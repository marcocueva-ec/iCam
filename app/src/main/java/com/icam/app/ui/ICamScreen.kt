package com.icam.app.ui

import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.util.Size
import android.view.TextureView
import androidx.compose.animation.AnimatedVisibility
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
import androidx.compose.foundation.gestures.detectTapGestures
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
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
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
import com.icam.app.data.SettingsRepository
import com.icam.app.processing.ImageProcessor
import com.icam.app.utils.LevelAndGyroSensor
import com.icam.app.utils.SoundAndHaptics
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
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
                evBias = initEv
            )
        )
    }

    var lastThumb by remember { mutableStateOf<Bitmap?>(null) }
    var textureViewRef by remember { mutableStateOf<TextureView?>(null) }

    var isTransitioning by remember { mutableStateOf(false) }
    var showShutterFlash by remember { mutableStateOf(false) }
    var shutterPressed by remember { mutableStateOf(false) }

    var showFormatTray by remember { mutableStateOf(false) }
    var showQuickMenu by remember { mutableStateOf(false) }
    var showStylesTray by remember { mutableStateOf(false) }
    var showZoomWheel by remember { mutableStateOf(false) }

    var focusPoint by remember { mutableStateOf<Offset?>(null) }
    var viewfinderSize by remember { mutableStateOf(IntSize.Zero) }
    var countdownSeconds by remember { mutableIntStateOf(0) }
    var tiltDegrees by remember { mutableFloatStateOf(0f) }

    val panoSlices = remember { mutableStateListOf<Bitmap>() }
    var panoYawAccum by remember { mutableFloatStateOf(0f) }
    var panoNextCaptureYaw by remember { mutableFloatStateOf(0f) }

    val engine = remember {
        Camera2Engine(
            context = context,
            onMediaSaved = { uri, msg, _ ->
                scope.launch {
                    lastThumb = withContext(Dispatchers.IO) {
                        try { context.contentResolver.loadThumbnail(uri, Size(180, 180), null) } catch (_: Exception) { null }
                    }
                    uiState = uiState.copy(isProcessing = false, statusToast = msg)
                    delay(1400)
                    uiState = uiState.copy(statusToast = null)
                }
            },
            onStatusMessage = { msg ->
                scope.launch {
                    uiState = uiState.copy(isProcessing = false, statusToast = msg)
                    delay(2000)
                    uiState = uiState.copy(statusToast = null)
                }
            }
        )
    }

    // Persist preserved settings automatically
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
        uiState = uiState.copy(isCapturingPano = false, panoProgress = 0f, isProcessing = true, statusToast = "Uniendo panorámica...")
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
                    uiState = uiState.copy(isProcessing = false, statusToast = "Gira un poco más para panorámica")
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
        uiState = uiState.copy(panoProgress = (panoSlices.size / 22f).coerceIn(0f, 1f))
        if (panoSlices.size >= 22) finishPanorama()
    }

    DisposableEffect(Unit) {
        val sensor = LevelAndGyroSensor(
            context = context,
            onTiltChanged = { tiltDegrees = it },
            onYawDelta = { delta ->
                if (uiState.isCapturingPano && delta > 0f) {
                    panoYawAccum += delta
                    if (panoYawAccum >= panoNextCaptureYaw) {
                        panoNextCaptureYaw += 4.2f
                        scope.launch(Dispatchers.Main) { capturePanoSlice() }
                    }
                }
            }
        )
        sensor.start()
        onDispose {
            sensor.stop()
            engine.stop()
        }
    }

    val isVideoFamily = uiState.mode == CameraMode.VIDEO || uiState.mode == CameraMode.SLO_MO || uiState.mode == CameraMode.TIME_LAPSE

    // Sync runtime parameters & live GPU style / Log preview
    LaunchedEffect(
        settings, uiState.aspectRatio, uiState.style, uiState.styleTone, uiState.styleColor, uiState.stylePalette,
        uiState.portraitFStop, uiState.portraitLighting, isVideoFamily, textureViewRef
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
        ImageProcessor.applyLiveStyleToView(
            view = textureViewRef,
            style = uiState.style,
            tone = uiState.styleTone,
            color = uiState.styleColor,
            palette = uiState.stylePalette,
            isLogPreview = isVideoFamily && settings.proResLogMode
        )
    }

    LaunchedEffect(uiState.isRecording) {
        if (uiState.isRecording) {
            var secs = 0
            while (uiState.isRecording) {
                uiState = uiState.copy(recordingSeconds = secs)
                delay(1000)
                secs++
            }
        } else {
            uiState = uiState.copy(recordingSeconds = 0)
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
        zoom: Float = if (lens == LensChoice.MAIN) uiState.activeFusionFocal.zoom else lens.displayZoom,
        format: CaptureFormat = uiState.format,
        res: PhotoResolution = uiState.resolution,
        macro: Boolean = (lens == LensChoice.ULTRA_WIDE && uiState.isMacroActive)
    ) {
        if (uiState.isRecording) engine.stopRecording()
        if (uiState.isCapturingPano) finishPanorama()
        scope.launch {
            isTransitioning = true
            uiState = uiState.copy(
                mode = mode,
                activeLens = lens,
                format = format,
                resolution = res,
                zoomDisplay = zoom,
                isMacroActive = macro,
                isAeAfLocked = false,
                isRecording = false
            )
            textureViewRef?.let { tv ->
                if (tv.isAvailable) {
                    engine.openCamera(tv, mode, lens, zoom, format, res, uiState.flashMode)
                }
            }
            delay(240)
            isTransitioning = false
        }
    }

    fun triggerMainAction() {
        when (uiState.mode) {
            CameraMode.VIDEO, CameraMode.SLO_MO, CameraMode.TIME_LAPSE -> {
                if (uiState.isRecording) {
                    soundAndHaptics.shutterHaptic()
                    soundAndHaptics.playVideoChime(isStart = false)
                    uiState = uiState.copy(isRecording = false, isProcessing = uiState.mode == CameraMode.SLO_MO)
                    engine.stopRecording()
                } else {
                    soundAndHaptics.shutterHaptic()
                    soundAndHaptics.playVideoChime(isStart = true)
                    engine.startRecording(
                        onStarted = { scope.launch { uiState = uiState.copy(isRecording = true) } },
                        onFailed = { err ->
                            scope.launch {
                                uiState = uiState.copy(isRecording = false, statusToast = err)
                                delay(2000)
                                uiState = uiState.copy(statusToast = null)
                            }
                        }
                    )
                }
            }
            CameraMode.PANO -> {
                if (uiState.isCapturingPano) {
                    finishPanorama()
                } else {
                    panoSlices.forEach { it.recycle() }
                    panoSlices.clear()
                    panoYawAccum = 0f
                    panoNextCaptureYaw = 4.2f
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
                    soundAndHaptics.shutterHaptic()
                    soundAndHaptics.playShutterSound()
                    shutterPressed = true
                    showShutterFlash = true
                    if (uiState.mode == CameraMode.PORTRAIT) {
                        uiState = uiState.copy(isProcessing = true, statusToast = "Procesando retrato...")
                    }
                    engine.capturePhoto()
                    delay(100)
                    showShutterFlash = false
                    shutterPressed = false
                }
            }
        }
    }

    // Volume Shutter & Burst
    LaunchedEffect(volumeTrigger) {
        if (volumeTrigger > 0 && !showSettingsScreen && !showGalleryScreen) triggerMainAction()
    }
    LaunchedEffect(burstTrigger) {
        if (burstTrigger > 0 && settings.volumeUpBurst && uiState.mode == CameraMode.PHOTO && !showSettingsScreen && !showGalleryScreen) {
            soundAndHaptics.tickHaptic()
            engine.capturePhoto()
        }
    }

    // Cycle Fusion Camera focal length (24mm -> 28mm -> 35mm)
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
            statusToast = "Fusión ${next.mmLabel}"
        )
        engine.setZoomRatio(next.zoom)
        scope.launch {
            delay(1000)
            if (uiState.statusToast?.startsWith("Fusión") == true) {
                uiState = uiState.copy(statusToast = null)
            }
        }
    }

    val effectiveAspect = if (isVideoFamily) AspectRatioMode.RATIO_16_9.ratio else uiState.aspectRatio.ratio
    val blurRadius by animateDpAsState(if (isTransitioning) 18.dp else 0.dp, tween(220), label = "blur")
    val shutterScale by animateFloatAsState(if (shutterPressed) 0.86f else 1f, tween(90), label = "shutter")

    Box(modifier = Modifier.fillMaxSize().background(Color.Black)) {
        Column(modifier = Modifier.fillMaxSize().systemBarsPadding()) {

            // TOP LIQUID GLASS BAR
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                // Top-Left: Format/ProRAW & Resolution or Video Quality Pill
                if (isVideoFamily || settings.proRawControlEnabled) {
                    Row(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(GlassBg)
                            .border(0.8.dp, GlassBorder, CircleShape)
                            .clickable(enabled = !uiState.isRecording) {
                                soundAndHaptics.tickHaptic()
                                showFormatTray = !showFormatTray
                                showQuickMenu = false
                                showStylesTray = false
                            }
                            .padding(horizontal = 12.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        if (isVideoFamily) {
                            Text(
                                text = when (uiState.mode) {
                                    CameraMode.SLO_MO -> "HD · 60→30"
                                    CameraMode.TIME_LAPSE -> "HD · 15x"
                                    else -> settings.videoQuality.label + if (settings.proResLogMode) " LOG" else ""
                                },
                                color = if (settings.proResLogMode && uiState.mode == CameraMode.VIDEO) AppleYellow else Color.White,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        } else {
                            Text(
                                text = uiState.format.label,
                                color = if (uiState.format == CaptureFormat.RAW) AppleYellow else Color.White,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text("·", color = Color(0x88FFFFFF), fontSize = 11.sp)
                            Text(uiState.resolution.label, color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Medium)
                        }
                    }
                } else {
                    Spacer(Modifier.width(40.dp))
                }

                // Center: Recording Timer / AE-AF Lock / Toast
                when {
                    uiState.isRecording -> {
                        val m = uiState.recordingSeconds / 60
                        val s = uiState.recordingSeconds % 60
                        Box(modifier = Modifier.clip(CircleShape).background(AppleRed).padding(horizontal = 12.dp, vertical = 4.dp)) {
                            Text("%02d:%02d".format(m, s), color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                    uiState.isAeAfLocked -> {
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

                // Top-Right: Indicators (Flash, Styles) + 6-Dot Menu + Settings Gear
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (settings.showFlashIndicator) {
                        Box(
                            modifier = Modifier
                                .size(34.dp)
                                .clip(CircleShape)
                                .background(if (uiState.flashMode != FlashMode.OFF) Color(0x33FFD60A) else GlassBg)
                                .border(0.7.dp, if (uiState.flashMode != FlashMode.OFF) AppleYellow else GlassBorder, CircleShape)
                                .clickable {
                                    val next = FlashMode.entries[(uiState.flashMode.ordinal + 1) % FlashMode.entries.size]
                                    uiState = uiState.copy(flashMode = next)
                                    engine.setFlashMode(next)
                                    soundAndHaptics.tickHaptic()
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = when (uiState.flashMode) {
                                    FlashMode.OFF -> Icons.Rounded.FlashOff
                                    FlashMode.AUTO -> Icons.Rounded.FlashAuto
                                    FlashMode.ON -> Icons.Rounded.FlashOn
                                },
                                contentDescription = "Flash",
                                tint = if (uiState.flashMode != FlashMode.OFF) AppleYellow else Color.White,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }

                    if (settings.showStyleIndicator) {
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
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.AutoAwesome,
                                contentDescription = "Estilos",
                                tint = if (showStylesTray || uiState.style != PhotographicStyle.STANDARD) AppleYellow else Color.White,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }

                    // 6-Dot Quick Controls
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .clip(CircleShape)
                            .background(if (showQuickMenu) Color(0x33FFD60A) else GlassBg)
                            .border(0.7.dp, if (showQuickMenu) AppleYellow else GlassBorder, CircleShape)
                            .clickable {
                                soundAndHaptics.tickHaptic()
                                showQuickMenu = !showQuickMenu
                                showStylesTray = false
                                showFormatTray = false
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(Icons.Rounded.Apps, contentDescription = "Controles", tint = if (showQuickMenu) AppleYellow else Color.White, modifier = Modifier.size(16.dp))
                    }

                    // Settings Button (Ajustes de iCam)
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .clip(CircleShape)
                            .background(GlassBg)
                            .border(0.7.dp, GlassBorder, CircleShape)
                            .clickable(enabled = !uiState.isRecording) {
                                soundAndHaptics.tickHaptic()
                                showFormatTray = false
                                showQuickMenu = false
                                showStylesTray = false
                                showSettingsScreen = true
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(Icons.Rounded.Settings, contentDescription = "Ajustes", tint = Color.White, modifier = Modifier.size(16.dp))
                    }
                }
            }

            // VIEWFINDER AREA (Anti-squeeze BoxWithConstraints)
            BoxWithConstraints(
                modifier = Modifier.fillMaxWidth().weight(1f).padding(horizontal = 4.dp),
                contentAlignment = Alignment.Center
            ) {
                val boxW = min(maxWidth.value, maxHeight.value * effectiveAspect).dp
                val boxH = (boxW.value / effectiveAspect).dp

                Box(
                    modifier = Modifier
                        .size(width = boxW, height = boxH)
                        .clip(RoundedCornerShape(22.dp))
                        .background(Color.Black)
                        .onSizeChanged {
                            viewfinderSize = it
                            engine.configureTransform(it.width, it.height)
                        }
                        .pointerInput(Unit) {
                            detectTapGestures(
                                onTap = { offset ->
                                    showFormatTray = false
                                    showQuickMenu = false
                                    showStylesTray = false
                                    showZoomWheel = false
                                    focusPoint = offset
                                    if (viewfinderSize.width > 0 && viewfinderSize.height > 0) {
                                        engine.focusAt(offset.x / viewfinderSize.width, offset.y / viewfinderSize.height, lock = false)
                                    }
                                    uiState = uiState.copy(isAeAfLocked = false)
                                    soundAndHaptics.tickHaptic()
                                },
                                onLongPress = { offset ->
                                    focusPoint = offset
                                    if (viewfinderSize.width > 0 && viewfinderSize.height > 0) {
                                        engine.focusAt(offset.x / viewfinderSize.width, offset.y / viewfinderSize.height, lock = true)
                                    }
                                    uiState = uiState.copy(isAeAfLocked = true)
                                    soundAndHaptics.shutterHaptic()
                                }
                            )
                        }
                        .pointerInput(focusPoint) {
                            if (focusPoint != null) {
                                detectVerticalDragGestures { _, dragAmount ->
                                    val nextEv = (uiState.evBias - dragAmount / 120f).coerceIn(-2.0f, 2.0f)
                                    val snapped = (nextEv * 10f).roundToInt() / 10f
                                    uiState = uiState.copy(evBias = snapped)
                                    engine.setExposureBias(snapped)
                                }
                            }
                        }
                ) {
                    AndroidView(
                        factory = { ctx ->
                            TextureView(ctx).apply {
                                surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                                    override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) {
                                        textureViewRef = this@apply
                                        ImageProcessor.applyLiveStyleToView(
                                            this@apply,
                                            uiState.style,
                                            uiState.styleTone,
                                            uiState.styleColor,
                                            uiState.stylePalette,
                                            isVideoFamily && settings.proResLogMode
                                        )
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

                    if (settings.showLevel && uiState.mode != CameraMode.PANO) {
                        HorizonLevelOverlay(tiltDegrees = tiltDegrees, modifier = Modifier.align(Alignment.Center))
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

                    // Focus Reticle + Sun Slider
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
                                Icon(Icons.Rounded.WbSunny, contentDescription = "Exposición", tint = AppleYellow, modifier = Modifier.size(18.dp))
                                Box(modifier = Modifier.width(1.5.dp).height(24.dp).background(Color(0x88FFD60A)))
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

                    // Macro Control Flower Button (bottom-left of viewfinder, like iPhone 17)
                    if (settings.macroControl && uiState.hasUltraWide && uiState.activeLens != LensChoice.FRONT && !uiState.isRecording && uiState.mode != CameraMode.PANO) {
                        Box(
                            modifier = Modifier
                                .align(Alignment.BottomStart)
                                .padding(12.dp)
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
                                modifier = Modifier.size(19.dp)
                            )
                        }
                    }
                }

                // OVERLAYS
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
                        if (isVideoFamily) {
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
                        } else {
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
                            Text("RESOLUCIÓN", color = Color(0x99FFFFFF), fontSize = 10.sp, fontWeight = FontWeight.Bold)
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

                androidx.compose.animation.AnimatedVisibility(
                    visible = showQuickMenu,
                    enter = fadeIn(),
                    exit = fadeOut(),
                    modifier = Modifier.align(Alignment.TopEnd).padding(10.dp)
                ) {
                    Column(
                        modifier = Modifier
                            .width(248.dp)
                            .clip(RoundedCornerShape(22.dp))
                            .background(Color(0xD918181A))
                            .border(0.8.dp, GlassBorder, RoundedCornerShape(22.dp))
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            QuickPill("⏱ ${uiState.timerMode.label}", uiState.timerMode != TimerMode.OFF) {
                                val next = TimerMode.entries[(uiState.timerMode.ordinal + 1) % TimerMode.entries.size]
                                uiState = uiState.copy(timerMode = next)
                                soundAndHaptics.tickHaptic()
                            }
                            QuickPill("Aspecto: ${uiState.aspectRatio.label}", uiState.aspectRatio != AspectRatioMode.RATIO_4_3) {
                                val next = AspectRatioMode.entries[(uiState.aspectRatio.ordinal + 1) % AspectRatioMode.entries.size]
                                uiState = uiState.copy(aspectRatio = next)
                                soundAndHaptics.tickHaptic()
                            }
                        }
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            QuickPill(if (settings.proResLogMode) "Log: Sí" else "Log: No", settings.proResLogMode) {
                                val upd = settings.copy(proResLogMode = !settings.proResLogMode)
                                settings = upd
                                settingsRepo.save(upd)
                                soundAndHaptics.tickHaptic()
                            }
                            QuickPill("Ajustes ⚙", false) {
                                showQuickMenu = false
                                showSettingsScreen = true
                            }
                        }
                        Column {
                            Text(
                                text = "EXPOSICIÓN  ${if (uiState.evBias >= 0) "+" else ""}${"%.1f".format(uiState.evBias)} EV",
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
                    visible = showStylesTray,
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

                if (uiState.mode == CameraMode.PORTRAIT && !showStylesTray && !showZoomWheel) {
                    PortraitControlBar(
                        fStop = uiState.portraitFStop,
                        lighting = uiState.portraitLighting,
                        onFStopChange = { uiState = uiState.copy(portraitFStop = it) },
                        onLightingChange = {
                            soundAndHaptics.tickHaptic()
                            uiState = uiState.copy(portraitLighting = it)
                        },
                        modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 58.dp)
                    )
                }

                // Floating Zoom Pills with Fusion Camera (24mm / 28mm / 35mm) + Semicircular Wheel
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
                                maxZoom = 8.0f,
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
                                if (uiState.hasUltraWide) add(LensChoice.ULTRA_WIDE)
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
                                        .pointerInput(lens, uiState.isRecording, uiState.activeLens, uiState.activeFusionFocal, settings) {
                                            detectTapGestures(
                                                onTap = {
                                                    soundAndHaptics.tickHaptic()
                                                    if (uiState.isRecording && settings.lockCameraInVideo) {
                                                        val z = if (lens == LensChoice.TELE_2X) 2f else 1f
                                                        uiState = uiState.copy(zoomDisplay = z)
                                                        engine.setZoomRatio(z)
                                                    } else if (lens == LensChoice.MAIN && uiState.activeLens == LensChoice.MAIN) {
                                                        // Tap 1x again -> Fusion Camera 24mm / 28mm / 35mm!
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
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // BOTTOM LIQUID GLASS CONTROL DECK
            Column(
                modifier = Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 32.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    // Left: Internal Gallery Button (or Snapshot while recording)
                    if (uiState.isRecording) {
                        Box(
                            modifier = Modifier
                                .size(50.dp)
                                .clip(CircleShape)
                                .background(Color.White)
                                .border(2.dp, GlassBorder, CircleShape)
                                .clickable {
                                    soundAndHaptics.shutterHaptic()
                                    engine.capturePhoto()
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
                                    contentDescription = "Galería Interna",
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.fillMaxSize()
                                )
                            } else {
                                Icon(Icons.Rounded.PhotoLibrary, contentDescription = "Galería Interna", tint = Color(0xAAFFFFFF), modifier = Modifier.size(22.dp))
                            }
                        }
                    }

                    // Center: Shutter / Record Morph Button
                    val activeRed = isVideoFamily || uiState.isCapturingPano
                    val isMorphSquare = uiState.isRecording || uiState.isCapturingPano
                    Box(
                        modifier = Modifier
                            .size(78.dp)
                            .clip(CircleShape)
                            .border(3.5.dp, Brush.linearGradient(listOf(Color.White, Color(0x88FFFFFF), Color.White)), CircleShape)
                            .padding(6.dp)
                            .clickable { triggerMainAction() },
                        contentAlignment = Alignment.Center
                    ) {
                        Box(
                            modifier = Modifier
                                .size(if (isMorphSquare) 30.dp else 62.dp)
                                .scale(shutterScale)
                                .clip(if (isMorphSquare) RoundedCornerShape(8.dp) else CircleShape)
                                .background(if (activeRed) AppleRed else Color.White)
                        )
                    }

                    // Right: Camera Flip
                    Box(
                        modifier = Modifier
                            .size(50.dp)
                            .clip(CircleShape)
                            .background(GlassBg)
                            .border(0.8.dp, GlassBorder, CircleShape)
                            .clickable(enabled = !uiState.isRecording && !uiState.isCapturingPano) {
                                soundAndHaptics.tickHaptic()
                                val nextLens = if (uiState.activeLens == LensChoice.FRONT) LensChoice.MAIN else LensChoice.FRONT
                                reopenWithBlur(lens = nextLens)
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(Icons.Rounded.Cameraswitch, contentDescription = "Cambiar cámara", tint = if (uiState.isRecording) Color(0x44FFFFFF) else Color.White, modifier = Modifier.size(24.dp))
                    }
                }

                // Mode Bar
                val scrollState = rememberScrollState(initial = 260)
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(scrollState).padding(horizontal = 36.dp),
                    horizontalArrangement = Arrangement.spacedBy(20.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    CameraMode.entries.forEach { mode ->
                        val isSelected = uiState.mode == mode
                        Box(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(if (isSelected) GlassBg else Color.Transparent)
                                .border(if (isSelected) 0.7.dp else 0.dp, if (isSelected) GlassBorder else Color.Transparent, CircleShape)
                                .clickable(enabled = !uiState.isRecording && !uiState.isCapturingPano) {
                                    soundAndHaptics.tickHaptic()
                                    val wasVideo = isVideoFamily
                                    val nowVideo = mode == CameraMode.VIDEO || mode == CameraMode.SLO_MO || mode == CameraMode.TIME_LAPSE
                                    if (wasVideo != nowVideo) {
                                        reopenWithBlur(mode = mode)
                                    } else {
                                        uiState = uiState.copy(mode = mode)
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

        // FULLSCREEN SETTINGS OVERLAY
        if (showSettingsScreen) {
            SettingsScreen(
                settings = settings,
                onUpdate = { updated ->
                    settings = updated
                    settingsRepo.save(updated)
                    uiState = uiState.copy(
                        videoQuality = updated.videoQuality,
                        activeFusionFocal = updated.defaultFusionFocal
                    )
                },
                onClose = { showSettingsScreen = false }
            )
        }

        // FULLSCREEN INTERNAL GALLERY OVERLAY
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