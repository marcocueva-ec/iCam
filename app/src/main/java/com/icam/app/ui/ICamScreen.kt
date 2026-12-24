package com.icam.app.ui

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.util.Size
import android.view.TextureView
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.Icon
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.icam.app.camera.*
import com.icam.app.data.LivePhotoStore
import com.icam.app.data.SettingsRepository
import com.icam.app.processing.CinematicEngine
import com.icam.app.processing.ImageProcessor
import com.icam.app.processing.OpticalBokehEngine
import com.icam.app.utils.LevelAndGyroSensor
import com.icam.app.utils.SoundAndHaptics
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.ArrayDeque
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.roundToInt

private val AppleYellow = Color(0xFFFFD60A)
private val AppleRed = Color(0xFFFF3B30)
private val GlassBg = Color(0x661C1C1E)
private val GlassBorder = Color(0x44FFFFFF)

@Composable
fun ICamScreen(volumeTrigger: Int, burstTrigger: Int) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val soundAndHaptics = remember { SoundAndHaptics(context) }
    val settingsRepo = remember { SettingsRepository(context) }
    val gpuBokehController = remember { OpticalBokehEngine.LiveGpuBokehController() }

    var settings by remember { mutableStateOf(settingsRepo.load()) }
    var showSettingsScreen by remember { mutableStateOf(false) }
    var showGalleryScreen by remember { mutableStateOf(false) }

    var uiState by remember {
        val s = settings
        val initMode = if (s.preserveCameraMode) s.lastMode else CameraMode.PHOTO
        val initFmt = if (s.preserveProRaw) s.lastFormat else s.defaultFormat
        val initRes = if (s.preserveProRaw) s.lastResolution else s.defaultResolution
        val initStyle = if (s.preserveStyle) s.lastStyle else PhotographicStyle.STANDARD
        val initTone = if (s.preserveStyle) s.lastTone else 0f
        val initColor = if (s.preserveStyle) s.lastColor else 0f
        val initPal = if (s.preserveStyle) s.lastPalette else 0.75f
        val initEv = if (s.preserveExposure) s.lastEvBias else 0f
        mutableStateOf(
            CameraUiState(
                mode = initMode,
                format = initFmt,
                resolution = initRes,
                videoQuality = s.videoQuality,
                activeFusionFocal = s.defaultFusionFocal,
                zoomDisplay = s.defaultFusionFocal.zoom,
                style = initStyle,
                styleTone = initTone,
                styleColor = initColor,
                stylePalette = initPal,
                evBias = initEv,
                livePhotoActive = s.livePhotosEnabled,
                nightMode = if (s.nightModeAuto) NightModeSetting.AUTO else NightModeSetting.OFF
            )
        )
    }

    var lastThumb by remember { mutableStateOf<Bitmap?>(null) }
    var textureViewRef by remember { mutableStateOf<TextureView?>(null) }

    var isTransitioning by remember { mutableStateOf(false) }
    var showShutterFlash by remember { mutableStateOf(false) }
    var flipAnimTarget by remember { mutableFloatStateOf(0f) }

    var showFormatTray by remember { mutableStateOf(false) }
    var showQuickMenu by remember { mutableStateOf(false) }
    var showStylesTray by remember { mutableStateOf(false) }
    var showCineProTray by remember { mutableStateOf(false) }
    var showNightTray by remember { mutableStateOf(false) }
    var showZoomWheel by remember { mutableStateOf(false) }

    var focusPoint by remember { mutableStateOf<Offset?>(null) }
    var viewfinderSize by remember { mutableStateOf(IntSize.Zero) }
    var countdownSeconds by remember { mutableIntStateOf(0) }

    // Orientation, Horizon Leveler & Zenith Dual Crosshair
    var tiltDegrees by remember { mutableFloatStateOf(0f) }
    var targetIconRotation by remember { mutableFloatStateOf(0f) }
    var isTopDownZenith by remember { mutableStateOf(false) }
    var zenithDx by remember { mutableFloatStateOf(0f) }
    var zenithDy by remember { mutableFloatStateOf(0f) }

    // Live GPU Optical Depth Matte (60fps AGSL shader input) + Face Tracking
    var trackedFaces by remember { mutableStateOf<List<TrackedFace>>(emptyList()) }
    var liveDepthMask by remember { mutableStateOf<Bitmap?>(null) }
    var liveHasSubject by remember { mutableStateOf(false) }
    var lastTrackedOpticalX by remember { mutableFloatStateOf(0.5f) }
    var lastTrackedOpticalY by remember { mutableFloatStateOf(0.45f) }

    // Live Photo rolling frame ring buffer
    val liveRingBuffer = remember { ArrayDeque<Bitmap>() }
    val liveRingLock = remember { Any() }

    var isBurstGestureActive by remember { mutableStateOf(false) }

    val panoSlices = remember { mutableStateListOf<Bitmap>() }
    var panoYawAccum by remember { mutableFloatStateOf(0f) }
    var panoNextCaptureYaw by remember { mutableFloatStateOf(0f) }

    val engine = remember {
        Camera2Engine(
            context = context,
            onMediaSaved = { uri, msg, isVideo, savedName ->
                scope.launch {
                    lastThumb = withContext(Dispatchers.IO) {
                        try { context.contentResolver.loadThumbnail(uri, Size(180, 180), null) } catch (_: Exception) { null }
                    }
                    if (!isVideo && uiState.livePhotoActive && savedName != null &&
                        uiState.mode == CameraMode.PHOTO && !savedName.endsWith(".dng", ignoreCase = true)
                    ) {
                        val snapshotFrames = synchronized(liveRingLock) {
                            liveRingBuffer.map { it.copy(Bitmap.Config.ARGB_8888, false) }
                        }
                        if (snapshotFrames.size >= 3) {
                            withContext(Dispatchers.IO) {
                                LivePhotoStore.saveFrames(context, savedName, snapshotFrames)
                                snapshotFrames.forEach { it.recycle() }
                            }
                        } else {
                            snapshotFrames.forEach { it.recycle() }
                        }
                    }
                    uiState = uiState.copy(isProcessing = false, isCapturingNight = false, statusToast = msg)
                    delay(1400)
                    uiState = uiState.copy(statusToast = null)
                }
            },
            onStatusMessage = { msg ->
                scope.launch {
                    uiState = uiState.copy(isProcessing = false, isCapturingNight = false, statusToast = msg)
                    delay(2000)
                    uiState = uiState.copy(statusToast = null)
                }
            },
            onLowLightChanged = { lowLight ->
                scope.launch {
                    uiState = uiState.copy(isLowLightDetected = lowLight)
                }
            }
        )
    }

    LaunchedEffect(
        uiState.mode, uiState.format, uiState.resolution,
        uiState.style, uiState.styleTone, uiState.styleColor, uiState.stylePalette, uiState.evBias
    ) {
        val updated = settings.copy(
            lastMode = uiState.mode,
            lastFormat = uiState.format,
            lastResolution = uiState.resolution,
            lastStyle = uiState.style,
            lastTone = uiState.styleTone,
            lastColor = uiState.styleColor,
            lastPalette = uiState.stylePalette,
            lastEvBias = uiState.evBias
        )
        settings = updated
        settingsRepo.save(updated)
    }

    fun finishPanorama() {
        if (!uiState.isCapturingPano) return
        engine.lockForPanorama(false)
        val captured = panoSlices.toList()
        panoSlices.clear()
        uiState = uiState.copy(isCapturingPano = false, panoProgress = 0f, isProcessing = true, statusToast = "Uniendo panor\u00E1mica...")
        soundAndHaptics.playVideoChime(isStart = false)

        scope.launch(Dispatchers.Default) {
            val saved = ImageProcessor.stitchAndSavePanorama(
                context = context,
                slices = captured,
                style = uiState.style,
                styleTone = uiState.styleTone,
                styleColor = uiState.styleColor,
                stylePalette = uiState.stylePalette
            )
            captured.forEach { it.recycle() }
            withContext(Dispatchers.Main) {
                if (saved != null) {
                    lastThumb = withContext(Dispatchers.IO) {
                        try { context.contentResolver.loadThumbnail(saved.first, Size(180, 180), null) } catch (_: Exception) { null }
                    }
                    uiState = uiState.copy(isProcessing = false, statusToast = saved.second)
                    delay(1500)
                    uiState = uiState.copy(statusToast = null)
                } else {
                    uiState = uiState.copy(isProcessing = false, statusToast = "Gira un poco m\u00E1s para panor\u00E1mica")
                    delay(1600)
                    uiState = uiState.copy(statusToast = null)
                }
            }
        }
    }

    fun capturePanoSlice() {
        val tv = textureViewRef ?: return
        val bmp = tv.getBitmap(720, 960) ?: return
        panoSlices.add(bmp)
        uiState = uiState.copy(panoProgress = (panoSlices.size / 24f).coerceIn(0f, 1f))
        if (panoSlices.size >= 24) finishPanorama()
    }

    DisposableEffect(Unit) {
        val sensor = LevelAndGyroSensor(
            context = context,
            onTiltChanged = { tiltDegrees = it },
            onYawDelta = { delta ->
                if (uiState.isCapturingPano && delta > 0f) {
                    panoYawAccum += delta
                    if (panoYawAccum >= panoNextCaptureYaw) {
                        panoNextCaptureYaw += 5.0f
                        scope.launch(Dispatchers.Main) { capturePanoSlice() }
                    }
                }
            },
            onIconRotationChanged = { rot -> targetIconRotation = rot },
            onZenithTiltChanged = { topDown, dx, dy ->
                isTopDownZenith = topDown
                zenithDx = dx
                zenithDy = dy
            }
        )
        sensor.start()
        onDispose {
            sensor.stop()
            OpticalBokehEngine.resetLiveTemporalMask()
            synchronized(liveRingLock) {
                while (liveRingBuffer.isNotEmpty()) liveRingBuffer.pollFirst()?.recycle()
            }
            engine.stop()
        }
    }

    val isCinematic = uiState.mode == CameraMode.CINEMATIC
    val isPortraitLive = uiState.mode == CameraMode.PORTRAIT || (uiState.mode == CameraMode.PHOTO && uiState.autoPortraitActive)
    val isVideoFamily = uiState.mode == CameraMode.VIDEO || isCinematic ||
        uiState.mode == CameraMode.SLO_MO || uiState.mode == CameraMode.TIME_LAPSE
    val needsLiveDepthMask = ((isCinematic && settings.liveCinematicBlur) || isPortraitLive) &&
        !showSettingsScreen && !showGalleryScreen

    // 1. Unified Live Depth Matte (GPU AGSL Shader) + Face Tracking Loop
    LaunchedEffect(needsLiveDepthMask, isCinematic, uiState.activeLens, textureViewRef) {
        if (!needsLiveDepthMask) {
            if (!isCinematic) trackedFaces = emptyList()
            liveDepthMask = null
            liveHasSubject = false
            OpticalBokehEngine.resetLiveTemporalMask()
            return@LaunchedEffect
        }
        OpticalBokehEngine.resetLiveTemporalMask()
        while (isActive) {
            val tv = textureViewRef
            if (tv != null && tv.isAvailable && !isTransitioning) {
                val capW = if (isCinematic) 144 else 160
                val capH = if (isCinematic) 256 else 214
                val snap = withContext(Dispatchers.Main) {
                    try { tv.getBitmap(capW, capH) } catch (_: Exception) { null }
                }
                if (snap != null) {
                    val targetNow = uiState.cineFocusTarget
                    val fxNow = uiState.cineFocusX
                    val fyNow = uiState.cineFocusY
                    val lockedId = if (uiState.cineTrackingLocked) uiState.cineLockedFaceId else null

                    val (maskPair, detected) = withContext(Dispatchers.Default) {
                        val depth = OpticalBokehEngine.computeLiveDepthMask(snap)
                        val faces = if (isCinematic) {
                            CinematicEngine.detectFacesFromBitmap(
                                frame = snap,
                                lockedFaceId = lockedId,
                                focusX = fxNow,
                                focusY = fyNow,
                                isFocusOnBackground = targetNow == FocusTargetType.BACKGROUND
                            )
                        } else emptyList()
                        snap.recycle()
                        depth to faces
                    }

                    // Let HWUI/GC safely reclaim previous BitmapShader backing bitmap
                    liveDepthMask = maskPair.first
                    liveHasSubject = maskPair.second

                    if (isCinematic) {
                        trackedFaces = detected
                        val primary = detected.firstOrNull { it.isPrimaryFocus }
                        if (primary != null && uiState.cineFocusTarget == FocusTargetType.SUBJECT && !uiState.cineTrackingLocked) {
                            val dist = hypot(
                                (primary.centerX - lastTrackedOpticalX).toDouble(),
                                (primary.centerY - lastTrackedOpticalY).toDouble()
                            )
                            if (dist > 0.14) {
                                lastTrackedOpticalX = primary.centerX
                                lastTrackedOpticalY = primary.centerY
                                engine.updateContinuousFocusRegion(primary.centerX, primary.centerY)
                            }
                        }
                    }
                }
            }
            delay(95)
        }
    }

    // 1b. Face tracking only when Cinematic Mode is open with Live Blur switched OFF in settings
    LaunchedEffect(isCinematic, settings.liveCinematicBlur, textureViewRef, showSettingsScreen, showGalleryScreen) {
        if (!isCinematic || settings.liveCinematicBlur || showSettingsScreen || showGalleryScreen) return@LaunchedEffect
        while (isActive) {
            val tv = textureViewRef
            if (tv != null && tv.isAvailable && !isTransitioning) {
                val snap = withContext(Dispatchers.Main) {
                    try { tv.getBitmap(160, 284) } catch (_: Exception) { null }
                }
                if (snap != null) {
                    val detected = withContext(Dispatchers.Default) {
                        val res = CinematicEngine.detectFacesFromBitmap(
                            frame = snap,
                            lockedFaceId = if (uiState.cineTrackingLocked) uiState.cineLockedFaceId else null,
                            focusX = uiState.cineFocusX,
                            focusY = uiState.cineFocusY,
                            isFocusOnBackground = uiState.cineFocusTarget == FocusTargetType.BACKGROUND
                        )
                        snap.recycle()
                        res
                    }
                    trackedFaces = detected
                }
            }
            delay(220)
        }
    }

    // 2. Auto-Portrait Detection in PHOTO Mode
    LaunchedEffect(uiState.mode, settings.autoPortraitInPhoto, textureViewRef, showSettingsScreen, showGalleryScreen) {
        if (uiState.mode != CameraMode.PHOTO || !settings.autoPortraitInPhoto || showSettingsScreen || showGalleryScreen) {
            uiState = uiState.copy(autoPortraitDetected = false, autoPortraitActive = false)
            return@LaunchedEffect
        }
        while (isActive) {
            val tv = textureViewRef
            if (tv != null && tv.isAvailable && !uiState.isRecording && !isTransitioning) {
                val snap = withContext(Dispatchers.Main) {
                    try { tv.getBitmap(160, 214) } catch (_: Exception) { null }
                }
                if (snap != null) {
                    val hasFace = withContext(Dispatchers.Default) {
                        val faces = CinematicEngine.detectFacesFromBitmap(snap, null, 0.5f, 0.5f, false)
                        snap.recycle()
                        faces.isNotEmpty()
                    }
                    if (hasFace != uiState.autoPortraitDetected) {
                        uiState = uiState.copy(
                            autoPortraitDetected = hasFace,
                            autoPortraitActive = if (!hasFace) false else uiState.autoPortraitActive
                        )
                    }
                }
            }
            delay(650)
        }
    }

    // 3. Live Photo Ring Buffer Capture Loop
    LaunchedEffect(uiState.mode, uiState.livePhotoActive, textureViewRef, showSettingsScreen, showGalleryScreen) {
        if (uiState.mode != CameraMode.PHOTO || !uiState.livePhotoActive || showSettingsScreen || showGalleryScreen) {
            synchronized(liveRingLock) {
                while (liveRingBuffer.isNotEmpty()) liveRingBuffer.pollFirst()?.recycle()
            }
            return@LaunchedEffect
        }
        while (isActive) {
            val tv = textureViewRef
            if (tv != null && tv.isAvailable && !uiState.isRecording && !isTransitioning) {
                val frame = withContext(Dispatchers.Main) {
                    try { tv.getBitmap(360, 480) } catch (_: Exception) { null }
                }
                if (frame != null) {
                    synchronized(liveRingLock) {
                        liveRingBuffer.addLast(frame)
                        while (liveRingBuffer.size > 10) {
                            liveRingBuffer.pollFirst()?.recycle()
                        }
                    }
                }
            }
            delay(150)
        }
    }

    // 4. Burst Loop while dragging shutter left
    LaunchedEffect(isBurstGestureActive) {
        if (!isBurstGestureActive) {
            if (uiState.burstCount > 0) {
                val total = uiState.burstCount
                uiState = uiState.copy(burstCount = 0, statusToast = "R\u00E1faga ($total fotos)")
                delay(1200)
                uiState = uiState.copy(statusToast = null)
            }
            return@LaunchedEffect
        }
        while (isActive && isBurstGestureActive) {
            soundAndHaptics.tickHaptic()
            engine.capturePhoto(forcePortrait = false, isBurst = true)
            uiState = uiState.copy(burstCount = uiState.burstCount + 1)
            delay(190)
        }
    }

    // Sync Camera2 runtime parameters
    LaunchedEffect(
        settings, uiState.aspectRatio, uiState.style, uiState.styleTone, uiState.styleColor, uiState.stylePalette,
        uiState.portraitFStop, uiState.portraitLighting,
        uiState.cineResolution, uiState.cineFps, uiState.cineFStop, uiState.cineShutter,
        uiState.cineWhiteBalance, uiState.cineLogEnabled
    ) {
        engine.updateRuntimeParams(
            newSettings = settings,
            aspect = uiState.aspectRatio,
            style = uiState.style,
            tone = uiState.styleTone,
            color = uiState.styleColor,
            palette = uiState.stylePalette,
            fStop = uiState.portraitFStop,
            lighting = uiState.portraitLighting
        )
        engine.updateCinematicParams(
            resolution = uiState.cineResolution,
            fps = uiState.cineFps,
            fStop = uiState.cineFStop,
            shutter = uiState.cineShutter,
            whiteBalance = uiState.cineWhiteBalance,
            logEnabled = uiState.cineLogEnabled
        )
    }

    // Apply Chained GPU AGSL Optical Bokeh + Apple Color Science Style directly on the 60fps TextureView!
    LaunchedEffect(
        textureViewRef, viewfinderSize, isTransitioning,
        uiState.mode, uiState.style, uiState.styleTone, uiState.styleColor, uiState.stylePalette,
        settings.proResLogMode, settings.liveCinematicBlur,
        uiState.cineLogEnabled, uiState.cinePreviewLut, uiState.cineFStop,
        uiState.cineFocusTarget, uiState.cineFocusX, uiState.cineFocusY,
        uiState.portraitFStop, uiState.autoPortraitActive,
        liveDepthMask, liveHasSubject
    ) {
        val tv = textureViewRef ?: return@LaunchedEffect
        val showFlatLog = (uiState.mode == CameraMode.VIDEO && settings.proResLogMode) ||
            (isCinematic && uiState.cineLogEnabled && !uiState.cinePreviewLut)
        val previewTone = if (isCinematic && uiState.cineLogEnabled && uiState.cinePreviewLut) -0.18f else uiState.styleTone
        val previewColor = if (isCinematic && uiState.cineLogEnabled && uiState.cinePreviewLut) 0.28f else uiState.styleColor
        val styleMatrix = ImageProcessor.buildStyleColorMatrix(
            style = if (isCinematic && uiState.cineLogEnabled && uiState.cinePreviewLut) PhotographicStyle.STANDARD else uiState.style,
            tone = previewTone,
            color = previewColor,
            palette = uiState.stylePalette,
            isLogPreview = showFlatLog
        )

        val bokehActive = !isTransitioning && ((isCinematic && settings.liveCinematicBlur) || isPortraitLive)
        val activeFStop = if (isCinematic) uiState.cineFStop else uiState.portraitFStop
        val activeTarget = if (isCinematic) uiState.cineFocusTarget else FocusTargetType.SUBJECT
        val activeFx = if (isCinematic) uiState.cineFocusX else 0.5f
        val activeFy = if (isCinematic) uiState.cineFocusY else 0.45f

        gpuBokehController.applyEffect(
            view = tv,
            styleMatrix = styleMatrix,
            bokehEnabled = bokehActive,
            fStop = activeFStop,
            maskBitmap = liveDepthMask,
            hasSubject = liveHasSubject,
            focusTarget = activeTarget,
            focusX = activeFx,
            focusY = activeFy,
            strengthScale = if (isCinematic) 0.35f else 1.0f
        )
    }

    LaunchedEffect(uiState.isRecording, uiState.isVideoPaused) {
        if (!uiState.isRecording) {
            uiState = uiState.copy(recordingSeconds = 0)
            return@LaunchedEffect
        }
        while (isActive && uiState.isRecording) {
            delay(1000)
            if (!uiState.isVideoPaused) {
                uiState = uiState.copy(recordingSeconds = uiState.recordingSeconds + 1)
            }
        }
    }

    LaunchedEffect(focusPoint, uiState.isAeAfLocked) {
        if (focusPoint != null && !uiState.isAeAfLocked) {
            delay(4000)
            focusPoint = null
        }
    }

    LaunchedEffect(Unit) {
        uiState = uiState.copy(hasUltraWide = engine.ultraWideCameraId != null)
    }

    fun reopenWithBlur(
        mode: CameraMode = uiState.mode,
        lens: LensChoice = uiState.activeLens,
        zoom: Float = if (lens == LensChoice.MAIN) {
            if (mode == CameraMode.CINEMATIC) 1.0f else uiState.activeFusionFocal.zoom
        } else lens.displayZoom,
        format: CaptureFormat = uiState.format,
        res: PhotoResolution = uiState.resolution,
        macro: Boolean = (lens == LensChoice.ULTRA_WIDE && uiState.isMacroActive),
        animate3dFlip: Boolean = false
    ) {
        if (uiState.isRecording) engine.stopRecording()
        if (uiState.isCapturingPano) finishPanorama()
        val safeLens = if (mode == CameraMode.CINEMATIC && lens == LensChoice.ULTRA_WIDE) LensChoice.MAIN else lens
        val safeZoom = if (mode == CameraMode.CINEMATIC && safeLens == LensChoice.MAIN) 1.0f else zoom

        scope.launch {
            isTransitioning = true
            if (animate3dFlip) flipAnimTarget += 180f
            showCineProTray = false
            showNightTray = false
            OpticalBokehEngine.resetLiveTemporalMask()
            uiState = uiState.copy(
                mode = mode,
                activeLens = safeLens,
                format = format,
                resolution = res,
                zoomDisplay = safeZoom,
                isMacroActive = if (mode == CameraMode.CINEMATIC) false else macro,
                isAeAfLocked = false,
                isRecording = false,
                isVideoPaused = false,
                isQuickTakeActive = false,
                isQuickTakeLocked = false
            )
            textureViewRef?.let { tv ->
                if (tv.isAvailable) {
                    engine.openCamera(tv, mode, safeLens, safeZoom, format, res, uiState.flashMode)
                }
            }
            delay(260)
            isTransitioning = false
        }
    }

    fun switchModeByDelta(delta: Int) {
        if (uiState.isRecording || uiState.isCapturingPano || uiState.isCapturingNight) return
        val entries = CameraMode.entries
        val nextIdx = (entries.indexOf(uiState.mode) + delta).coerceIn(0, entries.lastIndex)
        val nextMode = entries[nextIdx]
        if (nextMode == uiState.mode) return
        soundAndHaptics.tickHaptic()
        val needsReopen = isVideoFamily ||
            nextMode == CameraMode.VIDEO ||
            nextMode == CameraMode.CINEMATIC ||
            nextMode == CameraMode.SLO_MO ||
            nextMode == CameraMode.TIME_LAPSE
        if (needsReopen) {
            reopenWithBlur(mode = nextMode)
        } else {
            uiState = uiState.copy(mode = nextMode)
        }
    }

    fun handleCinematicTap(normX: Float, normY: Float, forceLock: Boolean) {
        val hitFace = trackedFaces.firstOrNull { f ->
            normX in (f.left - 0.05f)..(f.right + 0.05f) &&
                normY in (f.top - 0.05f)..(f.bottom + 0.05f)
        }

        if (hitFace != null) {
            val alreadyFocused = hitFace.isPrimaryFocus && uiState.cineFocusTarget == FocusTargetType.SUBJECT
            val shouldLock = forceLock || (alreadyFocused && !uiState.cineTrackingLocked)
            uiState = uiState.copy(
                cineFocusTarget = FocusTargetType.SUBJECT,
                cineTrackingLocked = shouldLock,
                cineLockedFaceId = if (shouldLock) hitFace.trackingId else null,
                cineFocusX = hitFace.centerX,
                cineFocusY = hitFace.centerY
            )
            engine.recordCinematicFocusKeyframe(
                targetType = FocusTargetType.SUBJECT,
                focusX = hitFace.centerX,
                focusY = hitFace.centerY,
                faceId = hitFace.trackingId,
                isLocked = shouldLock,
                isUserCreated = true
            )
            if (shouldLock) soundAndHaptics.shutterHaptic() else soundAndHaptics.tickHaptic()
        } else {
            val target = if (trackedFaces.isNotEmpty()) FocusTargetType.BACKGROUND else FocusTargetType.POINT
            uiState = uiState.copy(
                cineFocusTarget = target,
                cineTrackingLocked = forceLock,
                cineLockedFaceId = null,
                cineFocusX = normX,
                cineFocusY = normY
            )
            engine.recordCinematicFocusKeyframe(
                targetType = target,
                focusX = normX,
                focusY = normY,
                faceId = null,
                isLocked = forceLock,
                isUserCreated = true
            )
            if (forceLock) soundAndHaptics.shutterHaptic() else soundAndHaptics.tickHaptic()
        }
    }

    fun startQuickTake() {
        soundAndHaptics.shutterHaptic()
        soundAndHaptics.playVideoChime(isStart = true)
        uiState = uiState.copy(isQuickTakeActive = true, isQuickTakeLocked = false)
        engine.startRecording(
            quickTake = true,
            onStarted = { scope.launch { uiState = uiState.copy(isRecording = true) } },
            onFailed = { err ->
                scope.launch {
                    uiState = uiState.copy(isRecording = false, isQuickTakeActive = false, statusToast = err)
                    delay(1800)
                    uiState = uiState.copy(statusToast = null)
                }
            }
        )
    }

    fun stopActiveVideo() {
        soundAndHaptics.shutterHaptic()
        soundAndHaptics.playVideoChime(isStart = false)
        uiState = uiState.copy(
            isRecording = false,
            isVideoPaused = false,
            isQuickTakeActive = false,
            isQuickTakeLocked = false,
            isProcessing = (uiState.mode == CameraMode.SLO_MO || uiState.mode == CameraMode.CINEMATIC), statusToast = if (uiState.mode == CameraMode.CINEMATIC) "Aplicando desenfoque Cine..." else uiState.statusToast
        )
        engine.stopRecording()
    }

    fun triggerMainAction() {
        if (uiState.isCapturingNight) return
        if (uiState.isRecording) {
            stopActiveVideo()
            return
        }

        when (uiState.mode) {
            CameraMode.VIDEO, CameraMode.CINEMATIC, CameraMode.SLO_MO, CameraMode.TIME_LAPSE -> {
                soundAndHaptics.shutterHaptic()
                soundAndHaptics.playVideoChime(isStart = true)
                engine.startRecording(
                    quickTake = false,
                    onStarted = { scope.launch { uiState = uiState.copy(isRecording = true, isVideoPaused = false) } },
                    onFailed = { err ->
                        scope.launch {
                            uiState = uiState.copy(isRecording = false, statusToast = err)
                            delay(2000)
                            uiState = uiState.copy(statusToast = null)
                        }
                    }
                )
            }
            CameraMode.PANO -> {
                if (uiState.isCapturingPano) {
                    finishPanorama()
                } else {
                    panoSlices.forEach { it.recycle() }
                    panoSlices.clear()
                    panoYawAccum = 0f
                    panoNextCaptureYaw = 5.0f
                    engine.lockForPanorama(true)
                    soundAndHaptics.playVideoChime(isStart = true)
                    uiState = uiState.copy(isCapturingPano = true, panoProgress = 0.04f)
                    capturePanoSlice()
                }
            }
            CameraMode.PHOTO, CameraMode.PORTRAIT -> {
                scope.launch {
                    val timer = uiState.timerMode.seconds
                    if (timer > 0) {
                        for (s in timer downTo 1) {
                            countdownSeconds = s
                            soundAndHaptics.tickHaptic()
                            delay(1000)
                        }
                        countdownSeconds = 0
                    }

                    val useNight = uiState.mode == CameraMode.PHOTO &&
                        uiState.format != CaptureFormat.RAW &&
                        uiState.flashMode != FlashMode.ON &&
                        ((uiState.nightMode == NightModeSetting.AUTO && uiState.isLowLightDetected) ||
                            (uiState.nightMode != NightModeSetting.OFF && uiState.nightMode != NightModeSetting.AUTO))

                    if (useNight) {
                        val totalFrames = uiState.nightMode.frameCount
                        val secs = uiState.nightMode.secondsHint.coerceAtLeast(1)
                        uiState = uiState.copy(isCapturingNight = true, nightCountdownSec = secs)
                        soundAndHaptics.shutterHaptic()
                        engine.captureNightMode(totalFrames) { done, tot ->
                            val rem = (((tot - done).toFloat() / tot.toFloat()) * secs).roundToInt().coerceAtLeast(1)
                            scope.launch { uiState = uiState.copy(nightCountdownSec = rem) }
                        }
                        return@launch
                    }

                    val useRetinaFlash = uiState.activeLens == LensChoice.FRONT &&
                        (uiState.flashMode == FlashMode.ON || (uiState.flashMode == FlashMode.AUTO && uiState.isLowLightDetected))

                    val activity = context as? Activity
                    val prevBrightness = activity?.window?.attributes?.screenBrightness ?: -1f
                    if (useRetinaFlash) {
                        activity?.window?.let { win ->
                            val lp = win.attributes
                            lp.screenBrightness = 1.0f
                            win.attributes = lp
                        }
                        uiState = uiState.copy(showRetinaFlash = true)
                        delay(180)
                    }

                    soundAndHaptics.shutterHaptic()
                    soundAndHaptics.playShutterSound()
                    showShutterFlash = true
                    val forcePortrait = (uiState.mode == CameraMode.PHOTO && uiState.autoPortraitActive)
                    if (uiState.mode == CameraMode.PORTRAIT || forcePortrait) {
                        uiState = uiState.copy(isProcessing = true, statusToast = "Procesando retrato...")
                    }
                    engine.capturePhoto(forcePortrait = forcePortrait, isBurst = false)
                    delay(110)
                    showShutterFlash = false

                    if (useRetinaFlash) {
                        delay(160)
                        uiState = uiState.copy(showRetinaFlash = false)
                        activity?.window?.let { win ->
                            val lp = win.attributes
                            lp.screenBrightness = prevBrightness
                            win.attributes = lp
                        }
                    }
                }
            }
        }
    }

    LaunchedEffect(volumeTrigger) {
        if (volumeTrigger > 0 && !showSettingsScreen && !showGalleryScreen) triggerMainAction()
    }
    LaunchedEffect(burstTrigger) {
        if (burstTrigger > 0 && settings.volumeUpBurst && uiState.mode == CameraMode.PHOTO && !showSettingsScreen && !showGalleryScreen) {
            soundAndHaptics.tickHaptic()
            engine.capturePhoto(forcePortrait = false, isBurst = true)
        }
    }

    fun cycleFusionFocal() {
        val available = buildList {
            add(FusionFocal.MM_24)
            if (settings.fusion28mmEnabled) add(FusionFocal.MM_28)
            if (settings.fusion35mmEnabled) add(FusionFocal.MM_35)
        }
        val nextIdx = (available.indexOf(uiState.activeFusionFocal) + 1) % available.size
        val next = available[nextIdx]
        uiState = uiState.copy(
            activeLens = LensChoice.MAIN,
            activeFusionFocal = next,
            zoomDisplay = next.zoom,
            statusToast = "Fusi\u00F3n ${next.mmLabel}"
        )
        engine.setZoomRatio(next.zoom)
        scope.launch {
            delay(1000)
            if (uiState.statusToast?.startsWith("Fusi") == true) {
                uiState = uiState.copy(statusToast = null)
            }
        }
    }

    val effectiveAspect = if (isVideoFamily || uiState.isQuickTakeActive) AspectRatioMode.RATIO_16_9.ratio else uiState.aspectRatio.ratio
    val blurRadius by animateDpAsState(if (isTransitioning) 18.dp else 0.dp, tween(220), label = "blur")
    val iconRotation by animateFloatAsState(targetValue = targetIconRotation, animationSpec = tween(240), label = "iconRot")
    val flipRotationY by animateFloatAsState(targetValue = flipAnimTarget, animationSpec = tween(360), label = "flip3d")

    val nightWillTrigger = uiState.mode == CameraMode.PHOTO &&
        uiState.format != CaptureFormat.RAW &&
        ((uiState.nightMode == NightModeSetting.AUTO && uiState.isLowLightDetected) ||
            (uiState.nightMode != NightModeSetting.OFF && uiState.nightMode != NightModeSetting.AUTO))

    Box(modifier = Modifier.fillMaxSize().background(Color.Black)) {
        Column(modifier = Modifier.fillMaxSize().systemBarsPadding()) {

            // CLEAN iOS 26 LIQUID GLASS TOP BAR
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (isVideoFamily || settings.proRawControlEnabled) {
                        Row(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(GlassBg)
                                .border(0.8.dp, if (isCinematic) AppleYellow.copy(alpha = 0.7f) else GlassBorder, CircleShape)
                                .clickable(enabled = !uiState.isRecording) {
                                    soundAndHaptics.tickHaptic()
                                    showFormatTray = !showFormatTray
                                    showQuickMenu = false
                                    showStylesTray = false
                                    showCineProTray = false
                                    showNightTray = false
                                }
                                .padding(horizontal = 12.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            when {
                                isCinematic -> {
                                    Text(
                                        text = "${uiState.cineResolution.label} \u00B7 ${uiState.cineFps.label}",
                                        color = Color.White,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                    if (uiState.cineLogEnabled) {
                                        Text("LOG", color = AppleYellow, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                                    }
                                }
                                isVideoFamily -> {
                                    Text(
                                        text = when (uiState.mode) {
                                            CameraMode.SLO_MO -> "HD \u00B7 60\u219230"
                                            CameraMode.TIME_LAPSE -> "HD \u00B7 15x"
                                            else -> settings.videoQuality.label + if (settings.proResLogMode) " LOG" else ""
                                        },
                                        color = if (settings.proResLogMode && uiState.mode == CameraMode.VIDEO) AppleYellow else Color.White,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                }
                                else -> {
                                    Text(
                                        text = uiState.format.label,
                                        color = if (uiState.format == CaptureFormat.RAW) AppleYellow else Color.White,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                    Text("\u00B7", color = Color(0x88FFFFFF), fontSize = 11.sp)
                                    Text(uiState.resolution.label, color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Medium)
                                }
                            }
                        }
                    }

                    if (uiState.mode == CameraMode.PHOTO && (uiState.isLowLightDetected || uiState.nightMode != NightModeSetting.OFF) && !uiState.isRecording) {
                        Row(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(if (nightWillTrigger || showNightTray) Color(0x33FFD60A) else GlassBg)
                                .border(0.7.dp, if (nightWillTrigger || showNightTray) AppleYellow else GlassBorder, CircleShape)
                                .clickable {
                                    soundAndHaptics.tickHaptic()
                                    showNightTray = !showNightTray
                                    showFormatTray = false
                                    showQuickMenu = false
                                    showStylesTray = false
                                }
                                .padding(horizontal = 8.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(3.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.NightsStay,
                                contentDescription = "Modo Noche",
                                tint = if (nightWillTrigger) AppleYellow else Color(0xAAFFFFFF),
                                modifier = Modifier.size(14.dp).rotate(iconRotation)
                            )
                            if (nightWillTrigger) {
                                Text(
                                    text = "${uiState.nightMode.secondsHint}s",
                                    color = AppleYellow,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                    }

                    if (uiState.mode == CameraMode.PHOTO && !uiState.isRecording) {
                        Box(
                            modifier = Modifier
                                .size(32.dp)
                                .clip(CircleShape)
                                .background(if (uiState.livePhotoActive) Color(0x33FFD60A) else GlassBg)
                                .border(0.7.dp, if (uiState.livePhotoActive) AppleYellow else GlassBorder, CircleShape)
                                .clickable {
                                    soundAndHaptics.tickHaptic()
                                    val nextLive = !uiState.livePhotoActive
                                    uiState = uiState.copy(
                                        livePhotoActive = nextLive,
                                        statusToast = if (nextLive) "LIVE activado" else "LIVE desactivado"
                                    )
                                    val upd = settings.copy(livePhotosEnabled = nextLive)
                                    settings = upd
                                    settingsRepo.save(upd)
                                    scope.launch {
                                        delay(1100)
                                        if (uiState.statusToast?.startsWith("LIVE") == true) {
                                            uiState = uiState.copy(statusToast = null)
                                        }
                                    }
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.MotionPhotosOn,
                                contentDescription = "Live Photo",
                                tint = if (uiState.livePhotoActive) AppleYellow else Color(0x99FFFFFF),
                                modifier = Modifier.size(16.dp).rotate(iconRotation)
                            )
                        }
                    }
                }

                when {
                    uiState.isRecording -> {
                        val m = uiState.recordingSeconds / 60
                        val s = uiState.recordingSeconds % 60
                        Row(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(if (uiState.isVideoPaused) Color(0xCC3A3A3C) else AppleRed)
                                .padding(horizontal = 12.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            if (uiState.isVideoPaused) {
                                Text("PAUSA", color = AppleYellow, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                            }
                            Text("%02d:%02d".format(m, s), color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                    uiState.isAeAfLocked && !isCinematic -> {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(AppleYellow)
                                .clickable {
                                    engine.unlockAeAf()
                                    uiState = uiState.copy(isAeAfLocked = false)
                                    focusPoint = null
                                }
                                .padding(horizontal = 8.dp, vertical = 3.dp)
                        ) {
                            Text("BLOQUEO AE/AF", color = Color.Black, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                    uiState.statusToast != null -> {
                        Box(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(GlassBg)
                                .border(0.6.dp, GlassBorder, CircleShape)
                                .padding(horizontal = 10.dp, vertical = 4.dp)
                        ) {
                            Text(uiState.statusToast!!, color = Color.White, fontSize = 11.sp)
                        }
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (settings.showFlashIndicator && uiState.flashMode != FlashMode.OFF) {
                        Box(
                            modifier = Modifier
                                .size(32.dp)
                                .clip(CircleShape)
                                .background(Color(0x33FFD60A))
                                .border(0.7.dp, AppleYellow, CircleShape)
                                .clickable {
                                    val next = FlashMode.entries[(uiState.flashMode.ordinal + 1) % FlashMode.entries.size]
                                    uiState = uiState.copy(flashMode = next)
                                    engine.setFlashMode(next)
                                    soundAndHaptics.tickHaptic()
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = if (uiState.flashMode == FlashMode.AUTO) Icons.Rounded.FlashAuto else Icons.Rounded.FlashOn,
                                contentDescription = "Flash",
                                tint = AppleYellow,
                                modifier = Modifier.size(15.dp).rotate(iconRotation)
                            )
                        }
                    }

                    if (isCinematic) {
                        Box(
                            modifier = Modifier
                                .size(34.dp)
                                .clip(CircleShape)
                                .background(if (showCineProTray) Color(0x33FFD60A) else GlassBg)
                                .border(0.7.dp, if (showCineProTray) AppleYellow else GlassBorder, CircleShape)
                                .clickable {
                                    soundAndHaptics.tickHaptic()
                                    showCineProTray = !showCineProTray
                                    showQuickMenu = false
                                    showFormatTray = false
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "\u0192",
                                color = if (showCineProTray) AppleYellow else Color.White,
                                fontSize = 16.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.rotate(iconRotation)
                            )
                        }
                    } else if (settings.showStyleIndicator) {
                        Box(
                            modifier = Modifier
                                .size(34.dp)
                                .clip(CircleShape)
                                .background(if (showStylesTray || uiState.style != PhotographicStyle.STANDARD) Color(0x33FFD60A) else GlassBg)
                                .border(0.7.dp, if (showStylesTray || uiState.style != PhotographicStyle.STANDARD) AppleYellow else GlassBorder, CircleShape)
                                .clickable {
                                    soundAndHaptics.tickHaptic()
                                    showStylesTray = !showStylesTray
                                    showQuickMenu = false
                                    showFormatTray = false
                                    showNightTray = false
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.AutoAwesome,
                                contentDescription = "Estilos",
                                tint = if (showStylesTray || uiState.style != PhotographicStyle.STANDARD) AppleYellow else Color.White,
                                modifier = Modifier.size(16.dp).rotate(iconRotation)
                            )
                        }
                    }

                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .clip(CircleShape)
                            .background(if (showQuickMenu) Color(0x33FFD60A) else GlassBg)
                            .border(0.7.dp, if (showQuickMenu) AppleYellow else GlassBorder, CircleShape)
                            .pointerInput(uiState.isRecording) {
                                detectTapGestures(
                                    onTap = {
                                        soundAndHaptics.tickHaptic()
                                        showQuickMenu = !showQuickMenu
                                        showStylesTray = false
                                        showFormatTray = false
                                        showCineProTray = false
                                        showNightTray = false
                                    },
                                    onLongPress = {
                                        if (!uiState.isRecording) {
                                            soundAndHaptics.shutterHaptic()
                                            showQuickMenu = false
                                            showSettingsScreen = true
                                        }
                                    }
                                )
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Apps,
                            contentDescription = "Controles",
                            tint = if (showQuickMenu) AppleYellow else Color.White,
                            modifier = Modifier.size(16.dp).rotate(iconRotation)
                        )
                    }
                }
            }

            // VIEWFINDER AREA (Live 60fps GPU Optical Bokeh directly on TextureView!)
            BoxWithConstraints(
                modifier = Modifier.fillMaxWidth().weight(1f).padding(horizontal = 4.dp),
                contentAlignment = Alignment.Center
            ) {
                val boxW = min(maxWidth.value, maxHeight.value * effectiveAspect).dp
                val boxH = (boxW.value / effectiveAspect).dp
                var swipeAccum by remember { mutableFloatStateOf(0f) }

                Box(
                    modifier = Modifier
                        .size(width = boxW, height = boxH)
                        .graphicsLayer {
                            rotationY = flipRotationY
                            cameraDistance = 14f * density
                        }
                        .clip(RoundedCornerShape(22.dp))
                        .background(Color.Black)
                        .onSizeChanged {
                            viewfinderSize = it
                            engine.configureTransform(it.width, it.height)
                        }
                        .pointerInput(uiState.activeLens, isCinematic, uiState.zoomDisplay) {
                            detectTransformGestures { _, _, zoomChange, _ ->
                                if (abs(zoomChange - 1f) > 0.012f && uiState.activeLens != LensChoice.FRONT && uiState.mode != CameraMode.PANO) {
                                    val minZ = if (uiState.activeLens == LensChoice.ULTRA_WIDE) 0.5f else 1.0f
                                    val maxZ = if (isCinematic) 3.0f else 8.0f
                                    val nextZ = (uiState.zoomDisplay * zoomChange).coerceIn(minZ, maxZ)
                                    val rounded = (nextZ * 10f).roundToInt() / 10f
                                    if (rounded != uiState.zoomDisplay) {
                                        uiState = uiState.copy(zoomDisplay = rounded)
                                        val hwZoom = if (uiState.activeLens == LensChoice.ULTRA_WIDE) rounded * 2f else rounded
                                        engine.setZoomRatio(hwZoom)
                                        showZoomWheel = true
                                    }
                                }
                            }
                        }
                        .pointerInput(uiState.mode, uiState.isRecording, uiState.isCapturingPano) {
                            detectHorizontalDragGestures(
                                onDragStart = { swipeAccum = 0f },
                                onHorizontalDrag = { _, dragAmount -> swipeAccum += dragAmount },
                                onDragEnd = {
                                    if (abs(swipeAccum) > 130f) {
                                        switchModeByDelta(if (swipeAccum < 0f) 1 else -1)
                                    }
                                    swipeAccum = 0f
                                }
                            )
                        }
                        .pointerInput(isCinematic, trackedFaces, uiState.cineFocusTarget, uiState.cineTrackingLocked) {
                            detectTapGestures(
                                onTap = { offset ->
                                    showFormatTray = false
                                    showQuickMenu = false
                                    showStylesTray = false
                                    showNightTray = false
                                    showZoomWheel = false
                                    if (viewfinderSize.width > 0 && viewfinderSize.height > 0) {
                                        val nx = (offset.x / viewfinderSize.width).coerceIn(0.02f, 0.98f)
                                        val ny = (offset.y / viewfinderSize.height).coerceIn(0.02f, 0.98f)
                                        if (isCinematic) {
                                            handleCinematicTap(nx, ny, forceLock = false)
                                        } else {
                                            focusPoint = offset
                                            engine.focusAt(nx, ny, lock = false)
                                            uiState = uiState.copy(isAeAfLocked = false)
                                            soundAndHaptics.tickHaptic()
                                        }
                                    }
                                },
                                onLongPress = { offset ->
                                    if (viewfinderSize.width > 0 && viewfinderSize.height > 0) {
                                        val nx = (offset.x / viewfinderSize.width).coerceIn(0.02f, 0.98f)
                                        val ny = (offset.y / viewfinderSize.height).coerceIn(0.02f, 0.98f)
                                        if (isCinematic) {
                                            handleCinematicTap(nx, ny, forceLock = true)
                                        } else {
                                            focusPoint = offset
                                            engine.focusAt(nx, ny, lock = true)
                                            uiState = uiState.copy(isAeAfLocked = true)
                                            soundAndHaptics.shutterHaptic()
                                        }
                                    }
                                }
                            )
                        }
                        .pointerInput(focusPoint, isCinematic) {
                            if (focusPoint != null && !isCinematic) {
                                detectVerticalDragGestures { _, dragAmount ->
                                    val nextEv = (uiState.evBias - dragAmount / 120f).coerceIn(-2.0f, 2.0f)
                                    val snapped = (nextEv * 10f).roundToInt() / 10f
                                    uiState = uiState.copy(evBias = snapped)
                                    engine.setExposureBias(snapped)
                                }
                            }
                        }
                ) {
                    val flipNorm = ((flipRotationY % 360f) + 360f) % 360f
                    val innerMirror = if (flipNorm in 90f..270f) -1f else 1f

                    Box(modifier = Modifier.fillMaxSize().graphicsLayer { scaleX = innerMirror }) {
                        AndroidView(
                            factory = { ctx ->
                                TextureView(ctx).apply {
                                    surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                                        override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) {
                                            textureViewRef = this@apply
                                            engine.openCamera(
                                                this@apply,
                                                uiState.mode,
                                                uiState.activeLens,
                                                uiState.zoomDisplay,
                                                uiState.format,
                                                uiState.resolution,
                                                uiState.flashMode
                                            )
                                        }
                                        override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) {
                                            engine.configureTransform(w, h)
                                        }
                                        override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean = true
                                        override fun onSurfaceTextureUpdated(st: SurfaceTexture) {}
                                    }
                                }
                            },
                            modifier = Modifier.fillMaxSize().blur(blurRadius)
                        )

                        if (settings.showGrid && uiState.mode != CameraMode.PANO) {
                            Canvas(modifier = Modifier.fillMaxSize()) {
                                val c = Color(0x36FFFFFF)
                                drawLine(c, Offset(size.width / 3f, 0f), Offset(size.width / 3f, size.height), 1f)
                                drawLine(c, Offset(size.width * 2f / 3f, 0f), Offset(size.width * 2f / 3f, size.height), 1f)
                                drawLine(c, Offset(0f, size.height / 3f), Offset(size.width, size.height / 3f), 1f)
                                drawLine(c, Offset(0f, size.height * 2f / 3f), Offset(size.width, size.height * 2f / 3f), 1f)
                            }
                        }

                        if (settings.showLevel && uiState.mode != CameraMode.PANO && !uiState.isCapturingNight) {
                            if (isTopDownZenith) {
                                ZenithDualCrosshairOverlay(
                                    dxNorm = zenithDx,
                                    dyNorm = zenithDy,
                                    modifier = Modifier.align(Alignment.Center)
                                )
                            } else {
                                HorizonLevelOverlay(
                                    tiltDegrees = tiltDegrees,
                                    modifier = Modifier.align(Alignment.Center)
                                )
                            }
                        }

                        if (isCinematic) {
                            CinematicFaceTrackingOverlay(
                                faces = trackedFaces,
                                focusTarget = uiState.cineFocusTarget,
                                focusX = uiState.cineFocusX,
                                focusY = uiState.cineFocusY,
                                isTrackingLocked = uiState.cineTrackingLocked
                            )
                        }

                        if (uiState.isCapturingNight) {
                            NightModeCaptureOverlay(remainingSeconds = uiState.nightCountdownSec)
                        }

                        if (showShutterFlash) {
                            Box(modifier = Modifier.fillMaxSize().background(Color(0xAA000000)))
                        }

                        if (countdownSeconds > 0) {
                            Text(
                                text = countdownSeconds.toString(),
                                color = Color.White,
                                fontSize = 84.sp,
                                fontWeight = FontWeight.Light,
                                modifier = Modifier.align(Alignment.Center)
                            )
                        }

                        if (!isCinematic) {
                            focusPoint?.let { pt ->
                                Row(
                                    modifier = Modifier
                                        .align(Alignment.TopStart)
                                        .offset { IntOffset((pt.x - 36.dp.toPx()).roundToInt(), (pt.y - 36.dp.toPx()).roundToInt()) },
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Box(modifier = Modifier.size(72.dp).border(1.4.dp, AppleYellow, RoundedCornerShape(4.dp)))
                                    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                        Box(modifier = Modifier.width(1.5.dp).height(24.dp).background(Color(0x88FFD60A)))
                                        Icon(Icons.Rounded.WbSunny, contentDescription = "Exposici\u00F3n", tint = AppleYellow, modifier = Modifier.size(18.dp))
                                        Box(modifier = Modifier.width(1.5.dp).height(24.dp).background(Color(0x88FFD60A)))
                                    }
                                }
                            }
                        }

                        if (uiState.mode == CameraMode.PANO) {
                            PanoramaGuideBar(
                                isCapturing = uiState.isCapturingPano,
                                progress = uiState.panoProgress,
                                previewSlices = panoSlices,
                                modifier = Modifier.align(Alignment.Center)
                            )
                        }

                        Row(
                            modifier = Modifier.align(Alignment.BottomStart).padding(12.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            if (uiState.mode == CameraMode.PHOTO && uiState.autoPortraitDetected && !uiState.isRecording) {
                                Box(
                                    modifier = Modifier
                                        .size(36.dp)
                                        .clip(CircleShape)
                                        .background(if (uiState.autoPortraitActive) AppleYellow else GlassBg)
                                        .border(0.8.dp, if (uiState.autoPortraitActive) AppleYellow else GlassBorder, CircleShape)
                                        .clickable {
                                            soundAndHaptics.tickHaptic()
                                            val next = !uiState.autoPortraitActive
                                            uiState = uiState.copy(
                                                autoPortraitActive = next,
                                                statusToast = if (next) "Retrato autom\u00E1tico activo" else null
                                            )
                                        },
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = "\u0192",
                                        color = if (uiState.autoPortraitActive) Color.Black else AppleYellow,
                                        fontSize = 17.sp,
                                        fontWeight = FontWeight.Bold,
                                        modifier = Modifier.rotate(iconRotation)
                                    )
                                }
                            }

                            if (settings.macroControl && uiState.hasUltraWide && !isCinematic &&
                                uiState.activeLens != LensChoice.FRONT && !uiState.isRecording && uiState.mode != CameraMode.PANO
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(36.dp)
                                        .clip(CircleShape)
                                        .background(if (uiState.isMacroActive) AppleYellow else GlassBg)
                                        .border(0.8.dp, if (uiState.isMacroActive) AppleYellow else GlassBorder, CircleShape)
                                        .clickable {
                                            soundAndHaptics.tickHaptic()
                                            if (uiState.isMacroActive) {
                                                reopenWithBlur(lens = LensChoice.MAIN, zoom = uiState.activeFusionFocal.zoom, macro = false)
                                            } else {
                                                reopenWithBlur(lens = LensChoice.ULTRA_WIDE, zoom = 1.0f, macro = true)
                                            }
                                        },
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.LocalFlorist,
                                        contentDescription = "Macro",
                                        tint = if (uiState.isMacroActive) Color.Black else AppleYellow,
                                        modifier = Modifier.size(19.dp).rotate(iconRotation)
                                    )
                                }
                            }
                        }
                    }
                }

                // OVERLAY TRAYS
                androidx.compose.animation.AnimatedVisibility(
                    visible = showFormatTray,
                    enter = fadeIn(),
                    exit = fadeOut(),
                    modifier = Modifier.align(Alignment.TopStart).padding(10.dp)
                ) {
                    Column(
                        modifier = Modifier
                            .clip(RoundedCornerShape(20.dp))
                            .background(Color(0xD918181A))
                            .border(0.8.dp, GlassBorder, RoundedCornerShape(20.dp))
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        when {
                            isCinematic -> {
                                Text("RESOLUCI\u00D3N CINE", color = Color(0x99FFFFFF), fontSize = 10.sp, fontWeight = FontWeight.Bold)
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    CinematicResolution.entries.forEach { cr ->
                                        val selected = uiState.cineResolution == cr
                                        Box(
                                            modifier = Modifier
                                                .clip(CircleShape)
                                                .background(if (selected) AppleYellow else Color(0x33FFFFFF))
                                                .clickable {
                                                    soundAndHaptics.tickHaptic()
                                                    uiState = uiState.copy(cineResolution = cr)
                                                }
                                                .padding(horizontal = 12.dp, vertical = 6.dp)
                                        ) {
                                            Text(cr.label, color = if (selected) Color.Black else Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                        }
                                    }
                                }
                                Text("CUADROS POR SEGUNDO", color = Color(0x99FFFFFF), fontSize = 10.sp, fontWeight = FontWeight.Bold)
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    CinematicFps.entries.forEach { cf ->
                                        val selected = uiState.cineFps == cf
                                        Box(
                                            modifier = Modifier
                                                .clip(CircleShape)
                                                .background(if (selected) AppleYellow else Color(0x33FFFFFF))
                                                .clickable {
                                                    soundAndHaptics.tickHaptic()
                                                    uiState = uiState.copy(cineFps = cf)
                                                }
                                                .padding(horizontal = 12.dp, vertical = 6.dp)
                                        ) {
                                            Text("${cf.label} fps", color = if (selected) Color.Black else Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                        }
                                    }
                                }
                            }
                            isVideoFamily -> {
                                Text("CALIDAD DE VIDEO", color = Color(0x99FFFFFF), fontSize = 10.sp, fontWeight = FontWeight.Bold)
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    VideoQuality.entries.forEach { q ->
                                        val selected = settings.videoQuality == q
                                        Box(
                                            modifier = Modifier
                                                .clip(CircleShape)
                                                .background(if (selected) AppleYellow else Color(0x33FFFFFF))
                                                .clickable {
                                                    soundAndHaptics.tickHaptic()
                                                    val upd = settings.copy(videoQuality = q)
                                                    settings = upd
                                                    settingsRepo.save(upd)
                                                    uiState = uiState.copy(videoQuality = q)
                                                }
                                                .padding(horizontal = 10.dp, vertical = 6.dp)
                                        ) {
                                            Text(q.label, color = if (selected) Color.Black else Color.White, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                                        }
                                    }
                                }
                            }
                            else -> {
                                Text("FORMATO", color = Color(0x99FFFFFF), fontSize = 10.sp, fontWeight = FontWeight.Bold)
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    CaptureFormat.entries.forEach { fmt ->
                                        val selected = uiState.format == fmt
                                        Box(
                                            modifier = Modifier
                                                .clip(CircleShape)
                                                .background(if (selected) AppleYellow else Color(0x33FFFFFF))
                                                .clickable {
                                                    soundAndHaptics.tickHaptic()
                                                    reopenWithBlur(format = fmt)
                                                }
                                                .padding(horizontal = 12.dp, vertical = 6.dp)
                                        ) {
                                            Text(fmt.label, color = if (selected) Color.Black else Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                                        }
                                    }
                                }
                                Text("RESOLUCI\u00D3N", color = Color(0x99FFFFFF), fontSize = 10.sp, fontWeight = FontWeight.Bold)
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    PhotoResolution.entries.forEach { res ->
                                        val selected = uiState.resolution == res
                                        Box(
                                            modifier = Modifier
                                                .clip(CircleShape)
                                                .background(if (selected) AppleYellow else Color(0x33FFFFFF))
                                                .clickable {
                                                    soundAndHaptics.tickHaptic()
                                                    reopenWithBlur(res = res)
                                                }
                                                .padding(horizontal = 12.dp, vertical = 6.dp)
                                        ) {
                                            Text(res.label, color = if (selected) Color.Black else Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                androidx.compose.animation.AnimatedVisibility(
                    visible = showQuickMenu,
                    enter = fadeIn(),
                    exit = fadeOut(),
                    modifier = Modifier.align(Alignment.TopEnd).padding(10.dp)
                ) {
                    Column(
                        modifier = Modifier
                            .width(264.dp)
                            .clip(RoundedCornerShape(22.dp))
                            .background(Color(0xE018181A))
                            .border(0.8.dp, GlassBorder, RoundedCornerShape(22.dp))
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            QuickPill("Flash: ${uiState.flashMode.label}", uiState.flashMode != FlashMode.OFF) {
                                val next = FlashMode.entries[(uiState.flashMode.ordinal + 1) % FlashMode.entries.size]
                                uiState = uiState.copy(flashMode = next)
                                engine.setFlashMode(next)
                                soundAndHaptics.tickHaptic()
                            }
                            QuickPill("Temp: ${uiState.timerMode.label}", uiState.timerMode != TimerMode.OFF) {
                                val next = TimerMode.entries[(uiState.timerMode.ordinal + 1) % TimerMode.entries.size]
                                uiState = uiState.copy(timerMode = next)
                                soundAndHaptics.tickHaptic()
                            }
                        }
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            QuickPill("Aspecto: ${uiState.aspectRatio.label}", uiState.aspectRatio != AspectRatioMode.RATIO_4_3) {
                                val next = AspectRatioMode.entries[(uiState.aspectRatio.ordinal + 1) % AspectRatioMode.entries.size]
                                uiState = uiState.copy(aspectRatio = next)
                                soundAndHaptics.tickHaptic()
                            }
                            QuickPill("Noche: ${uiState.nightMode.label}", uiState.nightMode != NightModeSetting.OFF) {
                                showQuickMenu = false
                                showNightTray = true
                                soundAndHaptics.tickHaptic()
                            }
                        }
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            QuickPill(if (settings.smartHdrEnabled) "Smart HDR: S\u00ED" else "Smart HDR: No", settings.smartHdrEnabled) {
                                val upd = settings.copy(smartHdrEnabled = !settings.smartHdrEnabled)
                                settings = upd
                                settingsRepo.save(upd)
                                soundAndHaptics.tickHaptic()
                            }
                            QuickPill("Ajustes iCam", false) {
                                showQuickMenu = false
                                showSettingsScreen = true
                            }
                        }
                        Column {
                            Text(
                                text = "EXPOSICI\u00D3N  ${if (uiState.evBias >= 0) "+" else ""}${"%.1f".format(uiState.evBias)} EV",
                                color = if (uiState.evBias != 0f) AppleYellow else Color(0xBBFFFFFF),
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold
                            )
                            Slider(
                                value = uiState.evBias,
                                onValueChange = { v ->
                                    val snapped = (v * 10f).roundToInt() / 10f
                                    uiState = uiState.copy(evBias = snapped)
                                    engine.setExposureBias(snapped)
                                },
                                valueRange = -2.0f..2.0f,
                                colors = SliderDefaults.colors(
                                    thumbColor = AppleYellow,
                                    activeTrackColor = AppleYellow,
                                    inactiveTrackColor = Color(0x44FFFFFF)
                                )
                            )
                        }
                    }
                }

                androidx.compose.animation.AnimatedVisibility(
                    visible = showNightTray && uiState.mode == CameraMode.PHOTO,
                    enter = fadeIn(),
                    exit = fadeOut(),
                    modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 58.dp)
                ) {
                    NightModeSelectorTray(
                        selected = uiState.nightMode,
                        onSelect = { opt ->
                            soundAndHaptics.tickHaptic()
                            uiState = uiState.copy(nightMode = opt)
                        }
                    )
                }

                androidx.compose.animation.AnimatedVisibility(
                    visible = showStylesTray && !isCinematic,
                    enter = fadeIn(),
                    exit = fadeOut(),
                    modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 12.dp)
                ) {
                    PhotographicStylesSheet(
                        selectedStyle = uiState.style,
                        tone = uiState.styleTone,
                        color = uiState.styleColor,
                        palette = uiState.stylePalette,
                        onStyleSelect = {
                            soundAndHaptics.tickHaptic()
                            uiState = uiState.copy(style = it)
                        },
                        onPadChange = { t, c -> uiState = uiState.copy(styleTone = t, styleColor = c) },
                        onPaletteChange = { p -> uiState = uiState.copy(stylePalette = p) },
                        onReset = {
                            soundAndHaptics.tickHaptic()
                            uiState = uiState.copy(style = PhotographicStyle.STANDARD, styleTone = 0f, styleColor = 0f, stylePalette = 0.75f)
                        }
                    )
                }

                androidx.compose.animation.AnimatedVisibility(
                    visible = isCinematic && showCineProTray,
                    enter = fadeIn(),
                    exit = fadeOut(),
                    modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 58.dp)
                ) {
                    CinematicProControlTray(
                        fStop = uiState.cineFStop,
                        shutter = uiState.cineShutter,
                        whiteBalance = uiState.cineWhiteBalance,
                        logEnabled = uiState.cineLogEnabled,
                        previewLut = uiState.cinePreviewLut,
                        isRecording = uiState.isRecording,
                        onFStopChange = { uiState = uiState.copy(cineFStop = (it * 10f).roundToInt() / 10f) },
                        onShutterSelect = {
                            soundAndHaptics.tickHaptic()
                            uiState = uiState.copy(cineShutter = it)
                        },
                        onWhiteBalanceSelect = {
                            soundAndHaptics.tickHaptic()
                            uiState = uiState.copy(cineWhiteBalance = it)
                        },
                        onToggleLog = {
                            soundAndHaptics.tickHaptic()
                            uiState = uiState.copy(cineLogEnabled = it)
                        },
                        onTogglePreviewLut = {
                            soundAndHaptics.tickHaptic()
                            uiState = uiState.copy(cinePreviewLut = it)
                        }
                    )
                }

                if (isCinematic && !showCineProTray && !showZoomWheel) {
                    CinematicQuickBar(
                        fStop = uiState.cineFStop,
                        shutter = uiState.cineShutter,
                        whiteBalance = uiState.cineWhiteBalance,
                        logEnabled = uiState.cineLogEnabled,
                        previewLut = uiState.cinePreviewLut,
                        proTrayOpen = showCineProTray,
                        onToggleProTray = {
                            soundAndHaptics.tickHaptic()
                            showCineProTray = !showCineProTray
                        },
                        modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 58.dp)
                    )
                }

                if (uiState.mode == CameraMode.PORTRAIT && !showStylesTray && !showZoomWheel) {
                    PortraitControlBar(
                        fStop = uiState.portraitFStop,
                        lighting = uiState.portraitLighting,
                        onFStopChange = { uiState = uiState.copy(portraitFStop = (it * 10f).roundToInt() / 10f) },
                        onLightingChange = {
                            soundAndHaptics.tickHaptic()
                            uiState = uiState.copy(portraitLighting = it)
                        },
                        modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 58.dp)
                    )
                }

                if (uiState.activeLens != LensChoice.FRONT && !showStylesTray && uiState.mode != CameraMode.PANO) {
                    Column(
                        modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 10.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        androidx.compose.animation.AnimatedVisibility(visible = showZoomWheel) {
                            SemicircularZoomWheel(
                                zoom = uiState.zoomDisplay,
                                minZoom = if (uiState.activeLens == LensChoice.ULTRA_WIDE) 0.5f else 1.0f,
                                maxZoom = if (isCinematic) 3.0f else 8.0f,
                                onZoomChange = { z ->
                                    uiState = uiState.copy(zoomDisplay = z)
                                    val hwZoom = if (uiState.activeLens == LensChoice.ULTRA_WIDE) z * 2f else z
                                    engine.setZoomRatio(hwZoom)
                                },
                                onHapticTick = { soundAndHaptics.tickHaptic() }
                            )
                        }

                        Row(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(GlassBg)
                                .border(0.8.dp, GlassBorder, CircleShape)
                                .padding(horizontal = 6.dp, vertical = 4.dp),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            val lenses = buildList {
                                if (uiState.hasUltraWide && !isCinematic) add(LensChoice.ULTRA_WIDE)
                                add(LensChoice.MAIN)
                                add(LensChoice.TELE_2X)
                            }
                            lenses.forEach { lens ->
                                val isSelected = uiState.activeLens == lens
                                Box(
                                    modifier = Modifier
                                        .size(if (isSelected) 38.dp else 30.dp)
                                        .clip(CircleShape)
                                        .background(if (isSelected) Color(0x55000000) else Color.Transparent)
                                        .border(if (isSelected) 1.dp else 0.dp, if (isSelected) AppleYellow else Color.Transparent, CircleShape)
                                        .pointerInput(lens, uiState.isRecording, uiState.activeLens, uiState.activeFusionFocal, settings, isCinematic) {
                                            detectTapGestures(
                                                onTap = {
                                                    soundAndHaptics.tickHaptic()
                                                    if (isCinematic) {
                                                        val z = if (lens == LensChoice.TELE_2X) 2.0f else 1.0f
                                                        uiState = uiState.copy(activeLens = lens, zoomDisplay = z)
                                                        engine.setZoomRatio(z)
                                                    } else if (uiState.isRecording && settings.lockCameraInVideo) {
                                                        val z = if (lens == LensChoice.TELE_2X) 2f else 1f
                                                        uiState = uiState.copy(zoomDisplay = z)
                                                        engine.setZoomRatio(z)
                                                    } else if (lens == LensChoice.MAIN && uiState.activeLens == LensChoice.MAIN) {
                                                        cycleFusionFocal()
                                                    } else if (lens == LensChoice.TELE_2X && uiState.activeLens == LensChoice.MAIN) {
                                                        uiState = uiState.copy(activeLens = LensChoice.TELE_2X, zoomDisplay = 2.0f)
                                                        engine.setZoomRatio(2.0f)
                                                    } else if (lens == LensChoice.MAIN && uiState.activeLens == LensChoice.TELE_2X) {
                                                        uiState = uiState.copy(activeLens = LensChoice.MAIN, zoomDisplay = uiState.activeFusionFocal.zoom)
                                                        engine.setZoomRatio(uiState.activeFusionFocal.zoom)
                                                    } else {
                                                        reopenWithBlur(lens = lens)
                                                    }
                                                },
                                                onLongPress = {
                                                    soundAndHaptics.shutterHaptic()
                                                    showZoomWheel = !showZoomWheel
                                                }
                                            )
                                        },
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = if (isSelected) "${"%.1f".format(uiState.zoomDisplay).removeSuffix(".0")}x" else lens.label,
                                        color = if (isSelected) AppleYellow else Color.White,
                                        fontSize = if (isSelected) 11.sp else 10.sp,
                                        fontWeight = FontWeight.Bold,
                                        modifier = Modifier.rotate(iconRotation)
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // BOTTOM LIQUID GLASS CONTROL DECK
            Column(
                modifier = Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 14.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 28.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (uiState.isRecording) {
                        Box(
                            modifier = Modifier
                                .size(50.dp)
                                .clip(CircleShape)
                                .background(Color.White)
                                .border(2.dp, GlassBorder, CircleShape)
                                .clickable {
                                    soundAndHaptics.shutterHaptic()
                                    engine.capturePhoto(forcePortrait = false, isBurst = true)
                                }
                        )
                    } else {
                        Box(
                            modifier = Modifier
                                .size(50.dp)
                                .clip(CircleShape)
                                .background(Color(0xFF1C1C1E))
                                .border(1.dp, GlassBorder, CircleShape)
                                .clickable {
                                    soundAndHaptics.tickHaptic()
                                    showGalleryScreen = true
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            if (lastThumb != null) {
                                Image(
                                    bitmap = lastThumb!!.asImageBitmap(),
                                    contentDescription = "Galer\u00EDa Interna",
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.fillMaxSize().rotate(iconRotation)
                                )
                            } else {
                                Icon(
                                    imageVector = Icons.Rounded.PhotoLibrary,
                                    contentDescription = "Galer\u00EDa Interna",
                                    tint = Color(0xAAFFFFFF),
                                    modifier = Modifier.size(22.dp).rotate(iconRotation)
                                )
                            }
                        }
                    }

                    QuickTakeShutterButton(
                        isPhotoMode = (uiState.mode == CameraMode.PHOTO),
                        isVideoRed = isVideoFamily || uiState.isCapturingPano || uiState.isQuickTakeActive,
                        isRecording = uiState.isRecording || uiState.isCapturingPano,
                        isQuickTakeHolding = uiState.isQuickTakeActive && !uiState.isQuickTakeLocked,
                        isBursting = isBurstGestureActive,
                        burstCount = uiState.burstCount,
                        onTapAction = { triggerMainAction() },
                        onQuickTakeStart = { startQuickTake() },
                        onQuickTakeLock = {
                            soundAndHaptics.shutterHaptic()
                            uiState = uiState.copy(isQuickTakeLocked = true, statusToast = "Video bloqueado")
                        },
                        onQuickTakeStop = { stopActiveVideo() },
                        onBurstStart = {
                            soundAndHaptics.tickHaptic()
                            isBurstGestureActive = true
                        },
                        onBurstStop = { isBurstGestureActive = false }
                    )

                    if (uiState.isRecording) {
                        Box(
                            modifier = Modifier
                                .size(50.dp)
                                .clip(CircleShape)
                                .background(if (uiState.isVideoPaused) Color(0x33FFD60A) else GlassBg)
                                .border(0.8.dp, if (uiState.isVideoPaused) AppleYellow else GlassBorder, CircleShape)
                                .clickable {
                                    soundAndHaptics.tickHaptic()
                                    if (uiState.isVideoPaused) {
                                        if (engine.resumeRecording()) {
                                            uiState = uiState.copy(isVideoPaused = false)
                                        }
                                    } else {
                                        if (engine.pauseRecording()) {
                                            uiState = uiState.copy(isVideoPaused = true)
                                        }
                                    }
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = if (uiState.isVideoPaused) Icons.Rounded.PlayArrow else Icons.Rounded.Pause,
                                contentDescription = if (uiState.isVideoPaused) "Reanudar" else "Pausar",
                                tint = if (uiState.isVideoPaused) AppleYellow else Color.White,
                                modifier = Modifier.size(24.dp).rotate(iconRotation)
                            )
                        }
                    } else {
                        Box(
                            modifier = Modifier
                                .size(50.dp)
                                .clip(CircleShape)
                                .background(GlassBg)
                                .border(0.8.dp, GlassBorder, CircleShape)
                                .clickable(enabled = !uiState.isCapturingPano && !uiState.isCapturingNight) {
                                    soundAndHaptics.tickHaptic()
                                    val nextLens = if (uiState.activeLens == LensChoice.FRONT) LensChoice.MAIN else LensChoice.FRONT
                                    reopenWithBlur(lens = nextLens, animate3dFlip = true)
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Cameraswitch,
                                contentDescription = "Cambiar c\u00E1mara",
                                tint = Color.White,
                                modifier = Modifier.size(24.dp).rotate(iconRotation)
                            )
                        }
                    }
                }

                val scrollState = rememberScrollState(initial = 320)
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(scrollState).padding(horizontal = 36.dp),
                    horizontalArrangement = Arrangement.spacedBy(18.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    CameraMode.entries.forEach { mode ->
                        val isSelected = uiState.mode == mode
                        Box(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(if (isSelected) GlassBg else Color.Transparent)
                                .border(if (isSelected) 0.7.dp else 0.dp, if (isSelected) GlassBorder else Color.Transparent, CircleShape)
                                .clickable(enabled = !uiState.isRecording && !uiState.isCapturingPano && !uiState.isCapturingNight) {
                                    soundAndHaptics.tickHaptic()
                                    if (mode != uiState.mode) {
                                        val needsReopen = isVideoFamily ||
                                            mode == CameraMode.VIDEO ||
                                            mode == CameraMode.CINEMATIC ||
                                            mode == CameraMode.SLO_MO ||
                                            mode == CameraMode.TIME_LAPSE
                                        if (needsReopen) {
                                            reopenWithBlur(mode = mode)
                                        } else {
                                            uiState = uiState.copy(mode = mode)
                                        }
                                    }
                                }
                                .padding(horizontal = 12.dp, vertical = 5.dp)
                        ) {
                            Text(
                                text = mode.label,
                                color = if (isSelected) AppleYellow else Color(0xAAFFFFFF),
                                fontSize = 12.sp,
                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                letterSpacing = 0.8.sp
                            )
                        }
                    }
                }
            }
        }

        RetinaFlashOverlay(visible = uiState.showRetinaFlash)

        if (showSettingsScreen) {
            SettingsScreen(
                settings = settings,
                onUpdate = { updated ->
                    settings = updated
                    settingsRepo.save(updated)
                    uiState = uiState.copy(
                        videoQuality = updated.videoQuality,
                        activeFusionFocal = updated.defaultFusionFocal,
                        livePhotoActive = updated.livePhotosEnabled
                    )
                },
                onClose = { showSettingsScreen = false }
            )
        }

        if (showGalleryScreen) {
            GalleryScreen(onClose = { showGalleryScreen = false })
        }
    }
}

@Composable
private fun QuickPill(label: String, active: Boolean, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .clip(CircleShape)
            .background(if (active) Color(0x33FFD60A) else Color(0x22FFFFFF))
            .border(0.7.dp, if (active) AppleYellow else GlassBorder, CircleShape)
            .clickable { onClick() }
            .padding(horizontal = 10.dp, vertical = 6.dp)
    ) {
        Text(text = label, color = if (active) AppleYellow else Color.White, fontSize = 11.sp, fontWeight = FontWeight.Medium)
    }
}