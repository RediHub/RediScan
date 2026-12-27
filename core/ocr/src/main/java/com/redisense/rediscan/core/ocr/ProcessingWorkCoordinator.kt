package com.redisense.rediscan.core.ocr

import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/** Coordinates native enhancement with normal OCR work, including ML Kit's async lifetime. */
@Singleton
class ProcessingWorkCoordinator @Inject constructor() {
    private val cpu = Semaphore(1)
    private val ocr = Semaphore(1)

    suspend fun <T> enhance(block: suspend () -> T): T = cpu.withPermit { block() }

    // Re-enter between scripts so waiting enhancement gets a turn before the next model.
    suspend fun <T> recognizeStage(block: suspend () -> T): T = cpu.withPermit { block() }

    suspend fun <T> recognize(block: suspend (CompletionLease) -> T): T {
        ocr.acquire()
        val flight = CompletionLease { ocr.release() }
        return try {
            block(flight)
        } finally {
            // A timed-out ML Kit task keeps its OCR slot and bitmap until completion.
            // recognizeStage releases the CPU gate on timeout so page enhancement can continue.
            flight.close()
        }
    }
}
