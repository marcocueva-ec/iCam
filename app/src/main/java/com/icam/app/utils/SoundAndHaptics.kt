package com.icam.app.utils

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import kotlin.concurrent.thread
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin

class SoundAndHaptics(private val context: Context) {

    private val vibrator: Vibrator? by lazy {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val vm = context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
            vm?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        }
    }

    fun tickHaptic() {
        vibrator?.let {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                it.vibrate(VibrationEffect.createPredefined(VibrationEffect.EFFECT_TICK))
            } else {
                it.vibrate(VibrationEffect.createOneShot(8, 70))
            }
        }
    }

    fun shutterHaptic() {
        vibrator?.let {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                it.vibrate(VibrationEffect.createPredefined(VibrationEffect.EFFECT_CLICK))
            } else {
                it.vibrate(VibrationEffect.createOneShot(16, 150))
            }
        }
    }

    fun playShutterSound() {
        playPcm(55) { t ->
            val env1 = exp(-t * 140.0)
            val env2 = if (t > 0.018) exp(-(t - 0.018) * 180.0) else 0.0
            val tone1 = sin(2.0 * PI * 1850.0 * t) * 0.55 + sin(2.0 * PI * 4200.0 * t) * 0.35
            val tone2 = sin(2.0 * PI * 1450.0 * t) * 0.65 + sin(2.0 * PI * 3100.0 * t) * 0.25
            (tone1 * env1 + tone2 * env2 * 0.8) * 0.45
        }
    }

    fun playVideoChime(isStart: Boolean) {
        val f1 = if (isStart) 880.0 else 1175.0
        val f2 = if (isStart) 1175.0 else 880.0
        playPcm(150) { t ->
            if (t < 0.065) {
                sin(2.0 * PI * f1 * t) * exp(-t * 28.0) * 0.35
            } else {
                val t2 = t - 0.065
                sin(2.0 * PI * f2 * t2) * exp(-t2 * 24.0) * 0.35
            }
        }
    }

    private fun playPcm(durationMs: Int, sampleAt: (Double) -> Double) {
        thread(start = true) {
            try {
                val sampleRate = 44100
                val numSamples = (sampleRate * durationMs) / 1000
                val buffer = ShortArray(numSamples)
                for (i in 0 until numSamples) {
                    val v = sampleAt(i.toDouble() / sampleRate).coerceIn(-1.0, 1.0)
                    buffer[i] = (v * Short.MAX_VALUE).toInt().toShort()
                }
                val track = AudioTrack.Builder()
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                            .build()
                    )
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(sampleRate)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .build()
                    )
                    .setBufferSizeInBytes(buffer.size * 2)
                    .setTransferMode(AudioTrack.MODE_STATIC)
                    .build()
                track.write(buffer, 0, buffer.size)
                track.play()
                Thread.sleep(durationMs.toLong() + 30L)
                track.stop()
                track.release()
            } catch (_: Exception) {}
        }
    }
}