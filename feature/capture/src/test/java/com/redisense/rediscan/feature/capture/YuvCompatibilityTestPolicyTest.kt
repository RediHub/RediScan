package com.redisense.rediscan.feature.capture

import com.redisense.rediscan.core.data.YuvSupportStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class YuvCompatibilityTestPolicyTest {
    private val normal = CaptureResolution(4080, 3060)
    private val full = CaptureResolution(8160, 6120, true)
    private val normalRoute = YuvCaptureRoute(normal, CapturePixelFormat.YUV)
    private val pictureRoute = YuvCaptureRoute(full, CapturePixelFormat.SAMSUNG_YUV_PICTURE)
    private val highresRoute = YuvCaptureRoute(full, CapturePixelFormat.SAMSUNG_YUV_HIGHRES)
    private val probeRoute = YuvCaptureRoute(full, CapturePixelFormat.SAMSUNG_YUV_SESSION_PROBE)

    @Test fun standardPublicQueryDoesNotCreateASessionOrTakeAPhoto() = runBlocking {
        val result = testYuvRoute(normalRoute, { true }, { error("Unexpected configuration") })
        assertEquals(true, result.supported)
        assertTrue(result.detail.contains("query passed"))
    }

    @Test fun declaredSamsungRouteCanPassActualConfigurationDespiteAFalseStandardQuery() = runBlocking {
        var configurations = 0
        val result = testYuvRoute(pictureRoute, { false }, { configurations++ })
        assertEquals(1, configurations)
        assertEquals(true, result.supported)
        assertTrue(result.detail.contains("configured without taking a photo"))
        assertTrue(result.detail.contains("query reported unsupported"))
        assertEquals(listOf(full), yuvResolutionChoices(listOf(pictureRoute)))
    }

    @Test fun declaredVendorConfigurationAlsoVerifiesPositiveQueries() = runBlocking {
        var configurations = 0
        val result = testYuvRoute(highresRoute, { true }, { configurations++ })
        assertEquals(1, configurations)
        assertEquals(true, result.supported)
    }

    @Test fun a55JpegSizedDiagnosticStillCannotConfigureAfterANegativeQuery() = runBlocking {
        var configurations = 0
        val result = testYuvRoute(probeRoute, { false }, { configurations++ })
        assertEquals(false, result.supported)
        assertEquals(0, configurations)
    }

    @Test fun a55InvalidQueryAlsoDoesNotAuthorizeConfiguration() = runBlocking {
        val result = testYuvRoute(probeRoute, { throw IllegalArgumentException("vendor size rejected") },
            { error("Unsupported diagnostic must not configure") })
        assertEquals(false, result.supported)
        assertTrue(result.detail.contains("vendor size rejected"))
    }

    @Test fun vendorQueryExceptionsKeepExactReasonsAndUseIndependentlyDeclaredConfiguration() = runBlocking {
        for (error in listOf(IllegalArgumentException("unsupported use case"), UnsupportedOperationException("no query"))) {
            var configurations = 0
            val result = testYuvRoute(pictureRoute, { throw error }, { configurations++ })
            assertEquals(true, result.supported)
            assertEquals(1, configurations)
            assertTrue(result.detail.contains(error.message.orEmpty()))
        }
    }

    @Test fun unavailablePublicQueriesStayUnknownRatherThanBecomingCrosses() = runBlocking {
        val result = testYuvRoute(normalRoute, { throw UnsupportedOperationException("no query") },
            { error("Must not configure an unverified public combination") })
        assertNull(result.supported)
        val rows = yuvCompatibilityRows(listOf(normal), listOf(normalRoute), YuvManualTestResult(mapOf(normalRoute to result)))
        assertEquals(YuvSupportStatus.NOT_TESTED, rows.single().status)
    }

    @Test fun busyCameraQueryDoesNotAttemptVendorConfigurationOrCacheRejection() = runBlocking {
        val result = testYuvRoute(pictureRoute, { throw IllegalStateException("camera closed") },
            { error("Camera unavailable") })
        assertNull(result.supported)
        assertTrue(YuvManualTestResult(mapOf(pictureRoute to result)).checked.isEmpty())
    }

    @Test fun configurationResourceFailureIsUnknownAndAnotherVendorOptionCanStillPass() = runBlocking {
        val result = runYuvRouteTests(listOf(pictureRoute, highresRoute), { _, _, _ -> }) { route ->
            testYuvRoute(route, { false }) {
                if (route == pictureRoute) throw CaptureTransientFailure("resource pressure")
            }
        }
        assertNull(result.routes.getValue(pictureRoute).supported)
        assertEquals(true, result.checked[highresRoute])
        assertEquals(YuvSupportStatus.SUPPORTED,
            yuvCompatibilityRows(listOf(full), listOf(pictureRoute, highresRoute), result).single().status)
    }

    @Test fun invalidActualConfigurationProducesARealNegativeResult() = runBlocking {
        val result = testYuvRoute(highresRoute, { false }, { throw IllegalArgumentException("invalid output") })
        assertEquals(false, result.supported)
        assertTrue(result.detail.contains("invalid output"))
    }

    @Test fun cancellationStopsRemainingTestsWithoutCreatingAPartialReport() {
        val seen = mutableListOf<YuvCaptureRoute>()
        assertThrows(CancellationException::class.java) {
            runBlocking {
                runYuvRouteTests(listOf(normalRoute, pictureRoute), { _, _, _ -> }) {
                    seen += it
                    throw CancellationException("left Settings")
                }
            }
        }
        assertEquals(listOf(normalRoute), seen)
    }

    @Test fun progressVisitsUniqueRoutesAndKeepsPublicChecksBeforeVendorTests() = runBlocking {
        val progress = mutableListOf<Triple<Int, Int, YuvCaptureRoute>>()
        val result = runYuvRouteTests(listOf(pictureRoute, normalRoute, pictureRoute), { i, n, r -> progress += Triple(i, n, r) }) {
            YuvRouteTestResult(true, "passed")
        }
        assertEquals(listOf(Triple(1, 2, normalRoute), Triple(2, 2, pictureRoute)), progress)
        assertEquals(2, result.checked.size)
    }

    @Test fun tableKeepsAllExactSizesIncludingDifferentSizesWithTheSameNominalLabel() {
        val smaller = CaptureResolution(4000, 3000)
        val smallRoute = YuvCaptureRoute(smaller, CapturePixelFormat.YUV)
        val result = YuvManualTestResult(mapOf(normalRoute to YuvRouteTestResult(true, "passed"),
            smallRoute to YuvRouteTestResult(false, "unsupported")))
        val rows = yuvCompatibilityRows(listOf(normal, smaller, normal), listOf(normalRoute, smallRoute), result)
        assertEquals(2, rows.size)
        assertEquals(listOf(YuvSupportStatus.SUPPORTED, YuvSupportStatus.UNSUPPORTED), rows.map { it.status })
        assertEquals(listOf("12M", "12M"), rows.map { it.label })
        assertNotEquals(rows[0].width, rows[1].width)
    }

    @Test fun tableOmitsOutsideTwoToFiftyMegapixelsAndRetainsUnknownAndJpegOnlyResults() {
        val huge = CaptureResolution(16320, 12240, true)
        val rows = yuvCompatibilityRows(listOf(normal, full, huge), listOf(normalRoute), YuvManualTestResult(emptyMap()))
        assertFalse(rows.any { it.width == huge.width })
        assertEquals(2, rows.size)
        assertEquals(YuvSupportStatus.NOT_TESTED, rows.first { it.width == normal.width }.status)
        assertEquals(YuvSupportStatus.UNSUPPORTED, rows.first { it.width == full.width }.status)
    }

    @Test fun fullInventoryParsersRetainWideSmallAndOversizedModesWithoutTreatingRawAsYuv() {
        val picture = intArrayOf(33, 16320, 12240, 0, 33, 8160, 4592, 0, 35, 640, 480, 0, 32, 8160, 6120, 0)
        assertEquals(listOf(CaptureResolution(16320, 12240, true), CaptureResolution(8160, 4592, true)),
            samsungOutputDimensions(picture, 33))
        assertEquals(listOf(CaptureResolution(640, 480, true)), samsungOutputDimensions(picture, 35))
        assertTrue(samsungOutputDimensions(picture + 1, 35).isEmpty())
        val highres = intArrayOf(20, 8160, 4592, 0, 35, 20, 16320, 12240, 0, 35,
            20, 8160, 6120, 1, 35, 20, 8160, 6120, 0, 32)
        assertEquals(listOf(CaptureResolution(8160, 4592, true), CaptureResolution(16320, 12240, true)),
            samsungDefaultYuvDimensions(highres))
        assertTrue(samsungDefaultYuvDimensions(highres + 1).isEmpty())
    }
}
