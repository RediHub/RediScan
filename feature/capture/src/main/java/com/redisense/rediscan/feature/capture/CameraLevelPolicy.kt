package com.redisense.rediscan.feature.capture

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.sqrt

/** Gravity expressed on the device's natural sensor axes, in m/s². */
internal data class LevelGravity(val x: Float, val y: Float, val z: Float)

internal enum class CameraLevelMode { UPRIGHT, FLAT }

internal data class CameraLevelState(
    val mode: CameraLevelMode,
    /** Line tilt in gauge coordinates, with equivalent upside-down lines folded to ±90°. */
    val rollDegrees: Float,
    /** Front/back pitch, with zero when the screen is vertical. */
    val pitchDegrees: Float,
    /** Flat mode offsets, normalized so ±1 represents 15° and clamped there. */
    val flatOffsetX: Float,
    val flatOffsetY: Float,
    val rollAligned: Boolean,
    val flatAligned: Boolean,
    val pitchCentered: Boolean,
    /** Quarter-turn used to keep the upright gauge aligned with the handset when held sideways. */
    val uprightRotationDegrees: Int = 0,
    /** Signed pitch degree band: ±1/2/3 selects one side's rung, zero selects center rung. */
    val pitchRung: Int = 0,
)

/** Converts natural sensor-axis gravity to a stable screen-space leveling state. */
internal class CameraLevelPolicy {
    private var mode: CameraLevelMode? = null
    private var rollAligned = false
    private var flatAligned = false
    private var uprightRotationDegrees = 0

