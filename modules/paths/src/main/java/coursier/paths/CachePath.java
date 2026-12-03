package coursier.paths;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.net.MalformedURLException;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Cache paths logic, shared by the cache and bootstrap modules
 */
public class CachePath {

    private static int maxStructureLockAttemptCount = Integer.getInteger("coursier.structure-lock-retry-count", 5);
    private static long structureLockInitialRetryDelay = Long.getLong("coursier.structure-lock-retry-initial-delay-ms", 10L);
    private static double structureLockRetryDelayMultiplier = Double.parseDouble(System.getProperty("coursier.structure-lock-retry-multiplier", "2.0"));

    private static boolean throwExceptions = Boolean.getBoolean("coursier.cache.throw-exceptions");

    // based on https://stackoverflow.com/questions/4571346/how-to-encode-url-to-avoid-special-characters-in-java/4605848#4605848
    // '/' was removed from the unsafe list
    private static String escape(String input) {
        StringBuilder resultStr = new StringBuilder();
        for (char ch : input.toCharArray()) {
            if (isUnsafe(ch)) {
                resultStr.append('%');
                resultStr.append(toHex(ch / 16));
                resultStr.append(toHex(ch % 16));
            } else {
                resultStr.append(ch);
            }
        }
        return resultStr.toString();
    }

    private static char toHex(int ch) {
        return (char) (ch < 10 ? '0' + ch : 'A' + ch - 10);
    }

    private static boolean isUnsafe(char ch) {
        return ch > 128 || " %$&+,:;=?@<>#%".indexOf(ch) >= 0;
    }

    public static File localFile(String url, File cache, String user, boolean localArtifactsShouldBeCached) throws MalformedURLException {

        if (url.startsWith("file:/") && !localArtifactsShouldBeCached) {
            try {
                return Paths.get(new URI(url)).toFile();
            } catch (URISyntaxException e) {
                // Legacy way of converting URL to files in coursier
                // Maybe we should just throw e instead…
                if (url.startsWith("file:///"))
                    return new File(url.substring("file://".length()));

                return new File(url.substring("file:".length()));
            }
        }

        String[] split = url.split(":", 2);
        if (split.length != 2)
            throw new MalformedURLException("No protocol found in URL " + url);

        String protocol = split[0];
        String remaining = split[1];

        if (remaining.startsWith("///"))
            remaining = remaining.substring("///".length());
        else if (remaining.startsWith("/"))
            remaining = remaining.substring("/".length());
        else
            throw new MalformedURLException("URL " + url + " doesn't contain an absolute path");

        if (remaining.endsWith("/"))
            // keeping directory content in .directory files
            remaining = remaining + ".directory";

        while (remaining.startsWith("/"))
            remaining = remaining.substring(1);

        String userPart = "";
        if (user != null)
            userPart = user + "@";

        Path localPath = cache.toPath().normalize().resolve(escape(protocol + "/" + userPart + remaining));
        if (!localPath.normalize().equals(localPath)) {
          throw new IllegalArgumentException(url + " contains at least one redundant path element");
        }

        return localPath.toFile();
    }

    public static File temporaryFile(File file) {
        File dir = file.getParentFile();
        String name = file.getName();
        return new File(dir, "." + name + ".part");
    }

    public static Path lockFile(Path path) {
        return path.getParent().resolve(path.getFileName().toString() + ".lock");
    }

    public static File lockFile(File file) {
        return new File(file.getParentFile(), file.getName() + ".lock");
    }

    public static File defaultCacheDirectory() throws IOException {
        return CoursierPaths.cacheDirectory();
    }

    public static File defaultArchiveCacheDirectory() throws IOException {
        return CoursierPaths.archiveCacheDirectory();
    }

    public static File defaultPriviledgedArchiveCacheDirectory() throws IOException {
        return CoursierPaths.priviledgedArchiveCacheDirectory();
    }

    public static File defaultDigestBasedCacheDirectory() throws IOException {
        return CoursierPaths.digestBasedCacheDirectory();
    }

    private static final ConcurrentHashMap<Path, StructureLockState> structureLocks = new ConcurrentHashMap<>();

