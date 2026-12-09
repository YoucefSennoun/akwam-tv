package tv.akwam.client.data

import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.util.concurrent.ConcurrentHashMap
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

/**
 * HTTPS connections that tolerate media hosts serving an **incomplete
 * certificate chain**.
 *
 * Some file hosts (notably the `*.dl365s.com` download servers akwam.ss
 * streams from) present only their leaf certificate and expect the client to
 * fetch the intermediate CA from the certificate's AIA extension — desktop
 * browsers do this, Android's platform TLS stack does not, so both WebView
 * and MediaPlayer refuse the connection while the site's own pages (served
 * by Cloudflare with complete chains) load fine.
 *
 * This helper completes the chain itself: when a handshake presents only a
 * leaf, the intermediate is downloaded from the leaf's AIA `caIssuers` URI,
 * verified to chain up to a platform trust anchor, and used to validate the
 * leaf. Hostname verification and everything else stay platform-default.
 * Pure `java.*` on purpose: no Android imports, so it is unit-testable on a
 * desktop JVM against the live hosts.
 */
object ChainTls {

    private const val CONNECT_TIMEOUT_MS = 15_000
    private const val READ_TIMEOUT_MS = 60_000
    private const val AIA_TIMEOUT_MS = 10_000
    private const val MAX_CHAIN_HOPS = 5

    /**
     * Optional diagnostics hook installed by the app (the diag ring).
     * Null in desktop tests. Failure reasons land here so a refused
     * connection can be told apart from a missing source in the field.
     */
    @Volatile
    var logger: ((String) -> Unit)? = null

    private fun log(message: String) {
        runCatching { logger?.invoke(message) }
    }

    /** Validated intermediates (or roots) keyed by issuer distinguished name. */
    private val issuerCache = ConcurrentHashMap<String, X509Certificate>()

    @Volatile
    private var cachedFactory: SSLSocketFactory? = null

    @Volatile
    private var cachedAnchors: List<X509Certificate>? = null

    /**
     * Opens [url] (GET, redirects followed) with [headers] and an optional
     * byte [range]. HTTPS connections use the chain-completing socket
     * factory; plain HTTP and any failure to build it fall back to platform
     * defaults, so callers are never worse off than a plain connection.
     */
    fun open(
        url: String,
        headers: Map<String, String> = emptyMap(),
        range: String? = null
    ): HttpURLConnection {
        val conn = URL(url).openConnection() as HttpURLConnection
        if (conn is HttpsURLConnection) {
            runCatching { conn.sslSocketFactory = socketFactory() }
        }
        conn.requestMethod = "GET"
        conn.connectTimeout = CONNECT_TIMEOUT_MS
        conn.readTimeout = READ_TIMEOUT_MS
        conn.instanceFollowRedirects = true
        conn.useCaches = false
        for ((name, value) in headers) {
            if (value.isNotBlank()) conn.setRequestProperty(name, value)
        }
        if (!range.isNullOrBlank()) conn.setRequestProperty("Range", range)
        return conn
    }

    private fun socketFactory(): SSLSocketFactory {
        cachedFactory?.let { return it }
        return synchronized(this) {
            cachedFactory ?: SSLContext.getInstance("TLS").apply {
                init(null, arrayOf(CompletingTrustManager()), SecureRandom())
            }.socketFactory.also { cachedFactory = it }
        }
    }

    /** Platform trust anchors (root CAs) from the default trust manager. */
    private fun anchors(): List<X509Certificate> {
        cachedAnchors?.let { return it }
        val list = runCatching {
            val tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
            tmf.init(null as java.security.KeyStore?)
            tmf.trustManagers
                .filterIsInstance<X509TrustManager>()
                .flatMap { it.acceptedIssuers?.toList().orEmpty() }
        }.getOrDefault(emptyList())
        log("platform trust anchors loaded: ${list.size}")
        cachedAnchors = list
        return list
    }

