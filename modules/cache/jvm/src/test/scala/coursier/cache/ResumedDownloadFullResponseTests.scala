package coursier.cache

import java.net.{InetAddress, ServerSocket, Socket}
import java.nio.charset.StandardCharsets.US_ASCII
import java.nio.file.Files
import java.util.concurrent.{Executors, TimeUnit}

import coursier.util.{Artifact, Task}
import utest._

/** A full response after an interrupted transfer must replace the saved prefix. */
object ResumedDownloadFullResponseTests extends TestSuite {
  val tests = Tests {
    test("full response after an interrupted download replaces its prefix") {
      verifyFullResponseAfterInterruption()
    }
  }

  // Also supports a direct, single-attempt invocation of this exact scenario.
  def main(args: Array[String]): Unit = verifyFullResponseAfterInterruption()

  def verifyFullResponseAfterInterruption(): Unit = {
    val body = Array.tabulate[Byte](262144)(i => (i % 251).toByte)
    val prefix = body.take(65536)
    val directory = Files.createTempDirectory(java.nio.file.Paths.get("."), ".resumed-full-response-")
    val server = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
    val serving = Executors.newSingleThreadExecutor()
    val downloads = Executors.newFixedThreadPool(2)
    val sockets = new java.util.concurrent.CopyOnWriteArrayList[Socket]()
    try {
      val response = serving.submit(new java.util.concurrent.Callable[List[String]] {
        def call(): List[String] = {
          (0 until 2).map { index =>
            val socket = server.accept()
            sockets.add(socket)
            socket.setSoTimeout(10000)
            try {
              val input = socket.getInputStream
              val request = new java.io.ByteArrayOutputStream()
              var tail = 0
              while (tail != 0x0d0a0d0a) {
                val next = input.read()
                require(next >= 0, "Client closed before finishing its request headers")
                request.write(next)
                tail = (tail << 8) | next
              }
              val output = socket.getOutputStream
              if (index == 0) {
                // A real incomplete chunked body makes the client's stream read fail.
                output.write("HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\nConnection: close\r\n\r\n".getBytes(US_ASCII))
                output.write(s"${prefix.length.toHexString}\r\n".getBytes(US_ASCII))
                output.write(prefix)
                output.write("\r\n".getBytes(US_ASCII))
              } else {
                output.write(s"HTTP/1.1 200 OK\r\nContent-Length: ${body.length}\r\nConnection: close\r\n\r\n".getBytes(US_ASCII))
                output.write(body)
              }
              output.flush()
              request.toString("US-ASCII")
            } finally socket.close()
          }.toList
        }
      })
      val cache = FileCache[Task](directory.toFile).withPool(downloads)
      val artifact = Artifact(s"http://127.0.0.1:${server.getLocalPort}/body.bin")
      val interrupted = cache.file(artifact).run.unsafeRun(wrapExceptions = true)(cache.ec)
      assert(interrupted.isLeft)
      val recovered = cache.file(artifact).run.unsafeRun(wrapExceptions = true)(cache.ec)
        .fold(error => throw new Exception(error), identity)
      val requests = response.get(15, TimeUnit.SECONDS)
      val actual = Files.readAllBytes(recovered.toPath)
      println(s"served=${body.length} prefix=${prefix.length} returned=${actual.length} range=${requests.last.linesIterator.find(_.startsWith("Range:"))}")
      Predef.assert(java.util.Arrays.equals(actual, body),
        s"Expected exactly ${body.length} served bytes, but returned ${actual.length}; prefixPlusWhole=${java.util.Arrays.equals(actual, prefix ++ body)}")
    } finally {
      server.close()
      val iterator = sockets.iterator()
      while (iterator.hasNext) iterator.next().close()
      serving.shutdownNow()
      downloads.shutdownNow()
      assert(serving.awaitTermination(10, TimeUnit.SECONDS))
      assert(downloads.awaitTermination(10, TimeUnit.SECONDS))
      val paths = Files.walk(directory)
      try {
        val iterator = paths.sorted(java.util.Comparator.reverseOrder()).iterator()
        while (iterator.hasNext) Files.deleteIfExists(iterator.next())
      } finally paths.close()
    }
  }
}
