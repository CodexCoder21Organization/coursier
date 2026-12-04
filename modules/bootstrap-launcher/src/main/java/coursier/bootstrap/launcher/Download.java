package coursier.bootstrap.launcher;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.MalformedURLException;
import java.net.URL;
import java.net.URLConnection;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import coursier.bootstrap.launcher.credentials.Credentials;
import coursier.bootstrap.launcher.credentials.DirectCredentials;
import coursier.paths.CachePath;

class Download {

    private final int concurrentDownloadCount;
    private final File cacheDir;
    private final List<DirectCredentials> directCredentials;

    Download(int concurrentDownloadCount, File cacheDir, List<DirectCredentials> directCredentials) {
        this.concurrentDownloadCount = concurrentDownloadCount;
        this.cacheDir = cacheDir;
        this.directCredentials = Collections.unmodifiableList(directCredentials);
    }

    static Download getDefault() {
        int concurrentDownloadCount;
        File cacheDir;
        List<DirectCredentials> directCredentials;
        String prop = System.getProperty("coursier.parallel-download-count");
        if (prop == null)
            concurrentDownloadCount = 6;
        else
            concurrentDownloadCount = Integer.parseUnsignedInt(prop);
        try {
            cacheDir = CachePath.defaultCacheDirectory();
        } catch (IOException ex) {
            throw new RuntimeException("Error creating cache directory", ex);
        }
        try {
            directCredentials = Credentials.credentials().stream()
                .flatMap(credentials -> {
                    try {
                        return credentials.get().stream();
                    } catch (IOException e) {
                        e.printStackTrace(System.err);
                        return Stream.empty();
                    }
                })
                .collect(Collectors.toList());
        } catch (IOException ex) {
            throw new RuntimeException("Error reading credentials", ex);
        }
        return new Download(concurrentDownloadCount, cacheDir, directCredentials);
    }

    private static final class DownloadFailed extends RuntimeException {
        final int exitCode;

        DownloadFailed(int exitCode) {
            this.exitCode = exitCode;
        }
    }

    private static void awaitCleanup(CountDownLatch completion, long waitMillis) throws IOException {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(waitMillis);
        boolean interrupted = Thread.interrupted();
        try {
            while (completion.getCount() != 0L) {
                long remaining = deadline - System.nanoTime();
                if (remaining <= 0L)
                    throw new IOException("Bootstrap output cleanup did not finish within " + waitMillis + " ms");
                try {
                    completion.await(remaining, TimeUnit.NANOSECONDS);
                } catch (InterruptedException ex) {
                    // The file is still owned here; restore interruption once
                    // the concurrent open or cleanup has finished.
                    interrupted = true;
                }
            }
        } finally {
            if (interrupted)
                Thread.currentThread().interrupt();
        }
    }

    private static final class DownloadOutput {
        final File file;
        final DownloadOperation operation;
        final AtomicBoolean opening = new AtomicBoolean();
        final AtomicBoolean closing = new AtomicBoolean();
        final CountDownLatch opened = new CountDownLatch(1);
        final CountDownLatch closed = new CountDownLatch(1);
        volatile OutputStream stream;
        volatile IOException cleanupFailure;

        DownloadOutput(File file, DownloadOperation operation) {
            this.file = file;
            this.operation = operation;
        }

        OutputStream open() throws IOException {
            if (!opening.compareAndSet(false, true))
                throw new InterruptedIOException("Download cancelled before opening " + file);
            try {
                stream = Files.newOutputStream(file.toPath());
                return stream;
            } finally {
                opened.countDown();
            }
        }

        void close() throws IOException {
            if (closing.compareAndSet(false, true)) {
                try {
                    // Claiming an unopened output prevents any later creation.
                    // An open already in flight publishes its handle first.
                    if (opening.compareAndSet(false, true))
                        opened.countDown();
                    awaitCleanup(opened, 2L * operation.cleanupWaitMillis.get());
                    try {
                        if (stream != null)
                            stream.close();
                    } catch (IOException ex) {
                        cleanupFailure = ex;
                    }
                    try {
                        Files.deleteIfExists(file.toPath());
                    } catch (IOException ex) {
                        if (cleanupFailure == null)
                            cleanupFailure = ex;
                        else
                            cleanupFailure.addSuppressed(ex);
                    }
                } catch (IOException ex) {
                    cleanupFailure = ex;
                } finally {
                    closed.countDown();
                }
            } else {
                // Do not release the file lock while a shutdown hook still
                // owns deletion, or it could delete a later caller's output.
                awaitCleanup(closed, 2L * operation.cleanupWaitMillis.get());
            }
            if (cleanupFailure != null)
                throw cleanupFailure;
        }
    }

