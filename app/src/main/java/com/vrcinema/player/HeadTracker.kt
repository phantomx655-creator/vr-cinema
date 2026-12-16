package com.vrcinema.player

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.HandlerThread
import android.view.Surface
import android.view.WindowManager
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2

/**
 * Head tracking from the phone's gyro (fused rotation vector) plus the
 * "shake your head twice" gesture detector.
 */
class HeadTracker(
    context: Context,
    private val onDoubleShake: () -> Unit,
) : SensorEventListener {

    private val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val sensor: Sensor? =
        sensorManager.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR)
            ?: sensorManager.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)

    val isAvailable: Boolean get() = sensor != null

    private var thread: HandlerThread? = null
    private val lock = Any()
    private val raw = FloatArray(16)
    private val remapped = FloatArray(16)
    private val shared = FloatArray(16)

    @Volatile private var hasData = false

    /** Compass-style heading (radians, 0 = north, clockwise) the head is facing. */
    @Volatile var heading = 0f
        private set

    fun start() {
        val s = sensor ?: return
        resetDetector(0f, 0L)
        haveHeading = false
        havePrev = false
        val t = HandlerThread("head-tracker").also { it.start() }
        thread = t
        sensorManager.registerListener(this, s, SensorManager.SENSOR_DELAY_FASTEST, Handler(t.looper))
    }

    fun stop() {
        sensorManager.unregisterListener(this)
        thread?.quitSafely()
        thread = null
        hasData = false
    }

    /**
     * Copies the world->device rotation (column-major 4x4, ready for OpenGL) into [out].
     * Returns false until the first sensor sample has arrived.
     */
    fun copyView(out: FloatArray): Boolean {
        if (!hasData) return false
        synchronized(lock) { System.arraycopy(shared, 0, out, 0, 16) }
        return true
    }

    @Suppress("DEPRECATION")
    override fun onSensorChanged(event: SensorEvent) {
        SensorManager.getRotationMatrixFromVector(raw, event.values)
        when (windowManager.defaultDisplay.rotation) {
            Surface.ROTATION_90 ->
                SensorManager.remapCoordinateSystem(raw, SensorManager.AXIS_Y, SensorManager.AXIS_MINUS_X, remapped)
            Surface.ROTATION_270 ->
                SensorManager.remapCoordinateSystem(raw, SensorManager.AXIS_MINUS_Y, SensorManager.AXIS_X, remapped)
            Surface.ROTATION_180 ->
                SensorManager.remapCoordinateSystem(raw, SensorManager.AXIS_MINUS_X, SensorManager.AXIS_MINUS_Y, remapped)
            else -> System.arraycopy(raw, 0, remapped, 0, 16)
        }
        synchronized(lock) { System.arraycopy(remapped, 0, shared, 0, 16) }
        // The direction the viewer looks is -Z of the (remapped) device, in East/North/Up world space.
        val h = atan2(-remapped[2], -remapped[6])
        heading = h
        hasData = true
        detectShake(headYawDeltaDeg(), event.timestamp)
        System.arraycopy(remapped, 0, prev, 0, 16)
    }

    private val prev = FloatArray(16)
    private var havePrev = false

    /**
     * How far the head turned about its OWN vertical axis since the last sample (degrees).
     * Works in any position: sitting up, reclined or lying down.
     */
    private fun headYawDeltaDeg(): Float {
        if (!havePrev) {
            havePrev = true
            return 0f
        }
        var d02 = 0f
        var d20 = 0f
        for (k in 0..2) {
            d02 += prev[k * 4] * remapped[k * 4 + 2]
            d20 += prev[k * 4 + 2] * remapped[k * 4]
        }
        return Math.toDegrees(((d02 - d20) / 2f).toDouble()).toFloat()
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    // ---------------------------------------------------------------- shake detector
    //
    // A "shake" is a left-right-left-right head movement ("no, no"):
    // four quick direction swings of at least MIN_SWING_DEG each, with no more
    // than MAX_GAP_NS between one swing and the next.

    private var haveHeading = false
    private var lastHeading = 0f
    private var yawDeg = 0f
    private var dir = 0
    private var anchor = 0f
    private var anchorT = 0L
    private var extreme = 0f
    private var swings = 0
    private var lastSwingT = 0L
    private var cooldownUntil = 0L

    private fun resetDetector(yaw: Float, t: Long) {
        dir = 0
        swings = 0
        anchor = yaw
        anchorT = t
    }

    private fun detectShake(deltaDeg: Float, t: Long) {
        if (!haveHeading) {
            haveHeading = true
            yawDeg = 0f
            resetDetector(0f, t)
            return
        }
        yawDeg += deltaDeg

        if (t < cooldownUntil) {
            resetDetector(yawDeg, t)
            return
        }

        if (dir == 0) {
            if (t - anchorT > FIRST_SWING_NS) {
                anchor = yawDeg
                anchorT = t
            } else if (abs(yawDeg - anchor) >= MIN_SWING_DEG) {
                dir = if (yawDeg > anchor) 1 else -1
                extreme = yawDeg
                swings = 1
                lastSwingT = t
            }
        } else {
            if (t - lastSwingT > MAX_GAP_NS) {
                resetDetector(yawDeg, t)
                return
            }
            if ((yawDeg - extreme) * dir > 0) {
                extreme = yawDeg
            } else if ((extreme - yawDeg) * dir >= MIN_SWING_DEG) {
                dir = -dir
                extreme = yawDeg
                swings++
                lastSwingT = t
                if (swings >= REQUIRED_SWINGS) {
                    cooldownUntil = t + COOLDOWN_NS
                    resetDetector(yawDeg, t)
                    onDoubleShake()
                }
            }
        }
    }

    private companion object {
        const val MIN_SWING_DEG = 10f
        const val REQUIRED_SWINGS = 4
        const val FIRST_SWING_NS = 500_000_000L
        const val MAX_GAP_NS = 800_000_000L
        const val COOLDOWN_NS = 1_200_000_000L
    }
}
