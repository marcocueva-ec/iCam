package com.icam.app.utils

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import kotlin.math.abs
import kotlin.math.atan2

class LevelAndGyroSensor(
    context: Context,
    private val onTiltChanged: (Float) -> Unit,
    private val onYawDelta: (Float) -> Unit,
    private val onIconRotationChanged: (Float) -> Unit = {},
    private val onZenithTiltChanged: (Boolean, Float, Float) -> Unit = { _, _, _ -> }
) : SensorEventListener {

    private val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val accel = sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
    private val gyro = sensorManager.getDefaultSensor(Sensor.TYPE_GYROSCOPE)

    private var smoothTilt = 0f
    private var smoothAx = 0f
    private var smoothAy = 0f
    private var smoothAz = 0f
    private var currentIconRotation = 0f
    private var lastGyroNs = 0L

    fun start() {
        lastGyroNs = 0L
        accel?.let { sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_UI) }
        gyro?.let { sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) }
    }

    fun stop() {
        sensorManager.unregisterListener(this)
    }

    override fun onSensorChanged(event: SensorEvent) {
        when (event.sensor.type) {
            Sensor.TYPE_ACCELEROMETER -> {
                val ax = event.values[0]
                val ay = event.values[1]
                val az = event.values[2]

                smoothAx = smoothAx * 0.80f + ax * 0.20f
                smoothAy = smoothAy * 0.80f + ay * 0.20f
                smoothAz = smoothAz * 0.80f + az * 0.20f

                // 1. Zenith / Top-down flat camera detection (dual crosshair mode)
                val isTopDown = abs(smoothAz) > 8.1f
                val dxNorm = (smoothAx / 9.81f).coerceIn(-1f, 1f)
                val dyNorm = (-smoothAy / 9.81f).coerceIn(-1f, 1f)
                onZenithTiltChanged(isTopDown, dxNorm, dyNorm)

                // 2. Smooth horizon angle relative to current orientation
                val rawDeg = if (abs(smoothAx) > abs(smoothAy)) {
                    Math.toDegrees(atan2(smoothAy.toDouble(), abs(smoothAx).toDouble())).toFloat()
                } else {
                    Math.toDegrees(atan2(smoothAx.toDouble(), smoothAy.toDouble())).toFloat()
                }
                smoothTilt = smoothTilt * 0.82f + rawDeg * 0.18f
                onTiltChanged(smoothTilt)

                // 3. Quantized 90-deg icon rotation with hysteresis (iPhone landscape feel)
                if (!isTopDown) {
                    val nextRot = when {
                        smoothAx > 6.5f && abs(smoothAy) < 4.5f -> 90f
                        smoothAx < -6.5f && abs(smoothAy) < 4.5f -> -90f
                        smoothAy > 6.5f && abs(smoothAx) < 4.5f -> 0f
                        else -> currentIconRotation
                    }
                    if (nextRot != currentIconRotation) {
                        currentIconRotation = nextRot
                        onIconRotationChanged(nextRot)
                    }
                }
            }
            Sensor.TYPE_GYROSCOPE -> {
                if (lastGyroNs != 0L) {
                    val dt = (event.timestamp - lastGyroNs) / 1_000_000_000f
                    if (dt in 0f..0.2f) {
                        val yawDeg = Math.toDegrees((-event.values[1] * dt).toDouble()).toFloat()
                        onYawDelta(yawDeg)
                    }
                }
                lastGyroNs = event.timestamp
            }
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
}