package com.icam.app.camera

import android.Manifest
import android.annotation.SuppressLint
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.SurfaceTexture
import android.hardware.camera2.*
import android.hardware.camera2.params.MeteringRectangle
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.RggbChannelVector
import android.hardware.camera2.params.SessionConfiguration
import android.hardware.camera2.params.TonemapCurve
import android.media.Image
import android.media.ImageReader
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.provider.MediaStore
import android.util.Range
import android.util.Size
import android.view.Surface
import android.view.TextureView
import androidx.core.content.ContextCompat
import com.icam.app.processing.ImageProcessor
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToInt

private enum class MultiCaptureMode { NONE, HDR, NIGHT }

private data class PhotoCaptureSnapshot(
    val format: CaptureFormat,
    val aspect: AspectRatioMode,
    val style: PhotographicStyle,
    val tone: Float,
    val color: Float,
    val palette: Float,
    val isFront: Boolean,
    val mirrorFront: Boolean,
    val isPortrait: Boolean,
    val portraitFStop: Float,
    val portraitLighting: PortraitLighting
)

class Camera2Engine(
    private val context: Context,
    private val onMediaSaved: (Uri, String, Boolean, String?) -> Unit,
    private val onStatusMessage: (String) -> Unit,
    private val onLowLightChanged: (Boolean) -> Unit = {}
) {
    private val cameraManager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
    private var backgroundThread: HandlerThread? = null
    private var backgroundHandler: Handler? = null
    private val sessionExecutor = Executors.newSingleThreadExecutor()
    private val processingExecutor = Executors.newSingleThreadExecutor()

    private var cameraDevice: CameraDevice? = null
    private var captureSession: CameraCaptureSession? = null
    private var previewRequestBuilder: CaptureRequest.Builder? = null
    private var imageReader: ImageReader? = null
    private var mediaRecorder: MediaRecorder? = null
    private var tempVideoFile: File? = null
    private var textureView: TextureView? = null

    var mainCameraId: String = "0"
        private set
    var ultraWideCameraId: String? = null
        private set
    var frontCameraId: String? = null
        private set

    private var currentCameraId: String = "0"
    private var currentCharacteristics: CameraCharacteristics? = null
    private var currentPreviewSize: Size = Size(1440, 1080)
    private var previewScaleX: Float = 1f
    private var previewScaleY: Float = 1f

    private var currentMode: CameraMode = CameraMode.PHOTO
    private var activeFormat: CaptureFormat = CaptureFormat.HEIF
    private var activeResolution: PhotoResolution = PhotoResolution.MP12
    private var activeImageFormat: Int = ImageFormat.JPEG
    private var activeAspectRatio: AspectRatioMode = AspectRatioMode.RATIO_4_3
    private var activeStyle: PhotographicStyle = PhotographicStyle.STANDARD
    private var activeStyleTone: Float = 0f
    private var activeStyleColor: Float = 0f
    private var activeStylePalette: Float = 0.75f
    private var activePortraitFStop: Float = 2.8f
    private var activePortraitLighting: PortraitLighting = PortraitLighting.NATURAL
    private var settings: ICamSettings = ICamSettings()
    private var isFrontActive: Boolean = false

    // Cine Pro manual controls (pure optical, zero fake blur)
    private var cineResolution: CinematicResolution = CinematicResolution.UHD_4K
    private var cineFps: CinematicFps = CinematicFps.FPS_24
    private var cineShutter: ShutterPreset = ShutterPreset.AUTO
    private var cineWhiteBalance: WhiteBalancePreset = WhiteBalancePreset.AUTO
    private var cineLogEnabled: Boolean = false

    // AE telemetry & smart Spot Auto-Exposure convergence
    @Volatile private var lastAutoIso: Int = 200
    @Volatile private var lastAutoExposureNs: Long = 16_666_667L
    @Volatile private var lowLightState: Boolean = false
    private var lastLowLightCheckMs: Long = 0L

    // Active focus/metering region preserved across startRecording()
    @Volatile private var hasActiveSpotRegion: Boolean = false
    @Volatile private var activeSpotX: Float = 0.5f
    @Volatile private var activeSpotY: Float = 0.5f

    // Delayed lock-after-AE-convergence + manual-shutter spot remetering
    @Volatile private var pendingLockAfterConverge: Boolean = false
    @Volatile private var pendingLockRequestedAtMs: Long = 0L
    @Volatile private var manualShutterRemeterUntilMs: Long = 0L

    private var currentZoomRatio: Float = 1.0f
    private var currentEvFloat: Float = 0.0f
    private var currentEvSteps: Int = 0
    private var currentFlashMode: FlashMode = FlashMode.OFF
    private var aeAfLocked: Boolean = false
    private var isRecordingVideo: Boolean = false
    private var isVideoPaused: Boolean = false
    private var isQuickTakeSession: Boolean = false

    private val multiLock = Any()
    private var multiCaptureMode: MultiCaptureMode = MultiCaptureMode.NONE
    private var multiExpectedCount: Int = 0
    private val multiFrames = mutableListOf<ByteArray>()
    private var multiSnapshot: PhotoCaptureSnapshot? = null
    private var multiProgressCallback: ((Int, Int) -> Unit)? = null
    private var multiTimeoutRunnable: Runnable? = null

    private val rawLock = Any()
    private var pendingRawImage: Image? = null
    private var pendingRawResult: TotalCaptureResult? = null

    private val previewCaptureCallback = object : CameraCaptureSession.CaptureCallback() {
        override fun onCaptureCompleted(
            session: CameraCaptureSession,
            request: CaptureRequest,
            result: TotalCaptureResult
        ) {
            val now = SystemClock.elapsedRealtime()
            val iso = result.get(CaptureResult.SENSOR_SENSITIVITY) ?: lastAutoIso
            val exp = result.get(CaptureResult.SENSOR_EXPOSURE_TIME) ?: lastAutoExposureNs
            val isRemeteringManual = now < manualShutterRemeterUntilMs

            if (currentMode != CameraMode.CINEMATIC || cineShutter == ShutterPreset.AUTO || isRemeteringManual) {
                if (iso > 0) lastAutoIso = iso
                if (exp > 0L) lastAutoExposureNs = exp
            }

            // Finish temporary spot AE remetering for manual shutter mode
            if (manualShutterRemeterUntilMs != 0L && now >= manualShutterRemeterUntilMs) {
                manualShutterRemeterUntilMs = 0L
                refreshRepeatingRequest()
            }

            // Commit AE/AF Lock ONLY AFTER exposure & focus have converged to perfection
            if (pendingLockAfterConverge) {
                val aeState = result.get(CaptureResult.CONTROL_AE_STATE)
                val afState = result.get(CaptureResult.CONTROL_AF_STATE)
                val aeReady = aeState == null ||
                    aeState == CaptureResult.CONTROL_AE_STATE_CONVERGED ||
                    aeState == CaptureResult.CONTROL_AE_STATE_FLASH_REQUIRED ||
                    aeState == CaptureResult.CONTROL_AE_STATE_LOCKED
                val afReady = afState == null ||
                    afState == CaptureResult.CONTROL_AF_STATE_FOCUSED_LOCKED ||
                    afState == CaptureResult.CONTROL_AF_STATE_PASSIVE_FOCUSED ||
                    afState == CaptureResult.CONTROL_AF_STATE_NOT_FOCUSED_LOCKED
                val timedOut = (now - pendingLockRequestedAtMs) > 620L
                if ((aeReady && afReady && (now - pendingLockRequestedAtMs) > 160L) || timedOut) {
                    pendingLockAfterConverge = false
                    commitAeAfLockNow()
                }
            }

            if (now - lastLowLightCheckMs > 900L) {
                lastLowLightCheckMs = now
                val detectedLowLight = (iso >= 800 && exp >= 22_000_000L) || iso >= 1500
                if (detectedLowLight != lowLightState) {
                    lowLightState = detectedLowLight
                    onLowLightChanged(detectedLowLight)
                }
            }
        }
    }

    init {
        discoverCameras()
    }

    private fun discoverCameras() {
        try {
            val backCameras = mutableListOf<Pair<String, Float>>()
            for (id in cameraManager.cameraIdList) {
                val chars = cameraManager.getCameraCharacteristics(id)
                val facing = chars.get(CameraCharacteristics.LENS_FACING)
                val focals = chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)
                val minFocal = focals?.minOrNull() ?: 4.0f
                when (facing) {
                    CameraCharacteristics.LENS_FACING_BACK -> backCameras.add(id to minFocal)
                    CameraCharacteristics.LENS_FACING_FRONT -> if (frontCameraId == null) frontCameraId = id
                }
            }
            if (backCameras.isNotEmpty()) {
                val sorted = backCameras.sortedBy { it.second }
                if (sorted.size >= 2) {
                    ultraWideCameraId = sorted[0].first
                    mainCameraId = sorted[1].first
                } else {
                    mainCameraId = sorted[0].first
                }
            }
        } catch (e: Exception) {
            onStatusMessage("Error detectando lentes: ${e.message}")
        }
    }

    fun updateRuntimeParams(
        newSettings: ICamSettings,
        aspect: AspectRatioMode,
        style: PhotographicStyle,
        tone: Float,
        color: Float,
        palette: Float,
        fStop: Float,
        lighting: PortraitLighting
    ) {
        settings = newSettings
        activeAspectRatio = aspect
        activeStyle = style
        activeStyleTone = tone
        activeStyleColor = color
        activeStylePalette = palette
        activePortraitFStop = fStop
        activePortraitLighting = lighting
        refreshRepeatingRequest()
    }

    fun updateCinematicParams(
        resolution: CinematicResolution,
        fps: CinematicFps,
        shutter: ShutterPreset,
        whiteBalance: WhiteBalancePreset,
        logEnabled: Boolean
    ) {
        cineResolution = resolution
        cineFps = fps
        cineShutter = shutter
        cineWhiteBalance = whiteBalance
        cineLogEnabled = logEnabled
        refreshRepeatingRequest()
    }

    private fun refreshRepeatingRequest() {
        val builder = previewRequestBuilder ?: return
        val session = captureSession ?: return
        try {
            applyCommonParameters(builder, forVideo = isVideoMode() || isQuickTakeSession)
            session.setRepeatingRequest(builder.build(), previewCaptureCallback, backgroundHandler)
        } catch (_: Exception) {}
    }

    fun start() {
        if (backgroundThread == null) {
            backgroundThread = HandlerThread("iCamCameraThread").also { it.start() }
            backgroundHandler = Handler(backgroundThread!!.looper)
        }
    }

    fun stop() {
        if (isRecordingVideo) stopRecording()
        closeCamera()
        backgroundThread?.quitSafely()
        try { backgroundThread?.join() } catch (_: InterruptedException) {}
        backgroundThread = null
        backgroundHandler = null
    }

    @SuppressLint("MissingPermission")
    fun openCamera(
        view: TextureView,
        mode: CameraMode,
        lens: LensChoice,
        initialZoom: Float,
        format: CaptureFormat,
        resolution: PhotoResolution,
        flash: FlashMode
    ) {
        textureView = view
        currentMode = mode
        activeFormat = format
        activeResolution = resolution
        currentFlashMode = flash
        aeAfLocked = false
        pendingLockAfterConverge = false
        hasActiveSpotRegion = false
        isFrontActive = (lens == LensChoice.FRONT)
        isQuickTakeSession = false

        val targetId = when (lens) {
            LensChoice.ULTRA_WIDE -> ultraWideCameraId ?: mainCameraId
            LensChoice.FRONT -> frontCameraId ?: mainCameraId
            LensChoice.MAIN, LensChoice.TELE_2X -> mainCameraId
        }
        currentCameraId = targetId
        currentZoomRatio = if (lens == LensChoice.ULTRA_WIDE) 1.0f else initialZoom.coerceAtLeast(1.0f)

        closeCamera()
        start()

        try {
            currentCharacteristics = cameraManager.getCameraCharacteristics(targetId)
            cameraManager.openCamera(targetId, object : CameraDevice.StateCallback() {
                override fun onOpened(camera: CameraDevice) {
                    cameraDevice = camera
                    createPreviewSession()
                }
                override fun onDisconnected(camera: CameraDevice) {
                    camera.close()
                    cameraDevice = null
                }
                override fun onError(camera: CameraDevice, error: Int) {
                    camera.close()
                    cameraDevice = null
                    onStatusMessage("Error de c\u00E1mara ($error)")
                }
            }, backgroundHandler)
        } catch (e: Exception) {
            onStatusMessage("No se pudo abrir c\u00E1mara: ${e.message}")
        }
    }

    fun configureTransform(viewWidth: Int, viewHeight: Int) {
        val tv = textureView ?: return
        if (viewWidth <= 0 || viewHeight <= 0) return

        val bufferPortraitRatio = currentPreviewSize.height.toFloat() / currentPreviewSize.width.toFloat()
        val viewRatio = viewWidth.toFloat() / viewHeight.toFloat()

        val scaleX: Float
        val scaleY: Float
        if (viewRatio < bufferPortraitRatio) {
            scaleX = bufferPortraitRatio / viewRatio
            scaleY = 1f
        } else {
            scaleX = 1f
            scaleY = viewRatio / bufferPortraitRatio
        }
        previewScaleX = scaleX
        previewScaleY = scaleY

        val matrix = Matrix()
        matrix.setScale(scaleX, scaleY, viewWidth / 2f, viewHeight / 2f)
        tv.post { tv.setTransform(matrix) }
    }

    private fun isVideoMode(): Boolean =
        currentMode == CameraMode.VIDEO ||
            currentMode == CameraMode.CINEMATIC ||
            currentMode == CameraMode.SLO_MO ||
            currentMode == CameraMode.TIME_LAPSE

    private fun createPreviewSession() {
        val device = cameraDevice ?: return
        val tv = textureView ?: return
        val chars = currentCharacteristics ?: return
        val st = tv.surfaceTexture ?: return
        val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP) ?: return

        val previewSizes = map.getOutputSizes(SurfaceTexture::class.java)
        currentPreviewSize = if (isVideoMode()) {
            chooseOptimalPreviewSize(previewSizes, 1920, 1080)
        } else {
            chooseOptimalPreviewSize(previewSizes, 1440, 1080)
        }
        st.setDefaultBufferSize(currentPreviewSize.width, currentPreviewSize.height)
        configureTransform(tv.width, tv.height)
        val previewSurface = Surface(st)

        val useRaw = (activeFormat == CaptureFormat.RAW && currentMode == CameraMode.PHOTO)
        val (imgFmt, captureSize) = resolveFormatAndSize(map, useRaw, activeResolution)
        activeImageFormat = imgFmt

        imageReader?.close()
        val maxImgs = if (imgFmt == ImageFormat.RAW_SENSOR) 3 else 12
        imageReader = ImageReader.newInstance(captureSize.width, captureSize.height, imgFmt, maxImgs).apply {
            setOnImageAvailableListener({ reader ->
                val image = reader.acquireLatestImage() ?: return@setOnImageAvailableListener
                if (activeImageFormat == ImageFormat.RAW_SENSOR) {
                    synchronized(rawLock) {
                        pendingRawImage?.close()
                        pendingRawImage = image
                        tryFinalizeRaw()
                    }
                } else {
                    handleCapturedJpegImage(image)
                }
            }, backgroundHandler)
        }

        val outputs = listOf(
            OutputConfiguration(previewSurface),
            OutputConfiguration(imageReader!!.surface)
        )

        val sessionConfig = SessionConfiguration(
            SessionConfiguration.SESSION_REGULAR,
            outputs,
            sessionExecutor,
            object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(session: CameraCaptureSession) {
                    captureSession = session
                    try {
                        val template = if (isVideoMode()) CameraDevice.TEMPLATE_RECORD else CameraDevice.TEMPLATE_PREVIEW
                        previewRequestBuilder = device.createCaptureRequest(template).apply {
                            addTarget(previewSurface)
                            applyCommonParameters(this, forVideo = isVideoMode())
                        }
                        session.setRepeatingRequest(previewRequestBuilder!!.build(), previewCaptureCallback, backgroundHandler)
                    } catch (e: Exception) {
                        onStatusMessage("Error iniciando visor: ${e.message}")
                    }
                }

                override fun onConfigureFailed(session: CameraCaptureSession) {
                    onStatusMessage("Modo no soportado por el sensor")
                }
            }
        )

        try {
            device.createCaptureSession(sessionConfig)
        } catch (e: Exception) {
            onStatusMessage("Error creando sesi\u00F3n: ${e.message}")
        }
    }

    private fun resolveFormatAndSize(
        map: android.hardware.camera2.params.StreamConfigurationMap,
        useRaw: Boolean,
        res: PhotoResolution
    ): Pair<Int, Size> {
        if (useRaw && map.isOutputSupportedFor(ImageFormat.RAW_SENSOR)) {
            val rawSizes = map.getOutputSizes(ImageFormat.RAW_SENSOR)
            if (!rawSizes.isNullOrEmpty()) {
                return ImageFormat.RAW_SENSOR to rawSizes.maxBy { it.width.toLong() * it.height.toLong() }
            }
        }
        val jpegSizes = map.getOutputSizes(ImageFormat.JPEG)
        val chosen = if (!jpegSizes.isNullOrEmpty()) {
            val sorted = jpegSizes.sortedByDescending { it.width.toLong() * it.height.toLong() }
            if (res == PhotoResolution.MP50 && currentMode == CameraMode.PHOTO) {
                sorted.first()
            } else {
                sorted.firstOrNull {
                    val mp = (it.width.toLong() * it.height.toLong()) / 1_000_000.0
                    mp in 10.0..14.0
                } ?: sorted.first()
            }
        } else Size(4000, 3000)
        return ImageFormat.JPEG to chosen
    }

    private fun chooseOptimalPreviewSize(sizes: Array<Size>, targetW: Int, targetH: Int): Size {
        val targetRatio = targetW.toFloat() / targetH.toFloat()
        return sizes
            .filter { it.width <= 1920 && it.height <= 1440 }
            .minByOrNull { abs((it.width.toFloat() / it.height.toFloat()) - targetRatio) * 1500 + abs(it.width - targetW) }
            ?: sizes.first()
    }

    private fun kelvinToRggbGains(kelvin: Int): RggbChannelVector {
        val temp = (kelvin.coerceIn(2000, 10000)) / 100.0
        val r: Double
        val g: Double
        val b: Double
        if (temp <= 66.0) {
            r = 255.0
            g = (99.4708025861 * ln(temp) - 161.1195681661).coerceIn(1.0, 255.0)
            b = if (temp <= 19.0) 1.0 else (138.5177312231 * ln(temp - 10.0) - 305.0447927307).coerceIn(1.0, 255.0)
        } else {
            r = (329.698727446 * (temp - 60.0).pow(-0.1332047592)).coerceIn(1.0, 255.0)
            g = (288.1221695283 * (temp - 60.0).pow(-0.0755148492)).coerceIn(1.0, 255.0)
            b = 255.0
        }
        val refRatioR = 255.0 / 238.0
        val refRatioB = 212.0 / 238.0
        val rGain = ((r / g) / refRatioR).toFloat().coerceIn(0.85f, 3.2f)
        val bGain = ((b / g) / refRatioB).toFloat().coerceIn(0.85f, 3.2f)
        return RggbChannelVector(rGain, 1.0f, 1.0f, bGain)
    }

    private fun applyCommonParameters(builder: CaptureRequest.Builder, forVideo: Boolean = false) {
        val chars = currentCharacteristics
        val isCinematic = (currentMode == CameraMode.CINEMATIC)
        val useLog = (currentMode == CameraMode.VIDEO && settings.proResLogMode) ||
            (isCinematic && cineLogEnabled)

        builder.set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
        builder.set(
            CaptureRequest.CONTROL_AF_MODE,
            when {
                aeAfLocked -> CaptureRequest.CONTROL_AF_MODE_AUTO
                forVideo -> CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO
                else -> CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE
            }
        )

        // Preserve user's tapped AF/AE spot region across recording start & parameter updates
        if (hasActiveSpotRegion) {
            buildMeteringRect(activeSpotX, activeSpotY, sizeFraction = 0.085f)?.let { afRect ->
                builder.set(CaptureRequest.CONTROL_AF_REGIONS, afRect)
            }
            buildMeteringRect(activeSpotX, activeSpotY, sizeFraction = 0.115f)?.let { aeRect ->
                builder.set(CaptureRequest.CONTROL_AE_REGIONS, aeRect)
            }
        }

        if (isCinematic && cineWhiteBalance.kelvin != null) {
            builder.set(CaptureRequest.CONTROL_AWB_MODE, CaptureRequest.CONTROL_AWB_MODE_OFF)
            builder.set(CaptureRequest.COLOR_CORRECTION_MODE, CaptureRequest.COLOR_CORRECTION_MODE_TRANSFORM_MATRIX)
            builder.set(CaptureRequest.COLOR_CORRECTION_GAINS, kelvinToRggbGains(cineWhiteBalance.kelvin!!))
        } else {
            builder.set(CaptureRequest.CONTROL_AWB_MODE, CaptureRequest.CONTROL_AWB_MODE_AUTO)
            builder.set(CaptureRequest.COLOR_CORRECTION_MODE, CaptureRequest.COLOR_CORRECTION_MODE_HIGH_QUALITY)
            builder.set(CaptureRequest.CONTROL_AWB_LOCK, forVideo && settings.lockWhiteBalance && isRecordingVideo)
        }

        val distModes = chars?.get(CameraCharacteristics.DISTORTION_CORRECTION_AVAILABLE_MODES)
        if (distModes != null) {
            val mode = if (settings.lensCorrection && distModes.contains(CaptureRequest.DISTORTION_CORRECTION_MODE_HIGH_QUALITY)) {
                CaptureRequest.DISTORTION_CORRECTION_MODE_HIGH_QUALITY
            } else {
                CaptureRequest.DISTORTION_CORRECTION_MODE_OFF
            }
            builder.set(CaptureRequest.DISTORTION_CORRECTION_MODE, mode)
        }

        val tonemapModes = chars?.get(CameraCharacteristics.TONEMAP_AVAILABLE_TONE_MAP_MODES)
        if (forVideo && useLog && tonemapModes?.contains(CaptureRequest.TONEMAP_MODE_CONTRAST_CURVE) == true) {
            val logCurvePts = floatArrayOf(
                0.00f, 0.06f, 0.05f, 0.22f, 0.15f, 0.38f,
                0.30f, 0.54f, 0.55f, 0.72f, 0.80f, 0.86f, 1.00f, 0.95f
            )
            builder.set(CaptureRequest.TONEMAP_MODE, CaptureRequest.TONEMAP_MODE_CONTRAST_CURVE)
            builder.set(CaptureRequest.TONEMAP_CURVE, TonemapCurve(logCurvePts, logCurvePts, logCurvePts))
            builder.set(CaptureRequest.EDGE_MODE, CaptureRequest.EDGE_MODE_OFF)
            builder.set(CaptureRequest.NOISE_REDUCTION_MODE, CaptureRequest.NOISE_REDUCTION_MODE_MINIMAL)
        } else {
            builder.set(CaptureRequest.TONEMAP_MODE, CaptureRequest.TONEMAP_MODE_HIGH_QUALITY)
            builder.set(CaptureRequest.EDGE_MODE, CaptureRequest.EDGE_MODE_HIGH_QUALITY)
            builder.set(CaptureRequest.NOISE_REDUCTION_MODE, CaptureRequest.NOISE_REDUCTION_MODE_HIGH_QUALITY)
        }

        val isRemeteringManual = SystemClock.elapsedRealtime() < manualShutterRemeterUntilMs
        val manualExposureNs = if (isCinematic && !isRemeteringManual) cineShutter.exposureNs else null
        val expRange = chars?.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE)
        val isoRange = chars?.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE)

        if (manualExposureNs != null && expRange != null && isoRange != null) {
            val clampedExp = manualExposureNs.coerceIn(expRange.lower, expRange.upper)
            val ratio = (lastAutoExposureNs.toDouble() / clampedExp.toDouble()).coerceIn(0.05, 20.0)
            val evMult = 2.0.pow(currentEvFloat.toDouble())
            val computedIso = (lastAutoIso * ratio * evMult).roundToInt().coerceIn(isoRange.lower, isoRange.upper)
            builder.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_OFF)
            builder.set(CaptureRequest.SENSOR_EXPOSURE_TIME, clampedExp)
            builder.set(CaptureRequest.SENSOR_SENSITIVITY, computedIso)
        } else {
            if (forVideo) {
                builder.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
                builder.set(
                    CaptureRequest.FLASH_MODE,
                    if (currentFlashMode == FlashMode.ON) CaptureRequest.FLASH_MODE_TORCH else CaptureRequest.FLASH_MODE_OFF
                )
            } else {
                val aeMode = when (currentFlashMode) {
                    FlashMode.OFF -> CaptureRequest.CONTROL_AE_MODE_ON
                    FlashMode.AUTO -> CaptureRequest.CONTROL_AE_MODE_ON_AUTO_FLASH
                    FlashMode.ON -> if (isFrontActive) CaptureRequest.CONTROL_AE_MODE_ON else CaptureRequest.CONTROL_AE_MODE_ON_ALWAYS_FLASH
                }
                builder.set(CaptureRequest.CONTROL_AE_MODE, aeMode)
            }
            builder.set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, currentEvSteps)
            builder.set(CaptureRequest.CONTROL_AE_LOCK, aeAfLocked && !pendingLockAfterConverge)
        }

        if (forVideo) {
            builder.set(
                CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE,
                if (settings.enhancedStabilization) CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_ON
                else CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_OFF
            )
            builder.set(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE, CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_ON)

            val fpsRanges = chars?.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)
            val desiredFps = when {
                isQuickTakeSession -> 30
                currentMode == CameraMode.SLO_MO -> 60
                currentMode == CameraMode.TIME_LAPSE -> 30
                currentMode == CameraMode.CINEMATIC -> cineFps.fps
                else -> settings.videoQuality.fps
            }
            val matchedRange = fpsRanges?.firstOrNull { it.lower == desiredFps && it.upper == desiredFps }
                ?: fpsRanges?.firstOrNull { it.upper == desiredFps }
            if (matchedRange != null) {
                builder.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, matchedRange)
            }
            if (manualExposureNs != null && currentFlashMode == FlashMode.ON) {
                builder.set(CaptureRequest.FLASH_MODE, CaptureRequest.FLASH_MODE_TORCH)
            }
        }

        val zoomRange: Range<Float>? = chars?.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE)
        val clampedZoom = if (zoomRange != null) {
            currentZoomRatio.coerceIn(zoomRange.lower, zoomRange.upper)
        } else currentZoomRatio.coerceAtLeast(1.0f)
        builder.set(CaptureRequest.CONTROL_ZOOM_RATIO, clampedZoom)
    }

    fun setZoomRatio(zoom: Float) {
        currentZoomRatio = zoom
        val builder = previewRequestBuilder ?: return
        val session = captureSession ?: return
        val zoomRange = currentCharacteristics?.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE)
        val clamped = if (zoomRange != null) zoom.coerceIn(zoomRange.lower, zoomRange.upper) else zoom.coerceAtLeast(1.0f)
        try {
            builder.set(CaptureRequest.CONTROL_ZOOM_RATIO, clamped)
            session.setRepeatingRequest(builder.build(), previewCaptureCallback, backgroundHandler)
        } catch (_: Exception) {}
    }

    fun setExposureBias(evFloat: Float) {
        currentEvFloat = evFloat
        val chars = currentCharacteristics ?: return
        val range = chars.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE) ?: return
        val step = chars.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_STEP)?.toFloat() ?: 0.333f
        currentEvSteps = (evFloat / step).roundToInt().coerceIn(range.lower, range.upper)
        refreshRepeatingRequest()
    }

    fun setFlashMode(mode: FlashMode) {
        currentFlashMode = mode
        refreshRepeatingRequest()
    }

    /**
     * Exact screen-to-sensor metering coordinate mapping:
     * Compensates for TextureView center-crop scaling, active digital zoom ratio, and sensor orientation.
     */
    private fun buildMeteringRect(normX: Float, normY: Float, sizeFraction: Float = 0.10f): Array<MeteringRectangle>? {
        val chars = currentCharacteristics ?: return null
        val sensorArray: Rect = chars.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE) ?: return null
        val sensorOrientation = chars.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90

        // 1. Undo TextureView center-crop scale
        val bufX = (0.5f + (normX - 0.5f) / previewScaleX.coerceAtLeast(1f)).coerceIn(0.03f, 0.97f)
        val bufY = (0.5f + (normY - 0.5f) / previewScaleY.coerceAtLeast(1f)).coerceIn(0.03f, 0.97f)

        // 2. Map screen UV into sensor UV according to orientation & lens facing
        val adjX = if (isFrontActive) 1f - bufX else bufX
        val sensorU: Float
        val sensorV: Float
        when (sensorOrientation) {
            270 -> {
                sensorU = 1f - bufY
                sensorV = adjX
            }
            180 -> {
                sensorU = 1f - adjX
                sensorV = 1f - bufY
            }
            0 -> {
                sensorU = adjX
                sensorV = bufY
            }
            else -> { // 90 deg standard back camera
                sensorU = bufY
                sensorV = 1f - adjX
            }
        }

        // 3. Apply active digital zoom window inside sensor active array
        val z = currentZoomRatio.coerceAtLeast(1.0f)
        val visibleW = sensorArray.width() / z
        val visibleH = sensorArray.height() / z
        val offsetX = (sensorArray.width() - visibleW) * 0.5f
        val offsetY = (sensorArray.height() - visibleH) * 0.5f

        val cx = (offsetX + sensorU * visibleW).roundToInt()
        val cy = (offsetY + sensorV * visibleH).roundToInt()
        val halfW = (visibleW * sizeFraction * 0.5f).roundToInt().coerceAtLeast(24)
        val halfH = (visibleH * sizeFraction * 0.5f).roundToInt().coerceAtLeast(24)

        val rect = Rect(
            (cx - halfW).coerceAtLeast(0),
            (cy - halfH).coerceAtLeast(0),
            (cx + halfW).coerceAtMost(sensorArray.width()),
            (cy + halfH).coerceAtMost(sensorArray.height())
        )
        return arrayOf(MeteringRectangle(rect, MeteringRectangle.METERING_WEIGHT_MAX))
    }

    /**
     * Smoothly steers Spot AF + Spot AE onto a user-locked tracked object without hunting.
     */
    fun updateTrackingFocusAndExposure(normX: Float, normY: Float) {
        hasActiveSpotRegion = true
        activeSpotX = normX
        activeSpotY = normY
        val builder = previewRequestBuilder ?: return
        val session = captureSession ?: return
        val afRect = buildMeteringRect(normX, normY, sizeFraction = 0.085f) ?: return
        val aeRect = buildMeteringRect(normX, normY, sizeFraction = 0.12f) ?: return
        try {
            builder.set(CaptureRequest.CONTROL_AF_REGIONS, afRect)
            builder.set(CaptureRequest.CONTROL_AE_REGIONS, aeRect)
            builder.set(CaptureRequest.CONTROL_AE_LOCK, false)
            builder.set(
                CaptureRequest.CONTROL_AF_MODE,
                if (isVideoMode() || isQuickTakeSession) CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO
                else CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE
            )
            builder.set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_IDLE)
            session.setRepeatingRequest(builder.build(), previewCaptureCallback, backgroundHandler)
        } catch (_: Exception) {}
    }

    /**
     * Tap-to-Focus + Instant Spot Auto-Exposure:
     * - Places tight Spot AF + Spot AE rectangles on the exact tapped subject
     * - Resets stale EV bias & unlocks AE so exposure immediately adapts to look balanced and crisp
     * - If lock=true (Long Press), waits for AF + AE to finish converging BEFORE asserting lock
     */
    fun focusAndMeterAt(normX: Float, normY: Float, lock: Boolean) {
        val builder = previewRequestBuilder ?: return
        val session = captureSession ?: return
        val afRect = buildMeteringRect(normX, normY, sizeFraction = 0.085f) ?: return
        val aeRect = buildMeteringRect(normX, normY, sizeFraction = 0.115f) ?: return

        hasActiveSpotRegion = true
        activeSpotX = normX
        activeSpotY = normY
        currentEvFloat = 0f
        currentEvSteps = 0

        // Unlock temporarily so ISP immediately re-meters brightness for the tapped subject
        aeAfLocked = false
        pendingLockAfterConverge = lock
        pendingLockRequestedAtMs = SystemClock.elapsedRealtime()

        // If manual shutter is active in Cine, pulse auto-AE for 420ms to compute perfect ISO for tapped spot
        if (currentMode == CameraMode.CINEMATIC && cineShutter != ShutterPreset.AUTO) {
            manualShutterRemeterUntilMs = SystemClock.elapsedRealtime() + 420L
        }

        try {
            applyCommonParameters(builder, forVideo = isVideoMode() || isQuickTakeSession)
            builder.set(CaptureRequest.CONTROL_AF_REGIONS, afRect)
            builder.set(CaptureRequest.CONTROL_AE_REGIONS, aeRect)
            builder.set(CaptureRequest.CONTROL_AE_LOCK, false)
            builder.set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, 0)
            builder.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_AUTO)
            builder.set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_START)
            if (!isRecordingVideo) {
                builder.set(
                    CaptureRequest.CONTROL_AE_PRECAPTURE_TRIGGER,
                    CaptureRequest.CONTROL_AE_PRECAPTURE_TRIGGER_START
                )
            }
            session.capture(builder.build(), previewCaptureCallback, backgroundHandler)

            builder.set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_IDLE)
            builder.set(
                CaptureRequest.CONTROL_AE_PRECAPTURE_TRIGGER,
                CaptureRequest.CONTROL_AE_PRECAPTURE_TRIGGER_IDLE
            )
            if (!lock) {
                builder.set(
                    CaptureRequest.CONTROL_AF_MODE,
                    if (isVideoMode() || isQuickTakeSession) CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO
                    else CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE
                )
            }
            session.setRepeatingRequest(builder.build(), previewCaptureCallback, backgroundHandler)
        } catch (_: Exception) {}
    }

    private fun commitAeAfLockNow() {
        aeAfLocked = true
        val builder = previewRequestBuilder ?: return
        val session = captureSession ?: return
        try {
            builder.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_AUTO)
            builder.set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_IDLE)
            if (currentMode != CameraMode.CINEMATIC || cineShutter == ShutterPreset.AUTO) {
                builder.set(CaptureRequest.CONTROL_AE_LOCK, true)
            }
            session.setRepeatingRequest(builder.build(), previewCaptureCallback, backgroundHandler)
        } catch (_: Exception) {}
    }

    fun unlockAeAf() {
        aeAfLocked = false
        pendingLockAfterConverge = false
        hasActiveSpotRegion = false
        val builder = previewRequestBuilder ?: return
        val session = captureSession ?: return
        val chars = currentCharacteristics
        val fullArray = chars?.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)
        try {
            builder.set(CaptureRequest.CONTROL_AE_LOCK, false)
            if (fullArray != null) {
                val resetRegion = arrayOf(MeteringRectangle(fullArray, 0))
                builder.set(CaptureRequest.CONTROL_AF_REGIONS, resetRegion)
                builder.set(CaptureRequest.CONTROL_AE_REGIONS, resetRegion)
            }
            builder.set(
                CaptureRequest.CONTROL_AF_MODE,
                if (isVideoMode() || isQuickTakeSession) CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO
                else CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE
            )
            session.setRepeatingRequest(builder.build(), previewCaptureCallback, backgroundHandler)
        } catch (_: Exception) {}
    }

    private fun buildCurrentPhotoSnapshot(): PhotoCaptureSnapshot {
        return PhotoCaptureSnapshot(
            format = activeFormat,
            aspect = if (isRecordingVideo) AspectRatioMode.RATIO_16_9 else activeAspectRatio,
            style = activeStyle,
            tone = activeStyleTone,
            color = activeStyleColor,
            palette = activeStylePalette,
            isFront = isFrontActive,
            mirrorFront = settings.mirrorFrontCamera,
            isPortrait = (currentMode == CameraMode.PORTRAIT),
            portraitFStop = activePortraitFStop,
            portraitLighting = activePortraitLighting
        )
    }

    fun capturePhoto(isBurst: Boolean = false) {
        val device = cameraDevice ?: return
        val session = captureSession ?: return
        val reader = imageReader ?: return
        val chars = currentCharacteristics ?: return

        val shouldUseSmartHdr = settings.smartHdrEnabled &&
            !isBurst &&
            !isRecordingVideo &&
            activeImageFormat != ImageFormat.RAW_SENSOR &&
            currentFlashMode != FlashMode.ON &&
            (currentMode == CameraMode.PHOTO || currentMode == CameraMode.PORTRAIT)

        if (shouldUseSmartHdr && captureSmartHdrBracket()) {
            return
        }

        try {
            val captureBuilder = device.createCaptureRequest(
                if (isRecordingVideo) CameraDevice.TEMPLATE_VIDEO_SNAPSHOT else CameraDevice.TEMPLATE_STILL_CAPTURE
            ).apply {
                addTarget(reader.surface)
                applyCommonParameters(this, forVideo = isRecordingVideo)
                set(CaptureRequest.JPEG_QUALITY, 98.toByte())
                val orientation = chars.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90
                set(CaptureRequest.JPEG_ORIENTATION, orientation)
            }

            session.capture(captureBuilder.build(), object : CameraCaptureSession.CaptureCallback() {
                override fun onCaptureCompleted(
                    session: CameraCaptureSession,
                    request: CaptureRequest,
                    result: TotalCaptureResult
                ) {
                    if (activeImageFormat == ImageFormat.RAW_SENSOR) {
                        synchronized(rawLock) {
                            pendingRawResult = result
                            tryFinalizeRaw()
                        }
                    }
                }
            }, backgroundHandler)
        } catch (e: Exception) {
            onStatusMessage("Error al disparar: ${e.message}")
        }
    }

    private fun captureSmartHdrBracket(): Boolean {
        val device = cameraDevice ?: return false
        val session = captureSession ?: return false
        val reader = imageReader ?: return false
        val chars = currentCharacteristics ?: return false
        val aeRange = chars.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE) ?: return false
        val aeStep = chars.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_STEP)?.toFloat() ?: 0.333f

        synchronized(multiLock) {
            if (multiCaptureMode != MultiCaptureMode.NONE) return false
            multiCaptureMode = MultiCaptureMode.HDR
            multiExpectedCount = 3
            multiFrames.clear()
            multiSnapshot = buildCurrentPhotoSnapshot()
            multiProgressCallback = null
        }

        return try {
            val orientation = chars.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90
            val evOffsets = listOf(-1.5f, 0.0f, 1.3f)
            val requests = evOffsets.map { deltaEv ->
                val targetSteps = ((currentEvFloat + deltaEv) / aeStep).roundToInt().coerceIn(aeRange.lower, aeRange.upper)
                device.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE).apply {
                    addTarget(reader.surface)
                    applyCommonParameters(this, forVideo = false)
                    set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, targetSteps)
                    set(CaptureRequest.JPEG_QUALITY, 95.toByte())
                    set(CaptureRequest.JPEG_ORIENTATION, orientation)
                }.build()
            }

            scheduleMultiTimeout(4500L)
            session.captureBurst(requests, null, backgroundHandler)
            true
        } catch (_: Exception) {
            resetMultiCapture()
            false
        }
    }

    fun captureNightMode(frameCount: Int, onProgress: (Int, Int) -> Unit) {
        val device = cameraDevice ?: return
        val session = captureSession ?: return
        val reader = imageReader ?: return
        val chars = currentCharacteristics ?: return
        val count = frameCount.coerceIn(3, 8)

        synchronized(multiLock) {
            if (multiCaptureMode != MultiCaptureMode.NONE) return
            multiCaptureMode = MultiCaptureMode.NIGHT
            multiExpectedCount = count
            multiFrames.clear()
            multiSnapshot = buildCurrentPhotoSnapshot()
            multiProgressCallback = onProgress
        }

        try {
            val orientation = chars.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90
            val aeRange = chars.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE)
            val aeStep = chars.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_STEP)?.toFloat() ?: 0.333f
            val liftSteps = if (aeRange != null) {
                ((currentEvFloat + 0.6f) / aeStep).roundToInt().coerceIn(aeRange.lower, aeRange.upper)
            } else currentEvSteps

            val requests = (0 until count).map {
                device.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE).apply {
                    addTarget(reader.surface)
                    applyCommonParameters(this, forVideo = false)
                    set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, liftSteps)
                    set(CaptureRequest.NOISE_REDUCTION_MODE, CaptureRequest.NOISE_REDUCTION_MODE_HIGH_QUALITY)
                    set(CaptureRequest.JPEG_QUALITY, 95.toByte())
                    set(CaptureRequest.JPEG_ORIENTATION, orientation)
                }.build()
            }

            scheduleMultiTimeout(9500L)
            session.captureBurst(requests, null, backgroundHandler)
        } catch (e: Exception) {
            resetMultiCapture()
            onStatusMessage("Error en Modo Noche: ${e.message}")
        }
    }

    private fun scheduleMultiTimeout(timeoutMs: Long) {
        val h = backgroundHandler ?: return
        multiTimeoutRunnable?.let { h.removeCallbacks(it) }
        val r = Runnable { finalizeMultiCapture() }
        multiTimeoutRunnable = r
        h.postDelayed(r, timeoutMs)
    }

    private fun resetMultiCapture() {
        synchronized(multiLock) {
            multiTimeoutRunnable?.let { backgroundHandler?.removeCallbacks(it) }
            multiTimeoutRunnable = null
            multiCaptureMode = MultiCaptureMode.NONE
            multiExpectedCount = 0
            multiFrames.clear()
            multiSnapshot = null
            multiProgressCallback = null
        }
    }

    private fun finalizeMultiCapture() {
        val mode: MultiCaptureMode
        val frames: List<ByteArray>
        val snap: PhotoCaptureSnapshot?

        synchronized(multiLock) {
            if (multiCaptureMode == MultiCaptureMode.NONE) return
            mode = multiCaptureMode
            frames = multiFrames.toList()
            snap = multiSnapshot
            multiTimeoutRunnable?.let { backgroundHandler?.removeCallbacks(it) }
            multiTimeoutRunnable = null
            multiCaptureMode = MultiCaptureMode.NONE
            multiExpectedCount = 0
            multiFrames.clear()
            multiSnapshot = null
            multiProgressCallback = null
        }

        if (frames.isEmpty() || snap == null) return

        processingExecutor.execute {
            val saved = when (mode) {
                MultiCaptureMode.HDR -> ImageProcessor.processAndSaveHdrPhoto(
                    context = context,
                    framesBytes = frames,
                    format = snap.format,
                    aspectRatio = snap.aspect,
                    style = snap.style,
                    styleTone = snap.tone,
                    styleColor = snap.color,
                    stylePalette = snap.palette,
                    isFrontCamera = snap.isFront,
                    mirrorFront = snap.mirrorFront,
                    isPortrait = snap.isPortrait,
                    portraitFStop = snap.portraitFStop,
                    portraitLighting = snap.portraitLighting
                )
                MultiCaptureMode.NIGHT -> ImageProcessor.processAndSaveNightPhoto(
                    context = context,
                    framesBytes = frames,
                    format = snap.format,
                    aspectRatio = snap.aspect,
                    style = snap.style,
                    styleTone = snap.tone,
                    styleColor = snap.color,
                    stylePalette = snap.palette,
                    isFrontCamera = snap.isFront,
                    mirrorFront = snap.mirrorFront
                )
                MultiCaptureMode.NONE -> null
            }
            if (saved != null) {
                onMediaSaved(saved.first, saved.second, false, saved.third)
            } else {
                onStatusMessage("Error procesando captura")
            }
        }
    }

    fun startRecording(
        onStarted: () -> Unit,
        onFailed: (String) -> Unit,
        quickTake: Boolean = false
    ) {
        val device = cameraDevice ?: return onFailed("C\u00E1mara no lista")
        val tv = textureView ?: return onFailed("Visor no listo")
        val st = tv.surfaceTexture ?: return onFailed("Superficie no lista")
        val chars = currentCharacteristics ?: return onFailed("Sensor no listo")

        isQuickTakeSession = quickTake
        isVideoPaused = false

        val hasAudioPerm = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        val includeAudio = (quickTake || currentMode == CameraMode.VIDEO || currentMode == CameraMode.CINEMATIC) && hasAudioPerm

        val (vidW, vidH, vidFps) = when {
            quickTake -> Triple(1920, 1080, 30)
            currentMode == CameraMode.SLO_MO -> Triple(1920, 1080, 60)
            currentMode == CameraMode.TIME_LAPSE -> Triple(1920, 1080, 30)
            currentMode == CameraMode.CINEMATIC -> Triple(cineResolution.width, cineResolution.height, cineFps.fps)
            else -> Triple(settings.videoQuality.width, settings.videoQuality.height, settings.videoQuality.fps)
        }

        val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
        val recorderSizes = map?.getOutputSizes(MediaRecorder::class.java)
        val chosenSize = if (recorderSizes != null && recorderSizes.any { it.width == vidW && it.height == vidH }) {
            Size(vidW, vidH)
        } else Size(1920, 1080)

        val outFile = File(context.cacheDir, "icam_rec_${timestamp()}.mp4")
        tempVideoFile = outFile

        try {
            captureSession?.close()
            captureSession = null

            val recorder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                MediaRecorder(context)
            } else {
                @Suppress("DEPRECATION")
                MediaRecorder()
            }

            if (includeAudio) {
                recorder.setAudioSource(MediaRecorder.AudioSource.CAMCORDER)
            }
            recorder.setVideoSource(MediaRecorder.VideoSource.SURFACE)
            recorder.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            recorder.setOutputFile(outFile.absolutePath)

            val isLogActive = !quickTake && ((currentMode == CameraMode.VIDEO && settings.proResLogMode) ||
                (currentMode == CameraMode.CINEMATIC && cineLogEnabled))
            val bitrate = when {
                chosenSize.width >= 3840 && isLogActive -> 65_000_000
                chosenSize.width >= 3840 -> 50_000_000
                else -> 22_000_000
            }
            recorder.setVideoEncodingBitRate(bitrate)
            recorder.setVideoFrameRate(if (!quickTake && currentMode == CameraMode.TIME_LAPSE) 30 else vidFps)
            if (!quickTake && currentMode == CameraMode.TIME_LAPSE) {
                recorder.setCaptureRate(2.0)
            }
            recorder.setVideoSize(chosenSize.width, chosenSize.height)
            recorder.setVideoEncoder(
                if (settings.hdrVideo || isLogActive) MediaRecorder.VideoEncoder.HEVC
                else MediaRecorder.VideoEncoder.H264
            )
            if (includeAudio) {
                recorder.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                recorder.setAudioChannels(if (settings.audioMode == AudioRecordMode.MONO) 1 else 2)
                recorder.setAudioEncodingBitRate(if (settings.audioMode == AudioRecordMode.SPATIAL) 256_000 else 192_000)
                recorder.setAudioSamplingRate(48_000)
            }
            val sensorOrientation = chars.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90
            recorder.setOrientationHint(sensorOrientation)
            recorder.prepare()
            mediaRecorder = recorder

            st.setDefaultBufferSize(currentPreviewSize.width, currentPreviewSize.height)
            val previewSurface = Surface(st)
            val recorderSurface = recorder.surface

            val outputs = buildList {
                add(OutputConfiguration(previewSurface))
                add(OutputConfiguration(recorderSurface))
                imageReader?.surface?.let { add(OutputConfiguration(it)) }
            }

            val config = SessionConfiguration(
                SessionConfiguration.SESSION_REGULAR,
                outputs,
                sessionExecutor,
                object : CameraCaptureSession.StateCallback() {
                    override fun onConfigured(session: CameraCaptureSession) {
                        captureSession = session
                        try {
                            isRecordingVideo = true
                            previewRequestBuilder = device.createCaptureRequest(CameraDevice.TEMPLATE_RECORD).apply {
                                addTarget(previewSurface)
                                addTarget(recorderSurface)
                                applyCommonParameters(this, forVideo = true)
                            }
                            session.setRepeatingRequest(previewRequestBuilder!!.build(), previewCaptureCallback, backgroundHandler)
                            recorder.start()
                            onStarted()
                        } catch (e: Exception) {
                            isRecordingVideo = false
                            isQuickTakeSession = false
                            cleanupRecorder()
                            onFailed("Error iniciando grabaci\u00F3n: ${e.message}")
                        }
                    }

                    override fun onConfigureFailed(session: CameraCaptureSession) {
                        isQuickTakeSession = false
                        cleanupRecorder()
                        onFailed("Calidad no soportada en este lente")
                        createPreviewSession()
                    }
                }
            )
            device.createCaptureSession(config)
        } catch (e: Exception) {
            isQuickTakeSession = false
            cleanupRecorder()
            onFailed("No se pudo grabar: ${e.message}")
            createPreviewSession()
        }
    }

    fun pauseRecording(): Boolean {
        if (!isRecordingVideo || isVideoPaused) return false
        return try {
            mediaRecorder?.pause()
            isVideoPaused = true
            true
        } catch (_: Exception) {
            false
        }
    }

    fun resumeRecording(): Boolean {
        if (!isRecordingVideo || !isVideoPaused) return false
        return try {
            mediaRecorder?.resume()
            isVideoPaused = false
            true
        } catch (_: Exception) {
            false
        }
    }

    fun stopRecording() {
        if (!isRecordingVideo) return
        isRecordingVideo = false
        isVideoPaused = false

        val wasQuickTake = isQuickTakeSession
        isQuickTakeSession = false
        val recordedMode = if (wasQuickTake) CameraMode.VIDEO else currentMode
        val rawFile = tempVideoFile
        val snapLog = cineLogEnabled

        try {
            captureSession?.stopRepeating()
            captureSession?.abortCaptures()
        } catch (_: Exception) {}

        try { mediaRecorder?.stop() } catch (_: Exception) {}
        cleanupRecorder()
        createPreviewSession()

        if (rawFile != null && rawFile.exists() && rawFile.length() > 1024) {
            processingExecutor.execute {
                var finalFile = rawFile
                var tempSlowFile: File? = null

                if (recordedMode == CameraMode.SLO_MO) {
                    val outSlow = File(context.cacheDir, "icam_slomo_${timestamp()}.mp4")
                    if (ImageProcessor.retimeVideoToSlowMotion(rawFile, outSlow)) {
                        finalFile = outSlow
                        tempSlowFile = outSlow
                    }
                }
                val savedPair = copyVideoToGallery(finalFile, recordedMode, snapLog && !wasQuickTake)
                rawFile.delete()
                tempSlowFile?.delete()
                if (savedPair != null) {
                    val (savedUri, clipName) = savedPair
                    val label = when {
                        wasQuickTake -> "QuickTake guardado"
                        recordedMode == CameraMode.SLO_MO -> "C\u00E1m. Lenta guardada"
                        recordedMode == CameraMode.TIME_LAPSE -> "Time-Lapse guardado"
                        recordedMode == CameraMode.CINEMATIC -> if (snapLog) "Cine Log guardado" else "Video Cine guardado"
                        else -> if (settings.proResLogMode) "Video Log guardado" else "Video guardado"
                    }
                    onMediaSaved(savedUri, label, true, clipName)
                }
            }
        }
    }

    private fun copyVideoToGallery(file: File, mode: CameraMode, isCineLog: Boolean): Pair<Uri, String>? {
        val prefix = when (mode) {
            CameraMode.SLO_MO -> "ICAM_SLOMO"
            CameraMode.TIME_LAPSE -> "ICAM_TIMELAPSE"
            CameraMode.CINEMATIC -> if (isCineLog) "ICAM_CINE_LOG" else "ICAM_CINE"
            else -> if (settings.proResLogMode) "ICAM_LOG" else "ICAM_VID"
        }
        val displayName = "${prefix}_${timestamp()}.mp4"
        return try {
            val values = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, displayName)
                put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                put(MediaStore.Video.Media.RELATIVE_PATH, "DCIM/iCam")
            }
            val uri = context.contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
                ?: return null
            context.contentResolver.openOutputStream(uri)?.use { out ->
                file.inputStream().use { inp -> inp.copyTo(out) }
            }
            uri to displayName
        } catch (_: Exception) { null }
    }

    private fun cleanupRecorder() {
        try {
            mediaRecorder?.reset()
            mediaRecorder?.release()
        } catch (_: Exception) {}
        mediaRecorder = null
    }

    private fun handleCapturedJpegImage(image: Image) {
        val buffer = image.planes[0].buffer
        val bytes = ByteArray(buffer.remaining())
        buffer.get(bytes)
        image.close()

        var isMulti = false
        var shouldFinalize = false
        var progressPair: Pair<Int, Int>? = null
        var progressCb: ((Int, Int) -> Unit)? = null

        synchronized(multiLock) {
            if (multiCaptureMode != MultiCaptureMode.NONE) {
                isMulti = true
                multiFrames.add(bytes)
                progressPair = multiFrames.size to multiExpectedCount
                progressCb = multiProgressCallback
                if (multiFrames.size >= multiExpectedCount) {
                    shouldFinalize = true
                }
            }
        }

        if (isMulti) {
            progressPair?.let { (cur, tot) -> progressCb?.invoke(cur, tot) }
            if (shouldFinalize) {
                finalizeMultiCapture()
            }
            return
        }

        val snap = buildCurrentPhotoSnapshot()
        processingExecutor.execute {
            val saved = ImageProcessor.processAndSavePhoto(
                context = context,
                rawBytes = bytes,
                format = snap.format,
                aspectRatio = snap.aspect,
                style = snap.style,
                styleTone = snap.tone,
                styleColor = snap.color,
                stylePalette = snap.palette,
                isFrontCamera = snap.isFront,
                mirrorFront = snap.mirrorFront,
                isPortrait = snap.isPortrait,
                portraitFStop = snap.portraitFStop,
                portraitLighting = snap.portraitLighting
            )
            if (saved != null) {
                onMediaSaved(saved.first, saved.second, false, saved.third)
            } else {
                onStatusMessage("Error procesando foto")
            }
        }
    }

    private fun tryFinalizeRaw() {
        val image = pendingRawImage ?: return
        val result = pendingRawResult ?: return
        val chars = currentCharacteristics ?: return

        pendingRawImage = null
        pendingRawResult = null

        try {
            val name = "ICAM_${timestamp()}.dng"
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, name)
                put(MediaStore.Images.Media.MIME_TYPE, "image/x-adobe-dng")
                put(MediaStore.Images.Media.RELATIVE_PATH, "DCIM/iCam")
            }
            val uri = context.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            if (uri != null) {
                context.contentResolver.openOutputStream(uri)?.use { out ->
                    DngCreator(chars, result).use { dng -> dng.writeImage(out, image) }
                }
                onMediaSaved(uri, "RAW guardado", false, name)
            }
        } catch (e: Exception) {
            onStatusMessage("Error guardando RAW: ${e.message}")
        } finally {
            image.close()
        }
    }

    private fun timestamp(): String = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())

    fun closeCamera() {
        resetMultiCapture()
        try {
            captureSession?.close()
            captureSession = null
            cameraDevice?.close()
            cameraDevice = null
            imageReader?.close()
            imageReader = null
        } catch (_: Exception) {}
    }
}