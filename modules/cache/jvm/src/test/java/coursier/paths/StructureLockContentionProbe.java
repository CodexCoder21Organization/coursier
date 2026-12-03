package coursier.paths;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicIntegerArray;

public final class StructureLockContentionProbe {
    public static void main(String[] args) throws Exception {
        Path directory = Files.createTempDirectory(Paths.get("").toAbsolutePath(), ".structure-lock-contention-");
        ExecutorService workers = Executors.newFixedThreadPool(16);
        CountDownLatch ready = new CountDownLatch(16);
        CountDownLatch start = new CountDownLatch(1);
        AtomicIntegerArray active = new AtomicIntegerArray(8);
        AtomicInteger completed = new AtomicInteger();
        List<Future<?>> calls = new ArrayList<>();
        try {
            List<Path> roots = new ArrayList<>();
            for (int index = 0; index < 8; index++) roots.add(Files.createDirectory(directory.resolve("root-" + index)));
            for (int worker = 0; worker < 16; worker++) {
                final int caller = worker;
                calls.add(workers.submit(() -> {
                    ready.countDown();
                    if (!start.await(20, TimeUnit.SECONDS)) throw new AssertionError("Callers did not start");
                    for (int iteration = 0; iteration < 128; iteration++) {
                        final int rootIndex = (caller + iteration) % roots.size();
                        final Path root = roots.get(rootIndex);
                        final Path alias = iteration % 2 == 0 ? root.resolve(".") : Paths.get("").toAbsolutePath().relativize(root);
                        final boolean fileApi = (caller + iteration) % 2 == 0;
                        locked(fileApi, alias, () -> {
                            if (active.incrementAndGet(rootIndex) != 1)
                                throw new AssertionError("Two callbacks own root " + rootIndex);
                            try {
                                if (!"nested".equals(locked(!fileApi, root, () -> "nested")))
                                    throw new AssertionError("Nested result was lost");
                                IOException expected = new IOException("nested work stopped");
                                try {
                                    locked(!fileApi, alias, () -> { throw expected; });
                                    throw new AssertionError("Nested work must report its failure");
                                } catch (IOException observed) {
                                    if (observed != expected) throw observed;
                                }
                                completed.incrementAndGet();
                            } finally {
                                active.decrementAndGet(rootIndex);
                            }
                            return null;
                        });
                    }
                    return null;
                }));
            }
            if (!ready.await(20, TimeUnit.SECONDS)) throw new AssertionError("Callers did not become ready");
            start.countDown();
            for (Future<?> call : calls) call.get(20, TimeUnit.SECONDS);
            if (completed.get() != 16 * 128) throw new AssertionError("Expected 2048 completed outer callbacks, got " + completed.get());
            for (int index = 0; index < roots.size(); index++)
                if (active.get(index) != 0) throw new AssertionError("Root " + index + " retained a callback");
        } finally {
            start.countDown();
            workers.shutdownNow();
            if (!workers.awaitTermination(5, TimeUnit.SECONDS)) throw new AssertionError("Callers did not stop");
            try (java.util.stream.Stream<Path> files = Files.walk(directory)) {
                for (Path path : files.sorted(Comparator.reverseOrder()).collect(java.util.stream.Collectors.toList())) Files.delete(path);
            }
        }
    }
    private static <T> T locked(boolean fileApi, Path root, Callable<T> callback) throws Exception {
        return fileApi ? CachePath.withStructureLock(root.toFile(), callback) : CachePath.withStructureLock(root, callback);
    }
}
