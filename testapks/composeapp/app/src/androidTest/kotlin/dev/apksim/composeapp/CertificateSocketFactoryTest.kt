package dev.apksim.composeapp

import android.net.SSLCertificateSocketFactory
import android.util.Base64
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.IOException
import java.net.InetAddress
import java.net.Socket
import java.net.URL
import java.security.KeyFactory
import java.security.KeyStore
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.PKCS8EncodedKeySpec
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.KeyManager
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLException
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManager
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * SSLCertificateSocketFactory, and the default HostnameVerifier it checks a host with: Firebase Realtime Database's
 * client calls both each time it connects. The server is a local one, its certificates signed by a test CA and valid
 * from 2020 to 2120; the same tests pass on a device.
 */
@RunWith(AndroidJUnit4::class)
@Suppress("DEPRECATION")
class CertificateSocketFactoryTest {
  private val open = mutableListOf<AutoCloseable>()

  @After
  fun closeAll() = open.asReversed().forEach { runCatching { it.close() } }

  @Test
  fun everyOverloadConnects() {
    val server = Server(NAMES, NAMES_KEY)
    val factory = trusting(CA)
    val loopback = InetAddress.getByName("127.0.0.1")
    val sockets = listOf(
      factory.createSocket("localhost", server.port),
      factory.createSocket("localhost", server.port, loopback, 0),
      factory.createSocket(loopback, server.port),
      factory.createSocket(loopback, server.port, loopback, 0),
      factory.createSocket(plain(server), "test.example", server.port, true),
      factory.createSocket().apply { connect(java.net.InetSocketAddress(loopback, server.port)) },
    )
    for (socket in sockets) {
      open += socket
      (socket as SSLSocket).startHandshake()
      assertEquals('H'.code, socket.getInputStream().read())
    }
  }

  @Test
  fun onlyTheOverloadsGivenAHostNameCheckIt() {
    val server = Server(CN_ONLY, CN_ONLY_KEY) // a certificate for no name
    val factory = trusting(CA)
    val loopback = InetAddress.getByName("127.0.0.1")
    for (connect in listOf(
      { factory.createSocket("localhost", server.port) },
      { factory.createSocket("localhost", server.port, loopback, 0) },
      { factory.createSocket(plain(server), "test.example", server.port, true) },
    )) {
      assertThrows(SSLPeerUnverifiedException::class.java) { open += connect() }
    }
    val unchecked = factory.createSocket(loopback, server.port) as SSLSocket
    open += unchecked
    unchecked.startHandshake()
    assertThrows(SSLPeerUnverifiedException::class.java) {
      open += trusting(CA).createSocket(plain(Server(NAMES, NAMES_KEY)), "other.example", 443, true)
    }
  }

  @Test
  fun anUntrustedServerIsRefusedUnlessInsecure() {
    val server = Server(NAMES, NAMES_KEY)
    // The test CA is not one the platform trusts, whichever overload connects.
    val secure = SSLCertificateSocketFactory.getDefault(TIMEOUT, null)
    assertThrows(SSLHandshakeException::class.java) { open += secure.createSocket("localhost", server.port) }
    val byAddress = secure.createSocket(InetAddress.getByName("127.0.0.1"), server.port) as SSLSocket
    open += byAddress
    assertThrows(SSLHandshakeException::class.java) { byAddress.startHandshake() }

    val insecure = SSLCertificateSocketFactory.getInsecure(TIMEOUT, null)
    val socket = insecure.createSocket(plain(server), "other.example", server.port, true) as SSLSocket
    open += socket
    socket.startHandshake()
    assertEquals('H'.code, socket.getInputStream().read())
  }

  @Test
  fun theKeyManagersOfTheAppAnswerTheServer() {
    val server = Server(NAMES, NAMES_KEY, wantsClient = true)
    val factory = trusting(CA).apply { setKeyManagers(keyManagers(CN_ONLY, CN_ONLY_KEY)) }
    open += factory.createSocket("localhost", server.port)
    assertEquals("CN=common.example", server.clients.poll(10, TimeUnit.SECONDS))
  }

