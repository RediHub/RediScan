package com.redisense.rediscan.sync.webdav

import android.content.Context
import android.util.Base64
import androidx.core.content.edit
import com.google.crypto.tink.Aead
import com.google.crypto.tink.KeyTemplates
import com.google.crypto.tink.aead.AeadConfig
import com.google.crypto.tink.integration.android.AndroidKeysetManager
import com.redisense.rediscan.core.sync.SyncError
import dagger.hilt.android.qualifiers.ApplicationContext
import java.net.URI
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import javax.net.SocketFactory
import javax.net.ssl.SSLContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Credentials
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

data class NextcloudCredentials(val serverUrl: String, val username: String, val appPassword: String)
data class CertTrustRequest(val host: String, val fingerprint: String)

/**
 * App-password form auth (locked product decision — no Login Flow v2
 * polling/redirect dance). Stores a real credential (unlike Drive's
 * boolean-only prefs — Play Services owns Drive's token cache) encrypted
 * at rest via Google Tink AEAD (Android Keystore master key), directly
 * motivated by SPEC's own "never the real password" framing (an app
 * password is a scoped, revocable secret, but still a real bearer
 * credential worth encrypting at rest).
 *
 * [connect] also drives the TOFU cert-trust dance (see [WebDavTrustManager]):
 * tries the platform default trust store first; only prompts the user
 * (via [pendingCertTrust]) when the server's cert isn't CA-signed AND
 * doesn't already match a stored pin.
 */
