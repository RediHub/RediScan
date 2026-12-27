package com.redisense.rediscan.feature.capture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class CaptureReaderLifetimeTest {
    @Test fun ownerCloseWaitsForRetainedImageLease() {
        val resource = CountingResource()
        val lifetime = CaptureReaderLifetime(resource)
        val imageLease = lifetime.retain()

        lifetime.close()
        assertEquals(0, resource.closeCount.get())

        imageLease.close()
        assertEquals(1, resource.closeCount.get())
    }

    @Test fun everyRetainedImageMustReleaseBeforeReaderCloses() {
        val resource = CountingResource()
        val lifetime = CaptureReaderLifetime(resource)
        val first = lifetime.retain()
        val second = lifetime.retain()
        val third = lifetime.retain()

        lifetime.close()
        first.close()
        second.close()
        assertEquals(0, resource.closeCount.get())

        third.close()
        assertEquals(1, resource.closeCount.get())
    }

    @Test fun repeatedOwnerAndLeaseCloseAreIdempotent() {
        val resource = CountingResource()
        val lifetime = CaptureReaderLifetime(resource)
        val lease = lifetime.retain()

        lifetime.close()
        lifetime.close()
        lease.close()
        lease.close()
        lifetime.close()

        assertEquals(1, resource.closeCount.get())
    }

    @Test fun retainIsRejectedOnceOwnerRequestsClosure() {
        val lifetime = CaptureReaderLifetime(CountingResource())
        val lease = lifetime.retain()
        lifetime.close()

        assertThrows(IllegalStateException::class.java) { lifetime.retain() }
        lease.close()
    }

    @Test fun resourceCloseExceptionDoesNotCauseASecondCloseAttempt() {
        val attempts = AtomicInteger()
        val resource = AutoCloseable {
            attempts.incrementAndGet()
            throw IllegalStateException("close failed")
        }
        val lifetime = CaptureReaderLifetime(resource)

        assertThrows(IllegalStateException::class.java) { lifetime.close() }
        lifetime.close()

        assertEquals(1, attempts.get())
    }

    @Test fun concurrentOwnerCloseAndLastLeaseReleaseCloseExactlyOnce() {
        val workers = Executors.newFixedThreadPool(2)
        try {
            repeat(100) {
                val resource = CountingResource()
                val lifetime = CaptureReaderLifetime(resource)
                val lease = lifetime.retain()
                val start = CountDownLatch(1)
                val ready = CountDownLatch(2)
                val ownerClose = workers.submit {
                    ready.countDown()
                    assertTrue(start.await(5, TimeUnit.SECONDS))
                    lifetime.close()
                }
                val leaseClose = workers.submit {
                    ready.countDown()
                    assertTrue(start.await(5, TimeUnit.SECONDS))
                    lease.close()
                }

                assertTrue(ready.await(5, TimeUnit.SECONDS))
                start.countDown()
                ownerClose.get(5, TimeUnit.SECONDS)
                leaseClose.get(5, TimeUnit.SECONDS)
                assertEquals(1, resource.closeCount.get())
            }
        } finally {
            workers.shutdownNow()
        }
    }

    private class CountingResource : AutoCloseable {
        val closeCount = AtomicInteger()
        override fun close() {
            closeCount.incrementAndGet()
        }
    }
}
