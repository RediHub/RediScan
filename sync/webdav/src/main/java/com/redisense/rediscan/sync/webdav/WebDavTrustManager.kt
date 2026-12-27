package com.redisense.rediscan.sync.webdav

import java.security.KeyStore
import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

/** Thrown when a previously-pinned cert's fingerprint changes — never silently reconnected, indistinguishable from an active MITM otherwise. */
class CertificatePinChangedException(subject: String) :
    CertificateException("Certificate for $subject changed since it was trusted — refusing to connect silently")

/**
 * TOFU (trust-on-first-use) two-phase cert pinning for Nextcloud's optional
 * self-signed-server case (SPEC's stated requirement; this mechanism is
 * this batch's own interpretation of it, not a spec-mandated design).
 */
object WebDavTrustManager {
    fun platformDefaultTrustManager(): X509TrustManager =
        TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
            .apply { init(null as KeyStore?) }
            .trustManagers
            .filterIsInstance<X509TrustManager>()
            .first()

    fun sha256Fingerprint(cert: X509Certificate): String =
        MessageDigest.getInstance("SHA-256").digest(cert.encoded).joinToString(":") { "%02X".format(it) }

    /** One-off probe trust manager — captures the full chain on first connect (leaf at index 0). NEVER used for real traffic, never auto-trusts. */
    fun probeTrustManager(onServerChain: (Array<out X509Certificate>) -> Unit): X509TrustManager = object : X509TrustManager {
        override fun checkClientTrusted(chain: Array<out X509Certificate>, authType: String) = Unit
        override fun checkServerTrusted(chain: Array<out X509Certificate>, authType: String) {
            onServerChain(chain)
        }
        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    }

    /** True if [platformDefault] would accept this chain (i.e. it's an ordinary CA-signed cert, no pin needed). */
    fun isPlatformTrusted(platformDefault: X509TrustManager, chain: Array<out X509Certificate>): Boolean =
        runCatching { platformDefault.checkServerTrusted(chain, "RSA") }.isSuccess

    /**
     * Real per-request trust manager: [platformDefault] first (covers ordinary
     * CA-signed servers), falls back to an exact-fingerprint match against
     * [pinnedFingerprint] only when the platform check fails (the self-signed
     * case). A stored pin that no longer matches throws
     * [CertificatePinChangedException] rather than silently reconnecting.
     */
    fun pinnedTrustManager(platformDefault: X509TrustManager, pinnedFingerprint: () -> String?): X509TrustManager = object : X509TrustManager {
        override fun checkClientTrusted(chain: Array<out X509Certificate>, authType: String) =
            platformDefault.checkClientTrusted(chain, authType)

        override fun checkServerTrusted(chain: Array<out X509Certificate>, authType: String) {
            try {
                platformDefault.checkServerTrusted(chain, authType)
            } catch (platformFailure: CertificateException) {
                val leaf = chain.firstOrNull() ?: throw platformFailure
                val pinned = pinnedFingerprint() ?: throw platformFailure
                if (sha256Fingerprint(leaf) != pinned) throw CertificatePinChangedException(leaf.subjectX500Principal.name)
                // fingerprint matches the pin — accept despite the platform's CA-chain failure (expected for a self-signed cert).
            }
        }

        override fun getAcceptedIssuers(): Array<X509Certificate> = platformDefault.acceptedIssuers
    }
}
