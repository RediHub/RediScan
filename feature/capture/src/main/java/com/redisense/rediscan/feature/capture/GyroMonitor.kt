package com.redisense.rediscan.feature.capture

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Wraps `Sensor.TYPE_GYROSCOPE` for the auto-shutter gate's "device steady"
 * signal (SPEC.md §5: magnitude < ~0.15 rad/s). A generic motion sensor is a
 * different concern from the camera pipeline, so this is its own small
 * singleton rather than folded into [CameraController].
 *
 * Unlike CameraController's native detect-context handle (created once,
 * leaked for the process lifetime — a small leaked struct is harmless), a
 * live SensorManager listener at SENSOR_DELAY_GAME has a real, continuous
 * battery cost if left registered in the background. [start]/[stop] must be
 * tied explicitly to CaptureScreen's composition lifecycle (a
 * DisposableEffect), never fire-and-forget.
 */
@Singleton
class GyroMonitor @Inject constructor(
    @ApplicationContext context: Context,
) : SensorEventListener {

    private val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val gyroscope: Sensor? = sensorManager.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
    private val gravitySensor: Sensor? = sensorManager.getDefaultSensor(Sensor.TYPE_GRAVITY)
    private val gameRotationSensor: Sensor? = sensorManager.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR)
    private val accelerometer: Sensor? = sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
    private val levelSensors = listOfNotNull(gravitySensor, gameRotationSensor, accelerometer)
    private var activeLevelSensorType: Int? = null

    private val _gyroMagnitude = MutableStateFlow(0f)
    private val _orientationQuat = MutableStateFlow(floatArrayOf(1f, 0f, 0f, 0f))
    private val _levelGravity = MutableStateFlow<LevelGravity?>(null)
    @Volatile private var started = false
    private var gyroQuat = floatArrayOf(1f, 0f, 0f, 0f)
    private var lastGyroTimestampNs = 0L
    private var lastGyroPublishTimestampNs = 0L
    private var previousAcceleration: LevelGravity? = null
    private var filteredGravity: LevelGravity? = null
    private var lastGravityTimestampNs = 0L
    private var lastGravityPublishTimestampNs = 0L
    private val rotationMatrix = FloatArray(9)

    /**
     * Latest |gyro| in rad/s (`sqrt(x² + y² + z²)`). Stays 0f — i.e. never
     * blocks the gate — on a device with no gyroscope: the steady-check
     * degrades open, same spirit as the ImageAnalysis bind-failure fallback
     * degrading to manual-only rather than hard-failing.
     */
    val gyroMagnitude: StateFlow<Float> = _gyroMagnitude.asStateFlow()

    /** Integrated device orientation unit quaternion [w, x, y, z] for 60fps AR quad prediction. */
    val orientationQuat: StateFlow<FloatArray> = _orientationQuat.asStateFlow()

    @Synchronized
    fun currentOrientation(): FloatArray = gyroQuat.copyOf()

    /** Gravity in the device's natural sensor coordinates, or null when unavailable/unstable. */
    internal val levelGravity: StateFlow<LevelGravity?> = _levelGravity.asStateFlow()

    @Synchronized
    fun start() {
        if (started) return
        started = true
        previousAcceleration = null
        filteredGravity = null
        lastGravityTimestampNs = 0L
        lastGravityPublishTimestampNs = 0L
        gyroQuat = floatArrayOf(1f, 0f, 0f, 0f)
        lastGyroTimestampNs = 0L
        lastGyroPublishTimestampNs = 0L
        _gyroMagnitude.value = 0f
        _orientationQuat.value = gyroQuat.copyOf()
        _levelGravity.value = null
        gyroscope?.let { sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) }
        activeLevelSensorType = levelSensors.firstOrNull { sensor ->
            sensorManager.registerListener(this, sensor, SensorManager.SENSOR_DELAY_GAME)
        }?.type
    }

    @Synchronized
    fun stop() {
        if (!started) return
        started = false
        sensorManager.unregisterListener(this)
        _gyroMagnitude.value = 0f
        gyroQuat = floatArrayOf(1f, 0f, 0f, 0f)
        lastGyroTimestampNs = 0L
        lastGyroPublishTimestampNs = 0L
        _orientationQuat.value = gyroQuat.copyOf()
        _levelGravity.value = null
        previousAcceleration = null
        filteredGravity = null
        activeLevelSensorType = null
        lastGravityTimestampNs = 0L
        lastGravityPublishTimestampNs = 0L
    }

    @Synchronized
    override fun onSensorChanged(event: SensorEvent) {
        if (!started) return
        if (event.values.size < 3) return
        when (event.sensor.type) {
            Sensor.TYPE_GYROSCOPE -> {
                val x = event.values[0]
                val y = event.values[1]
                val z = event.values[2]
                val mag = sqrt(x * x + y * y + z * z)
                _gyroMagnitude.value = mag
                val prevTs = lastGyroTimestampNs
                lastGyroTimestampNs = event.timestamp
                if (prevTs != 0L) {
                    val dt = (event.timestamp - prevTs) * 1e-9f
                    gyroQuat = GyroQuadTracker.integrate(gyroQuat, x, y, z, dt)
                    if (event.timestamp - lastGyroPublishTimestampNs >= 11_000_000L) {
                        lastGyroPublishTimestampNs = event.timestamp
                        _orientationQuat.value = gyroQuat.copyOf()
                    }
                }
            }
            Sensor.TYPE_GRAVITY -> if (activeLevelSensorType == Sensor.TYPE_GRAVITY) {
                publishGravity(event.values[0], event.values[1], event.values[2], event.timestamp)
            }
            Sensor.TYPE_GAME_ROTATION_VECTOR -> if (activeLevelSensorType == Sensor.TYPE_GAME_ROTATION_VECTOR) {
                SensorManager.getRotationMatrixFromVector(rotationMatrix, event.values)
                // The rotation matrix's third row is world-up expressed on device sensor axes.
                publishGravity(rotationMatrix[6] * STANDARD_GRAVITY,
                    rotationMatrix[7] * STANDARD_GRAVITY, rotationMatrix[8] * STANDARD_GRAVITY, event.timestamp)
            }
            Sensor.TYPE_ACCELEROMETER -> if (activeLevelSensorType == Sensor.TYPE_ACCELEROMETER) {
                updateAccelerometerGravity(event)
            }
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    private fun updateAccelerometerGravity(event: SensorEvent) {
        val x = event.values[0]
        val y = event.values[1]
        val z = event.values[2]
        val magnitude = sqrt(x * x + y * y + z * z)
        val prior = previousAcceleration
        val suddenChange = prior != null && sqrt(
            (x - prior.x) * (x - prior.x) +
                (y - prior.y) * (y - prior.y) +
                (z - prior.z) * (z - prior.z),
        ) > MAX_ACCELERATION_STEP
        if (!magnitude.isFinite() || abs(magnitude - STANDARD_GRAVITY) > ACCELERATION_STABILITY_BAND || suddenChange) {
            previousAcceleration = null
            filteredGravity = null
            lastGravityTimestampNs = 0L
            lastGravityPublishTimestampNs = 0L
            _levelGravity.value = null
            return
        }

        previousAcceleration = LevelGravity(x, y, z)
        publishGravity(x, y, z, event.timestamp)
    }

    private fun publishGravity(x: Float, y: Float, z: Float, timestampNs: Long) {
        val norm = sqrt(x * x + y * y + z * z)
        if (!x.isFinite() || !y.isFinite() || !z.isFinite() || norm !in MIN_GRAVITY_MAGNITUDE..MAX_GRAVITY_MAGNITUDE) {
            filteredGravity = null
            lastGravityTimestampNs = 0L
            lastGravityPublishTimestampNs = 0L
            _levelGravity.value = null
            return
        }
        val prior = filteredGravity
        val elapsedSeconds = if (prior == null || lastGravityTimestampNs == 0L) 1f else
            ((timestampNs - lastGravityTimestampNs).coerceAtLeast(0L) / 1_000_000_000f).coerceAtMost(1f)
        val alpha = if (prior == null) 1f else elapsedSeconds / (GRAVITY_FILTER_SECONDS + elapsedSeconds)
        val filtered = if (prior == null) LevelGravity(x, y, z) else LevelGravity(
            prior.x + alpha * (x - prior.x),
            prior.y + alpha * (y - prior.y),
            prior.z + alpha * (z - prior.z),
        )
        filteredGravity = filtered
        lastGravityTimestampNs = timestampNs
        if (lastGravityPublishTimestampNs == 0L || timestampNs - lastGravityPublishTimestampNs >= MIN_GRAVITY_PUBLISH_INTERVAL_NS) {
            _levelGravity.value = filtered
            lastGravityPublishTimestampNs = timestampNs
        }
    }

    private companion object {
        const val STANDARD_GRAVITY = 9.80665f
        const val ACCELERATION_STABILITY_BAND = 2.0f
        const val MAX_ACCELERATION_STEP = 2.5f
        const val GRAVITY_FILTER_SECONDS = 0.075f
        const val MIN_GRAVITY_PUBLISH_INTERVAL_NS = 33_333_333L
        const val MIN_GRAVITY_MAGNITUDE = 7.0f
        const val MAX_GRAVITY_MAGNITUDE = 12.5f
    }
}
