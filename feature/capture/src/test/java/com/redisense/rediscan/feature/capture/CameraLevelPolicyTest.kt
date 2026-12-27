package com.redisense.rediscan.feature.capture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

class CameraLevelPolicyTest {
    private val policy = CameraLevelPolicy()

    @Test fun naturalPortraitLandscapeTabletAndInvertedGravityMapToScreenUp() {
        val gravityByRotation = mapOf(
            0 to LevelGravity(0f, G, 0f),
            90 to LevelGravity(-G, 0f, 0f),
            180 to LevelGravity(0f, -G, 0f),
            270 to LevelGravity(G, 0f, 0f),
        )

        gravityByRotation.forEach { (rotation, gravity) ->
            policy.reset()
            val state = policy.update(gravity, rotation)!!
            assertEquals("rotation=$rotation", CameraLevelMode.UPRIGHT, state.mode)
            assertEquals("rotation=$rotation", 0f, state.rollDegrees, 0.01f)
            assertTrue("rotation=$rotation", state.rollAligned)
        }
    }

    @Test fun gravityRotatesUprightGaugeForEitherLandscapeSideWithPortraitDisplayLocked() {
        val heldLandscape = listOf(
            LevelGravity(G, 0f, 0f) to 90,
            LevelGravity(-G, 0f, 0f) to -90,
        )

        for ((gravity, expectedRotation) in heldLandscape) {
            policy.reset()
            val state = policy.update(gravity, displayRotationDegrees = 0)!!
            assertEquals(CameraLevelMode.UPRIGHT, state.mode)
            assertEquals(expectedRotation, state.uprightRotationDegrees)
            assertEquals(0f, state.rollDegrees, 0.01f)
            assertTrue("landscape held level should keep horizon aligned", state.rollAligned)
        }
    }

    @Test fun landscapeOrientationUsesFiftyDegreeEntryAndFortyDegreeExitHysteresis() {
        policy.reset()
        assertEquals(0, policy.update(uprightTilt(45f), 0)!!.uprightRotationDegrees)
        assertEquals(0, policy.update(uprightTilt(49f), 0)!!.uprightRotationDegrees)
        assertEquals(90, policy.update(uprightTilt(51f), 0)!!.uprightRotationDegrees)
        assertEquals(90, policy.update(uprightTilt(45f), 0)!!.uprightRotationDegrees)
        assertEquals(0, policy.update(uprightTilt(39f), 0)!!.uprightRotationDegrees)
        assertEquals(0, policy.update(uprightTilt(45f), 0)!!.uprightRotationDegrees)
    }

    @Test fun bothFaceUpAndFaceDownFlatPhonesShowCenteredAlignedLevel() {
        listOf(G, -G).forEach { z ->
            policy.reset()
            val state = policy.update(LevelGravity(0f, 0f, z), 0)!!
            assertEquals(CameraLevelMode.FLAT, state.mode)
            assertTrue(state.flatAligned)
            assertEquals(0f, state.flatOffsetX, 0.001f)
            assertEquals(0f, state.flatOffsetY, 0.001f)
        }
    }

    @Test fun flatOffsetsAreScreenRelativeAndClampAtFifteenDegrees() {
        val angle = Math.toRadians(20.0)
        val gravity = LevelGravity((G * sin(angle)).toFloat(), 0f, (G * cos(angle)).toFloat())

        val state = policy.update(gravity, 0)!!

        assertEquals(CameraLevelMode.FLAT, state.mode)
        assertEquals(1f, state.flatOffsetX, 0.001f)
        assertEquals(0f, state.flatOffsetY, 0.001f)
    }

    @Test fun flatModeHasTwentyFiveDegreeEntryAndThirtyFiveDegreeExitHysteresis() {
        val entered = policy.update(flatTilt(24f), 0)!!
        val remainsFlat = policy.update(flatTilt(30f), 0)!!
        val exited = policy.update(flatTilt(35f), 0)!!

        assertEquals(CameraLevelMode.FLAT, entered.mode)
        assertEquals(CameraLevelMode.FLAT, remainsFlat.mode)
        assertEquals(CameraLevelMode.UPRIGHT, exited.mode)
        assertTrue(entered.rollDegrees.isFinite() && remainsFlat.rollDegrees.isFinite())
    }