  @Test
  fun theSocketMethodsTakeItsSocketsOnly() {
    val server = Server(NAMES, NAMES_KEY)
    val factory = trusting(CA)
    val socket = factory.createSocket(InetAddress.getByName("127.0.0.1"), server.port)
    open += socket
    factory.setHostname(socket, "test.example")
    factory.setUseSessionTickets(socket, true)
    (socket as SSLSocket).startHandshake()
    assertNull(factory.getNpnSelectedProtocol(socket))
    assertEquals("test.example", server.names.poll(10, TimeUnit.SECONDS))
    Socket().use { other ->
      assertThrows(IllegalArgumentException::class.java) { factory.setHostname(other, "test.example") }
      assertThrows(IllegalArgumentException::class.java) { factory.setUseSessionTickets(other, true) }
      assertThrows(IllegalArgumentException::class.java) { factory.getNpnSelectedProtocol(other) }
    }
  }

  @Test
  fun theDefaultHostnameVerifierReadsTheCertificatesNames() {
    val verifier = HttpsURLConnection.getDefaultHostnameVerifier()
    val names = session(NAMES, NAMES_KEY)
    for (host in listOf("localhost", "test.example", "TEST.example", "a.wild.example", "127.0.0.1")) {
      assertTrue(host, verifier.verify(host, names))
    }
    // The common name does not count beside or without alternative names; a wildcard is one label.
    for (host in listOf("other.example", "common.example", "a.b.wild.example", "wild.example", "127.0.0.2", "", "test.example.evil")) {
      assertFalse(host, verifier.verify(host, names))
    }
    val none = session(CN_ONLY, CN_ONLY_KEY)
    for (host in listOf("common.example", "localhost", "127.0.0.1")) assertFalse(host, verifier.verify(host, none))
  }

  @Test
  fun anHttpsConnectionStillChecksTheHost() {
    val right = Server(NAMES, NAMES_KEY)
    val wrong = Server(CN_ONLY, CN_ONLY_KEY)
    fun connection(server: Server) =
      (URL("https://localhost:${server.port}/").openConnection() as HttpsURLConnection).apply {
        sslSocketFactory = context(CA).socketFactory
        connectTimeout = 10_000
        readTimeout = 10_000
      }
    assertEquals(200, connection(right).responseCode)
    assertThrows(SSLException::class.java) { connection(wrong).responseCode }
    // With the default verifier set on it, as an app that wraps the default one does.
    val default = HttpsURLConnection.getDefaultHostnameVerifier()
    assertEquals(200, connection(right).apply { hostnameVerifier = default }.responseCode)
    // An IOException: the JDK's client has no SSLException for a host its connection's own verifier refused.
    assertThrows(IOException::class.java) { connection(wrong).apply { hostnameVerifier = default }.responseCode }
    assertTrue(connection(right).hostnameVerifier.verify("test.example", session(NAMES, NAMES_KEY)))
  }

  @Test
  fun aDefaultVerifierTheAppSetIsTheOneUsed() {
    val before = HttpsURLConnection.getDefaultHostnameVerifier()
    val asked = mutableListOf<String>()
    val own = HostnameVerifier { host, _ -> asked.add(host) }
    try {
      HttpsURLConnection.setDefaultHostnameVerifier(own)
      assertSame(own, HttpsURLConnection.getDefaultHostnameVerifier())
      val server = Server(CN_ONLY, CN_ONLY_KEY)
      open += trusting(CA).createSocket("localhost", server.port)
      assertEquals(listOf("localhost"), asked)
    } finally {
      HttpsURLConnection.setDefaultHostnameVerifier(before)
    }
  }

