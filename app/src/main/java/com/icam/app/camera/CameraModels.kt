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

data class CameraUiState(
    val mode: CameraMode = CameraMode.PHOTO,
    val format: CaptureFormat = CaptureFormat.HEIF,
    val resolution: PhotoResolution = PhotoResolution.MP12,
    val flashMode: FlashMode = FlashMode.OFF,
    val aspectRatio: AspectRatioMode = AspectRatioMode.RATIO_4_3,
    val timerMode: TimerMode = TimerMode.OFF,
    val showGrid: Boolean = true,
    val activeLens: LensChoice = LensChoice.MAIN,
    val zoomDisplay: Float = 1.0f,
    val evBias: Float = 0.0f,
    val isAeAfLocked: Boolean = false,
    val hasUltraWide: Boolean = false,
    val statusToast: String? = null
)
