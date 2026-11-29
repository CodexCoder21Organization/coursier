package coursier.cache.protocol;

import java.io.IOException;
import java.net.URL;
import java.net.URLConnection;
import java.net.URLStreamHandler;
import java.net.URLStreamHandlerFactory;

/** A discovered protocol adapter that reads real local files. */
public final class CurlfixtureHandler implements URLStreamHandlerFactory {
  @Override
  public URLStreamHandler createURLStreamHandler(String protocol) {
    if (!protocol.equals("curlfixture")) return null;
    return new URLStreamHandler() {
      @Override
      protected URLConnection openConnection(URL url) throws IOException {
        return new URL("file:" + url.getFile()).openConnection();
      }
    };
  }
}
