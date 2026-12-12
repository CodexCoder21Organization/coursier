package coursier.bootstrap.launcher

import java.io.{BufferedInputStream, File}
import java.net.{InetAddress, ServerSocket}
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.{Files, Path}
import java.util.concurrent.{CountDownLatch, Executors, TimeUnit}
import scala.jdk.CollectionConverters._
import utest._

object BootstrapDownloadConcurrentFailureTests extends TestSuite {
  val tests = Tests {
    test("a failed bootstrap removes partial output from sibling downloads") {
      val root = Files.createTempDirectory("bootstrap-concurrent-failure-")
      val cache = root.resolve("cache")
      val prefixSent = new CountDownLatch(1)
      val release = new CountDownLatch(1)
      val workers = Executors.newFixedThreadPool(2)
      val streaming = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
      val failing = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
      var process: Process = null
      try {
        streaming.setSoTimeout(20000)
        failing.setSoTimeout(20000)
        val streamingTask = workers.submit(new Runnable {
          def run(): Unit = {
            val socket = streaming.accept()
            try {
              socket.setSoTimeout(20000)
              socket.setSendBufferSize(4096)
              val input = new BufferedInputStream(socket.getInputStream)
              val end = Array[Byte](13, 10, 13, 10)
              var matched = 0
              while (matched < end.length) {
                val value = input.read()
                if (value < 0) throw new java.io.EOFException("Streaming request ended before headers")
                matched = if (value == end(matched)) matched + 1 else 0
              }
              val output = socket.getOutputStream
              output.write("HTTP/1.1 200 OK\r\nContent-Length: 16777216\r\nConnection: close\r\n\r\n".getBytes(UTF_8))
              val block = new Array[Byte](16384)
              // The small send buffer forces the child to consume the prefix before
              // the second server fails. No scheduler delay controls the ordering.
              (0 until 64).foreach(_ => output.write(block))
              output.flush()
              prefixSent.countDown()
              assert(release.await(30L, TimeUnit.SECONDS))
            }
            finally socket.close()
          }
        })
        val failingTask = workers.submit(new Runnable {
          def run(): Unit = {
            val socket = failing.accept()
            try {
              socket.setSoTimeout(20000)
              val input = new BufferedInputStream(socket.getInputStream)
              val end = Array[Byte](13, 10, 13, 10)
              var matched = 0
              while (matched < end.length) {
                val value = input.read()
                if (value < 0) throw new java.io.EOFException("Failing request ended before headers")
                matched = if (value == end(matched)) matched + 1 else 0
              }
              assert(prefixSent.await(20L, TimeUnit.SECONDS))
              socket.getOutputStream.write("HTTP/1.1 200 OK\r\nContent-Length: 100\r\nConnection: close\r\n\r\n12".getBytes(UTF_8))
              socket.getOutputStream.flush()
              socket.shutdownOutput()
            }
            finally socket.close()
          }
        })
        val streamingUrl = s"http://127.0.0.1:${streaming.getLocalPort}/streaming.jar"
        val failingUrl = s"http://127.0.0.1:${failing.getLocalPort}/failing.jar"
        val resources = root.resolve("resources")
        val resourceDir = resources.resolve("coursier/bootstrap/launcher")
        Files.createDirectories(resourceDir)
        Files.write(resourceDir.resolve("bootstrap-jar-urls"), s"$streamingUrl\n$failingUrl".getBytes(UTF_8))
        Files.write(resourceDir.resolve("bootstrap.properties"), "bootstrap.mainClass=java.lang.String\n".getBytes(UTF_8))
        val javaCommand = new File(new File(System.getProperty("java.home"), "bin"), "java").getPath
        val output = root.resolve("output.log")
        val builder = new ProcessBuilder(
          javaCommand, "-Xmx32m", "-Dcoursier.parallel-download-count=2",
          "-Dcoursier.bootstrap.connectTimeout=5000", "-Dcoursier.bootstrap.readTimeout=5000",
          s"-Dcoursier.cache=$cache", s"-Duser.home=${root.resolve("home")}",
          s"-Djava.io.tmpdir=$root", "-cp",
          resources.toString + File.pathSeparator + System.getProperty("java.class.path"),
          "coursier.bootstrap.launcher.Launcher"
        ).redirectErrorStream(true).redirectOutput(output.toFile)
        builder.environment().clear()
        process = builder.start()
        assert(process.waitFor(20L, TimeUnit.SECONDS))
        val text = new String(Files.readAllBytes(output), UTF_8).trim
        assert(process.exitValue() == 255)
        assert(text == s"Error while downloading $failingUrl: Error downloading $failingUrl (expected 100 B, got 2 B): Incomplete response body")
        assert(prefixSent.getCount == 0L)
        assert(release.getCount == 1L)
        // Inspect only the test-owned filesystem for leaked output after the public
        // CLI exits. The test does not seed or change the launcher's private files.
        val paths = Files.walk(cache)
        val unfinished = try paths.iterator().asScala.filter(path =>
          Files.isRegularFile(path) && path.getFileName.toString.endsWith(".part")
        ).map(path => path.toString -> Files.size(path)).toVector
        finally paths.close()
        assert(unfinished.isEmpty)
        release.countDown()
        streamingTask.get(20L, TimeUnit.SECONDS)
        failingTask.get(20L, TimeUnit.SECONDS)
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
          streaming.close()
          failing.close()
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
  }
}