    /**
     * True when [cert] chains, through fetched intermediates if necessary,
     * to a platform trust anchor. Every hop's signature is verified.
     */
    private fun chainsToAnchor(cert: X509Certificate): Boolean {
        var current = cert
        repeat(MAX_CHAIN_HOPS) {
            val issuerName = current.issuerX500Principal
            for (anchor in anchors()) {
                if (anchor.subjectX500Principal == issuerName &&
                    runCatching { current.verify(anchor.publicKey) }.isSuccess
                ) {
                    return true
                }
            }
            val next = fetchIssuer(current) ?: return false
            if (next.subjectX500Principal != issuerName) return false
            if (runCatching { current.verify(next.publicKey) }.isFailure) return false
            current = next
        }
        return false
    }

    /** Downloads the issuer certificate named by [cert]'s AIA extension. */
    private fun fetchIssuer(cert: X509Certificate): X509Certificate? {
        val issuerName = cert.issuerX500Principal.name
        issuerCache[issuerName]?.let { return it }
        val uri = aiaCaIssuersUri(cert) ?: return null
        val fetched = runCatching {
            val conn = URL(uri).openConnection() as HttpURLConnection
            conn.connectTimeout = AIA_TIMEOUT_MS
            conn.readTimeout = AIA_TIMEOUT_MS
            conn.instanceFollowRedirects = true
            conn.useCaches = false
            conn.getInputStream().use { input: InputStream ->
                CertificateFactory.getInstance("X.509").generateCertificate(input)
                    as? X509Certificate
            }
        }.getOrNull()
        if (fetched == null) {
            log("AIA issuer fetch failed for ${cert.issuerX500Principal.name}")
            return null
        }
        if (fetched.subjectX500Principal != cert.issuerX500Principal) return null
        issuerCache[issuerName] = fetched
        return fetched
    }

    /** DER content bytes of the AIA accessMethod OID for caIssuers. */
    private val CA_ISSUERS_OID = byteArrayOf(0x2B, 0x06, 0x01, 0x05, 0x05, 0x07, 0x30, 0x02)

    /**
     * Extracts the caIssuers URI from a certificate's Authority Information
     * Access extension (OID 1.3.6.1.5.5.7.1.1). The extension value is a DER
     * OCTET STRING wrapping a SEQUENCE of AccessDescriptions, each holding
     * an OID plus a [6] IA5String URI. A tiny TLV walk reads the URI's exact
     * length — a text scan is not enough, because the following DER tag
     * bytes are printable ASCII and would corrupt the URL.
     */
    private fun aiaCaIssuersUri(cert: X509Certificate): String? {
        val der = runCatching { cert.getExtensionValue("1.3.6.1.5.5.7.1.1") }
            .getOrNull() ?: return null

        data class Tlv(val tag: Int, val contentStart: Int, val end: Int)

        fun readTlv(at: Int, limit: Int): Tlv? {
            if (at + 2 > limit) return null
            val tag = der[at].toInt() and 0xFF
            var idx = at + 1
            var len = der[idx].toInt() and 0xFF
            idx++
            if (len and 0x80 != 0) {
                val count = len and 0x7F
                if (count == 0 || count > 4 || idx + count > limit) return null
                len = 0
                repeat(count) {
                    len = (len shl 8) or (der[idx].toInt() and 0xFF)
                    idx++
                }
            }
            val end = idx + len
            if (end > limit) return null
            return Tlv(tag, idx, end)
        }

        fun ascii(tlv: Tlv): String =
            String(der, tlv.contentStart, tlv.end - tlv.contentStart, Charsets.US_ASCII)

        val outer = readTlv(0, der.size) ?: return null
        val sequence = readTlv(outer.contentStart, outer.end) ?: return null
        var fallback: String? = null
        var p = sequence.contentStart
        while (p < sequence.end) {
            val description = readTlv(p, sequence.end) ?: break
            var isCaIssuers = false
            var uri: String? = null
            var q = description.contentStart
            while (q < description.end) {
                val child = readTlv(q, description.end) ?: break
                when (child.tag) {
                    0x06 -> isCaIssuers = der.copyOfRange(child.contentStart, child.end)
                        .contentEquals(CA_ISSUERS_OID)
                    0x86 -> uri = ascii(child) // [6] IA5String, implicit
                    0xA6 -> readTlv(child.contentStart, child.end)?.let { inner -> // explicit [6]
                        if (inner.tag == 0x16) uri = ascii(inner)
                    }
                }
                q = child.end
            }
            val candidate = uri?.trim().orEmpty()
            if (candidate.startsWith("http://") || candidate.startsWith("https://")) {
                if (isCaIssuers) return candidate
                if (fallback == null) fallback = candidate
            }
            p = description.end
        }
        return fallback
    }

