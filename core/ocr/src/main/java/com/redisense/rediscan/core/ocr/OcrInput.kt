package com.redisense.rediscan.core.ocr

import android.graphics.Bitmap

/** The queue owns one reference; each ML Kit task pins pixels until actual completion. */
class OcrInput(val bitmap: Bitmap, flight: CompletionLease) : AutoCloseable {
    private val flightReader = flight.retain()
    private val pixels = CompletionLease {
        try {
            bitmap.recycle()
        } finally {
            flightReader.close()
        }
    }

    fun retain(): AutoCloseable = pixels.retain()
    override fun close() = pixels.close()
}
