package com.redisense.rediscan.core.ocr

import com.google.android.gms.tasks.Task
import java.util.concurrent.Executor
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine

private val completionExecutor = Executor { it.run() }

/** Cancellation stops waiting, but only actual Task completion releases its input reader. */
internal suspend fun <T> awaitOcrTask(reader: AutoCloseable, start: () -> Task<T>): T =
    suspendCancellableCoroutine { continuation ->
        if (!continuation.isActive) {
            reader.close()
        } else {
            val task = try {
                start()
            } catch (error: Throwable) {
                reader.close()
                continuation.resumeWithException(error)
                return@suspendCancellableCoroutine
            }
            try {
                task.addOnCompleteListener(completionExecutor) { completed ->
                    try {
                        when {
                            // Without this, a Task that resolves to canceled (not success/failure — e.g. Play
                            // Services tearing down the client mid-call) never resumes cont at all: the coroutine
                            // hangs forever, and since PageOcrQueue drains its jobs Channel serially through one
                            // recognizer, that one stuck page wedges every OCR job queued after it indefinitely.
                            completed.isCanceled -> continuation.cancel()
                            completed.isSuccessful -> continuation.resume(completed.result)
                            else -> continuation.resumeWithException(completed.exception ?: IllegalStateException("OCR task failed"))
                        }
                    } finally {
                        reader.close()
                    }
                }
            } catch (error: Throwable) {
                // If listener registration fails after submission, pixels may still be
                // in use. Keep the reader pinned unless completion is already certain.
                if (task.isComplete) reader.close()
                if (continuation.isActive) continuation.resumeWithException(error)
            }
        }
    }
