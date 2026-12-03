package coursier.cache

import java.net.{Proxy, URLConnection, URLStreamHandlerFactory}
import javax.net.ssl.{HostnameVerifier, SSLSocketFactory}

import coursier.core.Authentication
import coursier.credentials.DirectCredentials
import dataclass.data

// format: off
@data class ConnectionBuilder(
  url: String,
  authentication: Option[Authentication] = None,
  alreadyDownloaded: Long = 0L,
  followHttpToHttpsRedirections: Boolean = false,
  followHttpsToHttpRedirections: Boolean = false,
  autoCredentials: Seq[DirectCredentials] = Nil,
  sslSocketFactoryOpt: Option[SSLSocketFactory] = None,
  hostnameVerifierOpt: Option[HostnameVerifier] = None,
  method: String = "GET",
  maxRedirectionsOpt: Option[Int] = Some(20),
  proxy: Option[Proxy] = None,
  @since("2.0.16")
    classLoaders: Seq[ClassLoader] = Nil,
  customHandlerFactory: Option[URLStreamHandlerFactory] = None,
  @since("2.1.32")
    connectTimeoutMillisOpt: Option[Int] = None,
  @since("2.1.32")
    readTimeoutMillisOpt: Option[Int] = None
) {
  // format: on

  if (connectTimeoutMillisOpt.exists(_ <= 0))
    throw new IllegalArgumentException(
      s"connectTimeoutMillis must be positive, but was ${connectTimeoutMillisOpt.get}"
    )
  if (readTimeoutMillisOpt.exists(_ <= 0))
    throw new IllegalArgumentException(
      s"readTimeoutMillis must be positive, but was ${readTimeoutMillisOpt.get}"
    )

  def connectTimeoutMillis: Int =
    connectTimeoutMillisOpt.getOrElse(CacheDefaults.connectTimeoutMillis)

  def withConnectTimeoutMillis(value: Int): ConnectionBuilder =
    withConnectTimeoutMillisOpt(Some(value))

  def readTimeoutMillis: Int = readTimeoutMillisOpt.getOrElse(CacheDefaults.readTimeoutMillis)

  def withReadTimeoutMillis(value: Int): ConnectionBuilder =
    withReadTimeoutMillisOpt(Some(value))

  def connection(): URLConnection = {
    val (c, partial) = connectionMaybePartial()
    assert(!partial)
    c
  }

  def connectionMaybePartial(): (URLConnection, Boolean) =
    CacheUrl.urlConnectionMaybePartial(CacheUrl.Args(
      url,
      url,
      authentication,
      alreadyDownloaded,
      followHttpToHttpsRedirections,
      followHttpsToHttpRedirections,
      autoCredentials,
      sslSocketFactoryOpt,
      hostnameVerifierOpt,
      proxy,
      method,
      None,
      redirectionCount = 0,
      maxRedirectionsOpt,
      classLoaders,
      customHandlerFactory,
      connectTimeoutMillisOpt,
      readTimeoutMillisOpt
    ))
}
