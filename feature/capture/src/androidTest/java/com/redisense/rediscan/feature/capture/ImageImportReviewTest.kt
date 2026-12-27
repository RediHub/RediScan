package com.redisense.rediscan.feature.capture

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import android.os.SystemClock
import com.redisense.rediscan.core.data.CapturePipelinePrefs
import com.redisense.rediscan.core.imaging.EnhanceMode
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ImageImportReviewTest {
    private val instrumentation=InstrumentationRegistry.getInstrumentation()
    private val context=instrumentation.targetContext
    private fun waitUntil(condition: ()->Boolean) {
        val end=SystemClock.uptimeMillis()+20_000
        while (!condition() && SystemClock.uptimeMillis()<end) SystemClock.sleep(20)
        assertTrue("Timed out waiting for image review",condition())
    }
    private fun image(file: File, width: Int, height: Int) {
        val bitmap=Bitmap.createBitmap(width,height,Bitmap.Config.ARGB_8888).apply { eraseColor(Color.GRAY) }
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG,100,it) };bitmap.recycle()
    }

    @Test fun mixedImagesWaitForSaveAndKeepPdfPositionAndOriginals() {
        val root=File(context.cacheDir,"import-fixture-${UUID.randomUUID()}").apply { mkdirs() }
        val first=File(root,"प्रथम.png");image(first,640,800)
        val second=File(root,"second.png");image(second,480,600)
        val pdf=File(root,"unchanged.pdf").apply { writeText("PDF fixture is never decoded during image review") }
        val original=first.readBytes();val pdfBytes=pdf.readBytes()
        val session=UUID.randomUUID().toString()
        val handle=SavedStateHandle(mapOf("uris" to arrayOf(Uri.fromFile(first).toString(),Uri.fromFile(pdf).toString(),Uri.fromFile(second).toString()),"sessionId" to session))
        val store=ViewModelStore()
        lateinit var vm: ImportedImageReviewViewModel
        instrumentation.runOnMainSync {
            vm=ImportedImageReviewViewModel(context,StillDocumentDetector(CornerModel(context)),CapturePipelinePrefs(context),handle)
            store.put("review",vm)
        }
        try {
            waitUntil { !vm.loading.value }
            assertNull(vm.error.value);assertEquals(2,vm.pages.value.size)
            assertEquals(EnhanceMode.CLEAN_DOCUMENT,vm.enhanceMode.value)
            assertNull("No worker handoff before Save",vm.handoffUris.value)
            instrumentation.runOnMainSync {
                vm.selectAll();vm.selectPage(1);vm.selectAll()
                vm.selectEnhanceMode(EnhanceMode.MAGIC_COLOR)
                vm.save()
                vm.selectEnhanceMode(EnhanceMode.ORIGINAL)
                vm.deleteActive();vm.rotate();vm.redetect()
                assertEquals("Edits cannot mutate a saving batch",2,vm.pages.value.size)
                assertEquals("The save operation locks its selected filter",EnhanceMode.MAGIC_COLOR,vm.enhanceMode.value)
            }
            waitUntil { vm.handoffUris.value!=null || vm.error.value!=null }
            assertNull(vm.error.value)
            val output=vm.handoffUris.value!!
            assertEquals(EnhanceMode.MAGIC_COLOR,vm.handoffEnhanceMode)
            assertEquals(3,output.size);assertEquals(Uri.fromFile(pdf).toString(),output[1])
            for ((index,expected) in listOf(0 to (640 to 800),2 to (480 to 600))) {
                val file=File(Uri.parse(output[index]).path!!)
                assertTrue(file.isFile)
                assertTrue(file.name.endsWith(".png"))
                val options=BitmapFactory.Options().apply { inJustDecodeBounds=true }
                BitmapFactory.decodeFile(file.path,options)
                assertEquals(expected.first,options.outWidth);assertEquals(expected.second,options.outHeight)
            }
            assertArrayEquals(original,first.readBytes());assertArrayEquals(pdfBytes,pdf.readBytes())
            // A recreated review replays the saved handoff rather than dropping pages.
            lateinit var restored: ImportedImageReviewViewModel
            instrumentation.runOnMainSync {
                restored=ImportedImageReviewViewModel(context,StillDocumentDetector(CornerModel(context)),CapturePipelinePrefs(context),handle)
                store.put("restored",restored)
            }
            assertEquals(output,restored.handoffUris.value)
            assertEquals(EnhanceMode.MAGIC_COLOR,restored.handoffEnhanceMode)
            instrumentation.runOnMainSync { store.clear() }
            assertTrue("Handoff owns files after review VM clears",File(Uri.parse(output[0]).path!!).exists())
        } finally {
            instrumentation.runOnMainSync { store.clear() }
            deleteImportReviewDraftDirectory(context.cacheDir,session)
            root.deleteRecursively()
        }
    }

    @Test fun cancelRemovesOwnedDraftsButKeepsSource() {
        val source=File(context.cacheDir,"cancel-source-${UUID.randomUUID()}.png");image(source,320,400)
        val session=UUID.randomUUID().toString();val store=ViewModelStore()
        lateinit var vm: ImportedImageReviewViewModel
        instrumentation.runOnMainSync {
            vm=ImportedImageReviewViewModel(context,StillDocumentDetector(CornerModel(context)),CapturePipelinePrefs(context),SavedStateHandle(mapOf("uris" to arrayOf(Uri.fromFile(source).toString()),"sessionId" to session)))
            store.put("review",vm)
        }
        try {
            waitUntil { !vm.loading.value };assertNull(vm.error.value)
            val draft=vm.pages.value.single().file
            assertTrue(draft.exists())
            instrumentation.runOnMainSync { store.clear() }
            waitUntil { !draft.exists() }
            assertTrue(source.exists());assertNull(vm.handoffUris.value)
        } finally {
            instrumentation.runOnMainSync { store.clear() };source.delete()
            deleteImportReviewDraftDirectory(context.cacheDir,session)
        }
    }
}
