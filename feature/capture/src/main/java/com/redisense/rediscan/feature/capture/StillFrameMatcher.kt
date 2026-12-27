package com.redisense.rediscan.feature.capture

/** Matches still metadata with the image carrying the same sensor timestamp. */
internal class StillFrameMatcher<T : AutoCloseable> : AutoCloseable {
    private val lock = Any()
    private val retained = LinkedHashMap<Long, T>()
    private var expectedTimestamp: Long? = null
    private var resultTaken = false
    private var closed = false

    /** Offer ownership of [frame] to this matcher. Unmatched frames are closed. */
    fun offer(timestamp: Long, frame: T) {
        val closeFrames = mutableListOf<T>()
        synchronized(lock) {
            if (closed || resultTaken) {
                closeFrames += frame
            } else {
                val expected = expectedTimestamp
                if (expected != null && timestamp != expected) {
                    closeFrames += frame
                    removeUnmatchedLocked(expected, closeFrames)
                } else if (retained.containsKey(timestamp)) {
                    // Keep the first image for a timestamp; duplicates cannot replace it.
                    closeFrames += frame
                } else {
                    retained[timestamp] = frame
                    if (expected == null && retained.size > MAX_PRE_EXPECT_IMAGES) {
                        val oldest = retained.entries.iterator()
                        closeFrames += oldest.next().value
                        oldest.remove()
                    }
                }
            }
        }
        closeAll(closeFrames)
    }

    /** Declare the timestamp for this still, dropping any images from other frames. */
    fun expect(timestamp: Long) {
        val closeFrames = mutableListOf<T>()
        synchronized(lock) {
            if (!closed && !resultTaken) {
                expectedTimestamp = timestamp
                removeUnmatchedLocked(timestamp, closeFrames)
            }
        }
        closeAll(closeFrames)
    }

    /** Transfer the exact matching image once its metadata and buffer have both arrived. */
    fun take(): T? = synchronized(lock) {
        if (closed || resultTaken) return@synchronized null
        val expected = expectedTimestamp ?: return@synchronized null
        val frame = retained.remove(expected) ?: return@synchronized null
        expectedTimestamp = null
        resultTaken = true
        frame
    }

    /** Close retained images; future callbacks are closed as soon as they arrive. */
    override fun close() {
        val closeFrames = synchronized(lock) {
            if (closed) return
            closed = true
            retained.values.toList().also { retained.clear() }
        }
        closeAll(closeFrames)
    }

    private fun removeUnmatchedLocked(expected: Long, closeFrames: MutableList<T>) {
        val iterator = retained.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            if (entry.key != expected) {
                closeFrames += entry.value
                iterator.remove()
            }
        }
    }

    /** Always attempt every close, even when one frame's close throws. */
    private fun closeAll(frames: List<T>) {
        var firstFailure: Throwable? = null
        for (frame in frames) {
            try {
                frame.close()
            } catch (failure: Throwable) {
                if (firstFailure == null) firstFailure = failure
            }
        }
        firstFailure?.let { throw it }
    }

    private companion object {
        const val MAX_PRE_EXPECT_IMAGES = 2
    }
}
