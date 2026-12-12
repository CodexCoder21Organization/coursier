package coursier.bootstrap.launcher

import java.io.{BufferedInputStream, File}
import java.net.{InetAddress, ServerSocket}
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.{Files, Path}
import java.util.concurrent.{CountDownLatch, Executors, TimeUnit}
import scala.jdk.CollectionConverters._
import utest._

object BootstrapDownloadCancellationTests extends TestSuite {
  val tests = Tests {
    def check(mode: String): Unit = {
      val root = Files.createTempDirectory("bootstrap-download-cancellation-")
      val cache = root.resolve("cache")
      val prefixSent = new CountDownLatch(1)
      val release = new CountDownLatch(1)
      val workers = Executors.newSingleThreadExecutor()
      val server = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
      var process: Process = null
      try {
        server.setSoTimeout(20000)
        val task = workers.submit(new Runnable {
          def run(): Unit = {
            val socket = server.accept()
            try {
              socket.setSoTimeout(20000)
              socket.setSendBufferSize(4096)
              val input = new BufferedInputStream(socket.getInputStream)
              val end = Array[Byte](13, 10, 13, 10)
              var matched = 0
              while (matched < end.length) {
                val value = input.read()
                if (value < 0) throw new java.io.EOFException("Request ended before headers")
                matched = if (value == end(matched)) matched + 1 else 0
              }
              val output = socket.getOutputStream
              output.write("HTTP/1.1 200 OK\r\nContent-Length: 16777216\r\nConnection: close\r\n\r\n".getBytes(UTF_8))
              val block = new Array[Byte](16384)
              // Socket backpressure makes cancellation follow a consumed prefix.
              (0 until 64).foreach(_ => output.write(block))
              output.flush()
              prefixSent.countDown()
              assert(release.await(30L, TimeUnit.SECONDS))
            }
            finally socket.close()
          }
        })
        val url = s"http://127.0.0.1:${server.getLocalPort}/streaming.jar"
        val resources = root.resolve("resources")
        val resourceDir = resources.resolve("coursier/bootstrap/launcher")
        Files.createDirectories(resourceDir)
        Files.write(resourceDir.resolve("bootstrap-jar-urls"), url.getBytes(UTF_8))
        Files.write(resourceDir.resolve("bootstrap.properties"), "bootstrap.mainClass=java.lang.String\n".getBytes(UTF_8))
        val javaCommand = new File(new File(System.getProperty("java.home"), "bin"), "java").getPath
        val output = root.resolve("output.log")
        val builder = new ProcessBuilder(
          javaCommand, "-Xmx32m", "-Dcoursier.parallel-download-count=1",
          "-Dcoursier.bootstrap.connectTimeout=5000", "-Dcoursier.bootstrap.readTimeout=5000",
          s"-Dcoursier.cache=$cache", s"-Duser.home=${root.resolve("home")}",
          s"-Djava.io.tmpdir=$root", "-cp",
          resources.toString + File.pathSeparator + System.getProperty("java.class.path"),
          "coursier.bootstrap.launcher.BootstrapDownloadCancellationTarget", mode
        ).redirectErrorStream(true).redirectOutput(output.toFile)
        builder.environment().clear()
        process = builder.start()
        assert(prefixSent.await(20L, TimeUnit.SECONDS))
        process.getOutputStream.write(1)
        process.getOutputStream.flush()
        assert(process.waitFor(20L, TimeUnit.SECONDS))
        val text = new String(Files.readAllBytes(output), UTF_8).trim
        assert(process.exitValue() == (if (mode == "interrupt") 1 else 17))
        assert(text == (if (mode == "interrupt") "Interrupted" else ""))
        assert(release.getCount == 1L)
        val paths = Files.walk(cache)
        val unfinished = try paths.iterator().asScala.filter(path =>
          Files.isRegularFile(path) && path.getFileName.toString.endsWith(".part")
        ).map(path => path.toString -> Files.size(path)).toVector
        finally paths.close()
        assert(unfinished.isEmpty)
        release.countDown()
        task.get(20L, TimeUnit.SECONDS)
      }
      finally {
        release.countDown()
        try {
          if (process != null && process.isAlive) {
            process.destroyForcibly()
            assert(process.waitFor(20L, TimeUnit.SECONDS))
          }
        }
        finally {
          server.close()
          workers.shutdown()
          try assert(workers.awaitTermination(30L, TimeUnit.SECONDS))
          finally {
            val paths = Files.walk(root)
            try paths.sorted(java.util.Comparator.reverseOrder[Path]()).forEach(path => Files.delete(path))
            finally paths.close()
          }
        }
      }
    }

    test("interrupting the public launcher removes its partial download")(check("interrupt"))
    test("orderly process exit removes an active bootstrap download")(check("exit"))
  }
}

object BootstrapDownloadCancellationTarget {
  def main(args: Array[String]): Unit = {
    val launcher = new Thread(new Runnable {
      def run(): Unit = Launcher.main(Array.empty[String])
    }, "public-launcher-caller")
    launcher.start()
    if (System.in.read() != 1) throw new java.io.EOFException("Missing cancellation command")
    if (args(0) == "exit") System.exit(17)
    launcher.interrupt()
    launcher.join(20000L)
    assert(!launcher.isAlive)
  }
}
