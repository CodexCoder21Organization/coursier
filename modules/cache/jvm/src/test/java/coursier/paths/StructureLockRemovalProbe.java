package coursier.paths;

import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.nio.channels.FileChannel;
import java.nio.channels.SeekableByteChannel;
import java.nio.file.*;
import java.nio.file.attribute.*;
import java.nio.file.spi.FileSystemProvider;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

/** A real filesystem with an ordering gate after a successful file existence check. */
public final class StructureLockRemovalProbe {
    public static void main(String[] args) throws Exception {
        Path root = Files.createTempDirectory("structure-lock-removal-").toRealPath();
        ExecutorService owner = Executors.newSingleThreadExecutor();
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        try {
            Future<String> older = owner.submit(() -> coursier.paths.legacy.CachePath.withStructureLock(
                root.toFile(), () -> {
                    entered.countDown();
                    if (!release.await(20, TimeUnit.SECONDS)) throw new AssertionError("Older callback was not released");
                    return "older finished";
                }));
            if (!entered.await(20, TimeUnit.SECONDS)) throw new AssertionError("Older callback did not enter");
            AtomicInteger removals = new AtomicInteger();
            GateFileSystem fs = new GateFileSystem(root.getFileSystem(), () -> {
                release.countDown();
                try {
                    if (!"older finished".equals(older.get(20, TimeUnit.SECONDS)))
                        throw new AssertionError("Older call returned the wrong result");
                    removals.incrementAndGet();
                } catch (Exception e) { throw new IOException("Older public call did not finish", e); }
            });
            File request = new File(root.toString()) {
                @Override public Path toPath() { return fs.wrap(root); }
            };
            AtomicInteger callbacks = new AtomicInteger();
            String result;
            try {
                result = CachePath.withStructureLock(request, () -> {
                    callbacks.incrementAndGet();
                    if (removals.get() != 1) throw new AssertionError("Current callback ran before the older call finished");
                    return "current finished";
                });
            } catch (Exception e) {
                throw new AssertionError("Current File call must finish when the older owner removes its file after an existence check", e);
            }
            if (!"current finished".equals(result) || callbacks.get() != 1 || removals.get() != 1)
                throw new AssertionError("Expected one completed handover and one callback: " + result);
            if (!"File recovery".equals(CachePath.withStructureLock(root.toFile(), () -> "File recovery")))
                throw new AssertionError("File recovery failed");
            if (!"Path recovery".equals(CachePath.withStructureLock(root, () -> "Path recovery")))
                throw new AssertionError("Path recovery failed");
        } finally {
            release.countDown();
            owner.shutdownNow();
            if (!owner.awaitTermination(5, TimeUnit.SECONDS)) throw new AssertionError("Older caller did not stop");
            try (java.util.stream.Stream<Path> paths = Files.walk(root)) {
                for (Path path : (Iterable<Path>) paths.sorted(Comparator.reverseOrder())::iterator) Files.delete(path);
            }
        }
    }

    private interface AfterExistence { void run() throws IOException; }

    private static final class GateFileSystem extends FileSystem {
        final FileSystem delegate;
        final FileSystemProvider provider;
        GateFileSystem(FileSystem delegate, AfterExistence gate) {
            this.delegate = delegate;
            provider = new FileSystemProvider() {
                boolean gated;
                final FileSystemProvider base = delegate.provider();
                @Override public String getScheme() { return base.getScheme(); }
                @Override public FileSystem newFileSystem(URI uri, Map<String, ?> env) throws IOException { return base.newFileSystem(uri, env); }
                @Override public FileSystem getFileSystem(URI uri) { return GateFileSystem.this; }
                @Override public Path getPath(URI uri) { return wrap(base.getPath(uri)); }
                @Override public SeekableByteChannel newByteChannel(Path p, Set<? extends OpenOption> o, FileAttribute<?>... a) throws IOException { return base.newByteChannel(unwrap(p), o, a); }
                @Override public FileChannel newFileChannel(Path p, Set<? extends OpenOption> o, FileAttribute<?>... a) throws IOException { return base.newFileChannel(unwrap(p), o, a); }
                @Override public DirectoryStream<Path> newDirectoryStream(Path p, DirectoryStream.Filter<? super Path> f) throws IOException {
                    DirectoryStream<Path> stream = base.newDirectoryStream(unwrap(p), item -> f.accept(wrap(item)));
                    return new DirectoryStream<Path>() {
                        @Override public void close() throws IOException { stream.close(); }
                        @Override public Iterator<Path> iterator() {
                            Iterator<Path> items = stream.iterator();
                            return new Iterator<Path>() {
                                @Override public boolean hasNext() { return items.hasNext(); }
                                @Override public Path next() { return wrap(items.next()); }
                            };
                        }
                    };
                }
                @Override public void createDirectory(Path p, FileAttribute<?>... a) throws IOException { base.createDirectory(unwrap(p), a); }
                @Override public void delete(Path p) throws IOException { base.delete(unwrap(p)); }
                @Override public void copy(Path p, Path t, CopyOption... o) throws IOException { base.copy(unwrap(p), unwrap(t), o); }
                @Override public void move(Path p, Path t, CopyOption... o) throws IOException { base.move(unwrap(p), unwrap(t), o); }
                @Override public boolean isSameFile(Path p, Path t) throws IOException { return base.isSameFile(unwrap(p), unwrap(t)); }
                @Override public boolean isHidden(Path p) throws IOException { return base.isHidden(unwrap(p)); }
                @Override public FileStore getFileStore(Path p) throws IOException { return base.getFileStore(unwrap(p)); }
                @Override public void checkAccess(Path p, AccessMode... modes) throws IOException {
                    base.checkAccess(unwrap(p), modes);
                    if (!gated && modes.length == 0 && !Files.isDirectory(unwrap(p))) {
                        gated = true;
                        gate.run();
                    }
                }
                @Override public <V extends FileAttributeView> V getFileAttributeView(Path p, Class<V> t, LinkOption... o) { return base.getFileAttributeView(unwrap(p), t, o); }
                @Override public <A extends BasicFileAttributes> A readAttributes(Path p, Class<A> t, LinkOption... o) throws IOException { return base.readAttributes(unwrap(p), t, o); }
                @Override public Map<String, Object> readAttributes(Path p, String t, LinkOption... o) throws IOException { return base.readAttributes(unwrap(p), t, o); }
                @Override public void setAttribute(Path p, String n, Object v, LinkOption... o) throws IOException { base.setAttribute(unwrap(p), n, v, o); }
            };
        }
        Path wrap(Path path) { return path == null ? null : new GatePath(path, this); }
        static Path unwrap(Path path) { return path instanceof GatePath ? ((GatePath) path).delegate : path; }
        @Override public FileSystemProvider provider() { return provider; }
        @Override public void close() { /* The default filesystem belongs to the JVM. */ }
        @Override public boolean isOpen() { return delegate.isOpen(); }
        @Override public boolean isReadOnly() { return delegate.isReadOnly(); }
        @Override public String getSeparator() { return delegate.getSeparator(); }
        @Override public Iterable<Path> getRootDirectories() { List<Path> roots = new ArrayList<>(); for (Path p : delegate.getRootDirectories()) roots.add(wrap(p)); return roots; }
        @Override public Iterable<FileStore> getFileStores() { return delegate.getFileStores(); }
        @Override public Set<String> supportedFileAttributeViews() { return delegate.supportedFileAttributeViews(); }
        @Override public Path getPath(String first, String... more) { return wrap(delegate.getPath(first, more)); }
        @Override public PathMatcher getPathMatcher(String pattern) { PathMatcher matcher = delegate.getPathMatcher(pattern); return p -> matcher.matches(unwrap(p)); }
        @Override public UserPrincipalLookupService getUserPrincipalLookupService() { return delegate.getUserPrincipalLookupService(); }
        @Override public WatchService newWatchService() throws IOException { return delegate.newWatchService(); }
    }

