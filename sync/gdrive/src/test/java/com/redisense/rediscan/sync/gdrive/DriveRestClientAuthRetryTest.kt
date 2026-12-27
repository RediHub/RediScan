package com.redisense.rediscan.sync.gdrive

import com.redisense.rediscan.core.sync.SyncError
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Test

class DriveRestClientAuthRetryTest {

    private fun fakeClient(vararg codes: Int): OkHttpClient {
        var idx = 0
        return OkHttpClient.Builder()
            .addInterceptor { chain ->
                val code = codes[idx.coerceAtMost(codes.lastIndex)]
                idx++
                val body = if (code == 401) {
                    """{"error":{"code":401,"errors":[{"reason":"authError"}]}}"""
                } else {
                    "{}"
                }
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(code)
                    .message(if (code == 200) "OK" else "Unauthorized")
                    .body(body.toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()
    }

    @Test
    fun http401InvalidatesTokenEverywhereAndRetriesOnceToSuccess() = runBlocking {
        val tokens = ArrayDeque(listOf("stale-token", "fresh-token"))
        val seenAuthHeaders = mutableListOf<String?>()
        val invalidated = mutableListOf<String?>()
        val client = fakeClient(401, 200)

        val response = executeCore(
            httpClient = client,
            ensureAuthorized = { tokens.removeFirst() },
            invalidateCachedToken = { fail("Should call invalidateTokenEverywhere, not invalidateCachedToken") },
            invalidateTokenEverywhere = { stale -> invalidated += stale },
            buildRequest = { token ->
                val header = "Bearer $token"
                seenAuthHeaders += header
                Request.Builder().url("https://www.googleapis.com/drive/v3/about").header("Authorization", header).build()
            },
        )
        response.close()

        assertEquals(200, response.code)
        assertEquals(listOf("stale-token"), invalidated)
        assertEquals(listOf("Bearer stale-token", "Bearer fresh-token"), seenAuthHeaders)
    }

    @Test
    fun secondHttp401ThrowsAuthDeadWithoutLooping() = runBlocking {
        val tokens = ArrayDeque(listOf("stale-1", "stale-2"))
        val invalidated = mutableListOf<String?>()
        var authCalls = 0
        val client = fakeClient(401, 401)

        try {
            executeCore(
                httpClient = client,
                ensureAuthorized = {
                    authCalls++
                    tokens.removeFirst()
                },
                invalidateCachedToken = { fail("Should call invalidateTokenEverywhere, not invalidateCachedToken") },
                invalidateTokenEverywhere = { stale -> invalidated += stale },
                buildRequest = { token ->
                    Request.Builder().url("https://www.googleapis.com/drive/v3/about").header("Authorization", "Bearer $token").build()
                },
            )
            fail("Expected SyncError.AuthDead on second 401")
        } catch (_: SyncError.AuthDead) {
            // Expected.
        }

        assertEquals(2, authCalls)
        assertEquals(listOf("stale-1"), invalidated)
    }
}
