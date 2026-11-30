import java.net.*;
import javax.net.ssl.HttpsURLConnection;
public final class UploadEndpointProbe {
 public static void main(String[] args) throws Exception {
  System.out.println("api.kotlin.directory=" + java.util.Arrays.toString(InetAddress.getAllByName("api.kotlin.directory")));
  HttpsURLConnection connection=(HttpsURLConnection) URI.create("https://api.kotlin.directory/upload").toURL().openConnection();
  connection.setConnectTimeout(15000);connection.setReadTimeout(20000);
  try {
   int code=connection.getResponseCode();
   System.out.println("HTTP="+code+" server="+connection.getHeaderField("Server")+" peer="+connection.getPeerPrincipal());
   if(code!=405) throw new AssertionError("The upload endpoint must reject GET with 405, received "+code);
  } finally { connection.disconnect(); }
 }
}