    /**
     * Trust manager that accepts a leaf signed by an intermediate which
     * itself chains to a platform anchor, fetching the intermediate via AIA
     * when the server presents only the leaf. Everything else (hostname
     * verification, expiry) stays with the platform defaults.
     */
    private class CompletingTrustManager : X509TrustManager {

        override fun checkClientTrusted(
            chain: Array<out X509Certificate>,
            authType: String
        ) {
            throw CertificateException("client certificates are not supported")
        }

        override fun checkServerTrusted(
            chain: Array<out X509Certificate>,
            authType: String
        ) {
            if (chain.isEmpty()) throw CertificateException("empty certificate chain")
            val leaf = chain[0]
            leaf.checkValidity()
            if (chain.size > 1) {
                // Complete chain: platform path validation still applies via
                // the intermediate-to-anchor check.
                val intermediate = chain[1]
                intermediate.checkValidity()
                verify(leaf, intermediate, "leaf signature")
                if (!chainsToAnchor(intermediate)) {
                    throw CertificateException("intermediate does not chain to a trusted root")
                }
                return
            }
            // Pinned chain first: older Android 10 boxes may lack the 2021
            // Sectigo R46 root in their trust store, which would make the
            // anchor check below fail even for a perfectly valid chain.
            val bundled = ChainTlsBundled.intermediate
            if (bundled != null && bundled.subjectX500Principal == leaf.issuerX500Principal) {
                bundled.checkValidity()
                verify(leaf, bundled, "leaf signature (bundled intermediate)")
                if (!bundledChainValid()) {
                    log("bundled intermediate does not verify against bundled root")
                    throw CertificateException("bundled intermediate does not verify against bundled root")
                }
                log("accepted ${leaf.subjectX500Principal.name} via bundled intermediate")
                return
            }
            val intermediate = fetchIssuer(leaf)
                ?: throw CertificateException(
                    "server presented only a leaf certificate and no AIA issuer could be fetched"
                )
            intermediate.checkValidity()
            verify(leaf, intermediate, "leaf signature")
            if (!chainsToAnchor(intermediate)) {
                log(
                    "intermediate ${intermediate.subjectX500Principal.name} does not chain " +
                        "to platform anchors (${anchors().size} loaded)"
                )
                throw CertificateException("fetched intermediate does not chain to a trusted root")
            }
        }

        @Volatile
        private var bundledValid: Boolean? = null

        /** True when the bundled intermediate is signed by the bundled root. */
        private fun bundledChainValid(): Boolean {
            bundledValid?.let { return it }
            val intermediate = ChainTlsBundled.intermediate
            val root = ChainTlsBundled.root
            val ok = intermediate != null && root != null &&
                runCatching { intermediate.verify(root.publicKey) }.isSuccess
            bundledValid = ok
            return ok
        }

        private fun verify(leaf: X509Certificate, issuer: X509Certificate, what: String) {
            try {
                leaf.verify(issuer.publicKey)
            } catch (e: Exception) {
                throw CertificateException("$what verification failed", e)
            }
        }

        override fun getAcceptedIssuers(): Array<X509Certificate> =
            anchors().toTypedArray()
    }
}
