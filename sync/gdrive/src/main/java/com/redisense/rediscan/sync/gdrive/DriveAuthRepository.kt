package com.redisense.rediscan.sync.gdrive

import android.content.Context
import android.content.Intent
import android.content.IntentSender
import android.os.SystemClock
import androidx.core.content.edit
import com.google.android.gms.auth.GoogleAuthUtil
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.Scope
import com.redisense.rediscan.core.sync.SyncError
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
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
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * OAuth via `Identity.getAuthorizationClient` (Google Identity Services'
 * `AuthorizationClient`, not the deprecated `GoogleSignInClient`) — account
 * picker + Google's own consent screen, no browser/Custom Tab/redirect URI,
 * no manual code paste.
 *
 * No token caching: Play Services owns the actual access-token cache/
 * refresh once a scope grant exists — a repeat [ensureAuthorized] call for
 * an already-granted scope returns immediately (`hasResolution() == false`)
 * via fast local IPC, no UI, no network round trip from this app's side.
 * `// ponytail: no token TTL cache — re-authorize() every call, add
 * caching only if profiling shows it's measurably slow.`
 *
 * Persistence is one boolean (`"connected"`) — no account email, no token.
 * `drive.file` doesn't request `email`/`profile`, so there's nothing to
 * show beyond "Connected"/"Not connected" without widening scope for a
 * cosmetic label (rejected).
 */
/**
 * RAM-only OAuth access-token cache (never persisted to SharedPreferences,
 * Room, files, or logs). Stored as a [CharArray] and zero-filled on expiry
 * and explicit invalidation.
 */
internal class InMemoryTokenCache(
    private val ttlMs: Long = DEFAULT_TTL_MS,
    private val clockMs: () -> Long = { SystemClock.elapsedRealtime() },
) {
    private val mutex = Mutex()
    private var tokenChars: CharArray? = null
    private var expiresAtMs: Long = 0L

    suspend fun get(): String? = mutex.withLock {
        val chars = tokenChars ?: return@withLock null
        if (clockMs() >= expiresAtMs) {
            chars.fill('\u0000')
            tokenChars = null
            expiresAtMs = 0L
            return@withLock null
        }
        String(chars)
    }

    suspend fun put(token: String) = mutex.withLock {
        tokenChars?.fill('\u0000')
        tokenChars = token.toCharArray()
        expiresAtMs = clockMs() + ttlMs
    }

    suspend fun invalidate() = mutex.withLock {
        tokenChars?.fill('\u0000')
        tokenChars = null
        expiresAtMs = 0L
    }

    companion object {
        const val DEFAULT_TTL_MS = 45L * 60 * 1000L
    }
}

internal class PendingAuthState(
    internal val tokenCache: InMemoryTokenCache = InMemoryTokenCache(),
) {
    private val mutex = Mutex()
    private var pendingAuth: CompletableDeferred<String>? = null

    suspend fun getOrCreate(
        hasListener: Boolean,
        emitConsent: () -> Boolean,
    ): Pair<CompletableDeferred<String>, Boolean> = mutex.withLock {
        pendingAuth?.takeIf { it.isActive }?.let { return@withLock it to false }
        if (!hasListener) {
            throw SyncError.AuthDead(IllegalStateException("no UI listening for Drive consent"))
        }
        val created = CompletableDeferred<String>()
        pendingAuth = created
        if (!emitConsent()) {
            created.cancel()
            pendingAuth = null
            throw SyncError.AuthDead(IllegalStateException("failed to emit Drive consent"))
        }
        created to true
    }

    suspend fun take(): CompletableDeferred<String>? = mutex.withLock {
        pendingAuth.also { pendingAuth = null }
    }

    suspend fun clearIfSame(deferred: CompletableDeferred<String>) = mutex.withLock {
        if (pendingAuth === deferred) pendingAuth = null
    }

    suspend fun reset() {
        tokenCache.invalidate()
        mutex.withLock {
            pendingAuth?.cancel()
            pendingAuth = null
        }
    }

    suspend fun hasActivePendingAuth(): Boolean = mutex.withLock {
        pendingAuth?.isActive == true
    }
}