    private static final class DownloadOperation {
        final ExecutorService pool;
        final AtomicBoolean cancelled = new AtomicBoolean();
        final AtomicLong cleanupWaitMillis = new AtomicLong(15000L + 60000L);
        final Set<DownloadOutput> outputs = Collections.newSetFromMap(new ConcurrentHashMap<DownloadOutput, Boolean>());

        DownloadOperation(ExecutorService pool) {
            this.pool = pool;
        }

        void closeForExit() {
            cancelled.set(true);
            pool.shutdownNow();
            IOException failure = null;
            for (DownloadOutput output : outputs) {
                try {
                    output.close();
                } catch (IOException ex) {
                    if (failure == null)
                        failure = ex;
                    else if (failure != ex)
                        failure.addSuppressed(ex);
                }
            }
            if (failure != null)
                throw new RuntimeException("Cannot remove incomplete bootstrap output during process exit", failure);
            // System.exit may have been requested by a download worker. Waiting
            // for that worker here would wait for this hook itself to return.
            // The JVM closes the remaining connections when process exit ends.
        }

        void close() {
            cancelled.set(true);
            pool.shutdownNow();
            // Socket reads need not react to interruption. Let their existing
            // connect/read limits expire, then wait for each worker's finally.
            long waitMillis = 2L * cleanupWaitMillis.get();
            long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(waitMillis);
            boolean interrupted = Thread.interrupted();
            try {
                while (!pool.isTerminated()) {
                    long remaining = deadline - System.nanoTime();
                    if (remaining <= 0L)
                        throw new IllegalStateException("Bootstrap download workers did not stop within " + waitMillis + " ms after cancellation");
                    try {
                        pool.awaitTermination(remaining, TimeUnit.NANOSECONDS);
                    } catch (InterruptedException ex) {
                        // Cleanup still owns these workers. Restore the caller's
                        // interruption only after their resources are released.
                        interrupted = true;
                    }
                }
            } finally {
                if (interrupted)
                    Thread.currentThread().interrupt();
            }
        }
    }

    private static void checkCancelled(DownloadOperation operation) throws InterruptedIOException {
        if (operation.cancelled.get() || Thread.currentThread().isInterrupted())
            throw new InterruptedIOException("Download cancelled");
    }

    List<URL> getLocalURLs(List<URL> urls) throws MalformedURLException {

        ThreadFactory threadFactory = new ThreadFactory() {
            AtomicInteger counter = new AtomicInteger(1);
            ThreadFactory defaultThreadFactory = Executors.defaultThreadFactory();
            public Thread newThread(Runnable r) {
                String name = "coursier-bootstrap-downloader-" + counter.getAndIncrement();
                Thread t = defaultThreadFactory.newThread(r);
                t.setName(name);
                t.setDaemon(false);
                return t;
            }
        };

        ExecutorService pool = Executors.newFixedThreadPool(concurrentDownloadCount, threadFactory);

        DownloadOperation operation = new DownloadOperation(pool);
        Thread shutdownHook = new Thread(operation::closeForExit, "coursier-bootstrap-download-cleanup");
        Runtime.getRuntime().addShutdownHook(shutdownHook);
        int exitCode;
        try {
            return getLocalURLs(urls, operation);
        } catch (DownloadFailed ex) {
            exitCode = ex.exitCode;
        } finally {
            try {
                operation.close();
            } finally {
                try {
                    Runtime.getRuntime().removeShutdownHook(shutdownHook);
                } catch (IllegalStateException ex) {
                    // JVM shutdown already started; the registered hook owns
                    // the same cleanup and must be allowed to finish it.
                }
            }
        }
        // System.exit skips worker finally blocks, so it belongs after cleanup.
        System.exit(exitCode);
        throw new IllegalStateException("Bootstrap process exit returned unexpectedly");
    }

    private static int timeoutMillis(String property, String jdkProperty, int defaultValue) {
        String value = System.getProperty(property);
        if (value != null) {
            try {
                int parsed = Integer.decode(value);
                if (parsed > 0)
                    return parsed;
            } catch (NumberFormatException ex) {
                throw new IllegalArgumentException(property + " must be positive integer milliseconds, but was '" + value + "'", ex);
            }
            throw new IllegalArgumentException(property + " must be positive integer milliseconds, but was '" + value + "'");
        }
        Integer existing = Integer.getInteger(jdkProperty);
        return existing != null && existing > 0 ? existing : defaultValue;
    }

