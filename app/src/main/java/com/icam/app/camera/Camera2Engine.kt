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
import com.icam.app.data.CinematicMetadataStore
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

class Camera2Engine(
    private val context: Context,
    private val onMediaSaved: (Uri, String, Boolean) -> Unit,
    private val onStatusMessage: (String) -> Unit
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

    // Cinematic Mode Pro runtime parameters
    private var cineResolution: CinematicResolution = CinematicResolution.UHD_4K
    private var cineFps: CinematicFps = CinematicFps.FPS_24
    private var cineFStop: Float = 2.8f
    private var cineShutter: ShutterPreset = ShutterPreset.AUTO
    private var cineWhiteBalance: WhiteBalancePreset = WhiteBalancePreset.AUTO
    private var cineLogEnabled: Boolean = false

    // Baseline AE metering for smooth manual shutter ISO compensation
    @Volatile private var lastAutoIso: Int = 200
    @Volatile private var lastAutoExposureNs: Long = 16_666_667L

    // Live Cinematic focus keyframe timeline
    private val cineKfLock = Any()
    private var recordingStartElapsedMs: Long = 0L
    private val recordedKeyframes = mutableListOf<CinematicFocusKeyframe>()
    private var lastCineFocusTarget: FocusTargetType = FocusTargetType.SUBJECT
    private var lastCineFocusX: Float = 0.5f
    private var lastCineFocusY: Float = 0.45f
    private var lastCineFaceId: Int? = null
    private var lastCineLocked: Boolean = false

    private var currentZoomRatio: Float = 1.0f
    private var currentEvFloat: Float = 0.0f
    private var currentEvSteps: Int = 0
    private var currentFlashMode: FlashMode = FlashMode.OFF
    private var aeAfLocked: Boolean = false
    private var isRecordingVideo: Boolean = false

    private val rawLock = Any()
    private var pendingRawImage: Image? = null
    private var pendingRawResult: TotalCaptureResult? = null

    private val previewCaptureCallback = object : CameraCaptureSession.CaptureCallback() {
        override fun onCaptureCompleted(
            session: CameraCaptureSession,
            request: CaptureRequest,
            result: TotalCaptureResult
        ) {
            if (currentMode != CameraMode.CINEMATIC || cineShutter == ShutterPreset.AUTO) {
                result.get(CaptureResult.SENSOR_SENSITIVITY)?.let { if (it > 0) lastAutoIso = it }
                result.get(CaptureResult.SENSOR_EXPOSURE_TIME)?.let { if (it > 0L) lastAutoExposureNs = it }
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
        fStop: Float,
        shutter: ShutterPreset,
        whiteBalance: WhiteBalancePreset,
        logEnabled: Boolean
    ) {
        cineResolution = resolution
        cineFps = fps
        cineFStop = fStop
        cineShutter = shutter
        cineWhiteBalance = whiteBalance
        cineLogEnabled = logEnabled
        refreshRepeatingRequest()
    }

    private fun refreshRepeatingRequest() {
        val builder = previewRequestBuilder ?: return
        val session = captureSession ?: return
        try {
            applyCommonParameters(builder, forVideo = isVideoMode())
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
        isFrontActive = (lens == LensChoice.FRONT)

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
                    onStatusMessage("Error de cÃ¡mara ($error)")
                }
            }, backgroundHandler)
        } catch (e: Exception) {
            onStatusMessage("No se pudo abrir cÃ¡mara: ${e.message}")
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
        imageReader = ImageReader.newInstance(captureSize.width, captureSize.height, imgFmt, 3).apply {
            setOnImageAvailableListener({ reader ->
                val image = reader.acquireLatestImage() ?: return@setOnImageAvailableListener
                if (activeImageFormat == ImageFormat.RAW_SENSOR) {
                    synchronized(rawLock) {
                        pendingRawImage?.close()
                        pendingRawImage = image
                        tryFinalizeRaw()
                    }
                } else {
                    handleCapturedPhoto(image)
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
            onStatusMessage("Error creando sesiÃ³n: ${e.message}")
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
        // Invert scene illuminant color to balance gains relative to green channel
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
            if (forVideo) CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO
            else CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE
        )

        // Manual White Balance (Kelvin) in Cinematic Mode vs Auto WB
        if (isCinematic && cineWhiteBalance.kelvin != null) {
            builder.set(CaptureRequest.CONTROL_AWB_MODE, CaptureRequest.CONTROL_AWB_MODE_OFF)
            builder.set(CaptureRequest.COLOR_CORRECTION_MODE, CaptureRequest.COLOR_CORRECTION_MODE_TRANSFORM_MATRIX)
            builder.set(CaptureRequest.COLOR_CORRECTION_GAINS, kelvinToRggbGains(cineWhiteBalance.kelvin!!))
        } else {
            builder.set(CaptureRequest.CONTROL_AWB_MODE, CaptureRequest.CONTROL_AWB_MODE_AUTO)
            builder.set(CaptureRequest.COLOR_CORRECTION_MODE, CaptureRequest.COLOR_CORRECTION_MODE_HIGH_QUALITY)
            builder.set(CaptureRequest.CONTROL_AWB_LOCK, forVideo && settings.lockWhiteBalance && isRecordingVideo)
        }

        // Lens Distortion Correction
        val distModes = chars?.get(CameraCharacteristics.DISTORTION_CORRECTION_AVAILABLE_MODES)
        if (distModes != null) {
            val mode = if (settings.lensCorrection && distModes.contains(CaptureRequest.DISTORTION_CORRECTION_MODE_HIGH_QUALITY)) {
                CaptureRequest.DISTORTION_CORRECTION_MODE_HIGH_QUALITY
            } else {
                CaptureRequest.DISTORTION_CORRECTION_MODE_OFF
            }
            builder.set(CaptureRequest.DISTORTION_CORRECTION_MODE, mode)
        }

        // Log Flat Tonemap Curve vs High Quality
        val tonemapModes = chars?.get(CameraCharacteristics.TONEMAP_AVAILABLE_TONE_MAP_MODES)
        if (forVideo && useLog && tonemapModes?.contains(CaptureRequest.TONEMAP_MODE_CONTRAST_CURVE) == true) {
            val logCurvePts = floatArrayOf(
                0.00f, 0.06f,
                0.05f, 0.22f,
                0.15f, 0.38f,
                0.30f, 0.54f,
                0.55f, 0.72f,
                0.80f, 0.86f,
                1.00f, 0.95f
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

        // Manual Shutter Speed in Cinematic Mode (with auto-matched ISO + EV compensation)
        val manualExposureNs = if (isCinematic) cineShutter.exposureNs else null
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
                if (currentFlashMode == FlashMode.ON) {
                    builder.set(CaptureRequest.FLASH_MODE, CaptureRequest.FLASH_MODE_TORCH)
                } else {
                    builder.set(CaptureRequest.FLASH_MODE, CaptureRequest.FLASH_MODE_OFF)
                }
            } else {
                val aeMode = when (currentFlashMode) {
                    FlashMode.OFF -> CaptureRequest.CONTROL_AE_MODE_ON
                    FlashMode.AUTO -> CaptureRequest.CONTROL_AE_MODE_ON_AUTO_FLASH
                    FlashMode.ON -> CaptureRequest.CONTROL_AE_MODE_ON_ALWAYS_FLASH
                }
                builder.set(CaptureRequest.CONTROL_AE_MODE, aeMode)
            }
            builder.set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, currentEvSteps)
            builder.set(CaptureRequest.CONTROL_AE_LOCK, aeAfLocked)
        }

        if (forVideo) {
            builder.set(
                CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE,
                if (settings.enhancedStabilization) CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_ON
                else CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_OFF
            )
            builder.set(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE, CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_ON)

            val fpsRanges = chars?.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)
            val desiredFps = when (currentMode) {
                CameraMode.SLO_MO -> 60
                CameraMode.TIME_LAPSE -> 30
                CameraMode.CINEMATIC -> cineFps.fps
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

    fun lockForPanorama(lock: Boolean) {
        val builder = previewRequestBuilder ?: return
        val session = captureSession ?: return
        try {
            builder.set(CaptureRequest.CONTROL_AE_LOCK, lock)
            builder.set(CaptureRequest.CONTROL_AWB_LOCK, lock)
            session.setRepeatingRequest(builder.build(), previewCaptureCallback, backgroundHandler)
        } catch (_: Exception) {}
    }

    /**
     * Moves optical focus on LYT-700C and logs a Rack Focus keyframe when recording in Cinematic Mode.
     */
    fun recordCinematicFocusKeyframe(
        targetType: FocusTargetType,
        focusX: Float,
        focusY: Float,
        faceId: Int? = null,
        isLocked: Boolean = false,
        isUserCreated: Boolean = true
    ) {
        lastCineFocusTarget = targetType
        lastCineFocusX = focusX
        lastCineFocusY = focusY
        lastCineFaceId = faceId
        lastCineLocked = isLocked

        focusAt(focusX, focusY, lock = isLocked)

        if (isRecordingVideo && currentMode == CameraMode.CINEMATIC) {
            val timeMs = (SystemClock.elapsedRealtime() - recordingStartElapsedMs).coerceAtLeast(0L)
            val kf = CinematicFocusKeyframe(
                timeMs = timeMs,
                targetType = targetType,
                focusX = focusX,
                focusY = focusY,
                faceId = faceId,
                isLocked = isLocked,
                isUserCreated = isUserCreated
            )
            synchronized(cineKfLock) {
                val merged = CinematicMetadataStore.addOrReplaceKeyframe(recordedKeyframes, kf)
                recordedKeyframes.clear()
                recordedKeyframes.addAll(merged)
            }
        }
    }

    fun focusAt(normX: Float, normY: Float, lock: Boolean) {
        val chars = currentCharacteristics ?: return
        val sensorArray: Rect = chars.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE) ?: return
        val builder = previewRequestBuilder ?: return
        val session = captureSession ?: return

        aeAfLocked = lock
        val cx = (normY.coerceIn(0.05f, 0.95f) * sensorArray.width()).toInt()
        val cy = ((1f - normX.coerceIn(0.05f, 0.95f)) * sensorArray.height()).toInt()
        val halfSize = (sensorArray.width() * 0.08f).toInt()
        val rect = Rect(
            (cx - halfSize).coerceAtLeast(0),
            (cy - halfSize).coerceAtLeast(0),
            (cx + halfSize).coerceAtMost(sensorArray.width()),
            (cy + halfSize).coerceAtMost(sensorArray.height())
        )
        val metering = arrayOf(MeteringRectangle(rect, MeteringRectangle.METERING_WEIGHT_MAX - 1))

        try {
            builder.set(CaptureRequest.CONTROL_AF_REGIONS, metering)
            builder.set(CaptureRequest.CONTROL_AE_REGIONS, metering)
            builder.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_AUTO)
            builder.set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_START)
            if (currentMode != CameraMode.CINEMATIC || cineShutter == ShutterPreset.AUTO) {
                builder.set(CaptureRequest.CONTROL_AE_LOCK, lock)
            }
            session.capture(builder.build(), null, backgroundHandler)

            builder.set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_IDLE)
            if (!lock) {
                builder.set(
                    CaptureRequest.CONTROL_AF_MODE,
                    if (isVideoMode()) CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO
                    else CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE
                )
            }
            session.setRepeatingRequest(builder.build(), previewCaptureCallback, backgroundHandler)
        } catch (_: Exception) {}
    }

    fun unlockAeAf() {
        aeAfLocked = false
        val builder = previewRequestBuilder ?: return
        val session = captureSession ?: return
        try {
            builder.set(CaptureRequest.CONTROL_AE_LOCK, false)
            builder.set(
                CaptureRequest.CONTROL_AF_MODE,
                if (isVideoMode()) CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO
                else CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE
            )
            session.setRepeatingRequest(builder.build(), previewCaptureCallback, backgroundHandler)
        } catch (_: Exception) {}
    }

    fun capturePhoto() {
        val device = cameraDevice ?: return
        val session = captureSession ?: return
        val reader = imageReader ?: return
        val chars = currentCharacteristics ?: return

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

    fun startRecording(onStarted: () -> Unit, onFailed: (String) -> Unit) {
        val device = cameraDevice ?: return onFailed("CÃ¡mara no lista")
        val tv = textureView ?: return onFailed("Visor no listo")
        val st = tv.surfaceTexture ?: return onFailed("Superficie no lista")
        val chars = currentCharacteristics ?: return onFailed("Sensor no listo")

        val hasAudioPerm = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        val includeAudio = (currentMode == CameraMode.VIDEO || currentMode == CameraMode.CINEMATIC) && hasAudioPerm

        val (vidW, vidH, vidFps) = when (currentMode) {
            CameraMode.SLO_MO -> Triple(1920, 1080, 60)
            CameraMode.TIME_LAPSE -> Triple(1920, 1080, 30)
            CameraMode.CINEMATIC -> Triple(cineResolution.width, cineResolution.height, cineFps.fps)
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

            val isLogActive = (currentMode == CameraMode.VIDEO && settings.proResLogMode) ||
                (currentMode == CameraMode.CINEMATIC && cineLogEnabled)
            val bitrate = when {
                chosenSize.width >= 3840 && isLogActive -> 65_000_000
                chosenSize.width >= 3840 -> 50_000_000
                else -> 22_000_000
            }
            recorder.setVideoEncodingBitRate(bitrate)
            recorder.setVideoFrameRate(if (currentMode == CameraMode.TIME_LAPSE) 30 else vidFps)
            if (currentMode == CameraMode.TIME_LAPSE) {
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
                            recordingStartElapsedMs = SystemClock.elapsedRealtime()
                            if (currentMode == CameraMode.CINEMATIC) {
                                synchronized(cineKfLock) {
                                    recordedKeyframes.clear()
                                    recordedKeyframes.add(
                                        CinematicFocusKeyframe(
                                            timeMs = 0L,
                                            targetType = lastCineFocusTarget,
                                            focusX = lastCineFocusX,
                                            focusY = lastCineFocusY,
                                            faceId = lastCineFaceId,
                                            isLocked = lastCineLocked,
                                            isUserCreated = false
                                        )
                                    )
                                }
                            }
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
                            cleanupRecorder()
                            onFailed("Error iniciando grabaciÃ³n: ${e.message}")
                        }
                    }

                    override fun onConfigureFailed(session: CameraCaptureSession) {
                        cleanupRecorder()
                        onFailed("Calidad no soportada en este lente")
                        createPreviewSession()
                    }
                }
            )
            device.createCaptureSession(config)
        } catch (e: Exception) {
            cleanupRecorder()
            onFailed("No se pudo grabar: ${e.message}")
            createPreviewSession()
        }
    }

    fun stopRecording() {
        if (!isRecordingVideo) return
        isRecordingVideo = false
        val recordedMode = currentMode
        val rawFile = tempVideoFile
        val durationMs = (SystemClock.elapsedRealtime() - recordingStartElapsedMs).coerceAtLeast(500L)
        val snapFStop = cineFStop
        val snapFps = cineFps.fps
        val snapLog = cineLogEnabled
        val snapKeyframes = synchronized(cineKfLock) { recordedKeyframes.toList() }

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
                var slowFile: File? = null
                if (recordedMode == CameraMode.SLO_MO) {
                    val outSlow = File(context.cacheDir, "icam_slomo_${timestamp()}.mp4")
                    if (ImageProcessor.retimeVideoToSlowMotion(rawFile, outSlow)) {
                        finalFile = outSlow
                        slowFile = outSlow
                    }
                }
                val savedPair = copyVideoToGallery(finalFile, recordedMode, snapLog)
                rawFile.delete()
                slowFile?.delete()
                if (savedPair != null) {
                    val (savedUri, clipName) = savedPair
                    if (recordedMode == CameraMode.CINEMATIC) {
                        CinematicMetadataStore.save(
                            context,
                            CinematicClipMetadata(
                                clipName = clipName,
                                cinematicEnabled = true,
                                fStop = snapFStop,
                                fps = snapFps,
                                isLog = snapLog,
                                durationMs = durationMs,
                                keyframes = snapKeyframes
                            )
                        )
                    }
                    val label = when (recordedMode) {
                        CameraMode.SLO_MO -> "CÃ¡m. Lenta guardada"
                        CameraMode.TIME_LAPSE -> "Time-Lapse guardado"
                        CameraMode.CINEMATIC -> "Clip Cine guardado Â· Editable"
                        else -> if (settings.proResLogMode) "Video Log guardado" else "Video guardado"
                    }
                    onMediaSaved(savedUri, label, true)
                }
            }
        }
    }

    private fun copyVideoToGallery(file: File, mode: CameraMode, isCineLog: Boolean): Pair<Uri, String>? {
        return try {
            val prefix = when (mode) {
                CameraMode.SLO_MO -> "ICAM_SLOMO"
                CameraMode.TIME_LAPSE -> "ICAM_TIMELAPSE"
                CameraMode.CINEMATIC -> if (isCineLog) "ICAM_CINE_LOG" else "ICAM_CINE"
                else -> if (settings.proResLogMode) "ICAM_LOG" else "ICAM_VID"
            }
            val displayName = "${prefix}_${timestamp()}.mp4"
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

    private fun handleCapturedPhoto(image: Image) {
        val buffer = image.planes[0].buffer
        val bytes = ByteArray(buffer.remaining())
        buffer.get(bytes)
        image.close()

        val fmt = activeFormat
        val aspect = if (isRecordingVideo) AspectRatioMode.RATIO_16_9 else activeAspectRatio
        val style = activeStyle
        val tone = activeStyleTone
        val color = activeStyleColor
        val palette = activeStylePalette
        val front = isFrontActive
        val mirror = settings.mirrorFrontCamera
        val portrait = (currentMode == CameraMode.PORTRAIT)
        val fStop = activePortraitFStop
        val lighting = activePortraitLighting

        processingExecutor.execute {
            val saved = ImageProcessor.processAndSavePhoto(
                context = context,
                rawBytes = bytes,
                format = fmt,
                aspectRatio = aspect,
                style = style,
                styleTone = tone,
                styleColor = color,
                stylePalette = palette,
                isFrontCamera = front,
                mirrorFront = mirror,
                isPortrait = portrait,
                portraitFStop = fStop,
                portraitLighting = lighting
            )
            if (saved != null) {
                onMediaSaved(saved.first, saved.second, false)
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
                onMediaSaved(uri, "RAW guardado", false)
            }
        } catch (e: Exception) {
            onStatusMessage("Error guardando RAW: ${e.message}")
        } finally {
            image.close()
        }
    }

    private fun timestamp(): String = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())

    fun closeCamera() {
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