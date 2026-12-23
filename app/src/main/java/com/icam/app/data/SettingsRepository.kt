package com.icam.app.data

import android.content.Context
import com.icam.app.camera.*

class SettingsRepository(context: Context) {
    private val prefs = context.getSharedPreferences("icam_ios26_settings", Context.MODE_PRIVATE)

    fun load(): ICamSettings {
        return ICamSettings(
            videoQuality = enumOrDefault(prefs.getString("videoQuality", null), VideoQuality.UHD_4K_30),
            enhancedStabilization = prefs.getBoolean("enhancedStabilization", true),
            hdrVideo = prefs.getBoolean("hdrVideo", true),
            lockCameraInVideo = prefs.getBoolean("lockCameraInVideo", true),
            lockWhiteBalance = prefs.getBoolean("lockWhiteBalance", false),
            proResLogMode = prefs.getBoolean("proResLogMode", false),
            audioMode = enumOrDefault(prefs.getString("audioMode", null), AudioRecordMode.STEREO),
            defaultFormat = enumOrDefault(prefs.getString("defaultFormat", null), CaptureFormat.HEIF),
            defaultResolution = enumOrDefault(prefs.getString("defaultResolution", null), PhotoResolution.MP12),
            proRawControlEnabled = prefs.getBoolean("proRawControlEnabled", true),
            smartHdrEnabled = prefs.getBoolean("smartHdrEnabled", true),
            livePhotosEnabled = prefs.getBoolean("livePhotosEnabled", false),
            nightModeAuto = prefs.getBoolean("nightModeAuto", true),
            autoPortraitInPhoto = prefs.getBoolean("autoPortraitInPhoto", true),
            liveCinematicBlur = prefs.getBoolean("liveCinematicBlur", true),
            fusion28mmEnabled = prefs.getBoolean("fusion28mmEnabled", true),
            fusion35mmEnabled = prefs.getBoolean("fusion35mmEnabled", true),
            defaultFusionFocal = enumOrDefault(prefs.getString("defaultFusionFocal", null), FusionFocal.MM_24),
            preserveCameraMode = prefs.getBoolean("preserveCameraMode", true),
            preserveStyle = prefs.getBoolean("preserveStyle", true),
            preserveProRaw = prefs.getBoolean("preserveProRaw", true),
            preserveExposure = prefs.getBoolean("preserveExposure", false),
            showGrid = prefs.getBoolean("showGrid", true),
            showLevel = prefs.getBoolean("showLevel", true),
            mirrorFrontCamera = prefs.getBoolean("mirrorFrontCamera", false),
            volumeUpBurst = prefs.getBoolean("volumeUpBurst", true),
            macroControl = prefs.getBoolean("macroControl", true),
            lensCorrection = prefs.getBoolean("lensCorrection", true),
            showFlashIndicator = prefs.getBoolean("showFlashIndicator", true),
            showStyleIndicator = prefs.getBoolean("showStyleIndicator", true),
            lastMode = enumOrDefault(prefs.getString("lastMode", null), CameraMode.PHOTO),
            lastFormat = enumOrDefault(prefs.getString("lastFormat", null), CaptureFormat.HEIF),
            lastResolution = enumOrDefault(prefs.getString("lastResolution", null), PhotoResolution.MP12),
            lastStyle = enumOrDefault(prefs.getString("lastStyle", null), PhotographicStyle.STANDARD),
            lastTone = prefs.getFloat("lastTone", 0f),
            lastColor = prefs.getFloat("lastColor", 0f),
            lastPalette = prefs.getFloat("lastPalette", 0.75f),
            lastEvBias = prefs.getFloat("lastEvBias", 0f)
        )
    }

    fun save(s: ICamSettings) {
        prefs.edit()
            .putString("videoQuality", s.videoQuality.name)
            .putBoolean("enhancedStabilization", s.enhancedStabilization)
            .putBoolean("hdrVideo", s.hdrVideo)
            .putBoolean("lockCameraInVideo", s.lockCameraInVideo)
            .putBoolean("lockWhiteBalance", s.lockWhiteBalance)
            .putBoolean("proResLogMode", s.proResLogMode)
            .putString("audioMode", s.audioMode.name)
            .putString("defaultFormat", s.defaultFormat.name)
            .putString("defaultResolution", s.defaultResolution.name)
            .putBoolean("proRawControlEnabled", s.proRawControlEnabled)
            .putBoolean("smartHdrEnabled", s.smartHdrEnabled)
            .putBoolean("livePhotosEnabled", s.livePhotosEnabled)
            .putBoolean("nightModeAuto", s.nightModeAuto)
            .putBoolean("autoPortraitInPhoto", s.autoPortraitInPhoto)
            .putBoolean("liveCinematicBlur", s.liveCinematicBlur)
            .putBoolean("fusion28mmEnabled", s.fusion28mmEnabled)
            .putBoolean("fusion35mmEnabled", s.fusion35mmEnabled)
            .putString("defaultFusionFocal", s.defaultFusionFocal.name)
            .putBoolean("preserveCameraMode", s.preserveCameraMode)
            .putBoolean("preserveStyle", s.preserveStyle)
            .putBoolean("preserveProRaw", s.preserveProRaw)
            .putBoolean("preserveExposure", s.preserveExposure)
            .putBoolean("showGrid", s.showGrid)
            .putBoolean("showLevel", s.showLevel)
            .putBoolean("mirrorFrontCamera", s.mirrorFrontCamera)
            .putBoolean("volumeUpBurst", s.volumeUpBurst)
            .putBoolean("macroControl", s.macroControl)
            .putBoolean("lensCorrection", s.lensCorrection)
            .putBoolean("showFlashIndicator", s.showFlashIndicator)
            .putBoolean("showStyleIndicator", s.showStyleIndicator)
            .putString("lastMode", s.lastMode.name)
            .putString("lastFormat", s.lastFormat.name)
            .putString("lastResolution", s.lastResolution.name)
            .putString("lastStyle", s.lastStyle.name)
            .putFloat("lastTone", s.lastTone)
            .putFloat("lastColor", s.lastColor)
            .putFloat("lastPalette", s.lastPalette)
            .putFloat("lastEvBias", s.lastEvBias)
            .apply()
    }

    private inline fun <reified T : Enum<T>> enumOrDefault(name: String?, fallback: T): T {
        if (name == null) return fallback
        return try { enumValueOf<T>(name) } catch (_: Exception) { fallback }
    }
}