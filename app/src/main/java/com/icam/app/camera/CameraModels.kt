package com.icam.app.camera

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
    UHD_4K_30("4K · 30", 3840, 2160, 30),
    FHD_60("HD · 60", 1920, 1080, 60),
    FHD_30("HD · 30", 1920, 1080, 30)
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

enum class PhotographicStyle(val label: String) {
    STANDARD("Estándar"),
    AMBER("Ámbar"),
    GOLD("Dorado"),
    ROSE_GOLD("Oro Rosa"),
    BRIGHT("Luminoso"),
    DRAMATIC("Dramático"),
    STARK_BW("B&N Intenso"),
    CINEMATIC("Cinemático")
}

enum class PortraitLighting(val label: String) {
    NATURAL("Natural"),
    STUDIO("Estudio"),
    CONTOUR("Contorno"),
    STAGE("Escenario")
}

data class CameraUiState(
    val mode: CameraMode = CameraMode.PHOTO,
    val format: CaptureFormat = CaptureFormat.HEIF,
    val resolution: PhotoResolution = PhotoResolution.MP12,
    val videoQuality: VideoQuality = VideoQuality.UHD_4K_30,
    val flashMode: FlashMode = FlashMode.OFF,
    val aspectRatio: AspectRatioMode = AspectRatioMode.RATIO_4_3,
    val timerMode: TimerMode = TimerMode.OFF,
    val showGrid: Boolean = true,
    val showLevel: Boolean = true,
    val mirrorFrontCamera: Boolean = true,
    val activeLens: LensChoice = LensChoice.MAIN,
    val zoomDisplay: Float = 1.0f,
    val evBias: Float = 0.0f,
    val isAeAfLocked: Boolean = false,
    val hasUltraWide: Boolean = false,
    val style: PhotographicStyle = PhotographicStyle.STANDARD,
    val styleTone: Float = 0.0f,   // -1.0 .. +1.0
    val styleColor: Float = 0.0f,  // -1.0 .. +1.0
    val portraitFStop: Float = 2.8f, // f/1.4 .. f/16
    val portraitLighting: PortraitLighting = PortraitLighting.NATURAL,
    val isRecording: Boolean = false,
    val recordingSeconds: Int = 0,
    val isCapturingPano: Boolean = false,
    val panoProgress: Float = 0f,
    val isProcessing: Boolean = false,
    val statusToast: String? = null
)