import coursierapi.Artifact;
import coursierapi.Cache;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

public final class SharedDownloadCaller {
    public static void main(String[] args) throws Exception {
        var pool = Executors.newFixedThreadPool(2);
        try {
            var file = Cache.create().withLocation(Path.of(args[0]).toFile()).withPool(pool)
                .get(Artifact.of(args[1]));
            byte[] bytes = Files.readAllBytes(file.toPath());
            System.out.println("OK " + bytes.length + " " + HexFormat.of().formatHex(
                MessageDigest.getInstance("SHA-256").digest(bytes)));
        } finally {
            pool.shutdownNow();
            if (!pool.awaitTermination(10, TimeUnit.SECONDS))
                throw new AssertionError("The download executor did not terminate");
        }
    }
}