    private void doDownload(URL url, File tmpDest, File dest, DownloadOperation operation) throws IOException {
        DownloadOutput downloadOutput = new DownloadOutput(tmpDest, operation);
        operation.outputs.add(downloadOutput);
        URLConnection conn = null;
        long size = -1L;
        long received = 0L;
        Throwable failure = null;
        try {
            checkCancelled(operation);
            conn = url.openConnection();
            conn.setConnectTimeout(timeoutMillis("coursier.bootstrap.connectTimeout", "sun.net.client.defaultConnectTimeout", 15000));
            conn.setReadTimeout(timeoutMillis("coursier.bootstrap.readTimeout", "sun.net.client.defaultReadTimeout", 60000));
            operation.cleanupWaitMillis.accumulateAndGet((long) conn.getConnectTimeout() + conn.getReadTimeout(), Math::max);
            checkCancelled(operation);
            if (conn instanceof HttpURLConnection) {
                final Optional<String> userInfoOpt = Optional.ofNullable(url.getUserInfo());
                final Optional<String> userInfoUserOpt = userInfoOpt.map(userInfo -> userInfo.split(":", 2)[0]);
                final Optional<DirectCredentials> directCredentialsOpt = directCredentials.stream()
                    .filter(DirectCredentials::isMatchHost)
                    .filter(credentials -> credentials.getUsernameOpt().isPresent() && (!userInfoUserOpt.isPresent() || credentials.getUsernameOpt().get().equals(userInfoUserOpt.get())))
                    .filter(credentials -> credentials.getPasswordOpt().isPresent())
                    .filter(credentials -> ("http".equals(url.getProtocol()) && !credentials.isHttpsOnly()) || "https".equals(url.getProtocol()))
                    .filter(credentials -> credentials.getHost().equals(url.getHost()))
                    .findFirst();
                final Optional<String> userOpt = userInfoUserOpt.map(Optional::of).orElse(directCredentialsOpt.flatMap(credentials -> credentials.getUsernameOpt())); // Java 9: .or(() -> directCredentialsOpt.flatMap(credentials -> credentials.getUsername()));
                final Optional<String> basicAuthOpt = userOpt.flatMap(user ->
                    userInfoOpt
                        .map(userInfo -> userInfo.split(":", 2))
                        .flatMap(userInfo -> (userInfo.length == 2) ? Optional.of(userInfo[1]) : Optional.empty())
                        .map(Optional::of).orElse(directCredentialsOpt.flatMap(credentials -> credentials.getPasswordOpt().map(password -> password.getValue()))) // Java 9: .or(() -> directCredentialsOpt.flatMap(credentials -> credentials.getPasswordOpt().map(password -> password.getValue())))
                        .map(password -> Base64.getEncoder().encodeToString((user + ":" + password).getBytes(StandardCharsets.UTF_8)))
                );
                if (basicAuthOpt.isPresent())
                    ((HttpURLConnection)conn).setRequestProperty("Authorization", "Basic " + basicAuthOpt.get());
            }
            long lastModified = conn.getLastModified();
            checkCancelled(operation);
            size = conn.getContentLengthLong();
            checkCancelled(operation);
            try (InputStream input = conn.getInputStream()) {
                checkCancelled(operation);
                try (OutputStream output = downloadOutput.open()) {
                    byte[] buffer = new byte[16384];
                    int count;
                    while ((count = input.read(buffer)) != -1) {
                        checkCancelled(operation);
                        output.write(buffer, 0, count);
                        received += count;
                    }
                }
            }
            checkCancelled(operation);
            // Seems java.net.HttpURLConnection doesn't always throw if the connection gets
            // abruptly closed during transfer, hence this extra check.
            if (size >= 0 && received != size)
                throw new IOException("Incomplete response body");
            tmpDest.setLastModified(lastModified);
            Files.move(tmpDest.toPath(), dest.toPath(), StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException ex) {
            IOException downloadFailure = new IOException("Error downloading " + url + " (expected " +
                    (size < 0 ? "unknown" : Long.toString(size)) + " B, got " + received + " B): " + ex.getMessage(), ex);
            failure = downloadFailure;
            throw downloadFailure;
        } catch (RuntimeException | Error ex) {
            failure = ex;
            throw ex;
        } finally {
            try {
                try {
                    downloadOutput.close();
                } catch (IOException cleanup) {
                    if (failure != null && failure != cleanup)
                        failure.addSuppressed(cleanup);
                    else if (failure == null)
                        throw cleanup;
                }
            } finally {
                operation.outputs.remove(downloadOutput);
                if (conn instanceof HttpURLConnection)
                    ((HttpURLConnection) conn).disconnect();
            }
        }
    }

    private List<URL> getLocalURLs(List<URL> urls, DownloadOperation operation) throws MalformedURLException {

        CompletionService<URL> completionService =
                new ExecutorCompletionService<>(operation.pool);

        List<URL> localURLs = new ArrayList<>();
        List<URL> missingURLs = new ArrayList<>();

        for (URL url : urls) {

            String protocol = url.getProtocol();

            if (protocol.equals("file") || protocol.equals("jar")) {
                localURLs.add(url);
            } else {
                // fourth argument is false because we don't want to store local files when bootstrapping
                File dest = CachePath.localFile(url.toString(), cacheDir, null, false);

                if (dest.exists()) {
                    localURLs.add(dest.toURI().toURL());
                } else {
                    missingURLs.add(url);
                }
            }
        }

        for (final URL url : missingURLs) {
            completionService.submit(() -> {
                // fourth argument is false because we don't want to store local files when bootstrapping
                final File dest = CachePath.localFile(url.toString(), cacheDir, null, false);
                boolean retry = true;
                boolean warnedConcurrentDownload = false;

                final File tmpDest = CachePath.temporaryFile(dest);
                final File lockFile = CachePath.lockFile(tmpDest);

                while (!dest.exists() && retry) {
                    checkCancelled(operation);
                    retry = false;

                    try (FileOutputStream out = CachePath.withStructureLock(cacheDir, () -> {
                        coursier.paths.Util.createDirectories(tmpDest.toPath().getParent());
                        coursier.paths.Util.createDirectories(lockFile.toPath().getParent());
                        coursier.paths.Util.createDirectories(dest.toPath().getParent());

                        return new FileOutputStream(lockFile);
                    })) {

                        try (FileLock lock = out.getChannel().tryLock()) {
                            if (lock == null) {
                                if (!warnedConcurrentDownload) {
                                    System.err.println("Waiting for ongoing concurrent download for " + url);
                                    warnedConcurrentDownload = true;
                                }
                                Thread.sleep(20L);
                                retry = true;
                            } else
                                try {
                                    doDownload(url, tmpDest, dest, operation);
                                }
                                finally {
                                    lockFile.delete();
                                }
                        }
                        catch (OverlappingFileLockException e) {
                            if (!warnedConcurrentDownload) {
                                System.err.println("Waiting for ongoing concurrent download for " + url);
                                warnedConcurrentDownload = true;
                            }
                            Thread.sleep(20L);
                            retry = true;
                        }
                        catch (IOException e) {
                            if (e.getMessage().contains("Resource deadlock avoided")) {
                                Thread.sleep(200L);
                                retry = true;
                            } else
                                throw e;
                        }
                    } catch (Exception e) {
                        // Cancellation is requested because another failure was
                        // already reported, or the caller is ending the operation.
                        if (!operation.cancelled.get())
                            System.err.println("Error while downloading " + url + ": " + e.getMessage());
                        throw e;
                    }
                }

                return dest.toURI().toURL();
            });
        }

        boolean useAnsiOutput = coursier.paths.Util.useAnsiOutput();
        String clearLine;
        String up;
        if (useAnsiOutput) {
            clearLine = "\033[2K";
            up = "\033[1A";
        } else {
            clearLine = "";
            up = "";
        }

        try {
            while (localURLs.size() < urls.size()) {
                Future<URL> future = completionService.take();
                try {
                    URL url = future.get();
                    localURLs.add(url);
                    int nowMissing = urls.size() - localURLs.size();
                    System.err.print(clearLine + "Downloaded " + (missingURLs.size() - nowMissing) + " missing file(s) / " + missingURLs.size() + "\n" + up);
                } catch (ExecutionException ex) {
                    // Error message already printed from the Callable above
                    throw new DownloadFailed(255);
                }
            }
        } catch (InterruptedException ex) {
            System.err.println("Interrupted");
            Thread.currentThread().interrupt();
            throw new DownloadFailed(1);
        }

        if (!missingURLs.isEmpty()) {
            System.err.print(clearLine);
        }

        return localURLs;
    }

}
