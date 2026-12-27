package com.redisense.rediscan.feature.capture

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.redisense.rediscan.core.data.CaptureSettingsPrefs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CaptureResolutionPersistenceTest {
    private val context = object : ContextWrapper(InstrumentationRegistry.getInstrumentation().targetContext) {
        override fun getSharedPreferences(name: String, mode: Int): SharedPreferences =
            super.getSharedPreferences("${name}_resolution_test", mode)
    }

    @Test fun reopeningPreferencesRestoresLowerResolutionInsteadOfLargestAvailable() {
        val file = context.getSharedPreferences("capture_settings", Context.MODE_PRIVATE)
        file.edit().clear().commit()
        try {
            val firstLaunch = CaptureSettingsPrefs(context)
            assertNull(firstLaunch.getCaptureResolutionSize())
            firstLaunch.setFlashModeName("AUTO")
            firstLaunch.setCaptureResolutionSize(4080, 3060)

            val reopened = CaptureSettingsPrefs(context)
            assertEquals("AUTO", reopened.getFlashModeName())
            val saved = reopened.getCaptureResolutionSize()!!
            val high = CaptureResolution(8160, 6120, vendorOnly = true)
            val normal = CaptureResolution(4080, 3060)
            assertEquals(normal, chooseYuvResolution(listOf(high, normal), CaptureResolution(saved.first, saved.second)))

            reopened.setCaptureResolutionSize(high.width, high.height)
            assertEquals(high.width to high.height, CaptureSettingsPrefs(context).getCaptureResolutionSize())
        } finally {
            file.edit().clear().commit()
        }
    }

    @Test fun invalidSavedDimensionsDoNotCreateAnUnsupportedResolution() {
        val file = context.getSharedPreferences("capture_settings", Context.MODE_PRIVATE)
        try {
            for (invalid in listOf("", "50MP", "0x3060", "4080x-1", "999999999999x3060", "4080x3060x1")) {
                file.edit().putString("capture_resolution", invalid).commit()
                assertNull(invalid, CaptureSettingsPrefs(context).getCaptureResolutionSize())
            }
        } finally {
            file.edit().clear().commit()
        }
    }
}
