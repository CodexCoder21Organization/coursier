package coursier.cache.internal

import java.io.{Serializable => _, _}
import java.net.{HttpURLConnection, URLConnection, URLStreamHandlerFactory, MalformedURLException}
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.{AccessDeniedException, Files, StandardCopyOption, StandardOpenOption}
import java.time.Clock
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.zip.{Inflater, InflaterInputStream, ZipException}
import javax.net.ssl.{HostnameVerifier, SSLSocketFactory}

import coursier.cache._
import coursier.core.Authentication
import coursier.credentials.DirectCredentials
import coursier.paths.{CachePath, Util}
import coursier.util.{Artifact, EitherT, Sync, WebPage}
import coursier.util.Monad.ops._
import dataclass._

import scala.annotation.tailrec
import scala.concurrent.duration.{Duration, FiniteDuration}
import scala.util.Properties
import scala.util.control.NonFatal

// format: off
@data class Downloader[F[_]](
  artifact: Artifact,
  cachePolicy: CachePolicy,
  location: File,
  actualChecksums: Seq[String],
  allCredentials: F[Seq[DirectCredentials]],
  logger: CacheLogger = CacheLogger.nop,
  pool: ExecutorService = CacheDefaults.pool,
  ttl: Option[Duration] = CacheDefaults.ttl,
  localArtifactsShouldBeCached: Boolean = false,
  followHttpToHttpsRedirections: Boolean = true,
  followHttpsToHttpRedirections: Boolean = false,
  maxRedirections: Option[Int] = CacheDefaults.maxRedirections,
  @deprecated("Unused, use retryCount instead", "2.1.11")
    sslRetry: Int = CacheDefaults.retryCount,
  sslSocketFactoryOpt: Option[SSLSocketFactory] = None,
  hostnameVerifierOpt: Option[HostnameVerifier] = None,
  bufferSize: Int = CacheDefaults.bufferSize,
  @since("2.0.16")
    classLoaders: Seq[ClassLoader] = Nil,
  customHandlerFactory: Option[URLStreamHandlerFactory] = None,
  @since("2.1.0-RC3")
    clock: Clock = Clock.systemDefaultZone(),
  @since("2.1.11")
    retryCount: Int = CacheDefaults.retryCount,
  @since("2.1.11")
    retryBackoffInitialDelay: FiniteDuration = CacheDefaults.retryBackoffInitialDelay,
  @since("2.1.11")
    retryBackoffMultiplier: Double = CacheDefaults.retryBackoffMultiplier,
  @since("2.1.32")
    connectTimeoutMillisOpt: Option[Int] = None,
  @since("2.1.32")
    readTimeoutMillisOpt: Option[Int] = None
)(implicit
  S: Sync[F]
) {
  // format: on

  private val retry = Retry(retryCount, retryBackoffInitialDelay, retryBackoffMultiplier)

  private def blockingIO[T](f: => T): F[T] =
    S.schedule(pool)(f)
  private def blockingIOE[T](f: => Either[ArtifactError, T]): EitherT[F, ArtifactError, T] =
    EitherT(S.schedule(pool)(f))

  private def localFile(url: String, user: Option[String]): File =
    FileCache.localFile0(url, location, user, localArtifactsShouldBeCached)

  // Reference file - if it exists, and we get not found errors on some URLs, we assume
  // we can keep track of these missing, and not try to get them again later.
  private lazy val referenceFileOpt = artifact.extra.get("metadata").map { a =>
    localFile(a.url, a.authentication.flatMap(_.userOpt))
  }

  private val cacheErrors = artifact.changing ||
    artifact.extra.contains("cache-errors")

  private def cacheErrors0: Boolean = cacheErrors || referenceFileOpt.exists(_.exists())

  private object Blocking {

    def fileLastModified(file: File): Either[ArtifactError, Option[Long]] =
      Right(Some(file.lastModified()).filter(_ > 0L))

    def urlLastModified(
      url: String,
      currentLastModifiedOpt: Option[Long], // for the logger
      logger: CacheLogger,
      allCredentials0: Seq[DirectCredentials]
    ): Either[ArtifactError, Option[Long]] = {
      var conn: URLConnection = null

      try {
        conn = ConnectionBuilder(url)
          .withAuthentication(artifact.authentication)
          .withFollowHttpToHttpsRedirections(followHttpToHttpsRedirections)
          .withFollowHttpsToHttpRedirections(followHttpsToHttpRedirections)
          .withAutoCredentials(allCredentials0)
          .withSslSocketFactoryOpt(sslSocketFactoryOpt)
          .withHostnameVerifierOpt(hostnameVerifierOpt)
          .withMethod("HEAD")
          .withMaxRedirectionsOpt(maxRedirections)
          .withClassLoaders(classLoaders)
          .withCustomHandlerFactory(customHandlerFactory)
          .withConnectTimeoutMillisOpt(connectTimeoutMillisOpt)
          .withReadTimeoutMillisOpt(readTimeoutMillisOpt)
          .connection()

        conn match {
          case c: HttpURLConnection =>
            logger.checkingUpdates(url, currentLastModifiedOpt)

            var success = false
            try {
              val remoteLastModified = c.getLastModified

              val res =
                if (remoteLastModified > 0L)
                  Some(remoteLastModified)
                else
                  None

              success = true
              logger.checkingUpdatesResult(url, currentLastModifiedOpt, res)

              Right(res)
            }
            finally if (!success)
                logger.checkingUpdatesResult(url, currentLastModifiedOpt, None)

          case other =>
            Left(
              new ArtifactError.DownloadError(
                s"Cannot do HEAD request with connection $other ($url)",
                None
              )
            )
        }
      }
      catch {
        case NonFatal(e) =>
          val ex = new ArtifactError.DownloadError(
            s"Caught $e${Option(e.getMessage).fold("")(" (" + _ + ")")} while getting last modified time of $url",
            Some(e)
          )
          if (Downloader.throwExceptions)
            throw ex
          Left(ex)
      }
      finally if (conn != null)
          CacheUrl.closeConn(conn)
    }

    def lastCheck(file: File): Option[Long] =
      for {
        f <- Some(ttlFile(file))
        if f.exists()
        ts = f.lastModified()
        if ts > 0L
      } yield ts

    def doTouchCheckFile(file: File, url: String, updateLinks: Boolean): Unit = {
      val ts = clock.millis()
      val f  = ttlFile(file)
      if (!f.exists())
        Files.write(f.toPath, Array.emptyByteArray)
      f.setLastModified(ts)

      if (updateLinks && file.getName == ".directory") {
        val linkFile = FileCache.auxiliaryFile(file, "links")

        val succeeded =
          try {
            val content =
              WebPage.listElements(
                url,
                new String(
                  retry.retry {
                    Files.readAllBytes(file.toPath)
                  } {
                    case _: AccessDeniedException if Properties.isWin =>
                  },
                  UTF_8
                )
              ).mkString("\n")

            Files.write(linkFile.toPath, content.getBytes(UTF_8))
            true
          }
          catch {
            case NonFatal(_) =>
              false
          }

        if (!succeeded)
          Files.deleteIfExists(linkFile.toPath)
      }
    }

    def doDownload(
      file: File,
      url: String,
      keepHeaderChecksums: Boolean,
      allCredentials0: Seq[DirectCredentials],
      tmp: File
    ): Either[ArtifactError, Unit] = {

      val alreadyDownloaded = tmp.length()

      var conn: URLConnection = null
      var completed           = false

      val authenticationOpt =
        artifact.authentication match {
          case Some(auth) if auth.userOnly =>
            auth.userOpt match {
              case Some(user) =>
                allCredentials0
                  .find(_.matches(url, user))
                  .map(_.authentication)
                  .orElse(artifact.authentication) // Default to None instead?
              case None =>
                artifact.authentication // Default to None instead?
            }
          case _ =>
            artifact.authentication
        }

      try {
        val (conn0, partialDownload) = ConnectionBuilder(url)
          .withAuthentication(authenticationOpt)
          .withAlreadyDownloaded(alreadyDownloaded)
          .withFollowHttpToHttpsRedirections(followHttpToHttpsRedirections)
          .withFollowHttpsToHttpRedirections(followHttpsToHttpRedirections)
          .withAutoCredentials(allCredentials0.filter(_.matchHost)) // just in case
          .withSslSocketFactoryOpt(sslSocketFactoryOpt)
          .withHostnameVerifierOpt(hostnameVerifierOpt)
          .withMethod("GET")
          .withMaxRedirectionsOpt(maxRedirections)
          .withClassLoaders(classLoaders)
          .withCustomHandlerFactory(customHandlerFactory)
          .withConnectTimeoutMillisOpt(connectTimeoutMillisOpt)
          .withReadTimeoutMillisOpt(readTimeoutMillisOpt)
          .connectionMaybePartial()
        conn = conn0

        val respCodeOpt = CacheUrl.responseCode(conn)

        if (respCodeOpt.contains(404))
          Left(new ArtifactError.NotFound(url, permanent = Some(true)))
        else if (respCodeOpt.contains(403))
          Left(new ArtifactError.Forbidden(url))
        else if (respCodeOpt.contains(401))
          Left(new ArtifactError.Unauthorized(url, realm = CacheUrl.realm(conn)))
        else {
          for (code <- respCodeOpt if code / 100 == 1 || code == 204 || code == 205 || code == 304)
            throw new ArtifactError.DownloadError(
              s"Unexpected HTTP status $code from $url: expected a response with an artifact body",
              None
            )

          if (bufferSize <= 0)
            throw new ArtifactError.DownloadError(
              s"Invalid download buffer size $bufferSize for $url: expected a positive size",
              None
            )

          val responseLength  = CacheUrl.responseLength(conn, url)
          val offset          = if (partialDownload) alreadyDownloaded else 0L
          val rangeLength     = CacheUrl.contentRangeLength(conn, offset, url)
          val contentEncoding = Downloader.contentEncoding(conn)
          val encodings = contentEncoding.toList.flatMap(_.split(",", -1))
            .map(_.trim.toLowerCase(Locale.ROOT))
            .filter(_.nonEmpty)
          if (
            encodings.exists(coding =>
              coding != "identity" && coding != "gzip" && coding != "deflate"
            )
          )
            throw new ArtifactError.DownloadError(
              s"Unsupported Content-Encoding '${contentEncoding.get}' from $url: expected identity, gzip, or deflate",
              None
            )
          val uncompressed = encodings.forall(_ == "identity")
          if (partialDownload && !uncompressed)
            throw new ArtifactError.DownloadError(
              s"Cannot resume encoded response from $url: expected identity encoding for saved prefix of $alreadyDownloaded bytes, received '${contentEncoding.get}'",
              None
            )
          val expectedLength = if (uncompressed) rangeLength.orElse(responseLength) else None

          for (len0 <- rangeLength.orElse(responseLength))
            logger.downloadLength(url, len0 + offset, offset, watching = false)

          val auxiliaryData: Map[String, Array[Byte]] =
            conn match {
              case conn0: HttpURLConnection if keepHeaderChecksums =>
                def entries = for {
                  c   <- Downloader.checksumHeader.iterator
                  str <- Option(conn0.getHeaderField(s"X-Checksum-$c")).iterator
                } yield (c, str.getBytes(UTF_8))
                entries.toMap
              case _ => Map()
            }

          val lastModifiedOpt = Option(conn.getLastModified).filter(_ > 0L)

          val downloadBufferSize =
            expectedLength.fold(bufferSize)(length =>
              math.min(bufferSize.toLong, math.max(1L, length)).toInt
            )

          val response = new Downloader.ResponseInputStream(
            conn.getInputStream,
            url,
            rangeLength.orElse(responseLength),
            bounded = responseLength.nonEmpty,
            chunked = Option(conn.getHeaderField("Transfer-Encoding"))
              .exists(_.split(",").exists(_.trim.equalsIgnoreCase("chunked")))
          )
          var in: InputStream = response
          val result =
            try {
              // Decode in reverse application order, while counting the framed response bytes.
              for (encoding <- encodings.reverse)
                in = Downloader.withDecodingError(contentEncoding.get, url, response) {
                  encoding match {
                    case "gzip"    => new GzipInputStream(in, downloadBufferSize)
                    case "deflate" => new Downloader.DeflateInputStream(in, downloadBufferSize)
                    case _         => in // identity was validated above
                  }
                }
              if (!uncompressed)
                in = new Downloader.DecodingInputStream(in, contentEncoding.get, url, response)
              // Buffer only unencoded unknown-length bodies: buffering decoded data can wait
              // for another compressed fragment before reporting bytes that are already decoded.
              if (uncompressed && expectedLength.isEmpty)
                in = new BufferedInputStream(in, downloadBufferSize)

              val out = CacheLocks.withStructureLock(location) {
                Util.createDirectories(tmp.toPath.getParent)
                if (partialDownload)
                  Files.newOutputStream(tmp.toPath, StandardOpenOption.APPEND)
                else
                  Files.newOutputStream(tmp.toPath)
              }
              try {
                Downloader.readFullyTo(
                  in,
                  out,
                  logger,
                  url,
                  offset,
                  downloadBufferSize,
                  expectedLength
                )
                // Decoder EOF and a range count do not establish the end of chunked framing.
                response.finish(downloadBufferSize)
              }
              finally out.close()
            }
            finally in.close()

          FileCache.clearAuxiliaryFiles(file)

          for ((key, data) <- auxiliaryData) {
            val dest    = FileCache.auxiliaryFile(file, key)
            val tmpDest = CachePath.temporaryFile(dest)
            Util.createDirectories(tmpDest.toPath.getParent)
            Files.write(tmpDest.toPath, data)
            for (lastModified <- lastModifiedOpt)
              tmpDest.setLastModified(lastModified)
            Util.createDirectories(dest.toPath.getParent)
            Files.move(tmpDest.toPath, dest.toPath, StandardCopyOption.ATOMIC_MOVE)
          }

          CacheLocks.withStructureLock(location) {
            Util.createDirectories(file.toPath.getParent)
            Files.move(tmp.toPath, file.toPath, StandardCopyOption.ATOMIC_MOVE)
          }

          for (lastModified <- lastModifiedOpt)
            file.setLastModified(lastModified)

          Blocking.doTouchCheckFile(file, url, updateLinks = true)

          completed = true
          Right(result)
        }
      }
      catch {
        case error: ArtifactError.DownloadError => Left(error)
      }
      finally
        try
          if (conn != null)
            CacheUrl.closeConn(conn)
        finally if (!completed)
            CacheLocks.withStructureLock(location) {
              Files.deleteIfExists(tmp.toPath)
            }
    }

    def checkDownload(
      file: File,
      url: String,
      allCredentials0: Seq[DirectCredentials],
      tmp: File
    ): Option[Either[ArtifactError, Unit]] = {

      var lenOpt = Option.empty[Option[Long]]

      def progress(currentLen: Long): Unit =
        if (lenOpt.isEmpty) {
          lenOpt = Some(
            Downloader.contentLength(
              url,
              artifact.authentication,
              followHttpToHttpsRedirections,
              followHttpsToHttpRedirections,
              allCredentials0,
              sslSocketFactoryOpt,
              hostnameVerifierOpt,
              logger,
              maxRedirections,
              customHandlerFactory,
              connectTimeoutMillisOpt,
              readTimeoutMillisOpt
            ).toOption.flatten
          )
          for (o <- lenOpt; len <- o)
            logger.downloadLength(url, len, currentLen, watching = true)
        }
        else
          logger.downloadProgress(url, currentLen)

      def done(): Unit =
        if (lenOpt.isEmpty) {
          lenOpt = Some(
            Downloader.contentLength(
              url,
              artifact.authentication,
              followHttpToHttpsRedirections,
              followHttpsToHttpRedirections,
              allCredentials0,
              sslSocketFactoryOpt,
              hostnameVerifierOpt,
              logger,
              maxRedirections,
              customHandlerFactory,
              connectTimeoutMillisOpt,
              readTimeoutMillisOpt
            ).toOption.flatten
          )
          for (o <- lenOpt; len <- o)
            logger.downloadLength(url, len, len, watching = true)
        }
        else
          for (o <- lenOpt; len <- o)
            logger.downloadProgress(url, len)

      if (file.exists()) {
        done()
        val res = lenOpt.flatten match {
          case None =>
            Right(())
          case Some(len) =>
            val fileLen = file.length()
            if (len == fileLen)
              Right(())
            else
              Left(new ArtifactError.WrongLength(fileLen, len, file.getAbsolutePath))
        }
        Some(res)
      }
      else {
        // yes, Thread.sleep. 'tis our thread pool anyway.
        // (And the various resources make it not straightforward to switch to a more Task-based internal API here.)
        Thread.sleep(20L)

        val currentLen = tmp.length()

        if (currentLen == 0L && file.exists()) { // check again if file exists in case it was created in the mean time
          done()
          Some(Right(()))
        }
        else {
          progress(currentLen)
          None
        }
      }
    }

    def remote(
      file: File,
      url: String,
      keepHeaderChecksums: Boolean,
      allCredentials0: Seq[DirectCredentials],
      proceed: () => Boolean
    ): Either[ArtifactError, Unit] = {

      val tmp = CachePath.temporaryFile(file)

      logger.downloadingArtifact(url, artifact)

      var success = false

      try {
        val res = Downloader.downloading(url, file, retry)(
          CacheLocks.withLockOr(location, file, retry)(
            if (proceed())
              doDownload(file, url, keepHeaderChecksums, allCredentials0, tmp)
            else
              Right(()),
            checkDownload(file, url, allCredentials0, tmp)
          ),
          checkDownload(file, url, allCredentials0, tmp)
        )
        success = res.isRight
        res
      }
      finally logger.downloadedArtifact(url, success = success)
    }

  }

  private def urlLastModified(
    url: String,
    currentLastModifiedOpt: Option[Long],
    logger: CacheLogger
  ): F[Either[ArtifactError, Option[Long]]] =
    allCredentials.flatMap { allCredentials0 =>
      blockingIO {
        Blocking.urlLastModified(url, currentLastModifiedOpt, logger, allCredentials0)
      }
    }

  private def ttlFile(file: File): File =
    new File(file.getParent, s".${file.getName}.checked")

  private def checkNeeded(file: File) = ttl match {
    case None                       => S.point(true)
    case Some(ttl) if !ttl.isFinite => S.point(false)
    case Some(ttl) =>
      blockingIO {
        Blocking.lastCheck(file).fold(true) { ts =>
          val now = clock.millis()
          now > ts + ttl.toMillis
        }
      }
  }

  private def checkNeededBlocking(file: File) = ttl match {
    case None                       => true
    case Some(ttl) if !ttl.isFinite => false
    case Some(ttl) =>
      Blocking.lastCheck(file).fold(true) { ts =>
        val now = clock.millis()
        now > ts + ttl.toMillis
      }
  }

  private def checkSideArtifact: EitherT[F, ArtifactError, Unit] =
    artifact.extra.get("check") match {
      case None => EitherT.point(())
      case Some(toCheck) =>
        blockingIOE {
          val toCheckFile    = localFile(toCheck.url, toCheck.authentication.flatMap(_.userOpt))
          val toCheckErrFile = errFile(toCheckFile).toPath
          if (Files.exists(toCheckFile.toPath) || Files.exists(toCheckErrFile))
            Right(())
          else
            Left(new ArtifactError.MissingOtherArtifactCheck(artifact, toCheck))
        }
    }

  private def shouldDownload(
    file: File,
    url: String,
    checkRemote: Boolean
  ): EitherT[F, ArtifactError, Boolean] = {

    def checkErrFile: Either[ArtifactError, Unit] = {
      val errFile0 = errFile(file)

      if (referenceFileOpt.exists(_.exists()) && errFile0.exists())
        Left(new ArtifactError.NotFound(url, Some(true)))
      else if (cacheErrors && errFile0.exists()) {
        val ts  = errFile0.lastModified()
        val now = clock.millis()
        if (ts > 0L && (ttl.exists(!_.isFinite) || now < ts + ttl.fold(0L)(_.toMillis)))
          Left(new ArtifactError.NotFound(url))
        else
          Right(())
      }
      else
        Right(())
    }

    def doCheckRemote = for {
      fileLastModOpt <- blockingIOE(Blocking.fileLastModified(file))
      urlLastModOpt  <- EitherT(urlLastModified(url, fileLastModOpt, logger))
    } yield {
      val fromDatesOpt = for {
        fileLastMod <- fileLastModOpt
        urlLastMod  <- urlLastModOpt
      } yield fileLastMod < urlLastMod

      fromDatesOpt.getOrElse(true)
    }

    def checkShouldDownload: F[Either[ArtifactError, Boolean]] =
      blockingIO(file.exists()).flatMap {
        case false => S.point(Right(true))
        case true =>
          checkNeeded(file).flatMap {
            case false => S.point(Right(false))
            case true =>
              if (checkRemote)
                doCheckRemote.run.flatMap {
                  case Right(false) =>
                    blockingIO {
                      Blocking.doTouchCheckFile(file, url, updateLinks = false)
                      Right(false)
                    }
                  case other => S.point(other)
                }
              else
                S.point(Right(true))
          }
      }

    for {
      _   <- blockingIOE(checkErrFile)
      _   <- checkSideArtifact
      res <- EitherT(checkShouldDownload)
    } yield res
  }

  private def shouldDownloadSecondCheckBlocking(file: File): Boolean =
    !file.exists() || checkNeededBlocking(file)

  private def remote(
    file: File,
    url: String,
    keepHeaderChecksums: Boolean,
    proceed: () => Boolean
  ): F[Either[ArtifactError, Unit]] =
    allCredentials.flatMap { allCredentials0 =>
      blockingIO(Blocking.remote(file, url, keepHeaderChecksums, allCredentials0, proceed))
    }

  private def errFile(file: File) = new File(file.getParentFile, "." + file.getName + ".error")

  private def remoteKeepErrors(
    file: File,
    url: String,
    keepHeaderChecksums: Boolean,
    proceed: () => Boolean
  ): F[Either[ArtifactError, Unit]] = {

    val errFile0 = errFile(file)

    def createErrFileBlocking() =
      if (cacheErrors0) {
        val p = errFile0.toPath
        Util.createDirectories(p.getParent)
        Files.write(p, Array.emptyByteArray)
      }

    def deleteErrFileBlocking() =
      if (errFile0.exists())
        errFile0.delete()

    remote(file, url, keepHeaderChecksums, proceed).flatMap { e =>
      blockingIO {
        e match {
          case err @ Left(nf: ArtifactError.NotFound) if nf.permanent.contains(true) =>
            createErrFileBlocking()
            err: Either[ArtifactError, Unit]
          case err @ Left(err0: ArtifactError.DownloadError)
              if err0.getCause.isInstanceOf[IOException] =>
            if (referenceFileOpt.exists(_.exists()) && errFile0.exists())
              // We got a download error, but we also got a not-found error
              // in the past. We assume the download error is transient
              // (user is offline for example), and return the cached
              // not-found error.
              Left(new ArtifactError.NotFound(url, permanent = Some(true), causeOpt = Some(err0)))
            else {
              deleteErrFileBlocking()
              err: Either[ArtifactError, Unit]
            }
          case other =>
            deleteErrFileBlocking()
            other
        }
      }
    }
  }

  private def checkFileExistsBlocking(
    file: File,
    url: String
  ): Boolean =
    file.exists() && {
      logger.foundLocally(url)
      true
    }

  private def checkFileExists(
    file: File,
    url: String,
    log: Boolean = true // ignored???
  ): F[Either[ArtifactError, Unit]] =
    blockingIO {
      if (checkFileExistsBlocking(file, url))
        Right(())
      else
        Left(new ArtifactError.NotFound(file.toString))
    }

  private val actualCachePolicy: CachePolicy.Mixed = cachePolicy.acceptChanging match {
    case CachePolicy.UpdateChanging if !artifact.changing =>
      CachePolicy.FetchMissing
    case CachePolicy.LocalUpdateChanging | CachePolicy.LocalOnlyIfValid
        if !artifact.changing && !artifact.extra.contains("check") =>
      CachePolicy.LocalOnly
    case other =>
      other
  }

  private def downloadUrl(url: String, keepHeaderChecksums: Boolean): F[DownloadResult] = {

    logger.checkingArtifact(url, artifact)

    val file = localFile(url, artifact.authentication.flatMap(_.userOpt))

    def run =
      if (url.startsWith("file:/") && !localArtifactsShouldBeCached)
        // for debug purposes, flaky with URL-encoded chars anyway
        // def filtered(s: String) =
        //   s.stripPrefix("file:/").stripPrefix("//").stripSuffix("/")
        // assert(
        //   filtered(url) == filtered(file.toURI.toString),
        //   s"URL: ${filtered(url)}, file: ${filtered(file.toURI.toString)}"
        // )
        checkFileExists(file, url)
      else {
        def maybeUpdate = for {
          needsUpdate <- shouldDownload(file, url, checkRemote = true)
          _ <- {
            val f: F[Either[ArtifactError, Unit]] =
              if (needsUpdate)
                remoteKeepErrors(
                  file,
                  url,
                  keepHeaderChecksums,
                  () => shouldDownloadSecondCheckBlocking(file)
                )
              else
                S.point(Right(()))
            EitherT(f)
          }
        } yield ()

        actualCachePolicy match {
          case CachePolicy.LocalOnly =>
            checkFileExists(file, url)
          case CachePolicy.LocalUpdateChanging | CachePolicy.LocalUpdate =>
            val e = for {
              _ <- EitherT(checkFileExists(file, url, log = false))
              _ <- maybeUpdate
            } yield ()
            e.run
          case CachePolicy.LocalOnlyIfValid =>
            val e = for {
              _           <- EitherT(checkFileExists(file, url, log = false))
              needsUpdate <- shouldDownload(file, url, checkRemote = false)
              _ <- {
                val e: Either[ArtifactError, Unit] =
                  if (needsUpdate) Left(new ArtifactError.FileTooOldOrNotFound(file.toString))
                  else Right(())
                EitherT(S.point(e))
              }
            } yield ()
            e.run
          case CachePolicy.UpdateChanging | CachePolicy.Update =>
            maybeUpdate.run
          case CachePolicy.FetchMissing =>
            checkSideArtifact
              .flatMap { _ =>
                EitherT(checkFileExists(file, url))
                  .leftFlatMap {
                    case nf: ArtifactError.NotFound =>
                      EitherT(
                        remoteKeepErrors(
                          file,
                          url,
                          keepHeaderChecksums,
                          () => !checkFileExistsBlocking(file, url)
                        )
                      )
                    case other =>
                      EitherT.fromEither(Left(other))
                  }
              }
              .run
          case CachePolicy.ForceDownload =>
            remoteKeepErrors(file, url, keepHeaderChecksums, () => true)
        }
      }

    val run0 =
      if (artifact.changing && !cachePolicy.acceptsChangingArtifacts)
        S.point[Either[ArtifactError, Unit]](Left(new ArtifactError.ForbiddenChangingArtifact(url)))
      else
        run

    run0.map(e => DownloadResult(url, file, e.left.toOption))
  }

  def download: F[Seq[DownloadResult]] = {

    val mainTask = downloadUrl(artifact.url, keepHeaderChecksums = true)

    def checksumRes(c: String): Seq[F[DownloadResult]] =
      artifact.checksumUrls.get(c).toSeq.map { url =>
        downloadUrl(url, keepHeaderChecksums = false)
      }

    mainTask.flatMap { r =>
      val l0 =
        if (r.errorOpt.isEmpty) {
          val l = actualChecksums.map { c =>
            val candidate = FileCache.auxiliaryFile(r.file, c)
            blockingIO(candidate.exists()).map {
              case false => checksumRes(c)
              case true =>
                def fallbackUrl = s"${artifact.url}.${c.toLowerCase(Locale.ROOT).filter(_ != '-')}"
                val url         = artifact.checksumUrls.getOrElse(c, fallbackUrl)
                Seq(S.point(DownloadResult(url, candidate)))
            }
          }
          S.gather(l).flatMap(l => S.gather(l.flatten))
        }
        else {
          val l = actualChecksums.flatMap(checksumRes)
          S.gather(l)
        }
      l0.map(r +: _)
    }
  }

}

