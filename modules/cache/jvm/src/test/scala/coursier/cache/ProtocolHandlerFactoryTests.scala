package coursier.cache

import java.net.{URL, URLConnection, URLStreamHandler, URLStreamHandlerFactory}
import java.nio.file.Files
import java.util.concurrent.{Executors, TimeUnit}

import coursier.util.{Artifact, Task}
import utest._

import scala.concurrent.Await
import scala.concurrent.duration._

object ProtocolHandlerFactoryTests extends TestSuite {
  val tests = Tests {
    def check(mode: String): Unit = {
      val directory = os.temp.dir(prefix = "protocol-handler-factory-")
      val pool      = Executors.newFixedThreadPool(2)
      try {
        val discoveredBytes = Array[Byte](0, 1, 2, -1, 42)
        val customBytes     = Array[Byte](9, 8, 7, 0, -128)
        val discoveredFile  = directory / "discovered artifact.bin"
        val customFile      = directory / "custom artifact.bin"
        os.write(discoveredFile, discoveredBytes)
        os.write(customFile, customBytes)

        val factory = new URLStreamHandlerFactory {
          override def createURLStreamHandler(protocol: String): URLStreamHandler =
            if (mode != "accept" || protocol != "curlfixture") null
            else
              new URLStreamHandler {
                override protected def openConnection(url: URL): URLConnection =
                  customFile.toIO.toURI.toURL.openConnection()
              }
        }
        val customFactory = if (mode == "absent") None else Some(factory)
        val cache = FileCache[Task]((directory / "cache").toIO)
          .withPool(pool)
          .withChecksums(Seq(None))
          .withClassLoaders(Seq(getClass.getClassLoader))
          .withCustomHandlerFactory(customFactory)
        val artifact = Artifact("curlfixture:" + discoveredFile.toIO.toURI.getRawPath)
        val result   = Await.result(cache.file(artifact).run.future()(cache.ec), 30.seconds)
        assert(result.isRight)
        val downloaded = result.fold(error => throw new Exception(error), identity)
        val bytes      = Files.readAllBytes(downloaded.toPath).toSeq
        val expected   = if (mode == "accept") customBytes.toSeq else discoveredBytes.toSeq
        assert(bytes == expected)
      }
      finally
        try {
          pool.shutdownNow()
          assert(pool.awaitTermination(10, TimeUnit.SECONDS))
        }
        finally os.remove.all(directory)
    }

    test("declining custom factory uses discovered handler") {
      check("decline")
    }
    test("accepting custom factory wins over discovered handler") {
      check("accept")
    }
    test("discovered handler works without custom factory") {
      check("absent")
    }
  }
}
