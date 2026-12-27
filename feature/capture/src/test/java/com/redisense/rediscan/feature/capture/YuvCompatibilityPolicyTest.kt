package com.redisense.rediscan.feature.capture

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class YuvCompatibilityPolicyTest {
    private val normal = CaptureResolution(4080, 3060)
    private val full = CaptureResolution(8160, 6120, vendorOnly = true)
    private val normalRoute = YuvCaptureRoute(normal, CapturePixelFormat.YUV)
    private val fullRoute = YuvCaptureRoute(full, CapturePixelFormat.SAMSUNG_YUV_SESSION_PROBE)

    @Test fun candidatesComeFromTheSelectedCamerasYuvDeclarationsNotHeicOrJpeg() {
        assertTrue(yuvCompatibilityCandidates(CapturePixelCapabilities(
            publicHeicSizes = listOf(normal))).isEmpty())
        assertEquals(listOf(normalRoute), yuvCompatibilityCandidates(CapturePixelCapabilities(
            publicYuvSizes = listOf(normal, normal, full))))
        assertThrows(IllegalArgumentException::class.java) { YuvCaptureRoute(normal, CapturePixelFormat.JPEG) }
        assertThrows(IllegalArgumentException::class.java) { YuvCaptureRoute(normal, CapturePixelFormat.HEIC) }
    }

    @Test fun candidatesRespectAspectAllocationAndActualVendorAcquisitionGuards() {
        val candidates = yuvCompatibilityCandidates(CapturePixelCapabilities(publicYuvSizes = listOf(normal,
            CaptureResolution(7680, 4320), CaptureResolution(12000, 9000), CaptureResolution(0, 3000),
            CaptureResolution(640, 480)), samsungPictureYuvSizes = listOf(full, CaptureResolution(6000, 4500, true))))
        assertEquals(listOf(normalRoute, YuvCaptureRoute(full, CapturePixelFormat.SAMSUNG_YUV_PICTURE)), candidates)
        assertEquals(listOf(YuvCaptureRoute(CaptureResolution(640, 480), CapturePixelFormat.YUV)),
            yuvCompatibilityCandidates(CapturePixelCapabilities(publicYuvSizes = listOf(CaptureResolution(640, 480)))))
    }

    @Test fun publicYuvIsCheckedBeforeTheExperimentalHighResolutionRoutes() {
        assertEquals(listOf(normalRoute, fullRoute), yuvCompatibilityCandidates(CapturePixelCapabilities(
            publicYuvSizes = listOf(normal), samsungSessionProbeSizes = listOf(full))))
        assertEquals(listOf(YuvCaptureRoute(full.copy(vendorOnly = false), CapturePixelFormat.YUV)),
            yuvCompatibilityCandidates(CapturePixelCapabilities(publicYuvSizes = listOf(full.copy(vendorOnly = false)),
                samsungSessionProbeSizes = listOf(full))))
    }

    @Test fun positiveQueryIsRequiredBeforeAnyResolutionAppears() = runBlocking {
        val queries = mutableListOf<YuvCaptureRoute>()
        val result = checkYuvCompatibility(listOf(normalRoute, fullRoute), emptyMap()) {
            queries += it
            it == normalRoute
        }
        assertEquals(listOf(normalRoute, fullRoute), queries)
        assertEquals(listOf(normal), yuvResolutionChoices(result.supported))
        assertEquals(false, result.checked[fullRoute])
        assertNull(result.problem)
        assertEquals(normal, chooseYuvResolution(yuvResolutionChoices(result.supported), full))
        assertNull(chooseYuvResolution(emptyList(), full))
    }

    @Test fun cachesBothPositiveAndNegativeResultsWithoutRepeatingQueries() = runBlocking {
        val first = checkYuvCompatibility(listOf(normalRoute, fullRoute), emptyMap()) { it == normalRoute }
        val second = checkYuvCompatibility(listOf(normalRoute, fullRoute), first.checked) { error("repeated query") }
        assertEquals(first, second)
        val restored = cachedYuvCompatibility(listOf(normalRoute, fullRoute), setOf(normalRoute.cacheId), setOf(fullRoute.cacheId))
        assertEquals(first.checked, restored)
        val third = YuvCaptureRoute(CaptureResolution(2040, 1530), CapturePixelFormat.YUV)
        val queried = mutableListOf<YuvCaptureRoute>()
        checkYuvCompatibility(listOf(normalRoute, fullRoute, third), restored) { queried += it; true }
        assertEquals(listOf(third), queried)
    }

    @Test fun corruptOrOutdatedCacheDoesNotInventSupport() {
        assertTrue(cachedYuvCompatibility(listOf(normalRoute), setOf("999x999:YUV"), emptySet()).isEmpty())
        assertTrue(cachedYuvCompatibility(listOf(normalRoute), setOf(normalRoute.cacheId), setOf(normalRoute.cacheId)).isEmpty())
    }

    @Test fun firmwareCameraDeviceAndStreamChangesInvalidateTheCache() {
        fun key(identity: String = "phone-a", firmware: String = "firmware-a", camera: String = "0",
            routes: List<YuvCaptureRoute> = listOf(normalRoute, fullRoute)) =
            yuvCompatibilityCacheKey(identity, firmware, camera, routes)
        assertEquals(key(), key(routes = listOf(fullRoute, normalRoute)))
        assertNotEquals(key(), key(identity = "phone-b"))
        assertNotEquals(key(), key(firmware = "firmware-b"))
        assertNotEquals(key(), key(camera = "1"))
        assertNotEquals(key(), key(routes = listOf(normalRoute)))
        assertNotEquals(key(), key(routes = listOf(YuvCaptureRoute(normal, CapturePixelFormat.SAMSUNG_YUV_PICTURE), fullRoute)))
        assertNotEquals(yuvCompatibilityCacheKey("phone-a", "firmware-a", "0", listOf(normalRoute), "policy-one"),
            yuvCompatibilityCacheKey("phone-a", "firmware-a", "0", listOf(normalRoute), "policy-two"))
        assertNotEquals(yuvCompatibilityCacheKey("ab", "c", "0", emptyList()),
            yuvCompatibilityCacheKey("a", "bc", "0", emptyList()))
    }

    @Test fun previouslyVersionedReportSurvivesUpdatesOnlyWithMatchingDeviceAndCameraPolicy() {
        // Fixed persisted fixture produced by build32's old version-dependent report identity.
        val legacyReport = "dc309bf494027d4d74c5bf376174763da2350985adf71c5a12633327164c0b9f"
        fun matches(device: String = "phone-a", firmware: String = "firmware-a", camera: String = "0",
            policy: String = YUV_CACHE_POLICY_REVISION) =
            isCompatibleYuvCacheKey(legacyReport, device, firmware, camera, emptyList(), policy)
        assertTrue(matches())
        assertFalse(matches(device = "other-phone"))
        assertFalse(matches(firmware = "new-firmware"))
        assertFalse(matches(camera = "1"))
        assertFalse(matches(policy = "new-stream-layout"))
        val migrated = yuvCompatibilityCacheKey("phone-a", "firmware-a", "0", emptyList())
        assertTrue(isCompatibleYuvCacheKey(migrated, "phone-a", "firmware-a", "0", emptyList()))
        assertFalse(isCompatibleYuvCacheKey(null, "phone-a", "firmware-a", "0", emptyList()))
    }

    @Test fun legacySupportResultsRequireExactDeclarationsAndPhysicalLens() {
        val legacyRoutes = "b5a6d626f06472c36bae9539390052f79803d19cad7ef9bd3542b4f2de35a1ea"
        assertTrue(isCompatibleYuvCacheKey(legacyRoutes, "phone-a", "firmware-a", "0", listOf(normalRoute)))
        assertFalse(isCompatibleYuvCacheKey(legacyRoutes, "phone-a", "firmware-a", "0", listOf(fullRoute)))
        assertFalse(isCompatibleYuvCacheKey(legacyRoutes, "phone-a", "firmware-a", "0",
            listOf(normalRoute.copy(physicalCameraId = "wide"))))
        assertFalse(isCompatibleYuvCacheKey("corrupt", "phone-a", "firmware-a", "0", listOf(normalRoute)))
    }

    @Test fun invalidCombinationIsRejectedWithoutRemovingAWorkingResolution() = runBlocking {
        val result = checkYuvCompatibility(listOf(normalRoute, fullRoute), emptyMap()) {
            if (it == fullRoute) throw IllegalArgumentException("invalid stream")
            true
        }
        assertEquals(listOf(normalRoute), result.supported)
        assertEquals(false, result.checked[fullRoute])
    }

    @Test fun unsupportedQueriesStayUnknownAndDoNotPretendMetadataIsConfirmation() = runBlocking {
        val result = checkYuvCompatibility(listOf(normalRoute, fullRoute), emptyMap()) {
            throw UnsupportedOperationException("no query")
        }
        assertTrue(result.checked.isEmpty())
        assertTrue(result.supported.isEmpty())
        assertNotNull(result.problem)
        var retries = 0
        val retry = checkYuvCompatibility(listOf(normalRoute), result.checked) { retries++; true }
        assertEquals(1, retries)
        assertEquals(listOf(normalRoute), retry.supported)
    }

    @Test fun transientDeviceFailureKeepsCompletedResultsAndRetriesUnfinishedRoutes() = runBlocking {
        val first = checkYuvCompatibility(listOf(normalRoute, fullRoute), emptyMap()) {
            if (it == fullRoute) throw IllegalStateException("camera closed")
            true
        }
        assertEquals(mapOf(normalRoute to true), first.checked)
        assertNotNull(first.problem)
        var queries = 0
        val second = checkYuvCompatibility(listOf(normalRoute, fullRoute), first.checked) { queries++; false }
        assertEquals(1, queries)
        assertEquals(mapOf(normalRoute to true, fullRoute to false), second.checked)
    }

    @Test fun cancellationPropagatesWithoutProducingACompatibilityResult() {
        assertThrows(CancellationException::class.java) {
            runBlocking { checkYuvCompatibility(listOf(normalRoute), emptyMap()) { throw CancellationException("backgrounded") } }
        }
    }

    @Test fun pickerUsesTheLargestConfirmedSizeForEachNominalLabel() {
        val smaller = YuvCaptureRoute(CaptureResolution(4000, 3000), CapturePixelFormat.YUV)
        val choices = yuvResolutionChoices(listOf(smaller, normalRoute, fullRoute))
        assertEquals(listOf(full, normal), choices)
        assertEquals(normal, chooseYuvResolution(choices, normal))
        assertEquals(full, chooseYuvResolution(choices, null))
        // The larger metadata size can fail while the smaller size of the same nominal label works.
        assertEquals(listOf(smaller.resolution), yuvResolutionChoices(listOf(smaller)))
    }

    @Test fun pickerOmits3MPWhenOtherResolutionsExist() {
        val threeMp = YuvCaptureRoute(CaptureResolution(2048, 1536), CapturePixelFormat.YUV)
        val twoMp = YuvCaptureRoute(CaptureResolution(1600, 1200), CapturePixelFormat.YUV)
        assertEquals(listOf(normal, twoMp.resolution), yuvResolutionChoices(listOf(normalRoute, threeMp, twoMp)))
        assertEquals(listOf(threeMp.resolution), yuvResolutionChoices(listOf(threeMp)))
    }

    @Test fun rememberedMegapixelsSurviveChangedStreamDimensionsAndRouteFlags() {
        val saved = CaptureResolution(4000, 3000)
        assertEquals(normal, chooseYuvResolution(listOf(full, normal), saved))
        assertEquals(full, chooseYuvResolution(listOf(full, normal), full.copy(vendorOnly = false)))
        assertEquals(normal, chooseYuvResolution(listOf(normal), full))
        assertNull(chooseYuvResolution(emptyList(), saved))
    }

    @Test fun yuvOnlyAttemptsNeverSubmitJpegOrHeicAfterACapabilityFailure() = runBlocking {
        val candidates = yuvCompatibilityCandidates(CapturePixelCapabilities(publicYuvSizes = listOf(normal),
            publicHeicSizes = listOf(normal)))
        val seen = mutableListOf<CapturePixelFormat>()
        val result = attemptPixelFormats(candidates.map { it.format }, mutableMapOf(), {}) {
            seen += it
            throw CaptureCapabilityFailure("unexpected dimensions")
        }
        assertNull(result)
        assertEquals(listOf(CapturePixelFormat.YUV), seen)
    }
}