object Downloader {

  private[cache] lazy val throwExceptions =
    java.lang.Boolean.getBoolean("coursier.cache.throw-exceptions")

  private val checksumHeader = Seq("MD5", "SHA1", "SHA256")

  private final class IncompleteResponse(url: String, expected: Long, received: Long)
      extends Exception(
        s"Incomplete response from $url: expected $expected bytes, received $received bytes"
      )

  private def contentEncoding(conn: URLConnection): Option[String] = {
    // Indexed fields retain wire order, unlike getHeaderFields and getContentEncoding.
    val values = Iterator.from(0)
      .map(index => (Option(conn.getHeaderFieldKey(index)), Option(conn.getHeaderField(index))))
      .takeWhile { case (key, value) => key.nonEmpty || value.nonEmpty }
      .collect {
        case (Some(key), Some(value)) if key.equalsIgnoreCase("Content-Encoding") => value
      }
      .toList
    if (values.nonEmpty) Some(values.mkString(", "))
    else Option(conn.getContentEncoding) // Custom URL connections may expose only the named field.
  }

  private final class DeflateInputStream(underlying: InputStream, bufferSize: Int)
      extends InflaterInputStream(underlying, new Inflater(), bufferSize) {
    private var verified = false

    override def read(bytes: Array[Byte], offset: Int, length: Int): Int = {
      val n = super.read(bytes, offset, length)
      if (n < 0 && !verified) {
        if (inf.needsDictionary())
          throw new ZipException(
            "Deflate dictionary required: expected a decoded body without a preset dictionary"
          )
        val remaining = inf.getRemaining
        if (remaining > 0 || underlying.read() >= 0)
          throw new ZipException(
            "Unexpected trailing deflate data: expected end of encoded layer, received additional bytes"
          )
        // Reading the underlying decoder through EOF also verifies every outer trailer.
        verified = true
      }
      n
    }

    // InflaterInputStream does not end an explicitly supplied inflater.
    override def close(): Unit =
      try super.close()
      finally inf.end()
  }

