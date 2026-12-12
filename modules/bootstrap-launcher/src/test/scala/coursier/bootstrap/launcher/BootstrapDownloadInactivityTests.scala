package coursier.bootstrap.launcher

import java.io.{BufferedInputStream, ByteArrayOutputStream, File}
import java.net.{InetAddress, InetSocketAddress, ServerSocket, Socket, SocketException}
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.util.concurrent.{CountDownLatch, Executors, TimeUnit}
import java.util.concurrent.atomic.AtomicBoolean
import java.util.jar.{JarEntry, JarOutputStream}

import utest._

object BootstrapDownloadInactivityTests extends TestSuite {
  val tests = Tests {
    test("a silent partial body fails with byte counts and the same URL can recover") {
      val root             = Files.createTempDirectory("bootstrap-download-inactivity-")
      val release          = new CountDownLatch(1)
      val received         = new CountDownLatch(1)
      val ready            = new CountDownLatch(1)
      val finishedServing  = new CountDownLatch(1)
      val stalled          = new AtomicBoolean(true)
      val workers          = Executors.newSingleThreadExecutor()
      val server           = new ServerSocket(0, 2, InetAddress.getByName("127.0.0.1"))
      var process: Process = null
      try {
        val jarBytes = new ByteArrayOutputStream()
        val jar      = new JarOutputStream(jarBytes)
        try {
          jar.putNextEntry(new JarEntry("bootstrap-download-payload.txt"))
          jar.write("complete downloaded body".getBytes(UTF_8))
          jar.closeEntry()
        }
        finally jar.close()
        // Both responses are prepared before the timed child starts. Send the
        // headers and prefix in one write, with no first-response header work.
        val partial = ("HTTP/1.1 200 OK\r\nContent-Length: 23241\r\nConnection: close\r\n\r\n"
          .getBytes(UTF_8)) ++ new Array[Byte](3195)
        val complete =
          (s"HTTP/1.1 200 OK\r\nContent-Length: ${jarBytes.size()}\r\nConnection: close\r\n\r\n"
            .getBytes(UTF_8)) ++ jarBytes.toByteArray
        server.setSoTimeout(10000)
        workers.execute(new Runnable {
          def run(): Unit =
            try {
              ready.countDown()
              // Readiness, the stalled download, then recovery use this one server.
              (0 until 3).foreach { index =>
                val socket = server.accept()
                try {
                  socket.setSoTimeout(10000)
                  // Send prepared bytes before parsing the incoming request, so
                  // that parsing cannot consume the client's body-read budget.
                  val fault = index != 0 && stalled.get()
                  socket.getOutputStream.write(if (fault) partial else complete)
                  socket.getOutputStream.flush()
                  if (!fault) socket.shutdownOutput()
                  val input   = new BufferedInputStream(socket.getInputStream)
                  val end     = Array[Byte](13, 10, 13, 10)
                  var matched = 0
                  while (matched < end.length) {
                    val value = input.read()
                    if (value < 0) throw new java.io.EOFException(
                      "Bootstrap closed before its request headers completed"
                    )
                    matched = if (value == end(matched)) matched + 1 else 0
                  }
                  if (fault) {
                    received.countDown()
                    assert(release.await(30L, TimeUnit.SECONDS))
                  }
                }
                finally socket.close()
              }
            }
            catch {
              case _: SocketException if server.isClosed =>
              // Fixture cleanup ends an unused recovery accept after a failure.
            }
            finally finishedServing.countDown()
        })
        assert(ready.await(10L, TimeUnit.SECONDS))
        val readiness = new Socket()
        try {
          readiness.connect(new InetSocketAddress("127.0.0.1", server.getLocalPort), 10000)
          readiness.setSoTimeout(10000)
          readiness.getOutputStream.write(
            "GET /ready HTTP/1.1\r\nHost: localhost\r\nConnection: close\r\n\r\n".getBytes(UTF_8)
          )
          readiness.getOutputStream.flush()
          val response = new ByteArrayOutputStream()
          val input    = readiness.getInputStream
          val buffer   = new Array[Byte](1024)
          var count    = input.read(buffer)
          while (count != -1) {
            response.write(buffer, 0, count)
            count = input.read(buffer)
          }
          assert(response.toByteArray.toSeq == complete.toSeq)
        }
        finally readiness.close()

        val url         = s"http://127.0.0.1:${server.getLocalPort}/artifact.jar"
        val resources   = root.resolve("resources")
        val resourceDir = resources.resolve("coursier/bootstrap/launcher")
        Files.createDirectories(resourceDir)
        Files.write(resourceDir.resolve("bootstrap-jar-urls"), url.getBytes(UTF_8))
        Files.write(
          resourceDir.resolve("bootstrap.properties"),
          "bootstrap.mainClass=coursier.bootstrap.launcher.BootstrapDownloadTarget\n".getBytes(
            UTF_8
          )
        )
        val javaCommand = new File(new File(System.getProperty("java.home"), "bin"), "java").getPath
        val classpath =
          resources.toString + File.pathSeparator + System.getProperty("java.class.path")
        def launch(label: String): (Int, String) = {
          val output = root.resolve(s"$label.log")
          val builder = new ProcessBuilder(
            javaCommand,
            "-Xmx32m",
            "-Dsun.net.client.defaultConnectTimeout=0",
            "-Dsun.net.client.defaultReadTimeout=0",
            "-Dcoursier.bootstrap.connectTimeout=500",
            "-Dcoursier.bootstrap.readTimeout=200",
            s"-Dcoursier.cache=${root.resolve("cache")}",
            s"-Duser.home=${root.resolve("home")}",
            s"-Djava.io.tmpdir=$root",
            "-cp",
            classpath,
            "coursier.bootstrap.launcher.Launcher"
          )
            .redirectErrorStream(true).redirectOutput(output.toFile)
          builder.environment().clear()
          process = builder.start()
          if (label == "stalled") assert(received.await(10L, TimeUnit.SECONDS))
          val finished = process.waitFor(10L, TimeUnit.SECONDS)
          if (!finished) {
            process.destroyForcibly()
            assert(process.waitFor(10L, TimeUnit.SECONDS))
          }
          val text = new String(Files.readAllBytes(output), UTF_8)
          if (!finished) throw new java.lang.AssertionError(
            s"Bootstrap stayed pending after the server sent 3195 of 23241 bytes and went silent: $url\n$text"
          )
          (process.exitValue(), text.trim)
        }
        val failure = launch("stalled")
        assert(failure._1 == 255)
        assert(
          failure._2 == s"Error while downloading $url: Error downloading $url (expected 23241 B, got 3195 B): Read timed out"
        )
        assert(release.getCount == 1L)
        stalled.set(false)
        release.countDown()
        val recovery = launch("recovery")
        assert(recovery._1 == 0)
        assert(recovery._2 == "Downloaded 1 missing file(s) / 1\nBOOTSTRAP_DOWNLOAD_OK")
      }
      finally {
        release.countDown()
        try
          if (process != null && process.isAlive) {
            process.destroyForcibly()
            assert(process.waitFor(10L, TimeUnit.SECONDS))
          }
        finally {
          server.close()
          workers.shutdown()
          try {
            assert(finishedServing.await(10L, TimeUnit.SECONDS))
            assert(workers.awaitTermination(10L, TimeUnit.SECONDS))
          }
          finally {
            val paths = Files.walk(root)
            try paths.sorted(java.util.Comparator.reverseOrder[java.nio.file.Path]()).forEach(
                path => Files.delete(path)
              )
            finally paths.close()
          }
        }
      }
    }
  }
}

object BootstrapDownloadTarget {
  def main(args: Array[String]): Unit = {
    val input = Thread.currentThread().getContextClassLoader.getResourceAsStream(
      "bootstrap-download-payload.txt"
    )
    if (input == null) throw new java.lang.AssertionError("Downloaded jar payload is missing")
    try {
      val bytes  = new ByteArrayOutputStream()
      val buffer = new Array[Byte](1024)
      var count  = input.read(buffer)
      while (count >= 0) {
        bytes.write(buffer, 0, count)
        count = input.read(buffer)
      }
      assert(new String(bytes.toByteArray, UTF_8) == "complete downloaded body")
    }
    finally input.close()
    println("BOOTSTRAP_DOWNLOAD_OK")
  }
}
