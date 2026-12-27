package com.redisense.rediscan.feature.capture

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PointF
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.test.platform.app.InstrumentationRegistry
import com.redisense.rediscan.core.imaging.Quad
import java.io.File
import kotlin.math.roundToInt
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class CropHandleAnchorTest {
    @get:Rule val compose = createComposeRule()

    @Test fun allEightHandlesStayOnTheirQuadLandmarksAtBordersAndThroughDrags() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val files = mutableListOf<File>()
        fun page(width: Int,height: Int): PendingPage {
            val file = File.createTempFile("crop-anchor-", ".png",context.cacheDir).also { files.add(it) }
            val bitmap = Bitmap.createBitmap(width,height,Bitmap.Config.ARGB_8888)
            Canvas(bitmap).apply {
                drawColor(Color.LTGRAY)
                val paint = Paint().apply { color=Color.DKGRAY;strokeWidth=2f }
                for (y in 30 until height step 30) drawLine(0f,y.toFloat(),width.toFloat(),y.toFloat(),paint)
            }
            file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG,100,it) };bitmap.recycle()
            return PendingPage(file.name,file,width,height,Quad.fullFrame(width,height))
        }
        val portrait = page(400,600)
        val landscape = page(600,400)
        val square = page(400,400)
        var current by mutableStateOf(portrait)
        var density = 1f
        try {
            compose.setContent {
                density = LocalDensity.current.density
                MaterialTheme(colorScheme=darkColorScheme()) {
                    CaptureReviewScreen(listOf(current),0,{}, { next ->
                        current=current.copy(quad=constrainCropQuad(current.quad,next,current.width,current.height))
                    },{}, {}, {}, {}, {}, {}, {}, onBackToCamera = {})
                }
            }
            fun assertAnchors() {
                compose.waitUntil(10_000) {
                    compose.onAllNodesWithTag("Crop corner TOP_LEFT").fetchSemanticsNodes().isNotEmpty()
                }
                val viewport = compose.onNodeWithTag("Crop preview").fetchSemanticsNode().boundsInRoot
                val fit = cropPreviewFitRect(viewport.width,viewport.height,current.width.toFloat(),current.height.toFloat(),
                    (24f*density).roundToInt().toFloat())
                fun map(point: PointF) = Offset(viewport.left+fit.left+point.x*fit.width/current.width,
                    viewport.top+fit.top+point.y*fit.height/current.height)
                fun check(tag: String,expected: Offset) {
                    val bounds = compose.onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot
                    assertEquals("$tag x",expected.x,bounds.center.x,1f)
                    assertEquals("$tag y",expected.y,bounds.center.y,1f)
                    assertTrue("$tag outside viewport",bounds.left>=viewport.left-.5f && bounds.top>=viewport.top-.5f &&
                        bounds.right<=viewport.right+.5f && bounds.bottom<=viewport.bottom+.5f)
                }
                val corners = Quad.CornerId.entries
                for (id in corners) check("Crop corner ${id.name}",map(current.quad.corner(id)))
                for (i in corners.indices) {
                    val a=map(current.quad.corner(corners[i]));val b=map(current.quad.corner(corners[(i+1)%4]))
                    check("Crop edge ${corners[i].name}",(a+b)/2f)
                }
            }
            for (candidate in listOf(portrait,landscape,square,portrait.copy(quad=Quad(
                PointF(0f,40f),PointF(350f,0f),PointF(400f,560f),PointF(50f,600f),
            )))) {
                compose.runOnIdle { current=candidate }
                assertAnchors()
            }
            compose.runOnIdle { current=portrait }
            assertAnchors()
            compose.onNodeWithTag("Crop corner TOP_LEFT").performTouchInput {
                down(center);moveBy(Offset(50f,70f),160);up()
            }
            compose.runOnIdle { assertTrue(current.quad.topLeft.x>0f && current.quad.topLeft.y>0f) }
            assertAnchors()
            compose.onNodeWithTag("Crop corner TOP_LEFT").performTouchInput {
                down(center);moveBy(Offset(-500f,-500f),160);up()
            }
            compose.runOnIdle { assertEquals(0f,current.quad.topLeft.x,.01f);assertEquals(0f,current.quad.topLeft.y,.01f) }
            assertAnchors()
            if (InstrumentationRegistry.getArguments().getString("capturePreview")=="true") {
                File(context.cacheDir,"crop-anchor-preview.png").outputStream().use {
                    compose.onRoot().captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG,100,it)
                }
            }
        } finally { files.forEach { it.delete() } }
    }
}