  /** Counts response bytes before decoding, and validates both their count and framing. */
  private final class ResponseInputStream(
    underlying: InputStream,
    url: String,
    expectedLength: Option[Long],
    bounded: Boolean,
    chunked: Boolean
  ) extends InputStream {
    private var count0 = 0L
    private var ended  = false
    private val single = new Array[Byte](1)

    def count: Long = count0

    override def read(): Int = {
      val n = read(single, 0, 1)
      if (n < 0) -1 else single(0) & 0xff
    }

    override def read(bytes: Array[Byte], offset: Int, length: Int): Int =
      if (length == 0) underlying.read(bytes, offset, 0)
      else if (ended || (bounded && expectedLength.contains(count0))) -1
      else {
        val size = if (bounded)
          expectedLength.fold(length)(expected => math.min(length.toLong, expected - count0).toInt)
        else length
        val n =
          try underlying.read(bytes, offset, size)
          catch {
            case error: IOException =>
              val framing = if (chunked) "a complete chunked message"
              else expectedLength.fold("a complete response body")(n => s"$n bytes")
              throw new ArtifactError.DownloadError(
                s"Invalid response framing from $url: expected $framing, received $count0 bytes (${Option(error.getMessage).getOrElse(error.getClass.getName)})",
                Some(error)
              )
          }
        if (n < 0) {
          ended = true
          for (expected <- expectedLength if count0 != expected)
            throw new IncompleteResponse(url, expected, count0)
        }
        else {
          count0 += n
          for (expected <- expectedLength if count0 > expected)
            throw new ArtifactError.DownloadError(
              s"Overlong response from $url: expected $expected bytes, received $count0 bytes",
              None
            )
        }
        n
      }

    override def available(): Int =
      if (ended || (bounded && expectedLength.contains(count0))) 0
      else underlying.available()

    def finish(bufferSize: Int): Unit = {
      val buffer = new Array[Byte](bufferSize)
      while (read(buffer, 0, buffer.length) >= 0) ()
    }

    override def close(): Unit = underlying.close()
  }

