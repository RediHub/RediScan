package com.redisense.rediscan.feature.capture

/** Returns clockwise output rotation for a rear camera relative to the display. */
internal fun rearCameraRotationDegrees(sensorOrientation: Int, displayRotationDegrees: Int): Int {
    require(sensorOrientation in RIGHT_ANGLE_ROTATIONS) {
        "Sensor orientation must be 0, 90, 180, or 270 degrees"
    }
    require(displayRotationDegrees in RIGHT_ANGLE_ROTATIONS) {
        "Display rotation must be 0, 90, 180, or 270 degrees"
    }
    return (sensorOrientation - displayRotationDegrees + FULL_TURN_DEGREES) % FULL_TURN_DEGREES
}

private val RIGHT_ANGLE_ROTATIONS = setOf(0, 90, 180, 270)
private const val FULL_TURN_DEGREES = 360