    private static final class GatePath implements Path {
        final Path delegate;
        final GateFileSystem fs;
        GatePath(Path delegate, GateFileSystem fs) { this.delegate = delegate; this.fs = fs; }
        @Override public FileSystem getFileSystem() { return fs; }
        @Override public boolean isAbsolute() { return delegate.isAbsolute(); }
        @Override public Path getRoot() { return fs.wrap(delegate.getRoot()); }
        @Override public Path getFileName() { return fs.wrap(delegate.getFileName()); }
        @Override public Path getParent() { return fs.wrap(delegate.getParent()); }
        @Override public int getNameCount() { return delegate.getNameCount(); }
        @Override public Path getName(int i) { return fs.wrap(delegate.getName(i)); }
        @Override public Path subpath(int begin, int end) { return fs.wrap(delegate.subpath(begin, end)); }
        @Override public boolean startsWith(Path other) { return delegate.startsWith(GateFileSystem.unwrap(other)); }
        @Override public boolean startsWith(String other) { return delegate.startsWith(other); }
        @Override public boolean endsWith(Path other) { return delegate.endsWith(GateFileSystem.unwrap(other)); }
        @Override public boolean endsWith(String other) { return delegate.endsWith(other); }
        @Override public Path normalize() { return fs.wrap(delegate.normalize()); }
        @Override public Path resolve(Path other) { return fs.wrap(delegate.resolve(GateFileSystem.unwrap(other))); }
        @Override public Path resolve(String other) { return fs.wrap(delegate.resolve(other)); }
        @Override public Path resolveSibling(Path other) { return fs.wrap(delegate.resolveSibling(GateFileSystem.unwrap(other))); }
        @Override public Path resolveSibling(String other) { return fs.wrap(delegate.resolveSibling(other)); }
        @Override public Path relativize(Path other) { return fs.wrap(delegate.relativize(GateFileSystem.unwrap(other))); }
        @Override public URI toUri() { return delegate.toUri(); }
        @Override public Path toAbsolutePath() { return fs.wrap(delegate.toAbsolutePath()); }
        @Override public Path toRealPath(LinkOption... options) throws IOException { return fs.wrap(delegate.toRealPath(options)); }
        @Override public File toFile() { return delegate.toFile(); }
        @Override public WatchKey register(WatchService watcher, WatchEvent.Kind<?>[] events, WatchEvent.Modifier... modifiers) throws IOException { return delegate.register(watcher, events, modifiers); }
        @Override public WatchKey register(WatchService watcher, WatchEvent.Kind<?>... events) throws IOException { return delegate.register(watcher, events); }
        @Override public Iterator<Path> iterator() { List<Path> names = new ArrayList<>(); for (Path p : delegate) names.add(fs.wrap(p)); return names.iterator(); }
        @Override public int compareTo(Path other) { return delegate.compareTo(GateFileSystem.unwrap(other)); }
        @Override public boolean equals(Object other) { return other instanceof GatePath && fs == ((GatePath) other).fs && delegate.equals(((GatePath) other).delegate); }
        @Override public int hashCode() { return delegate.hashCode(); }
        @Override public String toString() { return delegate.toString(); }
    }
}
