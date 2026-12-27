package com.redisense.rediscan.sync.gdrive

import android.util.Log
import com.redisense.rediscan.core.sync.MAX_ERROR_BODY_BYTES
import com.redisense.rediscan.core.sync.SyncError
import com.redisense.rediscan.core.sync.SyncErrorAction
import com.redisense.rediscan.core.sync.action
import com.redisense.rediscan.core.sync.backoffDelayMillis
import com.redisense.rediscan.core.sync.readBoundedUtf8
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

/**
 * Every Drive REST call site routes through [execute]. SPEC.md §10.4:
 * `BACKOFF_RETRY`/`REFETCH_RETRY` are the only classes retried
 * transparently here — `RESET_CURSOR`/`INVALIDATE_CACHE`/`STOP_AND_NOTIFY`
 * need caller-owned state (a cursor, a `RemoteIndex` row) a generic HTTP
 * client has no business touching.
 */
@Singleton
class DriveRestClient @Inject constructor(
    private val httpClient: OkHttpClient,
    private val authRepository: DriveAuthRepository,
) {
    suspend fun execute(buildRequest: (accessToken: String) -> Request): Response =
        executeCore(
            httpClient = httpClient,
            ensureAuthorized = authRepository::ensureAuthorized,
            invalidateCachedToken = authRepository::invalidateCachedToken,
            invalidateTokenEverywhere = authRepository::invalidateTokenEverywhere,
            logWarning = { msg -> Log.w("DriveRestClient", msg) },
            buildRequest = buildRequest,
        )

    private companion object {
        const val MAX_BACKOFF_ATTEMPTS = 6
    }
}

internal suspend fun executeCore(
    httpClient: OkHttpClient,
    ensureAuthorized: suspend () -> String,
    invalidateCachedToken: suspend () -> Unit,
    invalidateTokenEverywhere: suspend (staleToken: String?) -> Unit,
    logWarning: (String) -> Unit = {},
    maxBackoffAttempts: Int = 6,
    buildRequest: (accessToken: String) -> Request,
): Response {
    var attempt = 0
    var refetchAttempted = false
    var authRetryAttempted = false
    while (true) {
        val token = ensureAuthorized()
        val request = buildRequest(token)
        val response = try {
            withContext(Dispatchers.IO) { httpClient.newCall(request).execute() }
        } catch (e: IOException) {
            if (attempt >= maxBackoffAttempts) throw SyncError.Transient(e)
            delay(backoffDelayMillis(attempt++, retryAfterMillis = null))
            continue
        }
        if (response.isSuccessful) return response

        val (retryAfterMillis, body) = response.use { r ->
            r.header("Retry-After")?.toLongOrNull()?.times(1000) to
                readBoundedUtf8(r.body.byteStream(), MAX_ERROR_BODY_BYTES, truncateOnOverflow = true)
        }
        val reason = parseDriveErrorReason(body)
        logWarning("${request.method} -> ${response.code} reason=$reason")
        if (response.code == 401 && !authRetryAttempted) {
            authRetryAttempted = true
            invalidateTokenEverywhere(token)
            continue
        }
        val error = mapDriveError(response.code, reason)

        when (error.action) {
            SyncErrorAction.BACKOFF_RETRY -> {
                // Confirmed live: this loop previously had no attempt cap at all — a
                // persistently rate-limited/erroring server (e.g. this app's own testing
                // hammering Drive's API) retried FOREVER inside one execute() call, holding
                // SyncRunner's shared mutex the entire time so every other sync trigger
                // (including a user's manual "Sync now") just queued behind it forever —
                // indistinguishable from a hang. Giving up after MAX_BACKOFF_ATTEMPTS and
                // surfacing the error lets the normal Result.retry()/SyncStatus.Error path
                // (and WorkManager's own outer backoff) take over instead of one call
                // blocking every other sync attempt indefinitely.
                if (attempt >= maxBackoffAttempts) throw error
                delay(backoffDelayMillis(attempt++, retryAfterMillis))
            }
            SyncErrorAction.REFETCH_RETRY -> {
                if (refetchAttempted) throw error
                invalidateCachedToken()
                refetchAttempted = true
            }
            else -> throw error
        }
    }
}
