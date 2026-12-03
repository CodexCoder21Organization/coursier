package coursier.paths;

import java.io.IOException;
import java.nio.file.*;
import java.util.Comparator;
import java.util.concurrent.*;

/** Calls the current API alongside an unchanged, package-relocated main-version class. */
public final class StructureLockCompatibilityProbe {
    public static void main(String[] args) throws Exception {
        Path root = Files.createTempDirectory("structure-lock-versions-").toRealPath();
        Path requested = args.length < 2 ? root : args[1].equals("dot") ? root.resolve(".")
            : Paths.get("").toAbsolutePath().relativize(root);
        ExecutorService caller = Executors.newSingleThreadExecutor();
        boolean legacyOwner = args[0].equals("legacy-owner");
        try {
            CountDownLatch requesting = new CountDownLatch(1);
            Future<?>[] waiter = new Future<?>[1];
            String ownerResult = locked(legacyOwner, requested, () -> {
                waiter[0] = caller.submit(() -> {
                    requesting.countDown();
                    return locked(!legacyOwner, requested, () -> "waiting callback finished");
                });
                if (!requesting.await(20, TimeUnit.SECONDS))
                    throw new AssertionError("The other version did not start its request");
                try {
                    Object result = waiter[0].get(5, TimeUnit.SECONDS);
                    throw new AssertionError("The other version entered while the owner callback was active: " + result);
                } catch (TimeoutException expected) {
                    // The owner callback deliberately stays active until the observation ends.
                } catch (ExecutionException failure) {
                    throw new AssertionError("The other version failed instead of waiting for the owner callback", failure.getCause());
                }
                return "owner callback finished";
            });
            if (!"owner callback finished".equals(ownerResult)) throw new AssertionError(ownerResult);
            if (!"waiting callback finished".equals(waiter[0].get(20, TimeUnit.SECONDS)))
                throw new AssertionError("The waiting version did not finish after the owner returned");
        } finally {
            caller.shutdownNow();
            if (!caller.awaitTermination(5, TimeUnit.SECONDS)) throw new AssertionError("Caller did not stop");
            try (java.util.stream.Stream<Path> files = Files.walk(root)) {
                for (Path path : files.sorted(Comparator.reverseOrder()).collect(java.util.stream.Collectors.toList())) Files.delete(path);
            }
        }
    }
    private static <T> T locked(boolean legacy, Path root, Callable<T> callback) throws Exception {
        return legacy ? coursier.paths.legacy.CachePath.withStructureLock(root.toFile(), callback)
            : CachePath.withStructureLock(root.toFile(), callback);
    }
}