@Singleton
class DriveAuthRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val httpClient: OkHttpClient,
) {
    // Lazy, not eager: this class is resolved as part of Hilt's ViewModel-factory chain
    // (DriveSyncViewModel's constructor), which runs on Main — same pattern/fix as
    // DeviceIdRepository.prefs.
    private val prefs by lazy { context.getSharedPreferences("gdrive_auth", Context.MODE_PRIVATE) }

    private val authState = PendingAuthState()
    private val tokenCache get() = authState.tokenCache

    private val _pendingConsent = MutableSharedFlow<IntentSender>(extraBufferCapacity = 1)

    /** UI collects this and launches `ActivityResultContracts.StartIntentSenderForResult()`. */
    val pendingConsent: SharedFlow<IntentSender> = _pendingConsent.asSharedFlow()

    private val _connected by lazy { MutableStateFlow(prefs.getBoolean(KEY_CONNECTED, false)) }
    val connectedFlow: StateFlow<Boolean> by lazy { _connected.asStateFlow() }

    fun isConnected(): Boolean = prefs.getBoolean(KEY_CONNECTED, false)

    suspend fun invalidateCachedToken() {
        tokenCache.invalidate()
    }

    /** Clears both the RAM cache and Google Play Services' system-wide OAuth token cache. */
    suspend fun invalidateTokenEverywhere(staleToken: String? = null) {
        val tokenToClear = staleToken ?: tokenCache.get()
        tokenCache.invalidate()
        if (tokenToClear != null) {
            withContext(Dispatchers.IO) {
                runCatching { GoogleAuthUtil.clearToken(context, tokenToClear) }
            }
        }
    }

    /** Clears the cached token (RAM + GMS) and cancels any stalled consent waiter so re-auth can retry cleanly. */
    suspend fun resetPendingAuth() {
        val cached = tokenCache.get()
        authState.reset()
        if (cached != null) {
            withContext(Dispatchers.IO) {
                runCatching { GoogleAuthUtil.clearToken(context, cached) }
            }
        }
    }

    /**
     * Returns a valid Drive access token, suspending until the user
     * completes the consent screen if one is required. Throws
     * [SyncError.AuthDead] if nothing is collecting [pendingConsent] (e.g.
     * a future background sync with no foreground UI) rather than hanging
     * forever waiting for a screen that will never appear.
     */
    suspend fun ensureAuthorized(): String {
        tokenCache.get()?.let { return it }

        // Confirmed live (logcat breadcrumbs through SyncEngine.runOnce): this specific Task —
        // the very first Drive-adjacent call every sync makes — has no timeout at all. If Play
        // Services' AuthorizationClient never calls back (observed: process stays alive, no
        // exception, no cancel, just nothing — likely a Play Services hiccup around a screen-
        // lock/doze transition), .await() suspends forever, which then holds SyncRunner's
        // mutex forever too: every later "manual sync" call queues behind it and never runs,
        // looking identical to "sync doesn't complete" repeated indefinitely. A bounded timeout
        // converts that into an ordinary retryable error instead.
        val result = withTimeoutOrNull(AUTHORIZE_TIMEOUT_MS) {
            Identity.getAuthorizationClient(context).authorize(buildRequest()).await()
        } ?: throw SyncError.Transient(IllegalStateException("Identity.authorize() timed out after ${AUTHORIZE_TIMEOUT_MS}ms"))
        if (!result.hasResolution()) {
            prefs.edit { putBoolean(KEY_CONNECTED, true) }
            _connected.value = true
            val token = result.accessToken ?: throw SyncError.AuthDead()
            tokenCache.put(token)
            return token
        }
        val (deferred, _) = authState.getOrCreate(
            hasListener = _pendingConsent.subscriptionCount.value > 0,
            emitConsent = { _pendingConsent.tryEmit(result.pendingIntent!!.intentSender) },
        )
        return try {
            withTimeoutOrNull(CONSENT_TIMEOUT_MS) { deferred.await() }
                ?: throw SyncError.AuthDead(IllegalStateException("Drive consent timed out"))
        } finally {
            authState.clearIfSame(deferred)
        }
    }

    /**
     * Called after `StartIntentSenderForResult` returns — for ANY reason,
     * including after process death (a fresh Hilt singleton means
     * [pendingAuth] is naturally null then; the outcome is still
     * persisted). "Cache the outcome" and "notify the waiter" are
     * deliberately separate effects of the same event, not one derived
     * from the other — a dead waiter never loses the durable result.
     */
    suspend fun onConsentResult(data: Intent?) {
        val outcome = runCatching {
            Identity.getAuthorizationClient(context).getAuthorizationResultFromIntent(data).accessToken
                ?: error("no access token in AuthorizationResult")
        }
        outcome.onSuccess { tokenCache.put(it) }
        outcome.onFailure { tokenCache.invalidate() }
        prefs.edit { putBoolean(KEY_CONNECTED, outcome.isSuccess) }
        _connected.value = outcome.isSuccess
        val deferred = authState.take()
        deferred?.let { d -> outcome.fold(onSuccess = d::complete, onFailure = { d.completeExceptionally(SyncError.AuthDead(it)) }) }
    }

    /**
     * Revokes the grant server-side (standard OAuth `/revoke` endpoint — no
     * `AuthorizationClient` revoke call exists) so the NEXT [ensureAuthorized]
     * genuinely re-shows consent, instead of relying on Play Services'
     * locally-cached grant state to notice a revoke done elsewhere (e.g. at
     * myaccount.google.com/permissions), which it doesn't do promptly.
     */
    suspend fun disconnect() {
        val token = tokenCache.get()
            ?: runCatching { Identity.getAuthorizationClient(context).authorize(buildRequest()).await().accessToken }.getOrNull()
        try {
            if (token != null) {
                runCatching {
                    val request = Request.Builder()
                        .url("https://oauth2.googleapis.com/revoke")
                        .post(FormBody.Builder().add("token", token).build())
                        .build()
                    withContext(Dispatchers.IO) { httpClient.newCall(request).execute() }.close()
                }
            }
        } finally {
            if (token != null) {
                withContext(Dispatchers.IO) {
                    runCatching { GoogleAuthUtil.clearToken(context, token) }
                }
            }
            authState.reset()
            prefs.edit { putBoolean(KEY_CONNECTED, false) }
            _connected.value = false
        }
    }

    private fun buildRequest(): AuthorizationRequest =
        AuthorizationRequest.builder()
            .setRequestedScopes(listOf(Scope(DRIVE_FILE_SCOPE)))
            .build()

    private companion object {
        const val DRIVE_FILE_SCOPE = "https://www.googleapis.com/auth/drive.file"
        const val KEY_CONNECTED = "connected"
        const val AUTHORIZE_TIMEOUT_MS = 20_000L
        const val CONSENT_TIMEOUT_MS = 60_000L
    }
}
