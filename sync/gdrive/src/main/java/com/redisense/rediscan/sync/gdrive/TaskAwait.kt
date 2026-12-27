package com.redisense.rediscan.sync.gdrive

import com.google.android.gms.tasks.Task
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine

/**
 * Hand-rolled — no `kotlinx-coroutines-play-services` dependency for one
 * extension function (ladder rung 5: a few lines beats a new dependency).
 * Cancellation just detaches the listeners; the underlying [Task] keeps
 * running (plain `Task` has no cancel token), which is fine — its result
 * is simply ignored once the coroutine that awaited it is gone.
 */
suspend fun <T> Task<T>.await(): T = suspendCancellableCoroutine { cont ->
    addOnSuccessListener { cont.resume(it) }
    addOnFailureListener { cont.resumeWithException(it) }
    // A Task resolving to canceled (neither success nor failure) would otherwise never
    // resume cont, hanging the awaiting coroutine forever.
    addOnCanceledListener { cont.cancel() }
}
