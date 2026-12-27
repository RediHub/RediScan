package com.redisense.rediscan.feature.capture

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean

/** Stop low-resolution repeating work before a high-resolution still changes sensor mode. */
internal class CaptureMeteringDrain(private val timeoutMillis: Long = 2_500) {
    init { require(timeoutMillis > 0) }
    private val stopping = AtomicBoolean(false)
    private val finished = CompletableDeferred<Unit>()
    val isStopping: Boolean get() = stopping.get()

    fun onSequenceFinished() { finished.complete(Unit) }

    suspend fun stopAndAwait(stopRepeating: () -> Unit) {
        stopping.set(true)
        stopRepeating()
        // Do not abortCaptures(): it discards queued work and can invalidate 3A.
        if (withTimeoutOrNull(timeoutMillis) { finished.await() } == null) {
            throw CaptureTransientFailure("Metering did not drain; no still photo was submitted. Try again.")
        }
    }
}
