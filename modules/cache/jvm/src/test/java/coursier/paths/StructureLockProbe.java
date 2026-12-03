package coursier.paths;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;

/** Public API probe; the parent observes only messages from callers' lock callbacks. */
public final class StructureLockProbe {
    public static void main(String[] args) throws Exception {
        if (args.length == 3 && args[0].equals("child")) {
            Path cache = Paths.get(args[2]);
            System.out.println("READY");
            System.out.flush();
            Callable<Void> callback = () -> {
                System.out.println("ENTERED");
                System.out.flush();
                if (!"RELEASE".equals(new BufferedReader(new InputStreamReader(System.in)).readLine()))
                    throw new AssertionError("The owner did not receive its release message");
                return null;
            };
            if (args[1].equals("file")) CachePath.withStructureLock(cache.toFile(), callback);
            else CachePath.withStructureLock(cache, callback);
            System.out.println("DONE");
            return;
        }
        String api = args[0];
        Path root = Files.createTempDirectory("structure-lock-public-probe-");
        ExecutorService readers = Executors.newCachedThreadPool();
        List<Process> children = new ArrayList<>();
        List<BufferedWriter> controls = new ArrayList<>();
        List<BufferedReader> outputs = new ArrayList<>();
        Throwable primaryFailure = null;
        try {
            for (int index = 0; index < 3; index++) {
                Process child = new ProcessBuilder(
                    Paths.get(System.getProperty("java.home"), "bin", "java").toString(),
                    "-cp", System.getProperty("java.class.path"),
                    "coursier.paths.StructureLockProbe", "child", api, root.toString()
                ).redirectError(ProcessBuilder.Redirect.INHERIT).start();
                children.add(child);
                controls.add(new BufferedWriter(new OutputStreamWriter(child.getOutputStream())));
                BufferedReader output = new BufferedReader(new InputStreamReader(child.getInputStream()));
                outputs.add(output);
                String ready = readers.submit(output::readLine).get(20, TimeUnit.SECONDS);
                if (!"READY".equals(ready)) throw new AssertionError("Child did not become ready: " + ready);
                Future<String> entered = readers.submit(output::readLine);
                if (index == 0) {
                    if (!"ENTERED".equals(entered.get(20, TimeUnit.SECONDS)))
                        throw new AssertionError("The first caller did not own the callback");
                    System.out.println(api + " A owns callback");
                    continue;
                }
                try {
                    String message = entered.get(5, TimeUnit.SECONDS);
                    throw new AssertionError(api + " caller " + index + " entered while the previous caller still owns its callback: " + message);
                } catch (TimeoutException expected) {
                    // The previous caller deliberately retains the public structure lock.
                }
                controls.get(index - 1).write("RELEASE\n");
                controls.get(index - 1).flush();
                if (!children.get(index - 1).waitFor(20, TimeUnit.SECONDS) || children.get(index - 1).exitValue() != 0)
                    throw new AssertionError("The previous lock call did not return successfully");
                if (!"ENTERED".equals(entered.get(20, TimeUnit.SECONDS)))
                    throw new AssertionError("The waiting caller did not acquire the released lock");
                System.out.println(api + " owner returned; next callback owns lock");
            }
            controls.get(2).write("RELEASE\n");
            controls.get(2).flush();
            if (!children.get(2).waitFor(20, TimeUnit.SECONDS) || children.get(2).exitValue() != 0)
                throw new AssertionError("The last lock call did not return successfully");
            IOException callbackFailure = new IOException("expected callback failure");
            try {
                locked(api, root, () -> { throw callbackFailure; });
                throw new AssertionError("A callback failure must reach the caller");
            } catch (IOException observed) {
                if (observed != callbackFailure) throw observed;
            }
            if (!"released".equals(locked(api, root, () -> "released")))
                throw new AssertionError("A callback failure must release the lock");
            Process abandonedOwner = new ProcessBuilder(
                Paths.get(System.getProperty("java.home"), "bin", "java").toString(),
                "-cp", System.getProperty("java.class.path"),
                "coursier.paths.StructureLockProbe", "child", api, root.toString()
            ).redirectError(ProcessBuilder.Redirect.INHERIT).start();
            children.add(abandonedOwner);
            controls.add(new BufferedWriter(new OutputStreamWriter(abandonedOwner.getOutputStream())));
            BufferedReader abandonedOutput = new BufferedReader(new InputStreamReader(abandonedOwner.getInputStream()));
            outputs.add(abandonedOutput);
            if (!"READY".equals(readers.submit(abandonedOutput::readLine).get(20, TimeUnit.SECONDS)) ||
                !"ENTERED".equals(readers.submit(abandonedOutput::readLine).get(20, TimeUnit.SECONDS)))
                throw new AssertionError("The process-exit owner did not acquire the lock");
            abandonedOwner.destroyForcibly();
            if (!abandonedOwner.waitFor(20, TimeUnit.SECONDS))
                throw new AssertionError("The process-exit owner did not stop");
            Future<String> recovered = readers.submit(() -> locked(api, root, () -> "recovered"));
            if (!"recovered".equals(recovered.get(20, TimeUnit.SECONDS)))
                throw new AssertionError("A caller must acquire the lock after the owner process exits");
            System.out.println("PASS " + api);
        } catch (Throwable failure) {
            primaryFailure = failure;
            throw failure;
        } finally {
            for (int index = 0; index < controls.size(); index++) {
                if (!children.get(index).isAlive()) continue;
                try { controls.get(index).write("RELEASE\n"); controls.get(index).flush(); }
                catch (IOException failure) {
                    if (primaryFailure != null) primaryFailure.addSuppressed(failure);
                    else throw failure;
                }
            }
            for (Process child : children) {
                if (!child.waitFor(5, TimeUnit.SECONDS)) child.destroyForcibly();
                if (!child.waitFor(5, TimeUnit.SECONDS)) throw new AssertionError("Child did not stop");
            }
            for (BufferedReader output : outputs) output.close();
            for (BufferedWriter control : controls) {
                try { control.close(); }
                catch (IOException failure) {
                    if (primaryFailure != null) primaryFailure.addSuppressed(failure);
                    else throw failure;
                }
            }
            readers.shutdownNow();
            if (!readers.awaitTermination(5, TimeUnit.SECONDS)) throw new AssertionError("Readers did not stop");
            try (java.util.stream.Stream<Path> files = Files.walk(root)) {
                for (Path path : files.sorted(Comparator.reverseOrder()).collect(java.util.stream.Collectors.toList())) Files.delete(path);
            }
        }
    }
    private static <T> T locked(String api, Path cache, Callable<T> callback) throws Exception {
        if (api.equals("file")) return CachePath.withStructureLock(cache.toFile(), callback);
        return CachePath.withStructureLock(cache, callback);
    }

}
