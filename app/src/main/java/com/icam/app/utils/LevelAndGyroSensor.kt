package com.icam.app.utils

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import kotlin.math.atan2

class LevelAndGyroSensor(
    context: Context,
    private val onTiltChanged: (Float) -> Unit,
    private val onYawDelta: (Float) -> Unit
) : SensorEventListener {

    private val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val accel = sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
    private val gyro = sensorManager.getDefaultSensor(Sensor.TYPE_GYROSCOPE)

    private var smoothTilt = 0f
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
                val rawDeg = Math.toDegrees(atan2(ax.toDouble(), ay.toDouble())).toFloat()
                smoothTilt = smoothTilt * 0.82f + rawDeg * 0.18f
                onTiltChanged(smoothTilt)
            }
            Sensor.TYPE_GYROSCOPE -> {
                if (lastGyroNs != 0L) {
                    val dt = (event.timestamp - lastGyroNs) / 1_000_000_000f
                    if (dt in 0f..0.2f) {
                        // Horizontal pan around Y axis in portrait (deg)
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