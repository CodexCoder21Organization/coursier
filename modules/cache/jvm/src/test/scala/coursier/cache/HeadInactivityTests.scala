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

object HeadInactivityTests extends TestSuite {
  val tests = Tests {
    def scenario(watcher: Boolean): Unit = {
      val root = Files.createTempDirectory("coursier-head-inactivity-")
      var server: HttpServer = null
      var serverWorkers: ExecutorService = null
      var downloadWorkers: ExecutorService = null
      val releaseGet = new CountDownLatch(if (watcher) 1 else 0)
      val releaseHead = new CountDownLatch(1)
      val getStarted = new CountDownLatch(1)
      val headStarted = new CountDownLatch(1)
      val holdHead = new AtomicBoolean(true)
      try {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0)
        serverWorkers = Executors.newFixedThreadPool(3)
        downloadWorkers = Executors.newFixedThreadPool(4)
        server.setExecutor(serverWorkers)
        server.createContext("/artifact", exchange =>
          try {
            if (exchange.getRequestMethod == "HEAD") {
              headStarted.countDown()
              if (holdHead.get()) releaseHead.await()
              exchange.getResponseHeaders.set("Content-Length", "2")
              exchange.sendResponseHeaders(200, -1L)
            }
            else {
              exchange.sendResponseHeaders(200, 2L)
              exchange.getResponseBody.write(1)
              exchange.getResponseBody.flush()
              getStarted.countDown()
              releaseGet.await()
              exchange.getResponseBody.write(2)
            }
          }
          finally exchange.close()
        )
        server.start()
        val url = s"http://127.0.0.1:${server.getAddress.getPort}/artifact"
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
          retryBackoffMultiplier = 2.0
        )
        val artifact = Artifact(url)
        val owner = cache.file(artifact).run.future()(cache.ec)
        assert(getStarted.await(30L, TimeUnit.SECONDS))
        val pending = if (watcher) cache.file(artifact).run.future()(cache.ec)
        else {
          val completed = Await.result(owner, 30.seconds)
            .fold(error => throw new java.lang.AssertionError(error.describe), identity)
          assert(Files.readAllBytes(completed.toPath).toSeq == Seq[Byte](1, 2))
          cache.withCachePolicies(Seq(CachePolicy.Update)).withTtl(None)
            .file(artifact).run.future()(cache.ec)
        }
        assert(headStarted.await(30L, TimeUnit.SECONDS))
        // Complete the owner while the waiter's independent HEAD remains open.
        releaseGet.countDown()
        if (watcher) {
          val completed = Await.result(owner, 30.seconds)
            .fold(error => throw new java.lang.AssertionError(error.describe), identity)
          assert(Files.readAllBytes(completed.toPath).toSeq == Seq[Byte](1, 2))
        }
        val result = try Await.result(pending, 95.seconds)
        catch {
          case _: TimeoutException =>
            throw new java.lang.AssertionError("Repository HEAD remained pending while the server held its response open")
        }
        val error = result.left.toOption.getOrElse(
          throw new java.lang.AssertionError("A held HEAD request must report its failure")
        )
        val expected = if (watcher)
          s"download error: Caught java.net.SocketTimeoutException (Read timed out) while downloading $url"
        else
          s"download error: Caught java.net.SocketTimeoutException: Read timed out (Read timed out) while getting last modified time of $url"
        assert(error.describe == expected)
        holdHead.set(false)
        releaseHead.countDown()
        val recovered = Await.result(cache.file(artifact).run.future()(cache.ec), 30.seconds)
          .fold(error => throw new java.lang.AssertionError(error.describe), identity)
        assert(Files.readAllBytes(recovered.toPath).toSeq == Seq[Byte](1, 2))
      }
      finally {
        releaseGet.countDown()
        releaseHead.countDown()
        try if (server != null) server.stop(0)
        finally {
          if (serverWorkers != null) serverWorkers.shutdownNow()
          if (downloadWorkers != null) downloadWorkers.shutdownNow()
          try {
            if (serverWorkers != null)
              assert(serverWorkers.awaitTermination(10L, TimeUnit.SECONDS))
            if (downloadWorkers != null)
              assert(downloadWorkers.awaitTermination(10L, TimeUnit.SECONDS))
          }
          finally os.remove.all(os.Path(root))
        }
      }
    }

    test("update checks cannot wait indefinitely for HEAD headers") {
      scenario(watcher = false)
    }
    test("a same-file waiter cannot wait indefinitely for HEAD headers") {
      scenario(watcher = true)
    }
  }
}
