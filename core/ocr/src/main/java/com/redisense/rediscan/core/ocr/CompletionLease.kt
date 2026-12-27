package com.redisense.rediscan.core.ocr

import java.util.concurrent.atomic.AtomicBoolean

/** Owns a resource until the caller and every asynchronous reader have released it. */
class CompletionLease(private val release: () -> Unit) : AutoCloseable {
    private var readers = 1
    private val ownerClosed = AtomicBoolean(false)

    fun retain(): AutoCloseable {
        synchronized(this) {
            check(readers > 0) { "Resource already released" }
            readers++
        }
        val closed = AtomicBoolean(false)
        return AutoCloseable { if (closed.compareAndSet(false, true)) releaseReader() }
    }

    override fun close() {
        if (ownerClosed.compareAndSet(false, true)) releaseReader()
    }

    private fun releaseReader() {
        val finished = synchronized(this) { --readers == 0 }
        if (finished) release()
    }
}
