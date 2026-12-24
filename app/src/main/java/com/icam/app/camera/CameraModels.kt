package com.icam.app.camera

import android.net.Uri

enum class CaptureFormat(val label: String) {
    HEIF("HEIF"),
    RAW("RAW"),
    JPEG("JPG")
}

enum class PhotoResolution(val label: String) {
    MP12("12 MP"),
    MP50("50 MP")
}

enum class VideoQuality(val label: String, val width: Int, val height: Int, val fps: Int) {
    UHD_4K_24("4K \u00B7 24", 3840, 2160, 24),
    UHD_4K_30("4K \u00B7 30", 3840, 2160, 30),
    FHD_30("HD \u00B7 30", 1920, 1080, 30),
    FHD_60("HD \u00B7 60", 1920, 1080, 60)
}

enum class CinematicResolution(val label: String, val width: Int, val height: Int) {
    UHD_4K("4K", 3840, 2160),
    FHD_1080("HD", 1920, 1080)
}

enum class CinematicFps(val label: String, val fps: Int) {
    FPS_24("24", 24),
    FPS_30("30", 30)
}

enum class ShutterPreset(val label: String, val exposureNs: Long?) {
    AUTO("A", null),
    S_1_24("1/24", 41_666_667L),
    S_1_48("1/48", 20_833_333L),
    S_1_50("1/50", 20_000_000L),
    S_1_60("1/60", 16_666_667L),
    S_1_100("1/100", 10_000_000L),
    S_1_120("1/120", 8_333_333L),
    S_1_250("1/250", 4_000_000L)
}

enum class WhiteBalancePreset(val label: String, val kelvin: Int?) {
    AUTO("Auto", null),
    K_3200("3200K", 3200),
    K_4000("4000K", 4000),
    K_5200("5200K", 5200),
    K_5600("5600K", 5600),
    K_6500("6500K", 6500),
    K_7500("7500K", 7500)
}

enum class NightModeSetting(val label: String, val frameCount: Int, val secondsHint: Int) {
    OFF("No", 1, 0),
    AUTO("Auto", 5, 2),
    SEC_1("1 s", 4, 1),
    SEC_3("3 s", 7, 3),
    MAX("M\u00E1x", 10, 5)
}

enum class FocusTargetType {
    SUBJECT,
    BACKGROUND,
    POINT
}

data class TrackedFace(
    val trackingId: Int,
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
    val isPrimaryFocus: Boolean = false,
    val isLocked: Boolean = false
) {
    val centerX: Float get() = (left + right) * 0.5f
    val centerY: Float get() = (top + bottom) * 0.5f
}

data class CinematicFocusKeyframe(
    val timeMs: Long,
    val targetType: FocusTargetType,
    val focusX: Float,
    val focusY: Float,
    val faceId: Int? = null,
    val isLocked: Boolean = false,
    val isUserCreated: Boolean = true
)

data class CinematicClipMetadata(
    val clipName: String,
    val cinematicEnabled: Boolean = true,
    val fStop: Float = 4.0f,
    val fps: Int = 24,
    val isLog: Boolean = false,
    val durationMs: Long = 0L,
    val keyframes: List<CinematicFocusKeyframe> = emptyList()
)

data class PhotoEditParams(
    val style: PhotographicStyle = PhotographicStyle.STANDARD,
    val styleTone: Float = 0f,
    val styleColor: Float = 0f,
    val stylePalette: Float = 0.75f,
    val exposure: Float = 0f,       // -1.0 .. +1.0
    val contrast: Float = 0f,       // -1.0 .. +1.0
    val shadows: Float = 0f,        // -1.0 .. +1.0
    val highlights: Float = 0f,     // -1.0 .. +1.0
    val warmth: Float = 0f,         // -1.0 .. +1.0
    val saturation: Float = 0f,     // -1.0 .. +1.0
    val portraitEnabled: Boolean = false,
    val portraitFStop: Float = 2.8f,
    val portraitLighting: PortraitLighting = PortraitLighting.NATURAL,
    val cropAspect: AspectRatioMode? = null
)

enum class AudioRecordMode(val label: String) {
    SPATIAL("Audio espacial"),
    STEREO("Est\u00E9reo"),
    MONO("Mono")
}

enum class FusionFocal(val mmLabel: String, val zoom: Float) {
    MM_24("24 mm", 1.0f),
    MM_28("28 mm", 1.2f),
    MM_35("35 mm", 1.5f)
}

