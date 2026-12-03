package coursier.cache

import java.net.InetSocketAddress
import java.nio.file.Files
import java.util.concurrent.{CountDownLatch, ExecutorService, Executors, TimeUnit}
import java.util.concurrent.atomic.{AtomicBoolean, AtomicInteger}

import com.sun.net.httpserver.HttpServer
import coursier.util.{Artifact, Task}
import utest._

import scala.concurrent.{Await, TimeoutException}
import scala.concurrent.duration._

object HeadInactivityTests extends TestSuite {
  val tests = Tests {
    def scenario(
      watcher: Boolean,
      readTimeoutMillis: Int = 60000,
      waitBound: FiniteDuration = 95.seconds
    ): Unit = {
      val root                             = Files.createTempDirectory("coursier-head-inactivity-")
      var server: HttpServer               = null
      var serverWorkers: ExecutorService   = null
      var downloadWorkers: ExecutorService = null
      val releaseGet                       = new CountDownLatch(if (watcher) 1 else 0)
      val releaseHead                      = new CountDownLatch(1)
      val getStarted                       = new CountDownLatch(1)
      val headStarted                      = new CountDownLatch(1)
      val holdHead                         = new AtomicBoolean(true)
      val headRequests                     = new AtomicInteger()
      val recoveryPhase                    = new AtomicBoolean(false)
      val recoveryGetStarted               = new CountDownLatch(1)
      val recoveryHeadStarted              = new CountDownLatch(1)
      val releaseRecoveryGet               = new CountDownLatch(1)
      try {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0)
        serverWorkers = Executors.newFixedThreadPool(3)
        downloadWorkers = Executors.newFixedThreadPool(4)
        server.setExecutor(serverWorkers)
        server.createContext(
          "/artifact",
          exchange =>
            try {
              val recovering = recoveryPhase.get()
              if (exchange.getRequestMethod == "HEAD") {
                headRequests.incrementAndGet()
                if (recovering) recoveryHeadStarted.countDown()
                headStarted.countDown()
                if (holdHead.get()) releaseHead.await()
                exchange.getResponseHeaders.set("Content-Length", "2")
                exchange.sendResponseHeaders(200, -1L)
              }
              else {
                exchange.sendResponseHeaders(200, 2L)
                exchange.getResponseBody.write(1)
                exchange.getResponseBody.flush()
                if (recovering) {
                  recoveryGetStarted.countDown()
                  releaseRecoveryGet.await()
                }
                else {
                  getStarted.countDown()
                  releaseGet.await()
                }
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
          retryBackoffMultiplier = 2.0,
          connectTimeoutMillisOpt = Some(15000),
          readTimeoutMillisOpt = Some(60000)
        )
        val artifact = Artifact(url)
        val owner    = cache.file(artifact).run.future()(cache.ec)
        assert(getStarted.await(30L, TimeUnit.SECONDS))
        val pendingCache = cache.withReadTimeoutMillis(readTimeoutMillis)
        val pending = if (watcher) pendingCache.file(artifact).run.future()(cache.ec)
        else {
          val completed = Await.result(owner, 30.seconds)
            .fold(error => throw new java.lang.AssertionError(error.describe), identity)
          assert(Files.readAllBytes(completed.toPath).toSeq == Seq[Byte](1, 2))
          pendingCache.withCachePolicies(Seq(CachePolicy.Update)).withTtl(None)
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
        val result =
          try Await.result(pending, waitBound)
          catch {
            case _: TimeoutException =>
              throw new java.lang.AssertionError(
                "Repository HEAD remained pending while the server held its response open"
              )
          }
        val error = result.left.toOption.getOrElse(
          throw new java.lang.AssertionError("A held HEAD request must report its failure")
        )
        val expected = if (watcher)
          s"download error: Caught java.net.SocketTimeoutException (Read timed out) while downloading $url"
        else
          s"download error: Caught java.net.SocketTimeoutException: Read timed out (Read timed out) while getting last modified time of $url"
        assert(error.describe == expected)
        val cached = Await.result(cache.file(artifact).run.future()(cache.ec), 30.seconds)
          .fold(error => throw new java.lang.AssertionError(error.describe), identity)
        assert(Files.readAllBytes(cached.toPath).toSeq == Seq[Byte](1, 2))
        val headsBeforeRecovery = headRequests.get()
        holdHead.set(false)
        if (watcher) recoveryPhase.set(true)
        releaseHead.countDown()
        if (watcher) {
          // Force another owner and waiter for the same URL through the public API.
          val recoveryOwner = cache.withCachePolicies(Seq(CachePolicy.ForceDownload))
            .file(artifact).run.future()(cache.ec)
          assert(recoveryGetStarted.await(30L, TimeUnit.SECONDS))
          val recoveryWaiter = pendingCache.withCachePolicies(Seq(CachePolicy.ForceDownload))
            .file(artifact).run.future()(cache.ec)
          assert(recoveryHeadStarted.await(30L, TimeUnit.SECONDS))
          releaseRecoveryGet.countDown()
          Seq(recoveryOwner, recoveryWaiter).foreach { future =>
            val recovered = Await.result(future, 30.seconds)
              .fold(error => throw new java.lang.AssertionError(error.describe), identity)
            assert(Files.readAllBytes(recovered.toPath).toSeq == Seq[Byte](1, 2))
          }
        }
        else {
          val recoveryCache = pendingCache.withCachePolicies(Seq(CachePolicy.Update)).withTtl(None)
          val recovered =
            Await.result(recoveryCache.file(artifact).run.future()(cache.ec), 30.seconds)
              .fold(error => throw new java.lang.AssertionError(error.describe), identity)
          assert(Files.readAllBytes(recovered.toPath).toSeq == Seq[Byte](1, 2))
        }
        assert(headRequests.get() == headsBeforeRecovery + 1)
      }
      finally {
        releaseGet.countDown()
        releaseHead.countDown()
        releaseRecoveryGet.countDown()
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

    test("update checks cannot wait indefinitely for HEAD headers") {
      scenario(watcher = false)
    }
    test("a same-file waiter cannot wait indefinitely for HEAD headers") {
      scenario(watcher = true)
    }
    test("configured limits reach update HEAD requests") {
      scenario(watcher = false, readTimeoutMillis = 2000, waitBound = 15.seconds)
    }
    test("configured limits reach same-file watcher HEAD requests") {
      scenario(watcher = true, readTimeoutMillis = 2000, waitBound = 15.seconds)
    }
  }
}
