package coursier.paths;

import java.io.*;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.*;
import java.util.Comparator;
import java.util.concurrent.*;

/** Exercises public structure-lock calls against an independent process's real OS lock. */
public final class StructureLockReentryProbe {
    public static void main(String[] args) throws Exception {
        if (args[0].equals("observer")) {
            Path root = Paths.get(args[2]);
            BufferedReader commands = new BufferedReader(new InputStreamReader(System.in));
            say("READY");
            expect("CHECK", commands.readLine());
            boolean available;
            // A nonblocking OS request gives a positive verdict while the outer callback is held.
            // The observer is a different process, so closing its channel cannot release the owner's lock.
            try (FileChannel channel = FileChannel.open(root.resolve(".structure.lock"), StandardOpenOption.WRITE)) {
                try (FileLock lock = channel.tryLock()) {
                    available = lock != null;
                }
            }
            if (available) locked(args[1], root, () -> { say("ENTERED_WHILE_OUTER_ACTIVE"); return null; });
            else say("BLOCKED");
            expect("AFTER", commands.readLine());
            locked(args[1], root, () -> { say("ENTERED_AFTER_RELEASE"); return null; });
            return;
        }
        String api = args[0];
        String alias = args[1];
        Path root = Files.createTempDirectory(Paths.get("").toAbsolutePath(), ".structure-lock-reentry-");
        ExecutorService reader = Executors.newSingleThreadExecutor();
        Process child = null;
        try {
            final Path requestedRoot;
            if (alias.equals("symlink")) {
                requestedRoot = Files.createSymbolicLink(root.resolve("alias"), root);
            } else if (alias.equals("relative")) {
                requestedRoot = Paths.get("").toAbsolutePath().relativize(root);
            } else {
                requestedRoot = alias.equals("dot") ? root.resolve(".") : root;
            }
            final String nestedApi = alias.equals("mixed") ? (api.equals("file") ? "path" : "file") : api;
            final IOException callbackFailure = new IOException("nested callback failed partway");
            child = new ProcessBuilder(Paths.get(System.getProperty("java.home"), "bin", "java").toString(),
                "-cp", System.getProperty("java.class.path"), StructureLockReentryProbe.class.getName(),
                "observer", api, root.toString()).redirectError(ProcessBuilder.Redirect.INHERIT).start();
            try (BufferedReader output = new BufferedReader(new InputStreamReader(child.getInputStream()));
                 BufferedWriter commands = new BufferedWriter(new OutputStreamWriter(child.getOutputStream()))) {
                expect("READY", read(reader, output));
                locked(api, root, () -> {
                    Exception nestedFailure = null;
                    try {
                        String result = locked(nestedApi, requestedRoot, () -> {
                            if (alias.equals("throw")) {
                                return locked(nestedApi, root.resolve("."), () -> { throw callbackFailure; });
                            }
                            return "nested";
                        });
                        expect("nested", result);
                    } catch (Exception failure) {
                        nestedFailure = failure;
                    }
                    if (nestedFailure == callbackFailure)
                        expect("recovered", locked(nestedApi, requestedRoot, () -> "recovered"));
                    send(commands, "CHECK");
                    expect("BLOCKED", read(reader, output));
                    if (alias.equals("throw")) {
                        if (nestedFailure != callbackFailure)
                            throw new AssertionError("The exact nested callback failure must reach its caller", nestedFailure);
                    } else if (nestedFailure != null) {
                        throw new AssertionError("Nested request must succeed without releasing outer ownership", nestedFailure);
                    }
                    return null;
                });
                send(commands, "AFTER");
                expect("ENTERED_AFTER_RELEASE", read(reader, output));
                if (!child.waitFor(20, TimeUnit.SECONDS) || child.exitValue() != 0)
                    throw new AssertionError("Observer did not finish successfully");
            }
        } finally {
            if (child != null && child.isAlive()) {
                child.destroyForcibly();
                if (!child.waitFor(5, TimeUnit.SECONDS)) throw new AssertionError("Observer did not stop");
            }
            reader.shutdownNow();
            if (!reader.awaitTermination(5, TimeUnit.SECONDS)) throw new AssertionError("Reader did not stop");
            try (java.util.stream.Stream<Path> files = Files.walk(root)) {
                for (Path path : files.sorted(Comparator.reverseOrder()).collect(java.util.stream.Collectors.toList())) Files.delete(path);
            }
        }
    }
    private static <T> T locked(String api, Path root, Callable<T> callback) throws Exception {
        return api.equals("file") ? CachePath.withStructureLock(root.toFile(), callback) : CachePath.withStructureLock(root, callback);
    }
    private static String read(ExecutorService reader, BufferedReader output) throws Exception {
        return reader.submit(output::readLine).get(20, TimeUnit.SECONDS);
    }
    private static void send(BufferedWriter commands, String message) throws IOException {
        commands.write(message + "\n");
        commands.flush();
    }
    private static void say(String message) {
        System.out.println(message);
        System.out.flush();
    }
    private static void expect(String expected, String actual) {
        if (!expected.equals(actual)) throw new AssertionError("Expected " + expected + ", got " + actual);
    }
}
