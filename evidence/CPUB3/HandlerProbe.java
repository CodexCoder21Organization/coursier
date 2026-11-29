import coursierapi.*;
import java.nio.file.*;
import java.util.*;
import java.util.jar.*;
public final class HandlerProbe {
  public static void main(String[] args) throws Exception {
    Path root = Files.createTempDirectory("r98-handler-");
    try {
      Path dir = root.resolve("repository/review/protocol/publication/1.0");
      Files.createDirectories(dir);
      Files.writeString(dir.resolve("publication-1.0.pom"), "<project><modelVersion>4.0.0</modelVersion><groupId>review.protocol</groupId><artifactId>publication</artifactId><version>1.0</version></project>");
      Path jar = dir.resolve("publication-1.0.jar");
      try (JarOutputStream out = new JarOutputStream(Files.newOutputStream(jar))) {
        out.putNextEntry(new JarEntry("payload")); out.write(new byte[] {1,2,3}); out.closeEntry();
      }
      Cache cache = Cache.create().withLocation(root.resolve("cache").toFile());
      if (args.length == 0 || !args[0].equals("no-factory")) cache = cache.withCustomHandlerFactory(protocol -> null);
      java.util.List<java.io.File> result = Fetch.create().withCache(cache)
        .withRepositories(MavenRepository.of("r98fallback:" + root.resolve("repository")))
        .addDependencies(Dependency.of("review.protocol", "publication", "1.0").withTransitive(false)).fetch();
      if (result.size() != 1 || !Arrays.equals(Files.readAllBytes(jar), Files.readAllBytes(result.get(0).toPath())))
        throw new AssertionError("The resolver must return the complete file through the discovered handler: " + result);
      System.out.println("PASS: public Fetch returns exact JAR bytes with a declining custom factory and a discoverable handler");
    } finally {
      try (java.util.stream.Stream<Path> paths = Files.walk(root)) {
        for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) Files.delete(path);
      }
    }
  }
}
