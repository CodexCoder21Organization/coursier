package coursier.bootstrap.launcher

import java.io.{BufferedInputStream, ByteArrayOutputStream, File}
import java.net.{InetAddress, InetSocketAddress, ServerSocket, Socket, SocketException}
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.{Files, Path}
import java.util.concurrent.{CountDownLatch, Executors, TimeUnit}
import java.util.jar.{JarEntry, JarOutputStream}

import com.sun.net.httpserver.HttpServer
import utest._

object BootstrapDownloadBoundaryTests extends TestSuite {
  val tests = Tests {
    def check(mode: String): Unit = {
      val root              = Files.createTempDirectory("bootstrap-download-boundary-")
      val release           = new CountDownLatch(1)
      val requested         = new CountDownLatch(1)
      val workers           = Executors.newSingleThreadExecutor()
      val server            = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0)
      val rawServer         = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
      val rawReady          = new CountDownLatch(1)
      val rawFinished       = new CountDownLatch(1)
      var rawSocket: Socket = null
      var process: Process  = null
      try {
        val body = root.resolve("body.jar")
        val jar  = new JarOutputStream(Files.newOutputStream(body))
        try {
          jar.setLevel(0)
          if (mode == "large") {
            jar.putNextEntry(new JarEntry("large-unused-entry.bin"))
            val block = new Array[Byte](8192)
            // A real response larger than the launcher's whole 32 MiB heap.
            var remaining = 64 * 1024 * 1024
            while (remaining > 0) {
              jar.write(block)
              remaining -= block.length
            }
            jar.closeEntry()
          }
          jar.putNextEntry(new JarEntry("bootstrap-boundary-payload.txt"))
          jar.write("complete".getBytes(UTF_8))
          jar.closeEntry()
        }
        finally jar.close()
        server.setExecutor(workers)
        server.createContext(
          "/body.jar",
          exchange =>
            try {
              requested.countDown()
              mode match {
                case "headers" => assert(release.await(30L, TimeUnit.SECONDS))
                case _ =>
                  exchange.sendResponseHeaders(200, Files.size(body))
                  Files.copy(body, exchange.getResponseBody)
              }
            }
            finally exchange.close()
        )
        server.start()
        val useRaw = mode == "unknown" || mode == "truncated"
        val port = if (useRaw) {
          // Prepare framing before the client starts, so this exercises a silent
          // body rather than first-response header construction in HttpServer.
          val response =
            (if (mode == "unknown")
               "HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n2\r\n\u0001\u0002\r\n"
             else "HTTP/1.1 200 OK\r\nContent-Length: 100\r\nConnection: close\r\n\r\n\u0001\u0002")
              .getBytes(UTF_8)
          rawServer.setSoTimeout(10000)
          val readinessResponse =
            "HTTP/1.1 200 OK\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".getBytes(UTF_8)
          workers.execute(new Runnable {
            def run(): Unit =
              try {
                rawReady.countDown()
                (0 until 2).foreach { index =>
                  rawSocket = rawServer.accept()
                  try {
                    rawSocket.setSoTimeout(10000)
                    // Queue the prepared fault response before request parsing.
                    // Header parsing is setup work, outside the body condition.
                    rawSocket.getOutputStream.write(if (index == 0) readinessResponse else response)
                    rawSocket.getOutputStream.flush()
                    if (index == 0 || mode == "truncated") rawSocket.shutdownOutput()
                    val input   = new BufferedInputStream(rawSocket.getInputStream)
                    var matched = 0
                    val end     = Array[Byte](13, 10, 13, 10)
                    while (matched < end.length) {
                      val value = input.read()
                      if (value < 0) throw new java.io.EOFException(
                        "Bootstrap closed before its request headers completed"
                      )
                      matched = if (value == end(matched)) matched + 1 else 0
                    }
                    if (index != 0) {
                      requested.countDown()
                      if (mode == "unknown") assert(release.await(30L, TimeUnit.SECONDS))
                    }
                  }
                  finally rawSocket.close()
                }
              }
              catch {
                case _: SocketException if rawServer.isClosed =>
                // Fixture cleanup ends an unused accept after setup/test failure.
              }
              finally rawFinished.countDown()
          })
          assert(rawReady.await(10L, TimeUnit.SECONDS))
          // Complete a real request before starting a child with the short limit.
          val readiness = new Socket()
          try {
            readiness.connect(new InetSocketAddress("127.0.0.1", rawServer.getLocalPort), 10000)
            readiness.setSoTimeout(10000)
            readiness.getOutputStream.write(
              "GET /ready HTTP/1.1\r\nHost: localhost\r\nConnection: close\r\n\r\n".getBytes(UTF_8)
            )
            readiness.getOutputStream.flush()
            val bytes  = new ByteArrayOutputStream()
            val input  = readiness.getInputStream
            val buffer = new Array[Byte](1024)
            var count  = input.read(buffer)
            while (count != -1) {
              bytes.write(buffer, 0, count)
              count = input.read(buffer)
            }
            assert(bytes.toByteArray.toSeq == readinessResponse.toSeq)
          }
          finally readiness.close()
          rawServer.getLocalPort
        }
        else server.getAddress.getPort
        val url         = s"http://127.0.0.1:$port/body.jar"
        val resources   = root.resolve("resources")
        val resourceDir = resources.resolve("coursier/bootstrap/launcher")
        Files.createDirectories(resourceDir)
        Files.write(resourceDir.resolve("bootstrap-jar-urls"), url.getBytes(UTF_8))
        Files.write(
          resourceDir.resolve("bootstrap.properties"),
          "bootstrap.mainClass=coursier.bootstrap.launcher.BootstrapBoundaryTarget\n".getBytes(
            UTF_8
          )
        )
        val javaCommand = new File(new File(System.getProperty("java.home"), "bin"), "java").getPath
        val classpath =
          resources.toString + File.pathSeparator + System.getProperty("java.class.path")
        val settings = mode match {
          case "invalid-zero"     => Seq("-Dcoursier.bootstrap.readTimeout=0")
          case "invalid-negative" => Seq("-Dcoursier.bootstrap.connectTimeout=-1")
          case "invalid-text"     => Seq("-Dcoursier.bootstrap.readTimeout=invalid")
          case "jdk"              => Seq("-Dsun.net.client.defaultReadTimeout=200")
          case "large"            => Seq.empty
          case _ =>
            Seq("-Dcoursier.bootstrap.connectTimeout=500", "-Dcoursier.bootstrap.readTimeout=200")
        }
        val output = root.resolve("output.log")
        val args = Seq(
          javaCommand,
          "-Xmx32m",
          "-XX:+HeapDumpOnOutOfMemoryError",
          s"-XX:HeapDumpPath=${root.resolve("heap.hprof")}",
          "-Dsun.net.client.defaultConnectTimeout=0",
          "-Dsun.net.client.defaultReadTimeout=0",
          s"-Dcoursier.cache=${root.resolve("cache")}",
          s"-Duser.home=${root.resolve("home")}",
          s"-Djava.io.tmpdir=$root"
        ) ++ settings ++
          Seq("-cp", classpath, "coursier.bootstrap.launcher.Launcher")
        val builder = new ProcessBuilder(args: _*)
          .redirectErrorStream(true).redirectOutput(output.toFile)
        builder.environment().clear()
        process = builder.start()
        val finished = process.waitFor(10L, TimeUnit.SECONDS)
        if (!finished) {
          process.destroyForcibly()
          assert(process.waitFor(10L, TimeUnit.SECONDS))
        }
        val text = new String(Files.readAllBytes(output), UTF_8).trim
        if (!finished) throw new java.lang.AssertionError(
          s"Bootstrap stayed pending for mode=$mode after the loopback server stopped sending: $url\n$text"
        )
        val expectedError = mode match {
          case "headers" =>
            Some("Error downloading " + url + " (expected unknown B, got 0 B): Read timed out")
          case "unknown" =>
            Some("Error downloading " + url + " (expected unknown B, got 2 B): Read timed out")
          case "truncated" => Some(
              "Error downloading " + url + " (expected 100 B, got 2 B): Incomplete response body"
            )
          case "invalid-zero" => Some(
              "coursier.bootstrap.readTimeout must be positive integer milliseconds, but was '0'"
            )
          case "invalid-negative" => Some(
              "coursier.bootstrap.connectTimeout must be positive integer milliseconds, but was '-1'"
            )
          case "invalid-text" => Some(
              "coursier.bootstrap.readTimeout must be positive integer milliseconds, but was 'invalid'"
            )
          case _ => None
        }
        expectedError match {
          case Some(error) =>
            assert(process.exitValue() == 255)
            assert(text == s"Error while downloading $url: $error")
            assert(release.getCount == 1L)
          case None =>
            if (process.exitValue() != 0) throw new java.lang.AssertionError(
              s"Bootstrap must launch the complete download for mode=$mode, but exited ${process.exitValue()}:\n$text"
            )
            assert(text == "Downloaded 1 missing file(s) / 1\nBOOTSTRAP_BOUNDARY_OK")
        }
        if (mode == "headers" || mode == "unknown") assert(requested.getCount == 0L)
      }
      finally {
        release.countDown()
        try
          if (process != null && process.isAlive) {
            process.destroyForcibly()
            assert(process.waitFor(10L, TimeUnit.SECONDS))
          }
        finally
          try {
            rawServer.close()
            if (mode == "unknown" || mode == "truncated") {
              assert(rawFinished.await(10L, TimeUnit.SECONDS))
              if (rawSocket != null) rawSocket.close()
            }
          }
          finally {
            server.stop(0)
            workers.shutdown()
            try assert(workers.awaitTermination(10L, TimeUnit.SECONDS))
            finally {
              val paths = Files.walk(root)
              try paths.sorted(java.util.Comparator.reverseOrder[Path]()).forEach(path =>
                  Files.delete(path)
                )
              finally paths.close()
            }
          }
      }
    }

    test("silent response headers fail with the URL and zero received bytes")(check("headers"))
    test("silent chunked bodies report the bytes already received")(check("unknown"))
    test("a closed incomplete body reports its full byte counts")(check("truncated"))
    test("a body larger than the child heap streams and launches successfully")(check("large"))
    test("zero bootstrap timeout is rejected")(check("invalid-zero"))
    test("negative bootstrap timeout is rejected")(check("invalid-negative"))
    test("malformed bootstrap timeout is rejected")(check("invalid-text"))
    test("positive existing JDK settings allow complete downloads")(check("jdk"))
  }
}

object BootstrapBoundaryTarget {
  def main(args: Array[String]): Unit = {
    val input = Thread.currentThread().getContextClassLoader
      .getResourceAsStream("bootstrap-boundary-payload.txt")
    if (input == null) throw new java.lang.AssertionError("Downloaded payload is missing")
    try {
      val expected = "complete".getBytes(UTF_8)
      expected.foreach(value => assert(input.read() == (value & 0xff)))
      assert(input.read() == -1)
    }
    finally input.close()
    println("BOOTSTRAP_BOUNDARY_OK")
  }
}
