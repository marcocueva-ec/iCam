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
    UHD_4K_24("4K · 24", 3840, 2160, 24),
    UHD_4K_30("4K · 30", 3840, 2160, 30),
    FHD_30("HD · 30", 1920, 1080, 30),
    FHD_60("HD · 60", 1920, 1080, 60)
}

enum class AudioRecordMode(val label: String) {
    SPATIAL("Audio espacial"),
    STEREO("Estéreo"),
    MONO("Mono")
}

enum class FusionFocal(val mmLabel: String, val zoom: Float) {
    MM_24("24 mm", 1.0f),
    MM_28("28 mm", 1.2f),
    MM_35("35 mm", 1.5f)
}

enum class CameraMode(val label: String) {
    TIME_LAPSE("TIME-LAPSE"),
    SLO_MO("CÁM. LENTA"),
    VIDEO("VIDEO"),
    PHOTO("FOTO"),
    PORTRAIT("RETRATO"),
    PANO("PANORÁMICA")
}

enum class FlashMode(val label: String) {
    OFF("No"),
    AUTO("Auto"),
    ON("Sí")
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
    STANDARD("Estándar", "Ciencia de color equilibrada estilo Apple."),
    NEUTRAL("Neutro", "Neutraliza matices cálidos para tonos fieles."),
    AMBER("Ámbar", "Acentúa los tonos ámbar cálidos."),
    GOLD("Oro", "Acentúa los matices dorados en piel y luz."),
    ROSE_GOLD("Oro Rosa", "Aporta calidez suave con matiz rosado."),
    BRIGHT("Luminoso", "Levanta sombras y aporta claridad vibrante."),
    DRAMATIC("Dramático", "Contraste profundo y sombras intensas."),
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
    // Formats
    val defaultFormat: CaptureFormat = CaptureFormat.HEIF,
    val defaultResolution: PhotoResolution = PhotoResolution.MP12,
    val proRawControlEnabled: Boolean = true,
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
    val isRecording: Boolean = false,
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
    val badge: String
        get() = when {
            displayName.endsWith(".dng", ignoreCase = true) -> "RAW"
            displayName.endsWith(".heic", ignoreCase = true) -> "HEIF"
            displayName.contains("SLOMO", ignoreCase = true) -> "SLO-MO"
            displayName.contains("TIMELAPSE", ignoreCase = true) -> "LAPSE"
            displayName.contains("PANO", ignoreCase = true) -> "PANO"
            displayName.contains("PORTRAIT", ignoreCase = true) -> "RETRATO"
            isVideo && width >= 3800 -> "4K"
            isVideo -> "VIDEO"
            else -> "JPG"
        }
}