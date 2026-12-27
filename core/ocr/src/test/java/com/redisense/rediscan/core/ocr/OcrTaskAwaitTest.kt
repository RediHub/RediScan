package com.redisense.rediscan.core.ocr

import android.app.Activity
import com.google.android.gms.tasks.OnCompleteListener
import com.google.android.gms.tasks.OnFailureListener
import com.google.android.gms.tasks.OnSuccessListener
import com.google.android.gms.tasks.Task
import com.google.android.gms.tasks.TaskCompletionSource
import com.google.android.gms.tasks.Tasks
import java.util.concurrent.Executor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.*
import org.junit.Test

class OcrTaskAwaitTest {
    @Test fun successReleasesPixelsAtActualCompletion() = runBlocking {
        val source = TaskCompletionSource<String>()
        var releases = 0
        val pixels = CompletionLease { releases++ }
        val result = async(start = CoroutineStart.UNDISPATCHED) { awaitOcrTask(pixels.retain()) { source.task } }
        pixels.close()
        assertEquals(0, releases)
        source.setResult("English Hindi")
        assertEquals("English Hindi", withTimeout(1000) { result.await() })
        assertEquals(1, releases)
    }

    @Test fun timeoutDoesNotReleasePixelsBeforeLateCompletion() = runBlocking {
        val source = TaskCompletionSource<String>()
        var releases = 0
        val pixels = CompletionLease { releases++ }
        assertNull(withTimeoutOrNull(30) { awaitOcrTask(pixels.retain()) { source.task } })
        pixels.close()
        assertEquals(0, releases)
        source.setResult("late result")
        assertEquals(1, releases)
    }

    @Test fun asynchronousFailureReleasesReaderAndPropagates() = runBlocking {
        val source = TaskCompletionSource<String>()
        var releases = 0
        val pixels = CompletionLease { releases++ }
        source.setException(IllegalArgumentException("model error"))
        try {
            awaitOcrTask(pixels.retain()) { source.task }
            fail("failure ignored")
        } catch (error: IllegalArgumentException) {
            assertEquals("model error", error.message)
        }
        pixels.close()
        assertEquals(1, releases)
    }

    @Test fun synchronousStartFailureReleasesReader() = runBlocking {
        var releases = 0
        val pixels = CompletionLease { releases++ }
        try {
            awaitOcrTask<String>(pixels.retain()) { error("start failed") }
            fail("failure ignored")
        } catch (error: IllegalStateException) {
            assertEquals("start failed", error.message)
        }
        pixels.close()
        assertEquals(1, releases)
    }

    @Test fun canceledTaskResumesWaitAndReleasesReader() = runBlocking {
        // Tasks.forCanceled avoids Android's main-thread cancellation-token listener.
        val task = Tasks.forCanceled<String>()
        var releases = 0
        val pixels = CompletionLease { releases++ }
        val result = async(start = CoroutineStart.UNDISPATCHED) {
            try { awaitOcrTask(pixels.retain()) { task }; false } catch (_: CancellationException) { true }
        }
        assertTrue(withTimeout(1000) { result.await() })
        pixels.close()
        assertEquals(1, releases)
    }

    @Test fun timeoutWithLateFailureStillReleasesReader() = runBlocking {
        val source = TaskCompletionSource<String>()
        var releases = 0
        val pixels = CompletionLease { releases++ }
        assertNull(withTimeoutOrNull(30) { awaitOcrTask(pixels.retain()) { source.task } })
        pixels.close()
        source.setException(IllegalStateException("late failure"))
        assertEquals(1, releases)
    }

    @Test fun failedListenerRegistrationCannotReleaseAnActiveInput() = runBlocking {
        val source = TaskCompletionSource<String>()
        var releases = 0
        val pixels = CompletionLease { releases++ }
        val reader = pixels.retain()
        try {
            awaitOcrTask(reader) { RejectCompletionListener(source.task) }
            fail("registration failure ignored")
        } catch (_: IllegalStateException) { }
        pixels.close()
        assertEquals(0, releases)
        source.setResult("finished")
        // The test owns the task and can prove completion; production conservatively pins it.
        reader.close()
        assertEquals(1, releases)
    }

    @Test fun failedListenerRegistrationCanReleaseACompletedInput() = runBlocking {
        var releases = 0
        val pixels = CompletionLease { releases++ }
        try {
            awaitOcrTask(pixels.retain()) { RejectCompletionListener(Tasks.forResult("finished")) }
            fail("registration failure ignored")
        } catch (_: IllegalStateException) { }
        pixels.close()
        assertEquals(1, releases)
    }

    private class RejectCompletionListener(private val task: Task<String>) : Task<String>() {
        override fun isComplete() = task.isComplete
        override fun isSuccessful() = task.isSuccessful
        override fun isCanceled() = task.isCanceled
        override fun getException() = task.exception
        override fun getResult() = task.result
        override fun <X : Throwable> getResult(type: Class<X>) = task.getResult(type)
        override fun addOnSuccessListener(listener: OnSuccessListener<in String>) = task.addOnSuccessListener(listener)
        override fun addOnSuccessListener(activity: Activity, listener: OnSuccessListener<in String>) = task.addOnSuccessListener(activity, listener)
        override fun addOnSuccessListener(executor: Executor, listener: OnSuccessListener<in String>) = task.addOnSuccessListener(executor, listener)
        override fun addOnFailureListener(listener: OnFailureListener) = task.addOnFailureListener(listener)
        override fun addOnFailureListener(activity: Activity, listener: OnFailureListener) = task.addOnFailureListener(activity, listener)
        override fun addOnFailureListener(executor: Executor, listener: OnFailureListener) = task.addOnFailureListener(executor, listener)
        override fun addOnCompleteListener(executor: Executor, listener: OnCompleteListener<String>): Task<String> =
            throw IllegalStateException("listener registration failed")
    }
}
