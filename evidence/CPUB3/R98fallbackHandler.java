package coursier.cache.protocol;
import java.net.*;
import java.io.*;
public final class R98fallbackHandler implements URLStreamHandlerFactory {
  public URLStreamHandler createURLStreamHandler(String protocol) {
    if (!protocol.equals("r98fallback")) return null;
    return new URLStreamHandler() {
      protected URLConnection openConnection(URL url) throws IOException {
        return new URL("file:" + url.getPath()).openConnection();
      }
    };
  }
}
