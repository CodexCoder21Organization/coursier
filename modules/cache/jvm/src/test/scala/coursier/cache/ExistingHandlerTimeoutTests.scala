package coursier.cache

import java.io.File
import java.net.{HttpURLConnection, InetSocketAddress, SocketTimeoutException, URL, URLConnection, URLStreamHandler, URLStreamHandlerFactory}
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.util.concurrent.{CountDownLatch, Executors, TimeUnit}
import java.util.concurrent.atomic.AtomicBoolean

import com.sun.net.httpserver.HttpServer
import coursier.util.{Artifact, Task}
import utest._

import scala.concurrent.{Await, Future}
import scala.concurrent.duration._

object ExistingHandlerTimeoutTests extends TestSuite {
  val tests = Tests {
    def check(mode: String, connect: Int = 0, read: Int = 0): Unit = {
      val root = Files.createTempDirectory("coursier-handler-process-")
      var process: Process = null
      try {
        val output = root.resolve("output.txt")
        val javaCommand = new File(new File(System.getProperty("java.home"), "bin"), "java").getPath
        val builder = new ProcessBuilder(
          javaCommand, "-Xmx64m",
          s"-Dsun.net.client.defaultConnectTimeout=$connect",
          s"-Dsun.net.client.defaultReadTimeout=$read",
          "-cp", System.getProperty("java.class.path"),
          "coursier.cache.ExistingHandlerTimeoutProcess", mode
        ).redirectErrorStream(true).redirectOutput(output.toFile)
        Seq("JAVA_TOOL_OPTIONS", "_JAVA_OPTIONS", "JDK_JAVA_OPTIONS").foreach(builder.environment().remove(_))
        process = builder.start()
        val finished = process.waitFor(30L, TimeUnit.SECONDS)
        if (!finished) {
          process.destroyForcibly()
          assert(process.waitFor(10L, TimeUnit.SECONDS))
        }
        val text = new String(Files.readAllBytes(output), UTF_8)
        if (!finished || process.exitValue() != 0)
          throw new java.lang.AssertionError(s"Handler process mode=$mode finished=$finished exit=${process.exitValue()}:\n$text")
        assert(text.trim == s"OK $mode")
      }
      finally {
        try if (process != null && process.isAlive) {
          process.destroyForcibly()
          assert(process.waitFor(10L, TimeUnit.SECONDS))
        }
        finally os.remove.all(os.Path(root))
      }
    }

    test("existing handler limits bound a held response") { check("held") }
    test("each positive handler limit is retained independently") { check("independent") }
    test("explicit overrides replace handler limits even at default values") { check("explicit") }
    test("positive JDK properties do not replace positive handler limits") { check("jdk", 1234, 2345) }
    test("FileCache preserves handler limits across redirects and recovery") { check("cache") }
    test("FileCache explicit overrides replace handler limits") { check("cache-explicit") }
  }
}

