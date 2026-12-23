package com.icam.app.camera

import android.annotation.SuppressLint
import android.content.ContentValues
import android.content.Context
import android.graphics.ImageFormat
import android.graphics.Rect
import android.graphics.SurfaceTexture
import android.hardware.camera2.*
import android.hardware.camera2.params.MeteringRectangle
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.media.Image
import android.media.ImageReader
import android.net.Uri
import android.os.Handler
import android.os.HandlerThread
import android.provider.MediaStore
import android.util.Range
import android.util.Size
import android.view.Surface
import android.view.TextureView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.roundToInt

class Camera2Engine(
    private val context: Context,
    private val onPhotoSaved: (Uri, String) -> Unit,
    private val onStatusMessage: (String) -> Unit
) {
    private val cameraManager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
    private var backgroundThread: HandlerThread? = null
    private var backgroundHandler: Handler? = null
    private val sessionExecutor = Executors.newSingleThreadExecutor()

    private var cameraDevice: CameraDevice? = null
    private var captureSession: CameraCaptureSession? = null
    private var previewRequestBuilder: CaptureRequest.Builder? = null
    private var imageReader: ImageReader? = null
    private var textureView: TextureView? = null

    var mainCameraId: String = "0"
        private set
    var ultraWideCameraId: String? = null
        private set
    var frontCameraId: String? = null
        private set

    private var currentCameraId: String = "0"
    private var currentCharacteristics: CameraCharacteristics? = null
    private var activeFormat: CaptureFormat = CaptureFormat.HEIF
    private var activeResolution: PhotoResolution = PhotoResolution.MP12
    private var activeImageFormat: Int = ImageFormat.JPEG
    private var currentZoomRatio: Float = 1.0f
    private var currentEvSteps: Int = 0
    private var currentFlashMode: FlashMode = FlashMode.OFF
    private var aeAfLocked: Boolean = false

    // Synchronized RAW capture pairing
    private val rawLock = Any()
    private var pendingRawImage: Image? = null
    private var pendingRawResult: TotalCaptureResult? = null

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

    fun start() {
        if (backgroundThread == null) {
            backgroundThread = HandlerThread("iCamCameraThread").also { it.start() }
            backgroundHandler = Handler(backgroundThread!!.looper)
        }
    }

    fun stop() {
        closeCamera()
        backgroundThread?.quitSafely()
        try {
            backgroundThread?.join()
        } catch (_: InterruptedException) {}
        backgroundThread = null
        backgroundHandler = null
    }

    @SuppressLint("MissingPermission")
    fun openCamera(
        view: TextureView,
        lens: LensChoice,
        format: CaptureFormat,
        resolution: PhotoResolution,
        flash: FlashMode
    ) {
        textureView = view
        activeFormat = format
        activeResolution = resolution
        currentFlashMode = flash
        aeAfLocked = false

        val targetId = when (lens) {
            LensChoice.ULTRA_WIDE -> ultraWideCameraId ?: mainCameraId
            LensChoice.FRONT -> frontCameraId ?: mainCameraId
            LensChoice.MAIN, LensChoice.TELE_2X -> mainCameraId
        }
        currentCameraId = targetId
        currentZoomRatio = if (lens == LensChoice.TELE_2X) 2.0f else 1.0f

        closeCamera()
        start()

        try {
            currentCharacteristics = cameraManager.getCameraCharacteristics(targetId)
            cameraManager.openCamera(targetId, object : CameraDevice.StateCallback() {
                override fun onOpened(camera: CameraDevice) {
                    cameraDevice = camera
                    createSession()
                }

                override fun onDisconnected(camera: CameraDevice) {
                    camera.close()
                    cameraDevice = null
                }

                override fun onError(camera: CameraDevice, error: Int) {
                    camera.close()
                    cameraDevice = null
                    onStatusMessage("Error de cámara ($error)")
                }
            }, backgroundHandler)
        } catch (e: Exception) {
            onStatusMessage("No se pudo abrir cámara: ${e.message}")
        }
    }

    private fun createSession() {
        val device = cameraDevice ?: return
        val tv = textureView ?: return
        val chars = currentCharacteristics ?: return
        val st = tv.surfaceTexture ?: return
        val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP) ?: return

        val previewSizes = map.getOutputSizes(SurfaceTexture::class.java)
        val previewSize = chooseOptimalPreviewSize(previewSizes, 1440, 1080)
        st.setDefaultBufferSize(previewSize.width, previewSize.height)
        val previewSurface = Surface(st)

        // Pick output format & max resolution
        val (imgFmt, captureSize) = resolveFormatAndSize(map, activeFormat, activeResolution)
        activeImageFormat = imgFmt

        imageReader?.close()
        imageReader = ImageReader.newInstance(captureSize.width, captureSize.height, imgFmt, 2).apply {
            setOnImageAvailableListener({ reader ->
                val image = reader.acquireLatestImage() ?: return@setOnImageAvailableListener
                if (activeImageFormat == ImageFormat.RAW_SENSOR) {
                    synchronized(rawLock) {
                        pendingRawImage?.close()
                        pendingRawImage = image
                        tryFinalizeRaw()
                    }
                } else {
                    saveEncodedImage(image, activeImageFormat == ImageFormat.HEIC)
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
                        previewRequestBuilder = device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                            addTarget(previewSurface)
                            applyCommonParameters(this)
                        }
                        session.setRepeatingRequest(previewRequestBuilder!!.build(), null, backgroundHandler)
                    } catch (e: Exception) {
                        onStatusMessage("Error iniciando visor: ${e.message}")
                    }
                }

                override fun onConfigureFailed(session: CameraCaptureSession) {
                    onStatusMessage("Configuración de sensor no soportada, cambiando a JPEG")
                    if (activeFormat != CaptureFormat.JPEG) {
                        activeFormat = CaptureFormat.JPEG
                        createSession()
                    }
                }
            }
        )

        try {
            device.createCaptureSession(sessionConfig)
        } catch (e: Exception) {
            onStatusMessage("Error creando sesión: ${e.message}")
        }
    }

    private fun resolveFormatAndSize(
        map: android.hardware.camera2.params.StreamConfigurationMap,
        requested: CaptureFormat,
        res: PhotoResolution
    ): Pair<Int, Size> {
        if (requested == CaptureFormat.RAW && map.isOutputSupportedFor(ImageFormat.RAW_SENSOR)) {
            val rawSizes = map.getOutputSizes(ImageFormat.RAW_SENSOR)
            if (!rawSizes.isNullOrEmpty()) {
                val maxRaw = rawSizes.maxBy { it.width.toLong() * it.height.toLong() }
                return ImageFormat.RAW_SENSOR to maxRaw
            }
        }

        if (requested == CaptureFormat.HEIF && map.isOutputSupportedFor(ImageFormat.HEIC)) {
            val heicSizes = map.getOutputSizes(ImageFormat.HEIC)
            if (!heicSizes.isNullOrEmpty()) {
                return ImageFormat.HEIC to pickResolutionSize(heicSizes, res)
            }
        }

        val jpegSizes = map.getOutputSizes(ImageFormat.JPEG)
        val chosen = if (!jpegSizes.isNullOrEmpty()) {
            pickResolutionSize(jpegSizes, res)
        } else {
            Size(4000, 3000)
        }
        return ImageFormat.JPEG to chosen
    }

    private fun pickResolutionSize(sizes: Array<Size>, res: PhotoResolution): Size {
        val sorted = sizes.sortedByDescending { it.width.toLong() * it.height.toLong() }
        return if (res == PhotoResolution.MP50) {
            sorted.first()
        } else {
            // Prefer ~12MP 4:3 binned readout for fastest, cleanest dynamic range
            sorted.firstOrNull {
                val mp = (it.width.toLong() * it.height.toLong()) / 1_000_000.0
                mp in 10.0..14.0
            } ?: sorted.first()
        }
    }

    private fun chooseOptimalPreviewSize(sizes: Array<Size>, targetW: Int, targetH: Int): Size {
        val targetRatio = targetW.toFloat() / targetH.toFloat()
        return sizes
            .filter { it.width <= 1920 && it.height <= 1440 }
            .minByOrNull { abs((it.width.toFloat() / it.height.toFloat()) - targetRatio) * 1000 + abs(it.width - targetW) }
            ?: sizes.first()
    }

    private fun applyCommonParameters(builder: CaptureRequest.Builder) {
        builder.set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
        builder.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
        builder.set(CaptureRequest.CONTROL_AWB_MODE, CaptureRequest.CONTROL_AWB_MODE_AUTO)

        // Maximize detail without Motorola's over-sharpened watercolor artifacts
        builder.set(CaptureRequest.EDGE_MODE, CaptureRequest.EDGE_MODE_HIGH_QUALITY)
        builder.set(CaptureRequest.NOISE_REDUCTION_MODE, CaptureRequest.NOISE_REDUCTION_MODE_HIGH_QUALITY)
        builder.set(CaptureRequest.COLOR_CORRECTION_MODE, CaptureRequest.COLOR_CORRECTION_MODE_HIGH_QUALITY)
        builder.set(CaptureRequest.TONEMAP_MODE, CaptureRequest.TONEMAP_MODE_HIGH_QUALITY)

        val aeMode = when (currentFlashMode) {
            FlashMode.OFF -> CaptureRequest.CONTROL_AE_MODE_ON
            FlashMode.AUTO -> CaptureRequest.CONTROL_AE_MODE_ON_AUTO_FLASH
            FlashMode.ON -> CaptureRequest.CONTROL_AE_MODE_ON_ALWAYS_FLASH
        }
        builder.set(CaptureRequest.CONTROL_AE_MODE, aeMode)
        builder.set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, currentEvSteps)
        builder.set(CaptureRequest.CONTROL_AE_LOCK, aeAfLocked)

        val zoomRange: Range<Float>? = currentCharacteristics?.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE)
        val clampedZoom = if (zoomRange != null) {
            currentZoomRatio.coerceIn(zoomRange.lower, zoomRange.upper)
        } else {
            currentZoomRatio.coerceAtLeast(1.0f)
        }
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
            session.setRepeatingRequest(builder.build(), null, backgroundHandler)
        } catch (_: Exception) {}
    }

    fun setExposureBias(evFloat: Float) {
        val chars = currentCharacteristics ?: return
        val range = chars.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE) ?: return
        val step = chars.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_STEP)?.toFloat() ?: 0.333f
        currentEvSteps = (evFloat / step).roundToInt().coerceIn(range.lower, range.upper)
        val builder = previewRequestBuilder ?: return
        val session = captureSession ?: return
        try {
            builder.set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, currentEvSteps)
            session.setRepeatingRequest(builder.build(), null, backgroundHandler)
        } catch (_: Exception) {}
    }

    fun setFlashMode(mode: FlashMode) {
        currentFlashMode = mode
        val builder = previewRequestBuilder ?: return
        val session = captureSession ?: return
        applyCommonParameters(builder)
        try {
            session.setRepeatingRequest(builder.build(), null, backgroundHandler)
        } catch (_: Exception) {}
    }

    fun focusAt(normX: Float, normY: Float, lock: Boolean) {
        val chars = currentCharacteristics ?: return
        val sensorArray: Rect = chars.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE) ?: return
        val builder = previewRequestBuilder ?: return
        val session = captureSession ?: return

        aeAfLocked = lock

        // Map portrait normalized touch to landscape sensor coordinates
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
            builder.set(CaptureRequest.CONTROL_AE_LOCK, lock)
            session.capture(builder.build(), null, backgroundHandler)

            builder.set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_IDLE)
            if (!lock) {
                builder.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
            }
            session.setRepeatingRequest(builder.build(), null, backgroundHandler)
        } catch (_: Exception) {}
    }

    fun unlockAeAf() {
        aeAfLocked = false
        val builder = previewRequestBuilder ?: return
        val session = captureSession ?: return
        try {
            builder.set(CaptureRequest.CONTROL_AE_LOCK, false)
            builder.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
            session.setRepeatingRequest(builder.build(), null, backgroundHandler)
        } catch (_: Exception) {}
    }

    fun capturePhoto() {
        val device = cameraDevice ?: return
        val session = captureSession ?: return
        val reader = imageReader ?: return
        val chars = currentCharacteristics ?: return

        try {
            val captureBuilder = device.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE).apply {
                addTarget(reader.surface)
                applyCommonParameters(this)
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
                    DngCreator(chars, result).use { dng ->
                        dng.writeImage(out, image)
                    }
                }
                onPhotoSaved(uri, "RAW guardado")
            }
        } catch (e: Exception) {
            onStatusMessage("Error guardando RAW: ${e.message}")
        } finally {
            image.close()
        }
    }

    private fun saveEncodedImage(image: Image, isHeif: Boolean) {
        try {
            val buffer = image.planes[0].buffer
            val bytes = ByteArray(buffer.remaining())
            buffer.get(bytes)

            val ext = if (isHeif) "heic" else "jpg"
            val mime = if (isHeif) "image/heic" else "image/jpeg"
            val name = "ICAM_${timestamp()}.$ext"

            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, name)
                put(MediaStore.Images.Media.MIME_TYPE, mime)
                put(MediaStore.Images.Media.RELATIVE_PATH, "DCIM/iCam")
            }
            val uri = context.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            if (uri != null) {
                context.contentResolver.openOutputStream(uri)?.use { it.write(bytes) }
                onPhotoSaved(uri, if (isHeif) "HEIF guardado" else "Foto guardada")
            }
        } catch (e: Exception) {
            onStatusMessage("Error guardando foto: ${e.message}")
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