    private static class StructureLockState {
        // Interned monitors also coordinate shaded copies of this class in the same JVM.
        final Object monitor;
        final Object ownerMonitor;
        // Accessed only by structureLocks.compute, including requests waiting on monitor.
        int users;
        // Accessed only under monitor; a nested callback never opens another channel.
        int depth;

        StructureLockState(Path lockFile) {
            String key = lockFile.toUri().toString();
            monitor = ("coursier-jvm-lock-" + key).intern();
            ownerMonitor = ("coursier-jvm-lock-owner-" + key).intern();
        }
    }

    private static class StructureLockException extends Exception {
        public StructureLockException(Exception parent) {
            super(parent);
        }
    }

    public static <V> V withStructureLock(File cache, Callable<V> callable) throws Exception {
        return withStructureLock(cache.toPath(), callable);
    }

    public static <V> V withStructureLock(Path cache, Callable<V> callable) throws Exception {

        int attemptCount = 1;
        long retryDelay = structureLockInitialRetryDelay;
        while (attemptCount < maxStructureLockAttemptCount) {
            attemptCount = attemptCount + 1;

            try {
                return withStructureLockOnce(cache, callable);
            }
            catch (StructureLockException ex) {

            }

            Thread.sleep(retryDelay);
            retryDelay = (long) (structureLockRetryDelayMultiplier * retryDelay);
        }

        return withStructureLockOnce(cache, callable);
    }

    private static <V> V withStructureLockOnce(Path cache, Callable<V> callable) throws Exception {
        Util.createDirectories(cache);
        Path file = cache.toRealPath().resolve(".structure.lock");
        if (Files.exists(file)) {
            try {
                file = file.toRealPath();
            } catch (NoSuchFileException ex) {
                // Older copies delete the lock file when they release it. A file removed
                // after the existence check is handled like one that was never there.
            }
        }
        final Path lockFile = file;
        StructureLockState state = structureLocks.compute(lockFile, (key, current) -> {
            StructureLockState result = current == null ? new StructureLockState(key) : current;
            result.users++;
            return result;
        });

        try {
            // Nested calls already own the canonical monitor and OS handle. In particular,
            // do not wait for an alias monitor held by a caller queued behind this callback.
            if (Thread.holdsLock(state.ownerMonitor)) {
                synchronized (state.monitor) {
                    return callWithStructureLock(state, callable);
                }
            }

            // Keep the original folder-path key: older relocated versions use this exact
            // monitor too. Canonical state below still coordinates aliases in current copies.
            synchronized (("coursier-jvm-lock-" + cache.toString()).intern()) {
                synchronized (state.monitor) {
                    // The owner monitor is held only after the OS lock is acquired. It also lets
                    // a nested request through another shaded copy reuse this thread's ownership.
                    if (state.depth > 0 || Thread.holdsLock(state.ownerMonitor))
                        return callWithStructureLock(state, callable);

                    try (FileChannel channel = openStructureLockChannel(lockFile)) {
                        try (FileLock lock = acquireStructureLock(channel)) {
                            synchronized (state.ownerMonitor) {
                                return callWithStructureLock(state, callable);
                            }
                        }
                    }
                }
            }
        } finally {
            // Queued and nested callers retain the same entry until their own final exit.
            structureLocks.compute(lockFile, (key, current) -> {
                current.users--;
                return current.users == 0 ? null : current;
            });
        }
    }

    private static FileChannel openStructureLockChannel(Path lockFile) throws Exception {
        try {
            return FileChannel.open(lockFile, StandardOpenOption.CREATE, StandardOpenOption.WRITE);
        } catch (FileNotFoundException ex) {
            throw throwExceptions ? ex : new StructureLockException(ex);
        }
    }

    private static FileLock acquireStructureLock(FileChannel channel) throws Exception {
        try {
            return channel.lock();
        } catch (FileNotFoundException ex) {
            throw throwExceptions ? ex : new StructureLockException(ex);
        } catch (OverlappingFileLockException ex) {
            throw throwExceptions ? ex : new StructureLockException(ex);
        }
    }

    private static <V> V callWithStructureLock(StructureLockState state, Callable<V> callable) throws Exception {
        state.depth++;
        try {
            return callable.call();
        } finally {
            state.depth--;
        }
    }
}
