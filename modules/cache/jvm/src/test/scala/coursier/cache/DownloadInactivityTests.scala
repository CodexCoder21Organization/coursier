package coursier.cache

import java.net.InetSocketAddress
import java.nio.file.Files
import java.util.concurrent.{CountDownLatch, ExecutorService, Executors, TimeUnit}
import java.util.concurrent.atomic.AtomicBoolean

import com.sun.net.httpserver.HttpServer
import coursier.util.{Artifact, Task}
import utest._

import scala.concurrent.{Await, TimeoutException}
import scala.concurrent.duration._

object DownloadInactivityTests extends TestSuite {
  val tests = Tests {
    test("a repository that stops sending releases the download and allows recovery") {
      val root                             = Files.createTempDirectory("coursier-inactivity-")
      var server: HttpServer               = null
      var serverWorkers: ExecutorService   = null
      var downloadWorkers: ExecutorService = null
      val release                          = new CountDownLatch(1)
      try {
        val received = new CountDownLatch(2)
        val stalled  = new AtomicBoolean(true)
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0)
        serverWorkers = Executors.newFixedThreadPool(2)
        downloadWorkers = Executors.newFixedThreadPool(2)
        server.setExecutor(serverWorkers)
        server.createContext(
          "/",
          exchange =>
            try
              if (stalled.get()) {
                if (exchange.getRequestURI.getPath == "/body") {
                  exchange.sendResponseHeaders(200, 2L)
                  exchange.getResponseBody.write(1)
                  exchange.getResponseBody.flush()
                }
                received.countDown()
                release.await()
              }
              else {
                exchange.sendResponseHeaders(200, 2L)
                exchange.getResponseBody.write(Array[Byte](1, 2))
              }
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
          connectTimeoutMillisOpt = Some(15000),
          readTimeoutMillisOpt = Some(60000)
        )
        implicit val executionContext: scala.concurrent.ExecutionContext = cache.ec
        val urls = Seq("headers", "body").map(path =>
          s"http://127.0.0.1:${server.getAddress.getPort}/$path"
        )
        val pending = urls.map(url => cache.file(Artifact(url)).run.future()(cache.ec))
        assert(received.await(30L, TimeUnit.SECONDS))
        val failures =
          try Await.result(scala.concurrent.Future.sequence(pending), 95.seconds)
          catch {
            case _: TimeoutException =>
              throw new java.lang.AssertionError(
                "Repository responses remained pending after receiving no bytes; both downloads must fail without the server closing them"
              )
          }
        failures.zip(urls).foreach { case (result, url) =>
          val error = result.left.toOption.getOrElse(
            throw new java.lang.AssertionError(s"Incomplete response from $url was accepted")
          )
          val expected = if (url.endsWith("/body"))
            s"download error: Invalid response framing from $url: expected 2 bytes, received 1 bytes (Read timed out)"
          else
            s"download error: Caught java.net.SocketTimeoutException (Read timed out) while downloading $url"
          assert(error.describe == expected)
        }
        // The same public cache and URLs must work after the peer recovers.
        stalled.set(false)
        release.countDown()
        urls.foreach { url =>
          val file = Await.result(cache.file(Artifact(url)).run.future()(cache.ec), 30.seconds)
            .fold(error => throw new java.lang.AssertionError(error.describe), identity)
          assert(Files.readAllBytes(file.toPath).toSeq == Seq[Byte](1, 2))
        }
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
  }
}
