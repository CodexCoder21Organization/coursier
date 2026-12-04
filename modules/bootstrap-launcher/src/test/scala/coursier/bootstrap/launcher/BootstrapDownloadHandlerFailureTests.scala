package coursier.bootstrap.launcher

import java.io.{File, InputStream}
import java.net.{URL, URLConnection, URLStreamHandler, URLStreamHandlerFactory}
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.{Files, Path}
import java.util.concurrent.TimeUnit
import scala.jdk.CollectionConverters._
import utest._

object BootstrapDownloadHandlerFailureTests extends TestSuite {
  val tests = Tests {
    test("an unchecked URL handler failure removes its streamed partial output") {
      val root = Files.createTempDirectory("bootstrap-handler-failure-")
      var process: Process = null
      try {
        val cache = root.resolve("cache")
        val resources = root.resolve("resources")
        val resourceDir = resources.resolve("coursier/bootstrap/launcher")
        Files.createDirectories(resourceDir)
        Files.write(resourceDir.resolve("bootstrap-jar-urls"), "memory:/artifact.jar".getBytes(UTF_8))
        Files.write(resourceDir.resolve("bootstrap.properties"), "bootstrap.mainClass=java.lang.String\n".getBytes(UTF_8))
        val output = root.resolve("output.log")
        val javaCommand = new File(new File(System.getProperty("java.home"), "bin"), "java").getPath
        val builder = new ProcessBuilder(
          javaCommand, "-Xmx32m", s"-Dcoursier.cache=$cache",
          s"-Duser.home=${root.resolve("home")}", s"-Djava.io.tmpdir=$root", "-cp",
          resources.toString + File.pathSeparator + System.getProperty("java.class.path"),
          "coursier.bootstrap.launcher.BootstrapDownloadHandlerFailureTarget"
        ).redirectErrorStream(true).redirectOutput(output.toFile)
        builder.environment().clear()
        process = builder.start()
        assert(process.waitFor(20L, TimeUnit.SECONDS))
        val text = new String(Files.readAllBytes(output), UTF_8).trim
        assert(process.exitValue() == 255)
        assert(text == "Error while downloading memory:/artifact.jar: URL handler failed after 1048576 bytes")
        val paths = Files.walk(cache)
        val unfinished = try paths.iterator().asScala.filter(path =>
          Files.isRegularFile(path) && path.getFileName.toString.endsWith(".part")
        ).map(path => path.toString -> Files.size(path)).toVector
        finally paths.close()
        assert(unfinished.isEmpty)
      }
      finally {
        try {
          if (process != null && process.isAlive) {
            process.destroyForcibly()
            assert(process.waitFor(20L, TimeUnit.SECONDS))
          }
        }
        finally {
          val paths = Files.walk(root)
          try paths.sorted(java.util.Comparator.reverseOrder[Path]()).forEach(path => Files.delete(path))
          finally paths.close()
        }
      }
    }
  }
}

object BootstrapDownloadHandlerFailureTarget {
  def main(args: Array[String]): Unit = {
    // A caller-installed URL handler is a public URLConnection dependency. Its
    // unchecked stream failure cannot be produced by a normal loopback HTTP body.
    URL.setURLStreamHandlerFactory(new URLStreamHandlerFactory {
      def createURLStreamHandler(protocol: String): URLStreamHandler =
        if (protocol != "memory") null
        else new URLStreamHandler {
          def openConnection(url: URL): URLConnection = new URLConnection(url) {
            def connect(): Unit = ()
            override def getContentLengthLong(): Long = 16777216L
            override def getInputStream(): InputStream = new InputStream {
              private var remaining = 1048576
              override def read(bytes: Array[Byte], offset: Int, length: Int): Int = {
                if (remaining == 0)
                  throw new IllegalStateException("URL handler failed after 1048576 bytes")
                val count = math.min(length, remaining)
                java.util.Arrays.fill(bytes, offset, offset + count, 0.toByte)
                remaining -= count
                count
              }
              def read(): Int = {
                val bytes = new Array[Byte](1)
                read(bytes, 0, 1)
                bytes(0) & 0xff
              }
            }
          }
        }
    })
    Launcher.main(args)
  }
}
