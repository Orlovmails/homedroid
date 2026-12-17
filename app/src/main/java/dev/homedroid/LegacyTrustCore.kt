package dev.homedroid

import java.io.InputStream
import java.net.InetSocketAddress
import java.security.KeyStore
import java.security.cert.CertificateException
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLPeerUnverifiedException
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManager
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

/**
 * Extra root certificates for old Android releases (homedroid5.1 port).
 *
 * Android before 7.1.1 lacks newer roots such as ISRG Root X1 (Let's Encrypt), so HTTPS to
 * many hosts fails with "Trust anchor for certification path not found". The app bundles
 * Mozilla's root list (assets/cacert.pem, from Alpine's ca-certificates package) and trusts a
 * chain when either the system store or that bundle accepts it.
 */
object LegacyTrustCore {
    /** Android 7.1.1 (API 25) added ISRG Root X1 to the system store. */
    const val NEEDED_BELOW_SDK = 25

    private val PEM_BLOCK = Regex("-----BEGIN CERTIFICATE-----[^-]+-----END CERTIFICATE-----")

    /**
     * Each PEM certificate block in [text], in order. Split here rather than handing the whole
     * bundle to CertificateFactory.generateCertificates, which on Android 5 stops early on a
     * concatenated bundle and returns only some of the certificates.
     */
    fun pemBlocks(text: String): List<String> = PEM_BLOCK.findAll(text).map { it.value }.toList()

    /** A key store holding every certificate in a concatenated PEM [pem]. */
    fun keyStore(pem: InputStream): KeyStore {
        val factory = CertificateFactory.getInstance("X.509")
        val certs = pemBlocks(pem.reader(Charsets.US_ASCII).readText()).map { block ->
            factory.generateCertificate(block.byteInputStream(Charsets.US_ASCII))
        }
        return KeyStore.getInstance(KeyStore.getDefaultType()).apply {
            load(null, null)
            certs.forEachIndexed { i, c -> setCertificateEntry("bundled-$i", c) }
        }
    }

    fun trustManager(store: KeyStore?): X509TrustManager =
        TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).run {
            init(store)
            trustManagers.filterIsInstance<X509TrustManager>().first()
        }

    /** Trusts a server chain that [primary] or [fallback] trusts; client chains use [primary]. */
    @android.annotation.SuppressLint("CustomX509TrustManager")
    class Either(
        private val primary: X509TrustManager,
        private val fallback: X509TrustManager,
        private val onFallbackReject: (CertificateException) -> Unit = {},
    ) : X509TrustManager {
        override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) =
            primary.checkClientTrusted(chain, authType)

        override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
            try {
                primary.checkServerTrusted(chain, authType)
            } catch (e: CertificateException) {
                try {
                    fallback.checkServerTrusted(chain, authType)
                } catch (f: CertificateException) {
                    onFallbackReject(f)
                    throw e
                }
            }
        }

        override fun getAcceptedIssuers(): Array<X509Certificate> =
            primary.acceptedIssuers + fallback.acceptedIssuers
    }

    /** android.net.http.SslError.SSL_UNTRUSTED: the chain ends at a root the WebView doesn't know. */
    const val SSL_UNTRUSTED = 3

    /**
     * Whether the in-app browser may check a WebView TLS error against the bundled roots itself.
     * Only when an unknown root is the sole error ([errors] holds every SslError code the WebView
     * set), and only where the system store is known to be stale. Expired, wrong-host, invalid or
     * not-yet-valid certificates are never rechecked, and the recheck validates everything again.
     */
    fun mayRecheck(errors: Set<Int>, sdk: Int): Boolean = sdk < NEEDED_BELOW_SDK && errors == setOf(SSL_UNTRUSTED)

    /** True when the WebView saw exactly the leaf certificate a verified handshake returned. */
    fun sameLeaf(seen: ByteArray?, verified: ByteArray?): Boolean =
        seen != null && verified != null && seen.isNotEmpty() && seen.contentEquals(verified)

    /**
     * Connects to [host]:[port] with [ctx] (which validates the chain), checks the host name and
     * returns the server's leaf certificate in DER. Throws if either check fails.
     */
    fun verifiedLeaf(ctx: SSLContext, host: String, port: Int, timeoutMs: Int = 10_000): ByteArray {
        val plain = java.net.Socket()
        plain.use {
            it.soTimeout = timeoutMs
            it.connect(InetSocketAddress(host, port), timeoutMs)
            val tls = ctx.socketFactory.createSocket(it, host, port, true) as SSLSocket
            // SNI: SSLParameters.setServerNames is API 24 on Android; Conscrypt there has setHostname.
            runCatching { tls.javaClass.getMethod("setHostname", String::class.java).invoke(tls, host) }
            tls.use { s ->
                s.startHandshake()
                if (!HttpsURLConnection.getDefaultHostnameVerifier().verify(host, s.session)) {
                    throw SSLPeerUnverifiedException("certificate does not match $host")
                }
                return s.session.peerCertificates.first().encoded
            }
        }
    }

    /** A TLS context trusting the platform store plus the certificates in [pem]. */
    fun context(pem: InputStream, onFallbackReject: (CertificateException) -> Unit = {}): SSLContext {
        val tm = Either(trustManager(null), trustManager(keyStore(pem)), onFallbackReject)
        return SSLContext.getInstance("TLS").apply { init(null, arrayOf<TrustManager>(tm), null) }
    }
}