enum class CameraMode(val label: String) {
    TIME_LAPSE("TIME-LAPSE"),
    SLO_MO("C\u00C1M. LENTA"),
    VIDEO("VIDEO"),
    CINEMATIC("CINE"),
    PHOTO("FOTO"),
    PORTRAIT("RETRATO"),
    PANO("PANOR\u00C1MICA")
}

enum class FlashMode(val label: String) {
    OFF("No"),
    AUTO("Auto"),
    ON("S\u00ED")
}

enum class AspectRatioMode(val label: String, val ratio: Float) {
    RATIO_4_3("4:3", 3f / 4f),
    RATIO_16_9("16:9", 9f / 16f),
    RATIO_1_1("1:1", 1f)
}

enum class TimerMode(val label: String, val seconds: Int) {
    OFF("No", 0),
    SEC_3("3 s", 3),
    SEC_10("10 s", 10)
}

enum class LensChoice(val label: String, val displayZoom: Float) {
    ULTRA_WIDE("0.5", 0.5f),
    MAIN("1", 1.0f),
    TELE_2X("2", 2.0f),
    FRONT("Selfie", 1.0f)
}

enum class PhotographicStyle(val label: String, val description: String) {
    STANDARD("Est\u00E1ndar", "Ciencia de color equilibrada estilo Apple."),
    NEUTRAL("Neutro", "Neutraliza matices c\u00E1lidos para tonos fieles."),
    AMBER("\u00C1mbar", "Acent\u00FAa los tonos \u00E1mbar c\u00E1lidos."),
    GOLD("Oro", "Acent\u00FAa los matices dorados en piel y luz."),
    ROSE_GOLD("Oro Rosa", "Aporta calidez suave con matiz rosado."),
    BRIGHT("Luminoso", "Levanta sombras y aporta claridad vibrante."),
    DRAMATIC("Dram\u00E1tico", "Contraste profundo y sombras intensas."),
    STARK_BW("B&N Intenso", "Blanco y negro de alto contraste.")
}

enum class PortraitLighting(val label: String) {
    NATURAL("Natural"),
    STUDIO("Estudio"),
    CONTOUR("Contorno"),
    STAGE("Escenario")
}

data class ICamSettings(
    // Video
    val videoQuality: VideoQuality = VideoQuality.UHD_4K_30,
    val enhancedStabilization: Boolean = true,
    val hdrVideo: Boolean = true,
    val lockCameraInVideo: Boolean = true,
    val lockWhiteBalance: Boolean = false,
    val proResLogMode: Boolean = false,
    val audioMode: AudioRecordMode = AudioRecordMode.STEREO,
    // Formats & Computational Photo
    val defaultFormat: CaptureFormat = CaptureFormat.HEIF,
    val defaultResolution: PhotoResolution = PhotoResolution.MP12,
    val proRawControlEnabled: Boolean = true,
    val smartHdrEnabled: Boolean = true,
    val livePhotosEnabled: Boolean = false,
    val nightModeAuto: Boolean = true,
    val autoPortraitInPhoto: Boolean = true,
    val liveCinematicBlur: Boolean = true,
    // Fusion Camera (24mm / 28mm / 35mm)
    val fusion28mmEnabled: Boolean = true,
    val fusion35mmEnabled: Boolean = true,
    val defaultFusionFocal: FusionFocal = FusionFocal.MM_24,
    // Preserve Settings
    val preserveCameraMode: Boolean = true,
    val preserveStyle: Boolean = true,
    val preserveProRaw: Boolean = true,
    val preserveExposure: Boolean = false,
    // Composition & Lens
    val showGrid: Boolean = true,
    val showLevel: Boolean = true,
    val mirrorFrontCamera: Boolean = false,
    val volumeUpBurst: Boolean = true,
    val macroControl: Boolean = true,
    val lensCorrection: Boolean = true,
    // Indicators (iOS 26)
    val showFlashIndicator: Boolean = true,
    val showStyleIndicator: Boolean = true,
    // Persisted last values
    val lastMode: CameraMode = CameraMode.PHOTO,
    val lastFormat: CaptureFormat = CaptureFormat.HEIF,
    val lastResolution: PhotoResolution = PhotoResolution.MP12,
    val lastStyle: PhotographicStyle = PhotographicStyle.STANDARD,
    val lastTone: Float = 0f,
    val lastColor: Float = 0f,
    val lastPalette: Float = 0.75f,
    val lastEvBias: Float = 0f
)

