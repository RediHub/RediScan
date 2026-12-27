package com.redisense.rediscan.feature.library

import org.junit.Assert.assertEquals
import org.junit.Test

class AppVersionInfoTest {

    @Test
    fun formatVersionInfoLinesCollapsesMatchingDetectorVersions() {
        val info = AppVersionInfo(
            versionName = "V5.3-R204",
            stillDetectorVersion = "5.3",
            liveDetectorVersion = "5.3",
            uiVersion = "3.2",
        )
        assertEquals(
            listOf(
                "Version V5.3-R204",
                "Detector Version - 5.3",
                "UI Version - 3.2",
            ),
            formatVersionInfoLines(info),
        )
    }

    @Test
    fun formatVersionInfoLinesSplitsMismatchedDetectorVersions() {
        val info = AppVersionInfo(
            versionName = "V5.4-R205",
            stillDetectorVersion = "5.4",
            liveDetectorVersion = "5.3",
            uiVersion = "3.2",
        )
        assertEquals(
            listOf(
                "Version V5.4-R205",
                "Still Detector - 5.4",
                "Live Detector - 5.3",
                "UI Version - 3.2",
            ),
            formatVersionInfoLines(info),
        )
    }
}