    @Test fun alignmentUsesOnePointFiveDegreeEntryAndTwoPointFiveDegreeExit() {
        val aligned = policy.update(uprightTilt(1f), 0)!!
        val holds = policy.update(uprightTilt(2f), 0)!!
        val leaves = policy.update(uprightTilt(2.6f), 0)!!

        assertTrue(aligned.rollAligned)
        assertTrue(holds.rollAligned)
        assertFalse(leaves.rollAligned)

        policy.reset()
        val flatAligned = policy.update(flatTilt(1f), 0)!!
        val flatHolds = policy.update(flatTilt(2f), 0)!!
        val flatLeaves = policy.update(flatTilt(2.6f), 0)!!
        assertTrue(flatAligned.flatAligned)
        assertTrue(flatHolds.flatAligned)
        assertFalse(flatLeaves.flatAligned)
    }

    @Test fun pitchDegreeBandsSelectSamsungRungsAndClampAboveTwentyDegrees() {
        for (direction in listOf(-1, 1)) {
            policy.reset()
            for ((deg, expected) in listOf(
                0f to 0,
                5f to 0,
                8.9f to 0,
                9.5f to 1,
                13.9f to 1,
                14.5f to 2,
                19.9f to 2,
                20.5f to 3,
                30f to 3,
            )) {
                val state = policy.update(uprightPitchDegrees(deg * direction), 0)!!
                assertEquals("deg=${deg * direction}", expected * direction, state.pitchRung)
                assertEquals("center deg=$deg", deg <= 9f, state.pitchCentered)
            }
        }
    }

    @Test fun pitchBandsSwitchImmediatelyAtBoundariesWithoutRetainingPreviousSelection() {
        for (direction in listOf(-1, 1)) {
            policy.reset()
            val readings = listOf(8.9f to 0, 9.1f to 1, 13.9f to 1, 14.1f to 2, 19.9f to 2, 20.1f to 3, 28f to 3)
            for ((deg, expected) in readings + readings.reversed()) {
                val state = policy.update(uprightPitchDegrees(deg * direction), 0)!!
                assertEquals("deg=${deg * direction}", expected * direction, state.pitchRung)
                assertEquals("center deg=$deg", deg <= 9f, state.pitchCentered)
            }
            policy.update(uprightPitchDegrees(22f * direction), 0)
            assertEquals(-direction, policy.update(uprightPitchDegrees(-12f * direction), 0)!!.pitchRung)
        }
    }

    @Test fun centeredPitchBandIsIndependentOfRollAndResetsWithoutHistory() {
        for (roll in listOf(-40f, 20f, 40f)) {
            for (deg in listOf(-8.5f, 0f, 8.5f, -9.5f, 9.5f)) {
                val state = policy.update(uprightPitchDegrees(deg, roll), 0)!!
                assertEquals("roll=$roll deg=$deg", kotlin.math.abs(deg) <= 9f, state.pitchCentered)
                assertFalse(state.rollAligned)
            }
        }
        policy.update(uprightPitchDegrees(22f), 0)
        policy.reset()
        val afterReset = policy.update(uprightPitchDegrees(5f), 0)!!
        assertEquals(0, afterReset.pitchRung)
        assertTrue(afterReset.pitchCentered)
    }

    @Test fun missingInvalidAndMotionLikeGravityAreRejected() {
        assertNull(policy.update(null, 0))
        assertNull(policy.update(LevelGravity(0f, 0f, 0f), 0))
        assertNull(policy.update(LevelGravity(Float.NaN, 0f, G), 0))
        assertNull(policy.update(LevelGravity(0f, 0f, 30f), 0))
        assertNull(policy.update(LevelGravity(0f, G, 0f), 45))
    }

    @Test fun resetClearsModeAndAlignmentHysteresis() {
        assertTrue(policy.update(uprightTilt(0f), 0)!!.rollAligned)
        assertNull(policy.update(null, 0))
        val state = policy.update(uprightTilt(2f), 0)!!
        assertFalse(state.rollAligned)
    }

    private fun flatTilt(degrees: Float): LevelGravity {
        val angle = Math.toRadians(degrees.toDouble())
        return LevelGravity((G * sin(angle)).toFloat(), 0f, (G * cos(angle)).toFloat())
    }

    private fun uprightTilt(degrees: Float): LevelGravity {
        val angle = Math.toRadians(degrees.toDouble())
        return LevelGravity((G * sin(angle)).toFloat(), (G * cos(angle)).toFloat(), 0f)
    }

    private fun uprightPitchDegrees(pitchDegrees: Float, rollDegrees: Float = 0f): LevelGravity {
        val pitchRad = Math.toRadians(pitchDegrees.toDouble())
        val horizontal = (G * cos(pitchRad)).toFloat()
        val z = (G * sin(pitchRad)).toFloat()
        val roll = Math.toRadians(rollDegrees.toDouble())
        return LevelGravity(horizontal * sin(roll).toFloat(), horizontal * cos(roll).toFloat(), z)
    }

    private companion object {
        const val G = 9.80665f
    }
}
