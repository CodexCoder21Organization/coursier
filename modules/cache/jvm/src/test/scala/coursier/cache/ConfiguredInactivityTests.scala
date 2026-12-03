package coursier.cache

import java.net.InetSocketAddress
import java.nio.file.Files
import java.util.concurrent.{CountDownLatch, ExecutorService, Executors, TimeUnit}
import java.util.concurrent.atomic.AtomicBoolean

import com.sun.net.httpserver.{HttpExchange, HttpServer}
import coursier.util.{Artifact, Task}
import utest._

import scala.concurrent.{Await, TimeoutException}
import scala.concurrent.duration._

object ConfiguredInactivityTests extends TestSuite {
  val tests = Tests {
    def withCacheServer(release: CountDownLatch)(
      handle: HttpExchange => Unit
    )(run: (HttpServer, FileCache[Task]) => Unit): Unit = {
      val root               = Files.createTempDirectory("coursier-configured-inactivity-")
      var server: HttpServer = null
      var serverWorkers: ExecutorService   = null
      var downloadWorkers: ExecutorService = null
      try {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0)
        serverWorkers = Executors.newFixedThreadPool(2)
        downloadWorkers = Executors.newFixedThreadPool(2)
        server.setExecutor(serverWorkers)
        server.createContext(
          "/",
          exchange =>
            try handle(exchange)
            finally exchange.close()
        )
        server.start()
        val cache = FileCache[Task](
          location = root.toFile,
          cachePolicies = Seq(CachePolicy.FetchMissing),
          checksums = Seq(None),
          credentials = Nil,
          logger = CacheLogger.nop,
          pool = downloadWorkers,
          ttl = None,
          localArtifactsShouldBeCached = false,
          followHttpToHttpsRedirections = true,
          followHttpsToHttpRedirections = false,
          maxRedirections = Some(20),
          sslRetry = 0,
          sslSocketFactoryOpt = None,
          hostnameVerifierOpt = None,
          retry = 0,
          bufferSize = 1024 * 1024,
          classLoaders = Nil,
          customHandlerFactory = None,
          clock = java.time.Clock.systemUTC(),
          retryBackoffInitialDelay = 10.milliseconds,
          retryBackoffMultiplier = 2.0,
          connectTimeoutMillisOpt = Some(1500),
          readTimeoutMillisOpt = Some(2000)
        )
        run(server, cache)
      }
      finally {
        release.countDown()
        var serverWorkersTerminated   = true
        var downloadWorkersTerminated = true
        try if (server != null) server.stop(0)
        finally
          try
            try if (serverWorkers != null) serverWorkers.shutdownNow()
            finally if (downloadWorkers != null) downloadWorkers.shutdownNow()
          finally
            try
              try if (serverWorkers != null)
                  serverWorkersTerminated = serverWorkers.awaitTermination(10L, TimeUnit.SECONDS)
              finally if (downloadWorkers != null)
                  downloadWorkersTerminated =
                    downloadWorkers.awaitTermination(10L, TimeUnit.SECONDS)
            finally os.remove.all(os.Path(root))
        assert(serverWorkersTerminated)
        assert(downloadWorkersTerminated)
      }
    }

    def heldResponse(redirected: Boolean, partialBody: Boolean): Unit = {
      val release         = new CountDownLatch(1)
      val heldRequest     = new CountDownLatch(1)
      val redirectRequest = new CountDownLatch(if (redirected) 1 else 0)
      val stalled         = new AtomicBoolean(true)
      val suffix          = if (partialBody) "body" else "headers"
      val destination     = if (redirected) s"/destination/$suffix" else s"/direct/$suffix"
      val requestPath     = if (redirected) s"/redirect/$suffix" else destination
      withCacheServer(release) { exchange =>
        val path = exchange.getRequestURI.getPath
        if (redirected && path == requestPath) {
          exchange.getResponseHeaders.set("Location", destination)
          exchange.sendResponseHeaders(302, -1L)
          redirectRequest.countDown()
        }
        else if (path == destination)
          if (stalled.get()) {
            if (partialBody) {
              exchange.sendResponseHeaders(200, 2L)
              exchange.getResponseBody.write(1)
              exchange.getResponseBody.flush()
            }
            heldRequest.countDown()
            release.await()
          }
          else {
            exchange.sendResponseHeaders(200, 2L)
            exchange.getResponseBody.write(Array[Byte](1, 2))
          }
        else exchange.sendResponseHeaders(404, -1L)
      } { (server, cache) =>
        val url      = s"http://127.0.0.1:${server.getAddress.getPort}$requestPath"
        val artifact = Artifact(url)
        val pending  = cache.file(artifact).run.future()(cache.ec)
        assert(redirectRequest.await(30L, TimeUnit.SECONDS))
        assert(heldRequest.await(30L, TimeUnit.SECONDS))
        val result =
          try Await.result(pending, 15.seconds)
          catch {
            case _: TimeoutException =>
              throw new java.lang.AssertionError(
                s"Configured request to $url remained pending while the repository held its response open"
              )
          }
        val error = result.left.toOption.getOrElse(
          throw new java.lang.AssertionError(s"Incomplete response from $url was accepted")
        )
        val expected = if (partialBody)
          s"download error: Invalid response framing from $url: expected 2 bytes, received 1 bytes (Read timed out)"
        else
          s"download error: Caught java.net.SocketTimeoutException (Read timed out) while downloading $url"
        assert(error.describe == expected)
        assert(release.getCount == 1L)
        stalled.set(false)
        release.countDown()
        val recovered = Await.result(cache.file(artifact).run.future()(cache.ec), 15.seconds)
          .fold(error => throw new java.lang.AssertionError(error.describe), identity)
        assert(Files.readAllBytes(recovered.toPath).toSeq == Seq[Byte](1, 2))
      }
    }

    test("configured limits bound direct response headers") {
      heldResponse(redirected = false, partialBody = false)
    }

    test("configured limits bound a direct partial body") {
      heldResponse(redirected = false, partialBody = true)
    }

    test("configured limits reach redirected response headers") {
      heldResponse(redirected = true, partialBody = false)
    }

    test("configured limits reach a redirected partial body") {
      heldResponse(redirected = true, partialBody = true)
    }

    test("body progress permits a transfer longer than one inactivity interval") {
      val release  = new CountDownLatch(1)
      val received = new CountDownLatch(1)
      val bytes    = (1 to 20).map(_.toByte).toArray
      withCacheServer(release)(exchange =>
        if (exchange.getRequestURI.getPath == "/progress") {
          exchange.sendResponseHeaders(200, bytes.length.toLong)
          received.countDown()
          // The socket's deadline runs in the OS, so real timed delivery is needed.
          // Twenty 200 ms gaps exceed the 2000 ms idle limit in total, while each
          // gap is much shorter. A ManualClock cannot advance this native deadline.
          bytes.foreach { byte =>
            Thread.sleep(200L)
            exchange.getResponseBody.write(byte.toInt & 0xff)
            exchange.getResponseBody.flush()
          }
        }
        else exchange.sendResponseHeaders(404, -1L)
      ) { (server, cache) =>
        val url     = s"http://127.0.0.1:${server.getAddress.getPort}/progress"
        val pending = cache.file(Artifact(url)).run.future()(cache.ec)
        assert(received.await(30L, TimeUnit.SECONDS))
        val file = Await.result(pending, 15.seconds)
          .fold(error => throw new java.lang.AssertionError(error.describe), identity)
        assert(Files.readAllBytes(file.toPath).toSeq == bytes.toSeq)
      }
    }
  }
}