  private def withDecodingError[T](
    encoding: String,
    url: String,
    response: ResponseInputStream
  )(f: => T): T =
    try f
    catch {
      case error: IOException =>
        throw new ArtifactError.DownloadError(
          s"Invalid Content-Encoding '$encoding' from $url: expected a complete decoded body, received ${response.count} response bytes (${Option(error.getMessage).getOrElse(error.getClass.getName)})",
          Some(error)
        )
    }

  private final class DecodingInputStream(
    underlying: InputStream,
    encoding: String,
    url: String,
    response: ResponseInputStream
  ) extends FilterInputStream(underlying) {
    override def read(): Int =
      withDecodingError(encoding, url, response)(underlying.read())

    override def read(bytes: Array[Byte], offset: Int, length: Int): Int =
      withDecodingError(encoding, url, response)(underlying.read(bytes, offset, length))
  }

  private def readFullyTo(
    in: InputStream,
    out: OutputStream,
    logger: CacheLogger,
    url: String,
    alreadyDownloaded: Long,
    bufferSize: Int,
    expectedLength: Option[Long]
  ): Unit = {

    val b = new Array[Byte](bufferSize)

    // Keep the empty-body buffer observable without consuming any response bytes.
    if (expectedLength.contains(0L))
      in.read(b, 0, 0)

    @tailrec
    def helper(count: Long): Unit =
      if (!expectedLength.contains(count)) {
        val remaining = expectedLength.fold(bufferSize.toLong)(_ - count)
        val read      = in.read(b, 0, math.min(bufferSize.toLong, remaining).toInt)
        if (read < 0)
          for (expected <- expectedLength)
            throw new IncompleteResponse(url, expected, count)
        else {
          out.write(b, 0, read)
          out.flush()
          logger.downloadProgress(url, alreadyDownloaded + count + read)
          helper(count + read)
        }
      }

    helper(0L)
  }

