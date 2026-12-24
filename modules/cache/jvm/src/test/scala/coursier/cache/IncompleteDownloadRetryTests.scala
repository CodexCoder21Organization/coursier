package coursier.cache

import java.io.ByteArrayOutputStream
import java.net.{InetAddress, ServerSocket, Socket, SocketException}
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.util.zip.GZIPOutputStream
import java.util.concurrent.{Executors, TimeUnit}
import java.util.concurrent.atomic.{AtomicBoolean, AtomicInteger, AtomicReference}

import coursier.paths.CachePath
import coursier.util.{Artifact, Task}
import utest._

import scala.concurrent.{Await, ExecutionContext, Future}
import scala.concurrent.duration._

object IncompleteDownloadRetryTests extends TestSuite {
  private def scenario(
    shortBytes: Int,
    alwaysShort: Boolean = false,
    status: Int = 200,
    prefix: Boolean = false,
    attemptLimit: Int = CacheDefaults.defaultRetryCount,
    gzip: Boolean = false
  ): Unit = {
    val body = "complete artifact".getBytes(UTF_8)
    val wireBody = if (gzip) {
      val output  = new ByteArrayOutputStream()
      val encoder = new GZIPOutputStream(output)
      try encoder.write(body)
      finally encoder.close()
      output.toByteArray
    }
    else body
    val attempts        = math.max(1, attemptLimit)
    val directory       = Files.createTempDirectory("incomplete-download-retry")
    val server          = new ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
    val serverWorkers   = Executors.newSingleThreadExecutor()
    val downloadWorkers = Executors.newFixedThreadPool(2)
    val stopping        = new AtomicBoolean(false)
    val recovered       = new AtomicBoolean(false)
    val requests        = new AtomicInteger()
    val activeSocket    = new AtomicReference[Socket]()
    val serving = Future {
      while (!stopping.get()) {
        val accepted =
          try Some(server.accept())
          catch {
            // Closing the listener is how teardown ends the accept loop.
            case _: SocketException if stopping.get() => None
          }
        accepted.foreach { socket =>
          activeSocket.set(socket)
          try if (!stopping.get()) {
              val input = socket.getInputStream
              var tail  = 0
              while (tail != 0x0d0a0d0a) {
                val next = input.read()
                require(next >= 0, "Client closed before finishing request headers")
                tail = (tail << 8) | next
              }
              val attempt = requests.incrementAndGet()
              val sent = if (!recovered.get() && (alwaysShort || attempt == 1))
                wireBody.take(shortBytes)
              else wireBody
              val reason = status match {
                case 403 => "Forbidden"
                case 404 => "Not Found"
                case _   => "OK"
              }
              val output   = socket.getOutputStream
              val encoding = if (gzip) "Content-Encoding: gzip\r\n" else ""
              output.write(
                s"HTTP/1.1 $status $reason\r\nContent-Length: ${wireBody.length}\r\n${encoding}Connection: close\r\n\r\n".getBytes(
                  UTF_8
                )
              )
              output.write(sent)
              output.flush()
            }
          finally {
            socket.close()
            activeSocket.compareAndSet(socket, null)
          }
        }
      }
    }(ExecutionContext.fromExecutor(serverWorkers))
    try {
      val url      = s"http://127.0.0.1:${server.getLocalPort}/artifact"
      val artifact = Artifact(url)
      val cache = FileCache[Task](directory.toFile)
        .withPool(downloadWorkers)
        .withCachePolicies(Seq(CachePolicy.FetchMissing))
        .withChecksums(Seq(None))
        .withCredentials(Nil)
        .withRetry(attemptLimit)
      if (prefix) {
        // An interrupted process can leave this documented resumable prefix.
        val temporary = CachePath.temporaryFile(cache.localFile(url))
        Files.createDirectories(temporary.toPath.getParent)
        Files.write(temporary.toPath, body.take(3))
      }
      def fetch(): Either[ArtifactError, Seq[Byte]] =
        Await.result(cache.file(artifact).run.future()(cache.ec), 30.seconds)
          .map(file => Files.readAllBytes(file.toPath).toSeq)

      val first = fetch()
      if (status == 403 || status == 404) {
        val expected = if (status == 403) s"forbidden: $url" else s"not found: $url"
        assert(first.left.map(_.describe) == Left(expected))
        assert(requests.get() == 1)
      }
      else if (alwaysShort) {
        val expected =
          s"download error: Incomplete response from $url: expected ${wireBody.length} bytes, received $shortBytes bytes"
        assert(first.left.map(_.describe) == Left(expected))
        assert(requests.get() == attempts)
        val localOnly = cache.withCachePolicies(Seq(CachePolicy.LocalOnly))
        val absent = Await.result(localOnly.file(artifact).run.future()(localOnly.ec), 30.seconds)
        assert(absent.left.map(_.describe) == Left(s"not found: ${cache.localFile(url)}"))
        assert(requests.get() == attempts)
        recovered.set(true)
        // A new caller must download a complete artifact, never accept the failed prefix.
        assert(fetch() == Right(body.toSeq))
        assert(requests.get() == attempts + 1)
        assert(fetch() == Right(body.toSeq))
        assert(requests.get() == attempts + 1)
      }
      else {
        assert(first == Right(body.toSeq))
        val expectedRequests = if (prefix) 1 else 2
        assert(requests.get() == expectedRequests)
        assert(fetch() == Right(body.toSeq))
        assert(requests.get() == expectedRequests)
      }
    }
    finally {
      stopping.set(true)
      server.close()
      Option(activeSocket.get()).foreach(_.close())
      try Await.result(serving, 30.seconds)
      finally {
        serverWorkers.shutdownNow()
        downloadWorkers.shutdownNow()
        assert(serverWorkers.awaitTermination(10, TimeUnit.SECONDS))
        assert(downloadWorkers.awaitTermination(10, TimeUnit.SECONDS))
        os.remove.all(os.Path(directory))
      }
    }
  }

  val tests = Tests {
    test("short once")(scenario(4))
    test("zero bytes once")(scenario(0))
    test("one byte short once")(scenario("complete artifact".length - 1))
    test("always short and later recovery")(scenario(4, alwaysShort = true))
    test("explicit retry budget")(scenario(4, alwaysShort = true, attemptLimit = 2))
    test("disabled retry fails once and can recover") {
      scenario(4, alwaysShort = true, attemptLimit = 0)
    }
    test("short gzip once")(scenario(4, gzip = true))
    test("403 is not retried")(scenario(0, status = 403))
    test("404 is not retried")(scenario(0, status = 404))
    test("leftover prefix and full 200") {
      scenario("complete artifact".length, prefix = true)
    }
  }
}
