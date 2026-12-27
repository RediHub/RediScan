package com.redisense.rediscan.feature.capture

import java.util.concurrent.atomic.AtomicBoolean

/** Keeps a capture reader alive while staged frames still hold images from it. */
internal class CaptureReaderLifetime<T : AutoCloseable>(val resource: T) : AutoCloseable {
    private val lock = Any()
    private var retainedCount = 0
    private var closeRequested = false
    private var closeClaimed = false

    /** Retain the reader until the returned lease is closed. */
    fun retain(): AutoCloseable {
        synchronized(lock) {
            check(!closeRequested) { "Capture reader is already closing" }
            retainedCount++
        }
        return Lease()
    }

    /** Request closure; outstanding leases defer the underlying close. */
    override fun close() {
        val shouldClose = synchronized(lock) {
            closeRequested = true
            claimCloseIfReady()
        }
        if (shouldClose) resource.close()
    }

    private fun release() {
        val shouldClose = synchronized(lock) {
            check(retainedCount > 0) { "Capture reader lease count is already zero" }
            retainedCount--
            claimCloseIfReady()
        }
        if (shouldClose) resource.close()
    }

    /** Claim closure under lock, then call user/resource code only after unlocking. */
    private fun claimCloseIfReady(): Boolean {
        if (!closeRequested || retainedCount != 0 || closeClaimed) return false
        closeClaimed = true
        return true
    }

    private inner class Lease : AutoCloseable {
        private val closed = AtomicBoolean(false)

        override fun close() {
            if (closed.compareAndSet(false, true)) release()
        }
    }
}