  private def downloading[T](
    url: String,
    file: File,
    retry: Retry
  )(
    f: => Either[ArtifactError, T],
    ifLocked: => Option[Either[ArtifactError, T]]
  ): Either[ArtifactError, T] =
    try retry.retryOpt {
        try {
          val res0 = CacheLocks.withDownloadLock(file) {
            try f
            catch {
              case nfe: FileNotFoundException if nfe.getMessage != null =>
                Left(new ArtifactError.NotFound(nfe.getMessage))
            }
          }

          res0.orElse(ifLocked)
        }
        catch {
          case error: IncompleteResponse => throw error

          case NonFatal(e) if throwExceptions =>
            val ex = new ArtifactError.DownloadError(
              s"Caught ${e.getClass().getName()}${Option(e.getMessage).fold("")(" (" + _ + ")")} while downloading $url",
              Some(e)
            )
            throw ex

          case UnknownProtocol(e, msg0) =>
            val docUrl = "https://get-coursier.io/docs/extra.html#extra-protocols"

            val msg = List(
              s"Caught ${e.getClass.getName} ($msg0) while downloading $url.",
              s"Visit $docUrl to learn how to handle custom protocols."
            ).mkString(" ")

            val ex = new ArtifactError.DownloadError(msg, Some(e))

            Some(Left(ex))

          case NonFatal(e) =>
            val ex = new ArtifactError.DownloadError(
              s"Caught ${e.getClass().getName()}${Option(e.getMessage).fold("")(" (" + _ + ")")} while downloading $url",
              Some(e)
            )
            Some(Left(ex))
        }
      } {
        case _: IncompleteResponse                        =>
        case _: AccessDeniedException if Properties.isWin =>
        case _: javax.net.ssl.SSLException                =>
        // TODO Allow to log that exception.
      }
    catch {
      case error: IncompleteResponse =>
        Left(new ArtifactError.DownloadError(error.getMessage, None))
    }

