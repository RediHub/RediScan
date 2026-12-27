package com.redisense.rediscan.feature.library

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntSize
import org.junit.Assert.*
import org.junit.Test

class SignatureGesturePolicyTest {
    @Test fun rotationOnlyUpdateRetainsTheLatestPlacementAndScale() {
        val current = PlacementTransformUi(.63f, .71f, 2.4f, 37f)
        val rotated = current.withSignatureRotation(127f)
        assertEquals(current.centerXNorm, rotated.centerXNorm)
        assertEquals(current.centerYNorm, rotated.centerYNorm)
        assertEquals(current.scale, rotated.scale)
        assertEquals(127f, rotated.rotationDegrees)
        assertEquals(current, current.withSignatureRotation(Float.NaN))
    }
    private val page = IntSize(1000, 1400)
    private val start = PlacementTransformUi()
    @Test fun cornersWinHitTestingAndCenterMovesWhileBackgroundDoesNothing() {
        for (control in SignatureControl.entries.filter { it != SignatureControl.MOVE }) {
            val point = signatureControlPoint(control, start, page, 0.3f, 24f)
            assertEquals(control, hitSignatureControl(point, start, page, 0.3f, 24f))
        }
        assertEquals(SignatureControl.MOVE, hitSignatureControl(signatureCenter(start, page), start, page, 0.3f, 24f))
        assertNull(hitSignatureControl(Offset.Zero, start, page, 0.3f, 24f))
    }
    @Test fun moveDoesNotResizeOrRotate() {
        val next = dragSignature(start, SignatureControl.MOVE, Offset(500f, 700f), Offset(600f, 840f), page, .3f)
        assertEquals(.6f, next.centerXNorm, .0001f)
        assertEquals(.6f, next.centerYNorm, .0001f)
        assertEquals(start.scale, next.scale)
        assertEquals(start.rotationDegrees, next.rotationDegrees)
    }
    @Test fun resizingEachRotatedCornerKeepsOppositeImageCornerAnchored() {
        val t = start.copy(rotationDegrees = 37f)
        for (control in SignatureControl.entries.filter { it != SignatureControl.MOVE && it != SignatureControl.ROTATE }) {
            val base = signatureBaseSize(page, .3f)
            val diagonal = Offset(control.x * base.x, control.y * base.y)
            val down = signatureControlPoint(control, t, page, .3f, 24f)
            val next = dragSignature(t, control, down, down + rotateSignatureVector(diagonal * .3f, 37f), page, .3f)
            assertEquals(1.3f, next.scale, .0001f)
            assertEquals(37f, next.rotationDegrees)
            val before = signatureCenter(t, page) - rotateSignatureVector(diagonal * (t.scale / 2), 37f)
            val after = signatureCenter(next, page) - rotateSignatureVector(diagonal * (next.scale / 2), 37f)
            assertEquals(before.x, after.x, .001f)
            assertEquals(before.y, after.y, .001f)
        }
    }
    @Test fun grabbingOffCenterDoesNotJumpScaleOnFirstEvent() {
        val t = start.copy(scale = 2f, rotationDegrees = 25f)
        val down = signatureControlPoint(SignatureControl.BOTTOM_RIGHT, t, page, .3f, 24f) + Offset(8f, 8f)
        assertEquals(t, dragSignature(t, SignatureControl.BOTTOM_RIGHT, down, down, page, .3f))
    }
    @Test fun rotatingDoesNotMoveOrScaleAndPreservesGrabOffset() {
        val center = signatureCenter(start, page)
        val down = center + Offset(0f, -200f)
        val next = dragSignature(start, SignatureControl.ROTATE, down, center + Offset(200f, 0f), page, .3f)
        assertEquals(90f, next.rotationDegrees, .001f)
        assertEquals(start.centerXNorm, next.centerXNorm)
        assertEquals(start.centerYNorm, next.centerYNorm)
        assertEquals(start.scale, next.scale)
    }
    @Test fun handlesRemainPhysicalSizeAcrossSignatureScales() {
        for (scale in listOf(.2f, 1f, 5f)) {
            val t = start.copy(scale = scale)
            val point = signatureControlPoint(SignatureControl.BOTTOM_RIGHT, t, page, .3f, 24f)
            assertEquals(SignatureControl.BOTTOM_RIGHT, hitSignatureControl(point + Offset(15f, 0f), t, page, .3f, 24f))
        }
    }
}