    @Suppress("UNUSED_PARAMETER")
    fun update(
        gravity: LevelGravity?,
        displayRotationDegrees: Int,
        timestampNs: Long = 0L,
    ): CameraLevelState? {
        if (displayRotationDegrees !in RIGHT_ANGLE_ROTATIONS) {
            reset()
            return null
        }
        val input = gravity
        if (input == null) {
            reset()
            return null
        }
        if (!input.x.isFinite() || !input.y.isFinite() || !input.z.isFinite()) {
            reset()
            return null
        }
        val norm = sqrt(input.x * input.x + input.y * input.y + input.z * input.z)
        if (!norm.isFinite() || norm !in MIN_VALID_GRAVITY..MAX_VALID_GRAVITY) {
            reset()
            return null
        }

        val (screenX, screenY) = when (displayRotationDegrees) {
            0 -> input.x to input.y
            90 -> input.y to -input.x
            180 -> -input.x to -input.y
            else -> -input.y to input.x
        }
        val flatTiltDegrees = Math.toDegrees(atan2(hypot(screenX.toDouble(), screenY.toDouble()), abs(input.z).toDouble())).toFloat()
        val nextMode = when (mode) {
            CameraLevelMode.FLAT -> if (flatTiltDegrees < FLAT_EXIT_DEGREES) CameraLevelMode.FLAT else CameraLevelMode.UPRIGHT
            CameraLevelMode.UPRIGHT -> if (flatTiltDegrees <= FLAT_ENTER_DEGREES) CameraLevelMode.FLAT else CameraLevelMode.UPRIGHT
            null -> if (flatTiltDegrees <= FLAT_ENTER_DEGREES) CameraLevelMode.FLAT else CameraLevelMode.UPRIGHT
        }
        if (nextMode != mode) {
            rollAligned = false
            flatAligned = false
        }
        mode = nextMode

        val rawRoll = foldLineAngle(Math.toDegrees(atan2(screenX.toDouble(), screenY.toDouble())).toFloat())
        // Display rotation can remain portrait-locked while the handset is held sideways.
        // Gravity identifies that physical quarter-turn independently of the window size.
        val landscapeAngle = Math.toDegrees(atan2(abs(screenX).toDouble(), abs(screenY).toDouble())).toFloat()
        uprightRotationDegrees = when {
            uprightRotationDegrees == 0 && landscapeAngle > LANDSCAPE_ENTER_DEGREES ->
                if (screenX > 0f) 90 else -90
            uprightRotationDegrees != 0 && landscapeAngle < LANDSCAPE_EXIT_DEGREES -> 0
            uprightRotationDegrees != 0 && abs(screenX) > abs(screenY) ->
                if (screenX > 0f) 90 else -90
            else -> uprightRotationDegrees
        }
        val roll = foldLineAngle(rawRoll - uprightRotationDegrees)
        rollAligned = hysteresis(rollAligned, abs(roll), ALIGN_ENTER_DEGREES, ALIGN_EXIT_DEGREES)
        val flatMagnitude = Math.toDegrees(atan2(hypot(screenX.toDouble(), screenY.toDouble()), abs(input.z).toDouble())).toFloat()
        flatAligned = hysteresis(flatAligned, flatMagnitude, ALIGN_ENTER_DEGREES, ALIGN_EXIT_DEGREES)
        val pitch = Math.toDegrees(atan2(input.z.toDouble(), hypot(screenX.toDouble(), screenY.toDouble()))).toFloat()
        // Samsung Camera pitch degree bands: |pitch| <= 9 -> 0, <= 14 -> ±1, <= 20 -> ±2, > 20 -> ±3.
        val absPitch = abs(pitch)
        val pitchCentered = absPitch <= CENTER_PITCH_DEGREES
        val direction = if (pitch < 0f) -1 else 1
        val pitchRung = when {
            pitchCentered -> 0
            absPitch <= FIRST_PITCH_DEGREES -> direction
            absPitch <= SECOND_PITCH_DEGREES -> 2 * direction
            else -> 3 * direction
        }
        val zMagnitude = max(abs(input.z), MIN_FLAT_DENOMINATOR)
        val flatOffsetX = (screenX / zMagnitude / TAN_FIFTEEN_DEGREES).coerceIn(-1f, 1f)
        val flatOffsetY = (screenY / zMagnitude / TAN_FIFTEEN_DEGREES).coerceIn(-1f, 1f)

        return CameraLevelState(
            mode = nextMode,
            rollDegrees = roll,
            pitchDegrees = pitch,
            uprightRotationDegrees = uprightRotationDegrees,
            flatOffsetX = flatOffsetX,
            flatOffsetY = flatOffsetY,
            rollAligned = rollAligned,
            flatAligned = flatAligned,
            pitchCentered = pitchCentered,
            pitchRung = pitchRung,
        )
    }

    fun reset() {
        mode = null
        rollAligned = false
        flatAligned = false
        uprightRotationDegrees = 0
    }

    private fun hysteresis(currentlyAligned: Boolean, magnitude: Float, enter: Float, exit: Float): Boolean =
        if (currentlyAligned) magnitude <= exit else magnitude <= enter

    private fun foldLineAngle(angle: Float): Float {
        var folded = angle % 180f
        if (folded > 90f) folded -= 180f
        if (folded < -90f) folded += 180f
        return folded
    }

    private companion object {
        val RIGHT_ANGLE_ROTATIONS = setOf(0, 90, 180, 270)
        const val MIN_VALID_GRAVITY = 7.0f
        const val MAX_VALID_GRAVITY = 12.5f
        const val FLAT_ENTER_DEGREES = 25f
        const val FLAT_EXIT_DEGREES = 35f
        const val ALIGN_ENTER_DEGREES = 1.5f
        const val ALIGN_EXIT_DEGREES = 2.5f
        const val LANDSCAPE_ENTER_DEGREES = 50f
        const val LANDSCAPE_EXIT_DEGREES = 40f
        const val CENTER_PITCH_DEGREES = 9f
        const val FIRST_PITCH_DEGREES = 14f
        const val SECOND_PITCH_DEGREES = 20f
        const val TAN_FIFTEEN_DEGREES = 0.2679492f
        const val MIN_FLAT_DENOMINATOR = 0.01f
    }
}
