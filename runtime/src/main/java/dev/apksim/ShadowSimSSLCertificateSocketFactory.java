package dev.apksim;

import android.net.InetAddresses;
import android.net.SSLCertificateSocketFactory;
import dev.apksim.net.Net;
import java.io.IOException;
import java.net.InetAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.ArrayList;
import java.util.List;
import javax.net.ssl.KeyManager;
import javax.net.ssl.SNIHostName;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLException;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLPeerUnverifiedException;
import javax.net.ssl.SSLSession;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManager;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.robolectric.annotation.RealObject;
import org.robolectric.util.ReflectionHelpers;
import org.robolectric.util.ReflectionHelpers.ClassParameter;

/**
 * android.net.SSLCertificateSocketFactory over the JDK's TLS sockets. The framework's casts every socket to Conscrypt's,
 * so each createSocket threw ClassCastException (Firebase Realtime Database connects with it, and retried for ever), and
 * its SSLContext comes from the AndroidOpenSSL provider, without which it fell back to the default socket factory: the
 * trust and key managers an app set were dropped.
 *
 * What is checked is the framework's: the overloads given a host name verify it, those given an address and the
 * unconnected one do not, and getInsecure's check nothing. Not done, as nothing here has them: the session cache, NPN
 * and channel ids, a write timeout. The handshake timeout is ignored on a device too (ConscryptEngineSocket).
 * References only JDK and framework types: this shadow is installed for every app.
 */
@Implements(SSLCertificateSocketFactory.class)
public class ShadowSimSSLCertificateSocketFactory {
  @RealObject private SSLCertificateSocketFactory self;

  @Implementation
  protected SSLSocketFactory makeSocketFactory(KeyManager[] keyManagers, TrustManager[] trustManagers) {
    try {
      SSLContext context = SSLContext.getInstance("TLS", "SunJSSE"); // an app may put a provider of its own first
      context.init(keyManagers, trustManagers, null);
      return context.getSocketFactory();
    } catch (GeneralSecurityException e) {
      // Not the default factory, as the framework falls back to: it would not ask the app's trust managers.
      throw new IllegalStateException("no TLS for SSLCertificateSocketFactory", e);
    }
  }

  @Implementation
  protected Socket createSocket(Socket k, String host, int port, boolean close) throws IOException {
    return verified(delegate().createSocket(k, host, port, close), host);
  }

  @Implementation
  protected Socket createSocket() throws IOException {
    return configured(delegate().createSocket());
  }

  @Implementation
  protected Socket createSocket(InetAddress addr, int port, InetAddress localAddr, int localPort) throws IOException {
    return configured(delegate().createSocket(addr, port, localAddr, localPort));
  }

  @Implementation
  protected Socket createSocket(InetAddress addr, int port) throws IOException {
    return configured(delegate().createSocket(addr, port));
  }

  @Implementation
  protected Socket createSocket(String host, int port, InetAddress localAddr, int localPort) throws IOException {
    return verified(delegate().createSocket(host, port, localAddr, localPort), host);
  }

  @Implementation
  protected Socket createSocket(String host, int port) throws IOException {
    return verified(delegate().createSocket(host, port), host);
  }

  /** The framework's, with Android's default verifier: its own call gets the JDK's, which refuses every host. */
  @Implementation
  protected static void verifyHostname(Socket socket, String hostname) throws IOException {
    if (!(socket instanceof SSLSocket ssl)) throw new IllegalArgumentException("Attempt to verify non-SSL socket");
    ssl.startHandshake();
    SSLSession session = ssl.getSession();
    if (session == null) throw new SSLException("Cannot verify SSL socket without session");
    if (!Net.defaultHostnameVerifier().verify(hostname, session)) {
      throw new SSLPeerUnverifiedException("Cannot verify hostname: " + hostname);
    }
  }

  @Implementation
  protected byte[] getNpnSelectedProtocol(Socket socket) {
    tls(socket);
    return null; // as Conscrypt's, which no longer has NPN
  }

  @Implementation
  protected byte[] getAlpnSelectedProtocol(Socket socket) {
    String protocol = tls(socket).getApplicationProtocol();
    return protocol == null || protocol.isEmpty() ? null : protocol.getBytes(StandardCharsets.ISO_8859_1);
  }

  @Implementation
  protected void setUseSessionTickets(Socket socket, boolean useSessionTickets) {
    tls(socket); // the JDK's client offers session tickets by default
  }

  /** The name sent to the server (SNI); none for null, an address or a name without a dot, as Conscrypt decides it. */
  @Implementation
  protected void setHostname(Socket socket, String hostName) {
    SSLSocket ssl = tls(socket);
    boolean sent = hostName != null && hostName.indexOf('.') > 0 && !hostName.endsWith(".")
        && !InetAddresses.isNumericAddress(hostName);
    SSLParameters parameters = ssl.getSSLParameters();
    parameters.setServerNames(sent ? List.of(new SNIHostName(hostName)) : List.of());
    ssl.setSSLParameters(parameters);
  }

  @Implementation
  protected void setSoWriteTimeout(Socket socket, int writeTimeoutMilliseconds) {
    tls(socket);
  }

  private SSLSocketFactory delegate() {
    return ReflectionHelpers.callInstanceMethod(SSLCertificateSocketFactory.class, self, "getDelegate", new ClassParameter<?>[0]);
  }

  private Socket verified(Socket socket, String host) throws IOException {
    configured(socket);
    if (ReflectionHelpers.<Boolean>getField(self, "mSecure")) verifyHostname(socket, host);
    return socket;
  }

  /** The protocols of setAlpnProtocols, which the framework keeps as a length-prefixed list. */
  private Socket configured(Socket socket) {
    byte[] alpn = ReflectionHelpers.getField(self, "mAlpnProtocols");
    if (alpn != null) {
      List<String> protocols = new ArrayList<>();
      for (int i = 0; i < alpn.length; i += 1 + (alpn[i] & 0xff)) {
        protocols.add(new String(alpn, i + 1, alpn[i] & 0xff, StandardCharsets.ISO_8859_1));
      }
      SSLSocket ssl = (SSLSocket) socket;
      SSLParameters parameters = ssl.getSSLParameters();
      parameters.setApplicationProtocols(protocols.toArray(new String[0]));
      ssl.setSSLParameters(parameters);
    }
    return socket;
  }

  private static SSLSocket tls(Socket socket) {
    if (socket instanceof SSLSocket ssl) return ssl;
    throw new IllegalArgumentException("Socket not created by this factory: " + socket);
  }
}
