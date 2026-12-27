package com.redisense.rediscan.feature.library

import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class SignaturePlacementGestureTest {
    @get:Rule val compose = createComposeRule()
    @Test fun repeatedRotationKeepsAnAlreadyMovedAndResizedPlacementAndResetIsExplicit() {
        val initial = PlacementTransformUi(.62f, .58f, 1.7f, 35f)
        var transform by mutableStateOf(initial)
        compose.setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                Box(Modifier.size(360.dp, 620.dp)) {
                    PlacementEditor(PlacementUiState.Ready(null, .71f, Uri.parse("file:///generic-signature.png"), .3f, transform),
                        onTransformChanged = { transform = it },
                        onRotationChanged = { transform = transform.withSignatureRotation(it) })
                }
            }
        }
        val page = compose.onNodeWithTag("signature-placement-page")
        val bounds = page.fetchSemanticsNode().boundsInRoot
        val size = IntSize(bounds.width.toInt(), bounds.height.toInt())
        val radius = compose.density.run { 24.dp.toPx() }
        repeat(2) {
            val before = transform
            val center = signatureCenter(before, size)
            val down = signatureControlPoint(SignatureControl.ROTATE, before, size, .3f, radius)
            val next = center + rotateSignatureVector(down - center, 25f)
            page.performTouchInput { down(down); moveTo(next, 200); up() }
            compose.runOnIdle {
                assertEquals(initial.centerXNorm, transform.centerXNorm)
                assertEquals(initial.centerYNorm, transform.centerYNorm)
                assertEquals(initial.scale, transform.scale)
                assertEquals(before.rotationDegrees + 25f, transform.rotationDegrees, .1f)
            }
        }
        repeat(2) {
            val before = transform
            compose.onNodeWithContentDescription("Rotate signature 90 degrees").performClick()
            compose.runOnIdle {
                assertEquals(initial.centerXNorm, transform.centerXNorm)
                assertEquals(initial.centerYNorm, transform.centerYNorm)
                assertEquals(initial.scale, transform.scale)
                assertEquals(before.rotationDegrees + 90f, transform.rotationDegrees, .1f)
            }
        }
        compose.onNodeWithText("Reset placement").assertDoesNotExist()
        compose.onNodeWithContentDescription("More signature options").performClick()
        compose.onNodeWithText("Reset placement").performClick()
        compose.runOnIdle { assertEquals(PlacementTransformUi(), transform) }
        compose.onNodeWithContentDescription("Undo signature adjustment").performClick()
        compose.runOnIdle {
            assertEquals(initial.centerXNorm, transform.centerXNorm)
            assertEquals(initial.centerYNorm, transform.centerYNorm)
            assertEquals(initial.scale, transform.scale)
        }
    }
    @Test fun moveResizeRotateAndUndoRemainSeparateInTheActualEditor() {
        val file = File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir, "signature-gesture.png")
        Bitmap.createBitmap(100, 30, Bitmap.Config.ARGB_8888).apply {
            eraseColor(android.graphics.Color.BLACK)
            file.outputStream().use { compress(Bitmap.CompressFormat.PNG, 100, it) }; recycle()
        }
        var transform by mutableStateOf(PlacementTransformUi())
        compose.setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                Box(Modifier.size(360.dp, 620.dp).testTag("signature-editor-fixture")) {
                    PlacementEditor(PlacementUiState.Ready(null, .71f, Uri.fromFile(file), .3f, transform),
                        onTransformChanged = { transform = it })
                }
            }
        }
        val page = compose.onNodeWithTag("signature-placement-page")
        val bounds = page.fetchSemanticsNode().boundsInRoot
        val size = IntSize(bounds.width.toInt(), bounds.height.toInt())
        val radius = compose.density.run { 24.dp.toPx() }
        fun drag(control: SignatureControl, delta: Offset) {
            val point = if (control == SignatureControl.MOVE) signatureCenter(transform, size)
                else signatureControlPoint(control, transform, size, .3f, radius)
            page.performTouchInput { down(point); moveTo(point + delta, 200); up() }
            compose.waitForIdle()
        }
        try {
            drag(SignatureControl.MOVE, Offset(60f, 60f))
            compose.runOnIdle {
                assertTrue(transform.centerXNorm > .5f)
                assertEquals(1f, transform.scale)
                assertEquals(0f, transform.rotationDegrees)
            }
            compose.onNodeWithContentDescription("Undo signature adjustment").performClick()
            compose.runOnIdle { assertEquals(PlacementTransformUi(), transform) }
            drag(SignatureControl.BOTTOM_RIGHT, Offset(90f, 40f))
            compose.runOnIdle { assertTrue(transform.scale > 1f); assertEquals(0f, transform.rotationDegrees) }
            compose.onNodeWithContentDescription("Undo signature adjustment").performClick()
            val beforeRotate = transform
            drag(SignatureControl.ROTATE, Offset(100f, 30f))
            compose.runOnIdle {
                assertTrue(transform.rotationDegrees != 0f)
                assertEquals(beforeRotate.centerXNorm, transform.centerXNorm)
                assertEquals(beforeRotate.centerYNorm, transform.centerYNorm)
                assertEquals(beforeRotate.scale, transform.scale)
            }
            val beforeNudge = transform
            val actions = page.fetchSemanticsNode().config[SemanticsActions.CustomActions]
            compose.runOnIdle { assertTrue(actions.first { it.label == "Move signature left" }.action()) }
            compose.runOnIdle {
                assertTrue(transform.centerXNorm < beforeNudge.centerXNorm)
                assertEquals(beforeNudge.centerYNorm, transform.centerYNorm)
                assertEquals(beforeNudge.scale, transform.scale)
            }
            val screenshot = File(InstrumentationRegistry.getInstrumentation().targetContext.getExternalFilesDir(null), "signature-editor-v49.png")
            screenshot.outputStream().use {
                compose.onNodeWithTag("signature-editor-fixture").captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it)
            }
        } finally { file.delete() }
    }
}