  /** A TLS server on loopback that answers every connection with an HTTP response. */
  private inner class Server(certificate: String, key: String, wantsClient: Boolean = false) {
    val clients = LinkedBlockingQueue<String>()
    val names = LinkedBlockingQueue<String>()
    private val socket = SSLContext.getInstance("TLS").run {
      init(keyManagers(certificate, key), arrayOf<TrustManager>(AnyClient), null)
      serverSocketFactory.createServerSocket(0) as SSLServerSocket
    }
    val port get() = socket.localPort

    init {
      open += socket
      socket.needClientAuth = wantsClient
      Thread {
        while (!socket.isClosed) {
          val client = runCatching { socket.accept() as SSLSocket }.getOrNull() ?: break
          Thread { runCatching { answer(client, wantsClient) } }.start()
        }
      }.start()
    }

    private fun answer(client: SSLSocket, wantsClient: Boolean) = client.use {
      it.startHandshake()
      (it.session as? javax.net.ssl.ExtendedSSLSession)?.let { session ->
        runCatching { session.requestedServerNames }.getOrNull()?.firstOrNull()?.let { name -> names += String(name.encoded) }
      }
      if (wantsClient) clients += (it.session.peerCertificates[0] as X509Certificate).subjectX500Principal.name
      it.outputStream.write("HTTP/1.1 200 OK\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
      it.outputStream.flush()
      while (it.inputStream.read() != -1) Unit
    }
  }

  private object AnyClient : X509TrustManager {
    override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) = Unit
    override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) = throw AssertionError()
    override fun getAcceptedIssuers(): Array<X509Certificate> = arrayOf()
  }

  private fun plain(server: Server) = Socket("127.0.0.1", server.port).also { open += it }

  private fun trusting(ca: String) =
    (SSLCertificateSocketFactory.getDefault(TIMEOUT) as SSLCertificateSocketFactory).apply { setTrustManagers(trust(ca)) }

  private fun context(ca: String) = SSLContext.getInstance("TLS").apply { init(null, trust(ca), null) }

  /** The session of a connection to a server with [certificate], whose name nothing checked. */
  private fun session(certificate: String, key: String) =
    (context(CA).socketFactory as SSLSocketFactory).createSocket("127.0.0.1", Server(certificate, key).port)
      .let { open += it; (it as SSLSocket).startHandshake(); it.session }

  private fun trust(ca: String): Array<TrustManager> =
    TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
      .apply { init(store().apply { setCertificateEntry("ca", certificate(ca)) }) }.trustManagers

  private fun keyManagers(certificate: String, key: String): Array<KeyManager> {
    val private = KeyFactory.getInstance("EC").generatePrivate(PKCS8EncodedKeySpec(Base64.decode(key, Base64.DEFAULT)))
    val store = store().apply { setKeyEntry("key", private, CharArray(0), arrayOf(certificate(certificate))) }
    return KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(store, CharArray(0)) }.keyManagers
  }

  private fun store() = KeyStore.getInstance(KeyStore.getDefaultType()).apply { load(null, null) }

  private fun certificate(base64: String) = CertificateFactory.getInstance("X.509")
    .generateCertificate(Base64.decode(base64, Base64.DEFAULT).inputStream()) as X509Certificate

  // Keys made for this test only.
  private companion object {
    const val TIMEOUT = 10_000

    /** CN=apksim test CA, self-signed. */
    const val CA =
      "MIIBRTCB7KADAgECAgEBMAoGCCqGSM49BAMCMBkxFzAVBgNVBAMMDmFwa3NpbSB0ZXN0IENBMCAXDTIwMDEwMTAwMDAwMFoYDzIx" +
      "MjAwMTAxMDAwMDAwWjAZMRcwFQYDVQQDDA5hcGtzaW0gdGVzdCBDQTBZMBMGByqGSM49AgEGCCqGSM49AwEHA0IABOajF0TeATZD" +
      "QJnL8OmZoaEp8tq0Xv2LiBtms55NS9sTPidz8BF9BGoWO1P0UA6qVTevwwhNIOd4J1uO0Z0y63SjIzAhMA8GA1UdEwEB/wQFMAMB" +
      "Af8wDgYDVR0PAQH/BAQDAgIEMAoGCCqGSM49BAMCA0gAMEUCIQDOLGwpjRe8XrYqUl0rrf4Fd37ZrnQUZWInh1ZGTKX/bQIgNORo" +
      "50D2GkaHp6vQKVrVVQKr/xXFShe9iEnEI6Cep0o="

    /** CN=common.example, for localhost, test.example, *.wild.example and 127.0.0.1. */
    const val NAMES =
      "MIIBkTCCATigAwIBAgIBAjAKBggqhkjOPQQDAjAZMRcwFQYDVQQDDA5hcGtzaW0gdGVzdCBDQTAgFw0yMDAxMDEwMDAwMDBaGA8y" +
      "MTIwMDEwMTAwMDAwMFowGTEXMBUGA1UEAwwOY29tbW9uLmV4YW1wbGUwWTATBgcqhkjOPQIBBggqhkjOPQMBBwNCAATOPnc51tiL" +
      "xVVItHa7VGrhUEcyrBIucFjgdo+uAnyRhe7IaNY+aoDJYwtJQKg5jOaBng+gDUJStyy5VZW3vBAuo28wbTAMBgNVHRMBAf8EAjAA" +
      "MA4GA1UdDwEB/wQEAwIHgDATBgNVHSUEDDAKBggrBgEFBQcDATA4BgNVHREEMTAvgglsb2NhbGhvc3SCDHRlc3QuZXhhbXBsZYIO" +
      "Ki53aWxkLmV4YW1wbGWHBH8AAAEwCgYIKoZIzj0EAwIDRwAwRAIgaUNmDo3lyJIrpc/TwZ722ooXqBCW35YoyDZC2K5I1cgCIGI2" +
      "DF3JZZu1lOr08Q3sJcqQbnHjNrokS7FYvZVGhQ4l"

    /** The key of [NAMES]. */
    const val NAMES_KEY =
      "MIGHAgEAMBMGByqGSM49AgEGCCqGSM49AwEHBG0wawIBAQQgnhInOASMChwJBsOCSrb+c9a+0jXz/k19rVJ/IPYFNMWhRANCAATO" +
      "Pnc51tiLxVVItHa7VGrhUEcyrBIucFjgdo+uAnyRhe7IaNY+aoDJYwtJQKg5jOaBng+gDUJStyy5VZW3vBAu"

    /** CN=common.example, with no alternative names. */
    const val CN_ONLY =
      "MIIBVzCB/qADAgECAgEDMAoGCCqGSM49BAMCMBkxFzAVBgNVBAMMDmFwa3NpbSB0ZXN0IENBMCAXDTIwMDEwMTAwMDAwMFoYDzIx" +
      "MjAwMTAxMDAwMDAwWjAZMRcwFQYDVQQDDA5jb21tb24uZXhhbXBsZTBZMBMGByqGSM49AgEGCCqGSM49AwEHA0IABHdDkHRaqhL4" +
      "uNkHbe/PuRcDKZFhVSE9M4tSg3LKXky97EZzGvjMU8oxkCtP4z8O0zBtO8NGd48GgmQ7qf0u/6ajNTAzMAwGA1UdEwEB/wQCMAAw" +
      "DgYDVR0PAQH/BAQDAgeAMBMGA1UdJQQMMAoGCCsGAQUFBwMBMAoGCCqGSM49BAMCA0gAMEUCICLqDGiEK3GN1R5TSAGwjz6XBrPO" +
      "8PZ4Q4lS6kMA/kRMAiEAmqS5gCd0nT/XIO+w4eMhCX9ymvP9EQ7ZxvAiN782kBw="

    /** The key of [CN_ONLY]. */
    const val CN_ONLY_KEY =
      "MIGHAgEAMBMGByqGSM49AgEGCCqGSM49AwEHBG0wawIBAQQgUi0e0dKB8Bv2EgjrFWT0isnRbtfN9s0RrZNvoU0LR6ihRANCAAR3" +
      "Q5B0WqoS+LjZB23vz7kXAymRYVUhPTOLUoNyyl5MvexGcxr4zFPKMZArT+M/DtMwbTvDRnePBoJkO6n9Lv+m"
  }
}