data class CameraUiState(
    val mode: CameraMode = CameraMode.PHOTO,
    val format: CaptureFormat = CaptureFormat.HEIF,
    val resolution: PhotoResolution = PhotoResolution.MP12,
    val videoQuality: VideoQuality = VideoQuality.UHD_4K_30,
    val flashMode: FlashMode = FlashMode.OFF,
    val aspectRatio: AspectRatioMode = AspectRatioMode.RATIO_4_3,
    val timerMode: TimerMode = TimerMode.OFF,
    val activeLens: LensChoice = LensChoice.MAIN,
    val activeFusionFocal: FusionFocal = FusionFocal.MM_24,
    val isMacroActive: Boolean = false,
    val zoomDisplay: Float = 1.0f,
    val evBias: Float = 0.0f,
    val isAeAfLocked: Boolean = false,
    val hasUltraWide: Boolean = false,
    val style: PhotographicStyle = PhotographicStyle.STANDARD,
    val styleTone: Float = 0.0f,
    val styleColor: Float = 0.0f,
    val stylePalette: Float = 0.75f,
    val portraitFStop: Float = 2.8f,
    val portraitLighting: PortraitLighting = PortraitLighting.NATURAL,
    // Computational Photo Modes (Night, Live Photo, Auto Portrait, Retina Flash)
    val nightMode: NightModeSetting = NightModeSetting.AUTO,
    val isLowLightDetected: Boolean = false,
    val isCapturingNight: Boolean = false,
    val nightCountdownSec: Int = 0,
    val livePhotoActive: Boolean = false,
    val autoPortraitDetected: Boolean = false,
    val autoPortraitActive: Boolean = false,
    val showRetinaFlash: Boolean = false,
    // Cinematic Mode Pro State
    val cineResolution: CinematicResolution = CinematicResolution.UHD_4K,
    val cineFps: CinematicFps = CinematicFps.FPS_24,
    val cineFStop: Float = 4.0f,
    val cineShutter: ShutterPreset = ShutterPreset.AUTO,
    val cineWhiteBalance: WhiteBalancePreset = WhiteBalancePreset.AUTO,
    val cineLogEnabled: Boolean = false,
    val cinePreviewLut: Boolean = true,
    val cineFocusTarget: FocusTargetType = FocusTargetType.SUBJECT,
    val cineTrackingLocked: Boolean = false,
    val cineLockedFaceId: Int? = null,
    val cineFocusX: Float = 0.5f,
    val cineFocusY: Float = 0.45f,
    // Video / QuickTake / Burst / Pano
    val isRecording: Boolean = false,
    val isVideoPaused: Boolean = false,
    val isQuickTakeActive: Boolean = false,
    val isQuickTakeLocked: Boolean = false,
    val burstCount: Int = 0,
    val recordingSeconds: Int = 0,
    val isCapturingPano: Boolean = false,
    val panoProgress: Float = 0f,
    val isProcessing: Boolean = false,
    val statusToast: String? = null
)

data class GalleryItem(
    val uri: Uri,
    val displayName: String,
    val mimeType: String,
    val isVideo: Boolean,
    val dateAddedSec: Long,
    val sizeBytes: Long,
    val width: Int,
    val height: Int,
    val durationMs: Long
) {
    val isCinematic: Boolean
        get() = isVideo && displayName.contains("CINE", ignoreCase = true)

    val badge: String
        get() = when {
            displayName.endsWith(".dng", ignoreCase = true) -> "RAW"
            displayName.endsWith(".heic", ignoreCase = true) -> "HEIF"
            isCinematic -> "CINE"
            displayName.contains("NIGHT", ignoreCase = true) -> "NOCHE"
            displayName.contains("HDR", ignoreCase = true) -> "HDR"
            displayName.contains("SLOMO", ignoreCase = true) -> "SLO-MO"
            displayName.contains("TIMELAPSE", ignoreCase = true) -> "LAPSE"
            displayName.contains("PANO", ignoreCase = true) -> "PANO"
            displayName.contains("PORTRAIT", ignoreCase = true) -> "RETRATO"
            isVideo && width >= 3800 -> "4K"
            isVideo -> "VIDEO"
            else -> "JPG"
        }
}