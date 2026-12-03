package coursier.paths;

import java.io.*;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.nio.file.*;
import java.util.Comparator;
import java.util.concurrent.*;

/** Checks callback ordering through public structure-lock methods in two programs. */
public final class StructureLockReentryProbe {
    public static void main(String[] args) throws Exception {
        if (args[0].equals("observer")) {
            Path root = Paths.get(args[2]);
            BufferedReader commands = new BufferedReader(new InputStreamReader(System.in));
            say("READY");
            // Repeated handovers reuse the same cache and observer, as real callers do.
            for (int round = 0; round < 8; round++) {
                expect("CHECK", commands.readLine());
                Path events = root.resolve("callback-events-" + round);
                mark(events, "CHILD_ABOUT_TO_CALL");
                say("ABOUT_TO_CALL");
                locked(args[1], root, () -> {
                    mark(events, "CHILD_ENTERED");
                    try { return null; }
                    finally { mark(events, "CHILD_LEFT"); }
                });
                say("CALL_FINISHED");
                expect("AFTER", commands.readLine());
                locked(args[1], root, () -> { say("ENTERED_AFTER_RELEASE"); return null; });
            }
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
                // Serial rounds deliberately test handover and re-entry on the same cache.
                for (int round = 0; round < 8; round++) {
                    final Path events = root.resolve("callback-events-" + round);
                    final Path work = root.resolve("callback-work-" + round);
                    final Exception[] nestedFailure = new Exception[1];
                    locked(api, root, () -> {
                        mark(events, "PARENT_ENTERED");
                        try {
                            try {
                                String result = locked(nestedApi, requestedRoot, () -> {
                                    if (alias.equals("throw")) {
                                        return locked(nestedApi, root.resolve("."), () -> { throw callbackFailure; });
                                    }
                                    return "nested";
                                });
                                expect("nested", result);
                            } catch (Exception failure) {
                                nestedFailure[0] = failure;
                            }
                            if (nestedFailure[0] == callbackFailure)
                                expect("recovered", locked(nestedApi, requestedRoot, () -> "recovered"));
                            send(commands, "CHECK");
                            expect("ABOUT_TO_CALL", read(reader, output));
                            // Real protected work: publish and verify a durable payload. The verdict
                            // below is callback order, never silence or elapsed time.
                            writePayload(work);
                            return null;
                        } finally {
                            mark(events, "PARENT_LEFT");
                        }
                    });
                    expect("CALL_FINISHED", read(reader, output));
                    String actualOrder = new String(Files.readAllBytes(events), StandardCharsets.UTF_8);
                    expect("PARENT_ENTERED\nCHILD_ABOUT_TO_CALL\nPARENT_LEFT\nCHILD_ENTERED\nCHILD_LEFT\n", actualOrder);
                    if (alias.equals("throw")) {
                        if (nestedFailure[0] != callbackFailure)
                            throw new AssertionError("The exact nested callback failure must reach its caller", nestedFailure[0]);
                    } else if (nestedFailure[0] != null) {
                        throw new AssertionError("Nested request must succeed without releasing outer ownership", nestedFailure[0]);
                    }
                    send(commands, "AFTER");
                    expect("ENTERED_AFTER_RELEASE", read(reader, output));
                }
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
    private static void mark(Path events, String event) throws IOException {
        // This log belongs to the test, not the library. Its own lock gives both
        // programs one total order even if the callbacks incorrectly overlap.
        try (FileChannel channel = FileChannel.open(events, StandardOpenOption.CREATE,
                StandardOpenOption.WRITE, StandardOpenOption.APPEND);
             FileLock lock = channel.lock()) {
            ByteBuffer bytes = StandardCharsets.UTF_8.encode(event + "\n");
            while (bytes.hasRemaining()) channel.write(bytes);
        }
    }
    private static void writePayload(Path work) throws IOException {
        byte[] payload = new byte[128 * 4096];
        for (int i = 0; i < payload.length; i++) payload[i] = (byte) i;
        try (FileChannel channel = FileChannel.open(work, StandardOpenOption.CREATE,
                StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE)) {
            for (int block = 0; block < 128; block++) {
                ByteBuffer bytes = ByteBuffer.wrap(payload, block * 4096, 4096);
                while (bytes.hasRemaining()) channel.write(bytes);
                channel.force(true);
            }
        }
        if (!Arrays.equals(payload, Files.readAllBytes(work)))
            throw new AssertionError("Protected callback payload did not round-trip exactly");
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
