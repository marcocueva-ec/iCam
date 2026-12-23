package com.icam.app.ui

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.net.Uri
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
import com.icam.app.processing.ImageProcessor
import com.icam.app.utils.LevelAndGyroSensor
import com.icam.app.utils.SoundAndHaptics
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt

private val AppleYellow = Color(0xFFFFD60A)
private val AppleRed = Color(0xFFFF3B30)
private val GlassBg = Color(0x661C1C1E)
private val GlassBorder = Color(0x44FFFFFF)

@Composable
fun ICamScreen(volumeTrigger: Int) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val soundAndHaptics = remember { SoundAndHaptics(context) }

    var uiState by remember { mutableStateOf(CameraUiState()) }
    var lastMediaUri by remember { mutableStateOf<Uri?>(null) }
    var lastMediaIsVideo by remember { mutableStateOf(false) }
    var lastThumb by remember { mutableStateOf<Bitmap?>(null) }
    var textureViewRef by remember { mutableStateOf<TextureView?>(null) }

    var isTransitioning by remember { mutableStateOf(false) }
    var showShutterFlash by remember { mutableStateOf(false) }
    var shutterPressed by remember { mutableStateOf(false) }

    // Trays
    var showFormatTray by remember { mutableStateOf(false) }
    var showQuickMenu by remember { mutableStateOf(false) }
    var showStylesTray by remember { mutableStateOf(false) }
    var showZoomWheel by remember { mutableStateOf(false) }

    // Focus reticle + sun slider + countdown
    var focusPoint by remember { mutableStateOf<Offset?>(null) }
    var viewfinderSize by remember { mutableStateOf(IntSize.Zero) }
    var countdownSeconds by remember { mutableIntStateOf(0) }
    var tiltDegrees by remember { mutableFloatStateOf(0f) }

    // Panorama live state
    val panoSlices = remember { mutableStateListOf<Bitmap>() }
    var panoYawAccum by remember { mutableFloatStateOf(0f) }
    var panoNextCaptureYaw by remember { mutableFloatStateOf(0f) }

    val engine = remember {
        Camera2Engine(
            context = context,
            onMediaSaved = { uri, msg, isVideo ->
                scope.launch {
                    lastMediaUri = uri
                    lastMediaIsVideo = isVideo
                    lastThumb = try {
                        context.contentResolver.loadThumbnail(uri, Size(180, 180), null)
                    } catch (_: Exception) { null }
                    uiState = uiState.copy(isProcessing = false, statusToast = msg)
                    delay(1500)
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
                styleColor = uiState.styleColor
            )
            captured.forEach { it.recycle() }
            withContext(Dispatchers.Main) {
                if (saved != null) {
                    lastMediaUri = saved.first
                    lastMediaIsVideo = false
                    lastThumb = try {
                        context.contentResolver.loadThumbnail(saved.first, Size(180, 180), null)
                    } catch (_: Exception) { null }
                    uiState = uiState.copy(isProcessing = false, statusToast = saved.second)
                    delay(1500)
                    uiState = uiState.copy(statusToast = null)
                } else {
                    uiState = uiState.copy(isProcessing = false, statusToast = "Mueve un poco más para panorámica")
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
        val prog = (panoSlices.size / 22f).coerceIn(0f, 1f)
        uiState = uiState.copy(panoProgress = prog)
        if (panoSlices.size >= 22) {
            finishPanorama()
        }
    }

    // Sensors (Leveler + Panorama Gyro)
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

    // Sync processing parameters & live GPU style effect
    LaunchedEffect(
        uiState.aspectRatio, uiState.style, uiState.styleTone, uiState.styleColor,
        uiState.portraitFStop, uiState.portraitLighting, uiState.mirrorFrontCamera, uiState.videoQuality,
        textureViewRef
    ) {
        engine.updateProcessingParams(
            aspect = uiState.aspectRatio,
            style = uiState.style,
            tone = uiState.styleTone,
            color = uiState.styleColor,
            fStop = uiState.portraitFStop,
            lighting = uiState.portraitLighting,
            mirrorSelfie = uiState.mirrorFrontCamera,
            videoQuality = uiState.videoQuality
        )
        ImageProcessor.applyLiveStyleToView(textureViewRef, uiState.style, uiState.styleTone, uiState.styleColor)
    }

    // Video recording live timer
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

    // Auto-hide focus box after 4 seconds if not locked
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
        format: CaptureFormat = uiState.format,
        res: PhotoResolution = uiState.resolution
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
                zoomDisplay = lens.displayZoom,
                isAeAfLocked = false,
                isRecording = false
            )
            textureViewRef?.let { tv ->
                if (tv.isAvailable) {
                    engine.openCamera(tv, mode, lens, format, res, uiState.flashMode)
                }
            }
            delay(250)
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
                        onStarted = {
                            scope.launch { uiState = uiState.copy(isRecording = true) }
                        },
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
                    delay(110)
                    showShutterFlash = false
                    shutterPressed = false
                }
            }
        }
    }

    // Hardware Volume button trigger
    LaunchedEffect(volumeTrigger) {
        if (volumeTrigger > 0) triggerMainAction()
    }

    val isVideoFamily = uiState.mode == CameraMode.VIDEO || uiState.mode == CameraMode.SLO_MO || uiState.mode == CameraMode.TIME_LAPSE
    val effectiveAspect = if (isVideoFamily) AspectRatioMode.RATIO_16_9.ratio else uiState.aspectRatio.ratio

    val blurRadius by animateDpAsState(
        targetValue = if (isTransitioning) 18.dp else 0.dp,
        animationSpec = tween(220),
        label = "transitionBlur"
    )
    val shutterScale by animateFloatAsState(
        targetValue = if (shutterPressed) 0.86f else 1f,
        animationSpec = tween(90),
        label = "shutterScale"
    )

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .systemBarsPadding()
    ) {
        Column(modifier = Modifier.fillMaxSize()) {

            // TOP LIQUID GLASS BAR
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                // Top-left Format / Video Quality Pill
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
                        .padding(horizontal = 14.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (isVideoFamily) {
                        Text(
                            text = when (uiState.mode) {
                                CameraMode.SLO_MO -> "HD · 60→30"
                                CameraMode.TIME_LAPSE -> "HD · 15x"
                                else -> uiState.videoQuality.label
                            },
                            color = Color.White,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    } else {
                        Text(
                            text = uiState.format.label,
                            color = if (uiState.format == CaptureFormat.RAW) AppleYellow else Color.White,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(text = "·", color = Color(0x88FFFFFF), fontSize = 12.sp)
                        Text(
                            text = uiState.resolution.label,
                            color = Color.White,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium
                        )
                    }
                }

                // Center pill: Recording Timer / AE-AF Lock / Status Toast
                when {
                    uiState.isRecording -> {
                        val m = uiState.recordingSeconds / 60
                        val s = uiState.recordingSeconds % 60
                        Box(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(AppleRed)
                                .padding(horizontal = 12.dp, vertical = 4.dp)
                        ) {
                            Text(
                                text = "%02d:%02d".format(m, s),
                                color = Color.White,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold
                            )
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

                // Top-right: Styles Icon + 6-Dot Quick Menu
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    // Photographic Styles Quick Toggle (iPhone 17 icon)
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .clip(CircleShape)
                            .background(if (showStylesTray || uiState.style != PhotographicStyle.STANDARD) Color(0x33FFD60A) else GlassBg)
                            .border(
                                0.8.dp,
                                if (showStylesTray || uiState.style != PhotographicStyle.STANDARD) AppleYellow else GlassBorder,
                                CircleShape
                            )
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
                            modifier = Modifier.size(18.dp)
                        )
                    }

                    // 6-Dot Menu
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .clip(CircleShape)
                            .background(if (showQuickMenu) Color(0x33FFD60A) else GlassBg)
                            .border(0.8.dp, if (showQuickMenu) AppleYellow else GlassBorder, CircleShape)
                            .clickable {
                                soundAndHaptics.tickHaptic()
                                showQuickMenu = !showQuickMenu
                                showStylesTray = false
                                showFormatTray = false
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Apps,
                            contentDescription = "Menú",
                            tint = if (showQuickMenu) AppleYellow else Color.White,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }

            // VIEWFINDER AREA (Exact math via BoxWithConstraints: ZERO squeeze in 4:3, 16:9, 1:1)
            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .padding(horizontal = 4.dp),
                contentAlignment = Alignment.Center
            ) {
                val maxW = maxWidth
                val maxH = maxHeight
                val boxW = min(maxW.value, maxH.value * effectiveAspect).dp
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
                                        engine.focusAt(
                                            offset.x / viewfinderSize.width,
                                            offset.y / viewfinderSize.height,
                                            lock = false
                                        )
                                    }
                                    uiState = uiState.copy(isAeAfLocked = false)
                                    soundAndHaptics.tickHaptic()
                                },
                                onLongPress = { offset ->
                                    focusPoint = offset
                                    if (viewfinderSize.width > 0 && viewfinderSize.height > 0) {
                                        engine.focusAt(
                                            offset.x / viewfinderSize.width,
                                            offset.y / viewfinderSize.height,
                                            lock = true
                                        )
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
                    // Camera TextureView with live GPU style + anti-squeeze transform
                    AndroidView(
                        factory = { ctx ->
                            TextureView(ctx).apply {
                                surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                                    override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) {
                                        textureViewRef = this@apply
                                        ImageProcessor.applyLiveStyleToView(this@apply, uiState.style, uiState.styleTone, uiState.styleColor)
                                        engine.openCamera(
                                            this@apply,
                                            uiState.mode,
                                            uiState.activeLens,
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

                    // Rule of thirds grid
                    if (uiState.showGrid && uiState.mode != CameraMode.PANO) {
                        Canvas(modifier = Modifier.fillMaxSize()) {
                            val c = Color(0x36FFFFFF)
                            drawLine(c, Offset(size.width / 3f, 0f), Offset(size.width / 3f, size.height), 1f)
                            drawLine(c, Offset(size.width * 2f / 3f, 0f), Offset(size.width * 2f / 3f, size.height), 1f)
                            drawLine(c, Offset(0f, size.height / 3f), Offset(size.width, size.height / 3f), 1f)
                            drawLine(c, Offset(0f, size.height * 2f / 3f), Offset(size.width, size.height * 2f / 3f), 1f)
                        }
                    }

                    // Horizon leveler (turns yellow at 0°)
                    if (uiState.showLevel && uiState.mode != CameraMode.PANO) {
                        HorizonLevelOverlay(
                            tiltDegrees = tiltDegrees,
                            modifier = Modifier.align(Alignment.Center)
                        )
                    }

                    // Shutter flash pulse
                    if (showShutterFlash) {
                        Box(modifier = Modifier.fillMaxSize().background(Color(0xAA000000)))
                    }

                    // Countdown overlay
                    if (countdownSeconds > 0) {
                        Text(
                            text = countdownSeconds.toString(),
                            color = Color.White,
                            fontSize = 84.sp,
                            fontWeight = FontWeight.Light,
                            modifier = Modifier.align(Alignment.Center)
                        )
                    }

                    // Yellow Focus Reticle + Adjacent Sun Exposure Slider
                    focusPoint?.let { pt ->
                        Row(
                            modifier = Modifier
                                .align(Alignment.TopStart)
                                .offset {
                                    IntOffset(
                                        (pt.x - 36.dp.toPx()).roundToInt(),
                                        (pt.y - 36.dp.toPx()).roundToInt()
                                    )
                                },
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(72.dp)
                                    .border(1.4.dp, AppleYellow, RoundedCornerShape(4.dp))
                            )
                            // Sun exposure indicator bar
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                Box(modifier = Modifier.width(1.5.dp).height(24.dp).background(Color(0x88FFD60A)))
                                Icon(
                                    imageVector = Icons.Rounded.WbSunny,
                                    contentDescription = "Exposición",
                                    tint = AppleYellow,
                                    modifier = Modifier.size(18.dp)
                                )
                                Box(modifier = Modifier.width(1.5.dp).height(24.dp).background(Color(0x88FFD60A)))
                            }
                        }
                    }

                    // Panorama guide overlay
                    if (uiState.mode == CameraMode.PANO) {
                        PanoramaGuideBar(
                            isCapturing = uiState.isCapturingPano,
                            progress = uiState.panoProgress,
                            previewSlices = panoSlices,
                            modifier = Modifier.align(Alignment.Center)
                        )
                    }
                }

                // OVERLAYS ON TOP OF VIEWFINDER AREA

                // 1. Format & Resolution / Video Quality Tray
                AnimatedVisibility(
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
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                VideoQuality.entries.forEach { q ->
                                    val selected = uiState.videoQuality == q
                                    Box(
                                        modifier = Modifier
                                            .clip(CircleShape)
                                            .background(if (selected) AppleYellow else Color(0x33FFFFFF))
                                            .clickable {
                                                soundAndHaptics.tickHaptic()
                                                uiState = uiState.copy(videoQuality = q)
                                            }
                                            .padding(horizontal = 12.dp, vertical = 6.dp)
                                    ) {
                                        Text(q.label, color = if (selected) Color.Black else Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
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

                // 2. Quick 6-Dot Menu
                AnimatedVisibility(
                    visible = showQuickMenu,
                    enter = fadeIn(),
                    exit = fadeOut(),
                    modifier = Modifier.align(Alignment.TopEnd).padding(10.dp)
                ) {
                    Column(
                        modifier = Modifier
                            .width(250.dp)
                            .clip(RoundedCornerShape(22.dp))
                            .background(Color(0xD918181A))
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
                            QuickPill("⏱ ${uiState.timerMode.label}", uiState.timerMode != TimerMode.OFF) {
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
                            QuickPill(if (uiState.showGrid) "Cuadrícula" else "Sin guía", uiState.showGrid) {
                                uiState = uiState.copy(showGrid = !uiState.showGrid)
                                soundAndHaptics.tickHaptic()
                            }
                        }
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            QuickPill("Nivel", uiState.showLevel) {
                                uiState = uiState.copy(showLevel = !uiState.showLevel)
                                soundAndHaptics.tickHaptic()
                            }
                            QuickPill("Espejo Selfie", uiState.mirrorFrontCamera) {
                                uiState = uiState.copy(mirrorFrontCamera = !uiState.mirrorFrontCamera)
                                soundAndHaptics.tickHaptic()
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

                // 3. Photographic Styles 2D Pad Sheet
                AnimatedVisibility(
                    visible = showStylesTray,
                    enter = fadeIn(),
                    exit = fadeOut(),
                    modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 12.dp)
                ) {
                    PhotographicStylesSheet(
                        selectedStyle = uiState.style,
                        tone = uiState.styleTone,
                        color = uiState.styleColor,
                        onStyleSelect = {
                            soundAndHaptics.tickHaptic()
                            uiState = uiState.copy(style = it)
                        },
                        onPadChange = { t, c ->
                            uiState = uiState.copy(styleTone = t, styleColor = c)
                        },
                        onReset = {
                            soundAndHaptics.tickHaptic()
                            uiState = uiState.copy(style = PhotographicStyle.STANDARD, styleTone = 0f, styleColor = 0f)
                        }
                    )
                }

                // 4. Portrait Mode Controls (f/1.4..f/16 + Lighting)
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

                // 5. Floating Zoom Pills + Semicircular Zoom Wheel
                if (uiState.activeLens != LensChoice.FRONT && !showStylesTray && uiState.mode != CameraMode.PANO) {
                    Column(
                        modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 10.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        AnimatedVisibility(visible = showZoomWheel) {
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
                                        .size(if (isSelected) 36.dp else 30.dp)
                                        .clip(CircleShape)
                                        .background(if (isSelected) Color(0x55000000) else Color.Transparent)
                                        .border(
                                            width = if (isSelected) 1.dp else 0.dp,
                                            color = if (isSelected) AppleYellow else Color.Transparent,
                                            shape = CircleShape
                                        )
                                        .pointerInput(lens, uiState.isRecording) {
                                            detectTapGestures(
                                                onTap = {
                                                    soundAndHaptics.tickHaptic()
                                                    if (uiState.isRecording) {
                                                        val z = if (lens == LensChoice.TELE_2X) 2f else 1f
                                                        uiState = uiState.copy(zoomDisplay = z)
                                                        engine.setZoomRatio(z)
                                                    } else if (lens == LensChoice.TELE_2X && uiState.activeLens == LensChoice.MAIN) {
                                                        uiState = uiState.copy(activeLens = LensChoice.TELE_2X, zoomDisplay = 2.0f)
                                                        engine.setZoomRatio(2.0f)
                                                    } else if (lens == LensChoice.MAIN && uiState.activeLens == LensChoice.TELE_2X) {
                                                        uiState = uiState.copy(activeLens = LensChoice.MAIN, zoomDisplay = 1.0f)
                                                        engine.setZoomRatio(1.0f)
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
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 12.dp, bottom = 16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 32.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    // Left: Circular Gallery (or Snapshot button while recording video)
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
                                    lastMediaUri?.let { uri ->
                                        val intent = Intent(Intent.ACTION_VIEW).apply {
                                            setDataAndType(uri, if (lastMediaIsVideo) "video/*" else "image/*")
                                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                        }
                                        context.startActivity(intent)
                                    }
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            if (lastThumb != null) {
                                Image(
                                    bitmap = lastThumb!!.asImageBitmap(),
                                    contentDescription = "Galería",
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.fillMaxSize()
                                )
                            } else {
                                Icon(Icons.Rounded.PhotoLibrary, contentDescription = "Galería", tint = Color(0x88FFFFFF), modifier = Modifier.size(22.dp))
                            }
                        }
                    }

                    // Center: Morphing Liquid Glass Shutter / Record Button
                    val activeRed = isVideoFamily || uiState.isCapturingPano
                    val isMorphSquare = uiState.isRecording || uiState.isCapturingPano
                    Box(
                        modifier = Modifier
                            .size(78.dp)
                            .clip(CircleShape)
                            .border(
                                width = 3.5.dp,
                                brush = Brush.linearGradient(listOf(Color.White, Color(0x88FFFFFF), Color.White)),
                                shape = CircleShape
                            )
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
                        Icon(
                            imageVector = Icons.Rounded.Cameraswitch,
                            contentDescription = "Cambiar cámara",
                            tint = if (uiState.isRecording) Color(0x44FFFFFF) else Color.White,
                            modifier = Modifier.size(24.dp)
                        )
                    }
                }

                // Bottom Mode Switcher
                val scrollState = rememberScrollState(initial = 260)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(scrollState)
                        .padding(horizontal = 36.dp),
                    horizontalArrangement = Arrangement.spacedBy(20.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    CameraMode.entries.forEach { mode ->
                        val isSelected = uiState.mode == mode
                        Box(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(if (isSelected) GlassBg else Color.Transparent)
                                .border(
                                    width = if (isSelected) 0.7.dp else 0.dp,
                                    color = if (isSelected) GlassBorder else Color.Transparent,
                                    shape = CircleShape
                                )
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
        Text(
            text = label,
            color = if (active) AppleYellow else Color.White,
            fontSize = 11.sp,
            fontWeight = FontWeight.Medium
        )
    }
}