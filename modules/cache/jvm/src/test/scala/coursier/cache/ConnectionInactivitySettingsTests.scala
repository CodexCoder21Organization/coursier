package coursier.cache

import java.io.File
import java.net.InetSocketAddress
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.util.concurrent.{ExecutorService, Executors, TimeUnit}

import com.sun.net.httpserver.HttpServer
import coursier.util.{Artifact, Task}
import utest._

import scala.concurrent.Await
import scala.concurrent.duration._

object ConnectionInactivitySettingsTests extends TestSuite {
  val tests = Tests {
    def checkDefaults(
      jdkConnect: Option[String],
      jdkRead: Option[String],
      expectedConnect: Int,
      expectedRead: Int
    ): Unit = {
      val root             = Files.createTempDirectory("coursier-inactivity-defaults-")
      var process: Process = null
      try {
        val outputPath  = root.resolve("child-output.txt")
        val javaCommand = new File(new File(System.getProperty("java.home"), "bin"), "java").getPath
        // Each fork gets explicit properties. Expected results never depend on the
        // parent JVM's timeout properties, and this JVM's properties are not changed.
        val command = Seq(javaCommand, "-Xmx64m") ++
          jdkConnect.toSeq.map(value => s"-Dsun.net.client.defaultConnectTimeout=$value") ++
          jdkRead.toSeq.map(value => s"-Dsun.net.client.defaultReadTimeout=$value") ++
          Seq(
            "-cp",
            System.getProperty("java.class.path"),
            "coursier.cache.ConnectionInactivitySettingsProcess",
            expectedConnect.toString,
            expectedRead.toString
          )
        val builder = new ProcessBuilder(command: _*)
          .redirectErrorStream(true).redirectOutput(outputPath.toFile)
        Seq("JAVA_TOOL_OPTIONS", "_JAVA_OPTIONS", "JDK_JAVA_OPTIONS").foreach(
          builder.environment().remove(_)
        )
        process = builder.start()
        val finished = process.waitFor(30L, TimeUnit.SECONDS)
        if (!finished) {
          process.destroyForcibly()
          val stopped = process.waitFor(10L, TimeUnit.SECONDS)
          val output  = new String(Files.readAllBytes(outputPath), StandardCharsets.UTF_8)
          throw new java.lang.AssertionError(
            s"Settings JVM did not exit within 30 seconds; stopped after termination request: $stopped; output:\n$output"
          )
        }
        val output = new String(Files.readAllBytes(outputPath), StandardCharsets.UTF_8).trim
        if (process.exitValue() != 0)
          throw new java.lang.AssertionError(
            s"Settings JVM exited with ${process.exitValue()}; output:\n$output"
          )
        assert(output == s"OK $expectedConnect $expectedRead")
      }
      finally
        try if (process != null && process.isAlive) {
            process.destroyForcibly()
            assert(process.waitFor(10L, TimeUnit.SECONDS))
          }
        finally os.remove.all(os.Path(root))
    }

    def connectionWithLimits(connect: Int, read: Int): ConnectionBuilder =
      ConnectionBuilder(
        url = "file:/unused",
        authentication = None,
        alreadyDownloaded = 0L,
        followHttpToHttpsRedirections = false,
        followHttpsToHttpRedirections = false,
        autoCredentials = Nil,
        sslSocketFactoryOpt = None,
        hostnameVerifierOpt = None,
        method = "GET",
        maxRedirectionsOpt = Some(20),
        proxy = None,
        classLoaders = Nil,
        customHandlerFactory = None,
        connectTimeoutMillisOpt = Some(connect),
        readTimeoutMillisOpt = Some(read)
      )

    def cacheWithLimits(
      location: File,
      pool: ExecutorService,
      connect: Int,
      read: Int
    ): FileCache[Task] =
      FileCache[Task](
        location = location,
        cachePolicies = Seq(CachePolicy.FetchMissing),
        checksums = Seq(None),
        credentials = Nil,
        logger = CacheLogger.nop,
        pool = pool,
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
        connectTimeoutMillisOpt = Some(connect),
        readTimeoutMillisOpt = Some(read)
      )

    test("connections have finite default socket limits") {
      checkDefaults(None, None, 15000, 60000)
      checkDefaults(Some("0"), Some("0"), 15000, 60000)
    }

    test("positive existing JDK limits remain the default socket limits") {
      checkDefaults(Some("1234"), Some("2345"), 1234, 2345)
      checkDefaults(Some("70000"), Some("90000"), 70000, 90000)
      checkDefaults(Some("1"), Some(Int.MaxValue.toString), 1, Int.MaxValue)
    }

    test("existing hexadecimal and octal JDK limits keep their values") {
      checkDefaults(Some("0x3e8"), Some("01750"), 1000, 1000)
      checkDefaults(Some("#3e8"), Some("0X3E8"), 1000, 1000)
      checkDefaults(Some("+010"), Some("+0x3e8"), 8, 1000)
    }

    test("invalid existing JDK limits use finite default socket limits") {
      checkDefaults(Some("-1"), Some(Int.MinValue.toString), 15000, 60000)
      checkDefaults(Some("invalid"), Some("2147483648"), 15000, 60000)
      checkDefaults(Some("08"), Some("0x80000000"), 15000, 60000)
      checkDefaults(Some(""), Some(""), 15000, 60000)
    }

    test("connection constructors and copies preserve positive limits without IO") {
      val values = Seq((1500, 2000), (1, Int.MaxValue), (Int.MaxValue, 1))
      values.foreach { case (connect, read) =>
        // Constructing this public file URL connection does not open its file.
        val direct = connectionWithLimits(connect, read).connection()
        assert(direct.getConnectTimeout == connect)
        assert(direct.getReadTimeout == read)
        val copied = ConnectionBuilder("file:/unused")
          .withConnectTimeoutMillis(connect)
          .withReadTimeoutMillis(read)
          .connection()
        assert(copied.getConnectTimeout == connect)
        assert(copied.getReadTimeout == read)
      }
    }

    test("connection constructors and copies reject non-positive limits") {
      def check(make: => ConnectionBuilder, field: String, value: Int): Unit = {
        val error = assertThrows[IllegalArgumentException] {
          make
        }
        assert(error.getMessage == s"$field must be positive, but was $value")
      }
      val valid = ConnectionBuilder("file:/unused")
        .withConnectTimeoutMillis(1500)
        .withReadTimeoutMillis(2000)
      Seq(0, -1, Int.MinValue).foreach { value =>
        check(connectionWithLimits(value, 2000), "connectTimeoutMillis", value)
        check(valid.withConnectTimeoutMillis(value), "connectTimeoutMillis", value)
        check(connectionWithLimits(1500, value), "readTimeoutMillis", value)
        check(valid.withReadTimeoutMillis(value), "readTimeoutMillis", value)
      }
    }

    test("FileCache constructors and copies preserve positive limits as settings only") {
      val pool = Executors.newFixedThreadPool(1)
      try {
        val values = Seq((1500, 2000), (1, Int.MaxValue), (Int.MaxValue, 1))
        values.foreach { case (connect, read) =>
          val direct = cacheWithLimits(new File("/unused"), pool, connect, read)
          assert(direct.connectTimeoutMillis == connect)
          assert(direct.readTimeoutMillis == read)
          val copied = cacheWithLimits(new File("/unused"), pool, 1500, 2000)
            .withConnectTimeoutMillis(connect)
            .withReadTimeoutMillis(read)
          assert(copied.connectTimeoutMillis == connect)
          assert(copied.readTimeoutMillis == read)
        }
      }
      finally {
        pool.shutdownNow()
        assert(pool.awaitTermination(10L, TimeUnit.SECONDS))
      }
    }

    test("FileCache constructors and copies reject non-positive limits immediately") {
      val root               = Files.createTempDirectory("coursier-inactivity-validation-")
      var server: HttpServer = null
      var serverWorkers: ExecutorService   = null
      var downloadWorkers: ExecutorService = null
      try {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0)
        serverWorkers = Executors.newFixedThreadPool(2)
        downloadWorkers = Executors.newFixedThreadPool(2)
        server.setExecutor(serverWorkers)
        server.createContext(
          "/artifact",
          exchange =>
            try {
              exchange.sendResponseHeaders(200, 2L)
              exchange.getResponseBody.write(Array[Byte](111, 107))
            }
            finally exchange.close()
        )
        server.start()
        val artifact = Artifact(s"http://127.0.0.1:${server.getAddress.getPort}/artifact")
        def check(make: => FileCache[Task], field: String, value: Int): Unit = {
          val error = assertThrows[IllegalArgumentException] {
            make
          }
          assert(error.getMessage == s"$field must be positive, but was $value")
        }
        val valid = cacheWithLimits(root.toFile, downloadWorkers, 1500, 2000)
        Seq(0, -1, Int.MinValue).foreach { value =>
          check(
            cacheWithLimits(root.toFile, downloadWorkers, value, 2000),
            "connectTimeoutMillis",
            value
          )
          check(valid.withConnectTimeoutMillis(value), "connectTimeoutMillis", value)
          check(
            cacheWithLimits(root.toFile, downloadWorkers, 1500, value),
            "readTimeoutMillis",
            value
          )
          check(valid.withReadTimeoutMillis(value), "readTimeoutMillis", value)
        }
        val recovered = Await.result(valid.fetch(artifact).run.future()(valid.ec), 15.seconds)
          .fold(error => throw new java.lang.AssertionError(error), identity)
        assert(recovered == "ok")
      }
      finally {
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

// This main stays in the same source file so the default-setting fixture is standalone.
// The test starts it with explicit JDK properties before CacheDefaults is initialized.
object ConnectionInactivitySettingsProcess {
  def main(args: Array[String]): Unit = {
    val expectedConnect = args(0).toInt
    val expectedRead    = args(1).toInt
    val pool            = Executors.newFixedThreadPool(1)
    try {
      val connection = ConnectionBuilder("file:/unused").connection()
      assert(connection.getConnectTimeout == expectedConnect)
      assert(connection.getReadTimeout == expectedRead)
      val cache = FileCache[Task](
        location = new File("/unused"),
        cachePolicies = Seq(CachePolicy.FetchMissing),
        checksums = Seq(None),
        credentials = Nil,
        logger = CacheLogger.nop,
        pool = pool,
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
      assert(cache.connectTimeoutMillis == expectedConnect)
      assert(cache.readTimeoutMillis == expectedRead)
      val explicitConnection = ConnectionBuilder("file:/unused")
        .withConnectTimeoutMillis(1500)
        .withReadTimeoutMillis(2000)
        .connection()
      assert(explicitConnection.getConnectTimeout == 1500)
      assert(explicitConnection.getReadTimeout == 2000)
      val explicitCache = cache.withConnectTimeoutMillis(1500).withReadTimeoutMillis(2000)
      assert(explicitCache.connectTimeoutMillis == 1500)
      assert(explicitCache.readTimeoutMillis == 2000)
    }
    finally {
      pool.shutdownNow()
      assert(pool.awaitTermination(10L, TimeUnit.SECONDS))
    }
    println(s"OK $expectedConnect $expectedRead")
  }
}