  private object UnknownProtocol {
    def unapply(t: Throwable): Option[(MalformedURLException, String)] = t match {
      case ex: MalformedURLException if ex.getMessage.startsWith("unknown protocol: ") =>
        Some((ex, ex.getMessage))
      case _ => None
    }
  }

  private def contentLength(
    url: String,
    authentication: Option[Authentication],
    followHttpToHttpsRedirections: Boolean,
    followHttpsToHttpRedirections: Boolean,
    credentials: Seq[DirectCredentials],
    sslSocketFactoryOpt: Option[SSLSocketFactory],
    hostnameVerifierOpt: Option[HostnameVerifier],
    logger: CacheLogger,
    maxRedirectionsOpt: Option[Int],
    customHandlerFactory: Option[URLStreamHandlerFactory] = None,
    connectTimeoutMillisOpt: Option[Int] = None,
    readTimeoutMillisOpt: Option[Int] = None
  ): Either[ArtifactError, Option[Long]] = {

    var conn: URLConnection = null

    try {
      conn = ConnectionBuilder(url)
        .withAuthentication(authentication)
        .withFollowHttpToHttpsRedirections(followHttpToHttpsRedirections)
        .withFollowHttpsToHttpRedirections(followHttpsToHttpRedirections)
        .withAutoCredentials(credentials)
        .withSslSocketFactoryOpt(sslSocketFactoryOpt)
        .withHostnameVerifierOpt(hostnameVerifierOpt)
        .withMethod("HEAD")
        .withMaxRedirectionsOpt(maxRedirectionsOpt)
        .withCustomHandlerFactory(customHandlerFactory)
        .withConnectTimeoutMillisOpt(connectTimeoutMillisOpt)
        .withReadTimeoutMillisOpt(readTimeoutMillisOpt)
        .connection()

      conn match {
        case c: HttpURLConnection =>
          logger.gettingLength(url)

          var success = false
          try {
            val len = Some(c.getContentLengthLong)
              .filter(_ >= 0L)

            success = true
            logger.gettingLengthResult(url, len)

            Right(len)
          }
          finally if (!success)
              logger.gettingLengthResult(url, None)

        case other =>
          Left(
            new ArtifactError.DownloadError(
              s"Cannot do HEAD request with connection $other ($url)",
              None
            )
          )
      }
    }
    finally if (conn != null)
        CacheUrl.closeConn(conn)
  }

}