@Singleton
class NextcloudAuthRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val certStore: NextcloudCertStore,
) {
    private val prefs by lazy {
        context.getSharedPreferences(AUTH_PREFS_NAME, Context.MODE_PRIVATE)
    }

    private val aead: Aead by lazy {
        AeadConfig.register()
        AndroidKeysetManager.Builder()
            .withSharedPref(context, KEYSET_NAME, KEYSET_PREF_FILE_NAME)
            .withKeyTemplate(KeyTemplates.get("AES256_GCM"))
            .withMasterKeyUri(MASTER_KEY_URI)
            .build()
            .keysetHandle
            .getPrimitive(Aead::class.java)
    }

    private data class PendingCertTrust(
        val host: String,
        val fingerprint: String,
        val deferred: CompletableDeferred<Boolean>,
    )

    private val certTrustLock = Any()
    private var pendingCertTrustState: PendingCertTrust? = null
    private val _pendingCertTrust = MutableSharedFlow<CertTrustRequest>(extraBufferCapacity = 1)

    /** UI collects this, shows the fingerprint, and calls [onCertTrustDecision]. */
    val pendingCertTrust: SharedFlow<CertTrustRequest> = _pendingCertTrust.asSharedFlow()

    private val _connected by lazy { MutableStateFlow(prefs.getBoolean(KEY_CONNECTED, false)) }
    val connectedFlow: StateFlow<Boolean> by lazy { _connected.asStateFlow() }

    fun isConnected(): Boolean = prefs.getBoolean(KEY_CONNECTED, false)

    fun credentials(): NextcloudCredentials? {
        if (!isConnected()) return null
        val serverUrl = decryptPref(KEY_SERVER_URL) ?: return null
        val username = decryptPref(KEY_USERNAME) ?: return null
        val appPassword = decryptPref(KEY_APP_PASSWORD) ?: return null
        return NextcloudCredentials(serverUrl, username, appPassword)
    }

    private fun encryptPref(key: String, value: String): String {
        val ciphertext = aead.encrypt(value.toByteArray(Charsets.UTF_8), key.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(ciphertext, Base64.NO_WRAP)
    }

    private fun decryptPref(key: String): String? {
        val encoded = prefs.getString(key, null) ?: return null
        return runCatching {
            val ciphertext = Base64.decode(encoded, Base64.NO_WRAP)
            String(aead.decrypt(ciphertext, key.toByteArray(Charsets.UTF_8)), Charsets.UTF_8)
        }.getOrNull()
    }

    fun pinnedFingerprint(host: String): String? = certStore.pinnedFingerprint(host)

    /**
     * Validates the credential against the real server (a `PROPFIND
     * Depth: 0` on the user's files root) and, if the cert isn't
     * platform-trusted, suspends on [pendingCertTrust] until the user
     * accepts or rejects it. Throws on any failure — the caller (a connect
     * form) surfaces the message, nothing is persisted on failure.
     */
    // Whole method runs on IO — every step here (building an OkHttpClient, the TLS handshake,
    // TrustManagerImpl.checkServerTrusted's OCSP/CRL checks) does real disk/network/crypto work.
    // A `withContext(Dispatchers.IO)` around only part of this body still let `buildClient()`
    // run on Main via `viewModelScope.launch`'s default dispatcher — confirmed by a real
    // StrictMode hit (`buildTrustRootIndex` CustomViolation) before this was wrapped fully.
    suspend fun connect(serverUrl: String, username: String, appPassword: String) = withContext(Dispatchers.IO) {
        // Mobile keyboards' autocorrect/predictive-text can silently insert invisible or
        // lookalike whitespace into a typed URL (confirmed real-world case, not hypothetical) —
        // strip every whitespace char (regular and unicode) before parsing, not just the ends.
        val normalizedUrl = serverUrl.filterNot { it.isWhitespace() }.trimEnd('/')
        val uri = try {
            URI(normalizedUrl)
        } catch (e: java.net.URISyntaxException) {
            throw IllegalArgumentException("Invalid server URL: $serverUrl", e)
        }
        require(uri.scheme.equals("https", ignoreCase = true)) { "Only https:// server URLs are supported" }
        val host = requireNotNull(uri.host) { "Invalid server URL: $serverUrl" }

        // Step 1: Unauthenticated TLS probe (NO Authorization header) to capture the cert chain
        // and verify CA trust or user pin BEFORE ever sending Basic Auth credentials.
        val capturedChain = CompletableDeferred<Array<out X509Certificate>>()
        val probeClient = buildClient(WebDavTrustManager.probeTrustManager { chain -> capturedChain.complete(chain) })
        val probeRequest = Request.Builder()
            .url("$normalizedUrl/")
            .method("OPTIONS", null)
            .build()

        // ponytail: hostname verification stays OkHttp's default strict check even with a
        // permissive trust manager — a self-signed cert whose CN/SAN doesn't match the typed
        // host fails here with the cert already captured but credentials unverified. Accepted
        // edge case; a real Nextcloud test server (on-device checklist) exercises the common case.
        val probeResult = runCatching { probeClient.newCall(probeRequest).execute().close() }
        if (!capturedChain.isCompleted) {
            throw SyncError.AuthDead(probeResult.exceptionOrNull() ?: IllegalStateException("TLS handshake failed for $host"))
        }
        val chain = capturedChain.await()
        val platformDefault = WebDavTrustManager.platformDefaultTrustManager()
        val platformTrusted = WebDavTrustManager.isPlatformTrusted(platformDefault, chain)

        val fingerprint = WebDavTrustManager.sha256Fingerprint(chain.first())
        if (!platformTrusted && certStore.pinnedFingerprint(host) != fingerprint) {
            val accepted = requestUserTrustDecision(host, fingerprint)
            if (!accepted) throw java.security.cert.CertificateException("Certificate for $host was not trusted")
            certStore.pin(host, fingerprint)
        }

        // Step 2: Authenticated PROPFIND using the pinned trust manager ONLY after trust is established.
        val pinnedClient = buildClient(
            WebDavTrustManager.pinnedTrustManager(platformDefault) { certStore.pinnedFingerprint(host) },
        )
        val authRequest = Request.Builder()
            .url("$normalizedUrl${WebDavPaths.filesRoot(username)}")
            .method("PROPFIND", ByteArray(0).toRequestBody(null))
            .header("Authorization", Credentials.basic(username, appPassword))
            .header("Depth", "0")
            .build()

        val response = runCatching { pinnedClient.newCall(authRequest).execute() }
            .getOrElse { throw SyncError.AuthDead(it) }
        response.use {
            if (it.code in 300..399) {
                throw SyncError.AuthDead(IllegalStateException("Unexpected redirect HTTP ${it.code} from $host"))
            }
            if (!it.isSuccessful) throw SyncError.AuthDead(IllegalStateException("HTTP ${it.code} from $host"))
        }

        prefs.edit {
            putString(KEY_SERVER_URL, encryptPref(KEY_SERVER_URL, normalizedUrl))
            putString(KEY_USERNAME, encryptPref(KEY_USERNAME, username))
            putString(KEY_APP_PASSWORD, encryptPref(KEY_APP_PASSWORD, appPassword))
            putBoolean(KEY_CONNECTED, true)
        }
        _connected.value = true
    }

    fun onCertTrustDecision(accepted: Boolean) {
        val pending = synchronized(certTrustLock) { pendingCertTrustState.also { pendingCertTrustState = null } }
        pending?.deferred?.complete(accepted)
    }

    fun disconnect() {
        prefs.edit { clear() }
        _connected.value = false
    }

    private suspend fun requestUserTrustDecision(host: String, fingerprint: String): Boolean {
        val pending = synchronized(certTrustLock) {
            val existing = pendingCertTrustState
            if (existing != null && existing.host == host && existing.fingerprint == fingerprint) {
                return@synchronized existing
            }
            if (_pendingCertTrust.subscriptionCount.value == 0) {
                throw IllegalStateException("no UI listening for Nextcloud cert trust")
            }
            val created = PendingCertTrust(host, fingerprint, CompletableDeferred())
            pendingCertTrustState = created
            _pendingCertTrust.tryEmit(CertTrustRequest(host, fingerprint))
            created
        }
        return try {
            pending.deferred.await()
        } finally {
            synchronized(certTrustLock) {
                if (pendingCertTrustState === pending) {
                    pendingCertTrustState = null
                }
            }
        }
    }

    private fun buildClient(trustManager: javax.net.ssl.X509TrustManager): OkHttpClient {
        val sslContext = SSLContext.getInstance("TLS").apply { init(null, arrayOf(trustManager), null) }
        return OkHttpClient.Builder()
            .sslSocketFactory(sslContext.socketFactory, trustManager)
            .socketFactory(TaggingSocketFactory(SocketFactory.getDefault()))
            .followRedirects(false)
            .followSslRedirects(false)
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .build()
    }

    private companion object {
        const val AUTH_PREFS_NAME = "nextcloud_auth_tink"
        const val KEYSET_NAME = "nextcloud_auth_keyset"
        const val KEYSET_PREF_FILE_NAME = "nextcloud_auth_tink_keyset"
        const val MASTER_KEY_URI = "android-keystore://rediscan_nextcloud_master_key"
        const val KEY_CONNECTED = "connected"
        const val KEY_SERVER_URL = "server_url"
        const val KEY_USERNAME = "username"
        const val KEY_APP_PASSWORD = "app_password"
    }
}
