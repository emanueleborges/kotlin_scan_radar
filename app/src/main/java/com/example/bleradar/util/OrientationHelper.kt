package com.example.bleradar.util

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

/**
 * Heading (yaw) a partir do giroscópio / rotation vector.
 *
 * Preferência:
 * 1) GAME_ROTATION_VECTOR (giro + accel, sem bússola — ideal no Pi)
 * 2) ROTATION_VECTOR
 * 3) Integração do GYROSCOPE (deriva com o tempo)
 */
class OrientationHelper(
    context: Context,
    private val onHeading: (headingDeg: Float, source: Source) -> Unit
) : SensorEventListener {

    enum class Source { GAME_ROTATION, ROTATION, GYROSCOPE, NONE }

    private val sm = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private var registered = false
    private var source = Source.NONE

    private val rotationMatrix = FloatArray(9)
    private val orientation = FloatArray(3)

    /** Yaw integrado do giro (°), só no fallback. */
    private var gyroYawDeg = 0f
    private var lastGyroTsNs = 0L

    fun availableSource(): Source {
        return when {
            sm.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR) != null -> Source.GAME_ROTATION
            sm.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR) != null -> Source.ROTATION
            sm.getDefaultSensor(Sensor.TYPE_GYROSCOPE) != null -> Source.GYROSCOPE
            else -> Source.NONE
        }
    }

    fun start(): Source {
        if (registered) return source
        val game = sm.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR)
        val rot = sm.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
        val gyro = sm.getDefaultSensor(Sensor.TYPE_GYROSCOPE)

        val sensor = when {
            game != null -> {
                source = Source.GAME_ROTATION
                game
            }
            rot != null -> {
                source = Source.ROTATION
                rot
            }
            gyro != null -> {
                source = Source.GYROSCOPE
                gyroYawDeg = 0f
                lastGyroTsNs = 0L
                gyro
            }
            else -> {
                source = Source.NONE
                null
            }
        } ?: return Source.NONE

        sm.registerListener(this, sensor, SensorManager.SENSOR_DELAY_GAME)
        registered = true
        return source
    }

    fun stop() {
        if (!registered) return
        sm.unregisterListener(this)
        registered = false
    }

    fun isRunning(): Boolean = registered

    override fun onSensorChanged(event: SensorEvent) {
        when (event.sensor.type) {
            Sensor.TYPE_GAME_ROTATION_VECTOR,
            Sensor.TYPE_ROTATION_VECTOR -> {
                SensorManager.getRotationMatrixFromVector(rotationMatrix, event.values)
                SensorManager.getOrientation(rotationMatrix, orientation)
                // azimuth: -π..π → 0..360 (0 = eixo Y do device no mundo do sensor)
                val deg = Math.toDegrees(orientation[0].toDouble()).toFloat()
                onHeading(normalizeDeg(deg), source)
            }
            Sensor.TYPE_GYROSCOPE -> {
                val ts = event.timestamp
                if (lastGyroTsNs != 0L) {
                    val dt = (ts - lastGyroTsNs) * 1e-9f
                    // eixo Z (yaw) em rad/s — gira o aparelho no plano horizontal
                    val wz = event.values[2]
                    gyroYawDeg = normalizeDeg(gyroYawDeg + Math.toDegrees(wz * dt.toDouble()).toFloat())
                    onHeading(gyroYawDeg, Source.GYROSCOPE)
                }
                lastGyroTsNs = ts
            }
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    companion object {
        fun normalizeDeg(deg: Float): Float {
            var d = deg % 360f
            if (d < 0f) d += 360f
            return d
        }

        /** Diferença angular assinada (−180..180). */
        fun deltaDeg(from: Float, to: Float): Float {
            var d = (to - from) % 360f
            if (d > 180f) d -= 360f
            if (d < -180f) d += 360f
            return d
        }

        /** Média circular ponderada (graus). */
        fun weightedCircularMean(samples: List<Pair<Float, Float>>): Float? {
            if (samples.isEmpty()) return null
            var sx = 0.0
            var sy = 0.0
            for ((deg, w) in samples) {
                val r = Math.toRadians(deg.toDouble())
                sx += cos(r) * w
                sy += sin(r) * w
            }
            if (sx == 0.0 && sy == 0.0) return null
            return normalizeDeg(Math.toDegrees(atan2(sy, sx)).toFloat())
        }
    }
}
