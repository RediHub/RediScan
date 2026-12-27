package com.redisense.rediscan.sync.webdav

import android.util.Log
import com.redisense.rediscan.core.sync.MAX_ERROR_BODY_BYTES
import com.redisense.rediscan.core.sync.SyncError
import com.redisense.rediscan.core.sync.SyncErrorAction
import com.redisense.rediscan.core.sync.action
import com.redisense.rediscan.core.sync.backoffDelayMillis
import com.redisense.rediscan.core.sync.readBoundedUtf8
import java.io.IOException
import java.net.URI
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import javax.net.SocketFactory
import javax.net.ssl.SSLContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.Credentials
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

private const val MAX_BACKOFF_ATTEMPTS = 6

/** Precondition element inside a WebDAV `<d:error>` body, e.g. `{DAV:}valid-sync-token` — null if absent/unparseable. */
private fun parseDavPrecondition(body: String): String? =
    Regex("""<d:error[^>]*>.*?<d:(\S+?)\s*/?>""", RegexOption.DOT_MATCHES_ALL).find(body)?.groupValues?.get(1)
        ?.let { "{DAV:}$it" }

/**
 * Every WebDAV REST call site routes through [execute]. Rebuilds its
 * `OkHttpClient` whenever the server host or pinned cert fingerprint
 * changes (see [WebDavModule]'s kdoc — a static Hilt-provided client
 * doesn't fit, unlike Drive's fixed-host bean) — cached otherwise so
 * repeated calls in the same session reuse the connection pool.
 */
@Singleton
class WebDavRestClient @Inject constructor(
    private val authRepository: NextcloudAuthRepository,
) {
    private var cachedClient: OkHttpClient? = null
    private var cachedKey: String? = null

    suspend fun execute(buildRequest: (credentials: NextcloudCredentials) -> Request): Response {
        var attempt = 0
        while (true) {
            val credentials = authRepository.credentials()
                ?: throw com.redisense.rediscan.core.sync.SyncError.AuthDead(IllegalStateException("Nextcloud not connected"))
            val uri = URI(credentials.serverUrl)
            require(uri.scheme.equals("https", ignoreCase = true)) { "Only https:// server URLs are supported" }
            val host = requireNotNull(uri.host) { "Invalid server URL: ${credentials.serverUrl}" }
            val request = buildRequest(credentials)
            val response = try {
                withContext(Dispatchers.IO) { clientFor(host).newCall(request).execute() }
            } catch (e: IOException) {
                Log.w("WebDavRestClient", "${request.method} -> IOException: ${e.javaClass.simpleName} attempt=$attempt")
                if (attempt >= MAX_BACKOFF_ATTEMPTS) throw SyncError.Transient(e)
                delay(backoffDelayMillis(attempt++, retryAfterMillis = null))
                continue
            }
            if (response.isSuccessful) return response

            val (retryAfterMillis, body) = response.use { r ->
                r.header("Retry-After")?.toLongOrNull()?.times(1000) to
                    readBoundedUtf8(r.body.byteStream(), MAX_ERROR_BODY_BYTES, truncateOnOverflow = true)
            }
            val davError = parseDavPrecondition(body)
            val error = mapWebDavError(response.code, davError)
            Log.w("WebDavRestClient", "${request.method} -> ${response.code} davError=$davError action=${error.action} attempt=$attempt")

            when (error.action) {
                SyncErrorAction.BACKOFF_RETRY if attempt < MAX_BACKOFF_ATTEMPTS -> delay(backoffDelayMillis(attempt++, retryAfterMillis))
                else -> throw error
            }
        }
    }

    fun basicAuthHeader(credentials: NextcloudCredentials): String = Credentials.basic(credentials.username, credentials.appPassword)

    /** Currently-connected credentials, or null if not connected — no network call, unlike [execute]. */
    suspend fun credentials(): NextcloudCredentials? = authRepository.credentials()

    private fun clientFor(host: String): OkHttpClient {
        val key = "$host:${authRepository.pinnedFingerprint(host)}"
        cachedClient?.let { if (cachedKey == key) return it }
        val trustManager = WebDavTrustManager.pinnedTrustManager(WebDavTrustManager.platformDefaultTrustManager()) { authRepository.pinnedFingerprint(host) }
        val sslContext = SSLContext.getInstance("TLS").apply { init(null, arrayOf(trustManager), null) }
        val client = OkHttpClient.Builder()
            .sslSocketFactory(sslContext.socketFactory, trustManager)
            .socketFactory(TaggingSocketFactory(SocketFactory.getDefault()))
            .followRedirects(false)
            .followSslRedirects(false)
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .writeTimeout(60, TimeUnit.SECONDS)
            .build()
        cachedClient = client
        cachedKey = key
        return client
    }
}