object ExistingHandlerTimeoutProcess {
  def main(args: Array[String]): Unit = {
    val mode = args(0)
    val root = Files.createTempDirectory("coursier-handler-cache-")
    val release = new CountDownLatch(1)
    val received = new CountDownLatch(1)
    val stalled = new AtomicBoolean(true)
    val workers = Executors.newFixedThreadPool(4)
    val server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0)
    val downloadWorkers = Executors.newFixedThreadPool(2)
    val pending = scala.collection.mutable.ArrayBuffer.empty[Future[_]]
    val connections = scala.collection.mutable.ArrayBuffer.empty[HttpURLConnection]
    try {
      server.setExecutor(workers)
      server.createContext("/", exchange =>
        try {
          if (exchange.getRequestURI.getPath == "/redirect") {
            exchange.getResponseHeaders.set("Location", "/body")
            exchange.sendResponseHeaders(302, -1L)
          }
          else {
            exchange.sendResponseHeaders(200, 2L)
            exchange.getResponseBody.write(1)
            exchange.getResponseBody.flush()
            received.countDown()
            if (stalled.get()) release.await()
            exchange.getResponseBody.write(2)
          }
        }
        finally exchange.close()
      )
      server.start()
      val base = s"http://127.0.0.1:${server.getAddress.getPort}"
      def factory(connect: Int, read: Int): URLStreamHandlerFactory =
        new URLStreamHandlerFactory {
          def createURLStreamHandler(protocol: String): URLStreamHandler =
            if (protocol != "http") null
            else new URLStreamHandler {
              def openConnection(url: URL): URLConnection = {
                // A fresh ordinary URL uses the JDK HTTP handler, not this URL's handler.
                val connection = new URL(url.toExternalForm).openConnection().asInstanceOf[HttpURLConnection]
                connection.setConnectTimeout(connect)
                connection.setReadTimeout(read)
                connections.synchronized { connections += connection }
                connection
              }
            }
        }
      def builder(connect: Int, read: Int): ConnectionBuilder =
        ConnectionBuilder(base + "/body").withCustomHandlerFactory(Some(factory(connect, read)))
      def limits(connection: URLConnection, connect: Int, read: Int): Unit = {
        assert(connection.getConnectTimeout == connect)
        assert(connection.getReadTimeout == read)
      }
      def readFailure(connection: URLConnection): Unit = {
        val future = Future {
          val stream = connection.getInputStream
          try {
            assert(stream.read() == 1)
            val error = assertThrows[SocketTimeoutException] { stream.read() }
            assert(error.getMessage == "Read timed out")
          }
          finally stream.close()
        }(scala.concurrent.ExecutionContext.fromExecutor(downloadWorkers))
        pending += future
        assert(received.await(10L, TimeUnit.SECONDS))
        Await.result(future, 10.seconds)
        assert(release.getCount == 1L)
      }
      mode match {
        case "held" | "jdk" =>
          val connection = builder(700, 900).connection()
          limits(connection, 700, 900)
          readFailure(connection)
        case "independent" =>
          limits(builder(700, 0).connection(), 700, 60000)
          limits(builder(0, 900).connection(), 15000, 900)
          limits(builder(70000, 90000).connection(), 70000, 90000)
        case "explicit" =>
          limits(builder(700, 900).withConnectTimeoutMillis(15000).connection(), 15000, 900)
          limits(builder(700, 900).withReadTimeoutMillis(60000).connection(), 700, 60000)
          limits(builder(700, 900).withConnectTimeoutMillis(300).withReadTimeoutMillis(400).connection(), 300, 400)
        case "cache" | "cache-explicit" =>
          val initial = FileCache[Task](
            location = root.toFile, cachePolicies = Seq(CachePolicy.FetchMissing),
            checksums = Seq(None), credentials = Nil, logger = CacheLogger.nop,
            pool = downloadWorkers, ttl = None, localArtifactsShouldBeCached = false,
            followHttpToHttpsRedirections = true, followHttpsToHttpRedirections = false,
            maxRedirections = Some(20), sslRetry = 0, sslSocketFactoryOpt = None,
            hostnameVerifierOpt = None, retry = 0, bufferSize = 1024,
            classLoaders = Nil, customHandlerFactory = Some(factory(700, 900)),
            clock = java.time.Clock.systemUTC(), retryBackoffInitialDelay = 10.milliseconds,
            retryBackoffMultiplier = 2.0
          )
          val cache = if (mode == "cache-explicit")
            initial.withConnectTimeoutMillis(300).withReadTimeoutMillis(400)
          else initial
          val artifact = Artifact(base + "/redirect")
          val future = cache.file(artifact).run.future()(cache.ec)
          pending += future
          assert(received.await(10L, TimeUnit.SECONDS))
          val result = Await.result(future, 10.seconds)
          val error = result.left.toOption.getOrElse(throw new java.lang.AssertionError("Incomplete body accepted"))
          assert(error.describe == s"download error: Invalid response framing from ${artifact.url}: expected 2 bytes, received 1 bytes (Read timed out)")
          assert(release.getCount == 1L)
          val expected = if (mode == "cache-explicit") (300, 400) else (700, 900)
          assert(connections.synchronized(connections.size) == 2)
          connections.synchronized(connections.foreach(c => limits(c, expected._1, expected._2)))
          stalled.set(false)
          release.countDown()
          val recovery = cache.file(artifact).run.future()(cache.ec)
          pending += recovery
          val file = Await.result(recovery, 10.seconds).fold(e => throw new java.lang.AssertionError(e.describe), identity)
          assert(Files.readAllBytes(file.toPath).toSeq == Seq[Byte](1, 2))
        case _ => throw new IllegalArgumentException(s"Unknown handler test mode: $mode")
      }
    }
    finally {
      release.countDown()
      server.stop(0)
      // Finish continuations before shutting down the executor they borrow.
      try pending.foreach(f => Await.ready(f, 10.seconds))
      finally {
        connections.synchronized(connections.foreach(_.disconnect()))
        workers.shutdownNow()
        downloadWorkers.shutdownNow()
        try {
          assert(workers.awaitTermination(10L, TimeUnit.SECONDS))
          assert(downloadWorkers.awaitTermination(10L, TimeUnit.SECONDS))
        }
        finally os.remove.all(os.Path(root))
      }
    }
    println(s"OK $mode")
  }
}
