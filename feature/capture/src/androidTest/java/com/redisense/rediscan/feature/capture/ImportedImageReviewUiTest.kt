package com.redisense.rediscan.feature.capture

import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelStore
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import com.redisense.rediscan.core.data.CapturePipelinePrefs
import com.redisense.rediscan.core.imaging.EnhanceMode

class ImportedImageReviewUiTest {
    @get:Rule val compose=createComposeRule()
    @Test fun cropScreenRequiresSaveAndDoesNotOfferCameraRetake() {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val source=File(context.cacheDir,"review-ui-${UUID.randomUUID()}.png")
        val bitmap=Bitmap.createBitmap(400,500,Bitmap.Config.ARGB_8888).apply { eraseColor(Color.GRAY) }
        source.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG,100,it) };bitmap.recycle()
        val session=UUID.randomUUID().toString();val store=ViewModelStore()
        lateinit var vm: ImportedImageReviewViewModel
        var result: List<String>?=null
        var resultMode: EnhanceMode?=null
        val handle=SavedStateHandle(mapOf("uris" to arrayOf(Uri.fromFile(source).toString()),"sessionId" to session))
        compose.runOnIdle {
            vm=ImportedImageReviewViewModel(context,StillDocumentDetector(CornerModel(context)),CapturePipelinePrefs(context),handle)
            store.put("review",vm)
        }
        try {
            compose.setContent {
                MaterialTheme(colorScheme=darkColorScheme()) {
                    ImportedImageReviewScreen(onCancel={},onSave={uris, mode -> result=uris;resultMode=mode},viewModel=vm)
                }
            }
            compose.waitUntil(20_000) { !vm.loading.value }
            compose.onNodeWithText("Image 1 of 1").assertIsDisplayed()
            compose.onNodeWithText("Select all").assertIsDisplayed()
            compose.onNodeWithText("Re-detect").assertIsDisplayed()
            assertEquals(EnhanceMode.CLEAN_DOCUMENT, vm.enhanceMode.value)
            compose.onNodeWithContentDescription("Filter: Clean Document").performClick()
            compose.onNodeWithText("Original").performClick()
            compose.runOnIdle { assertEquals(EnhanceMode.ORIGINAL, vm.enhanceMode.value) }
            compose.onNodeWithContentDescription("Filter: Original").assertIsDisplayed()
            compose.onNodeWithText("Retake").assertDoesNotExist()
            compose.runOnIdle { assertNull(result);assertTrue(vm.pages.value.single().file.exists()) }
            compose.onNodeWithText("Save").performClick()
            compose.waitUntil(20_000) { result!=null }
            compose.runOnIdle {
                assertEquals(1,result!!.size)
                assertEquals(EnhanceMode.ORIGINAL,resultMode)
                assertEquals(EnhanceMode.ORIGINAL,vm.handoffEnhanceMode)
                assertTrue(source.exists())
            }
            lateinit var restored: ImportedImageReviewViewModel
            compose.runOnIdle {
                restored=ImportedImageReviewViewModel(context,StillDocumentDetector(CornerModel(context)),CapturePipelinePrefs(context),handle)
                store.put("restored",restored)
            }
            assertEquals(EnhanceMode.ORIGINAL,restored.handoffEnhanceMode)
        } finally {
            compose.runOnIdle { store.clear() }
            deleteImportReviewDraftDirectory(context.cacheDir,session);source.delete()
        }
    }
}
