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
import com.icam.app.utils.SoundAndHaptics
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

private val AppleYellow = Color(0xFFFFD60A)
private val GlassBg = Color(0x661C1C1E)
private val GlassBorder = Color(0x44FFFFFF)

@Composable
fun ICamScreen() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val soundAndHaptics = remember { SoundAndHaptics(context) }

    var uiState by remember { mutableStateOf(CameraUiState()) }
    var lastPhotoUri by remember { mutableStateOf<Uri?>(null) }
    var lastThumb by remember { mutableStateOf<Bitmap?>(null) }
    var textureViewRef by remember { mutableStateOf<TextureView?>(null) }

    // Transition blur & shutter flash
    var isTransitioning by remember { mutableStateOf(false) }
    var showShutterFlash by remember { mutableStateOf(false) }
    var shutterPressed by remember { mutableStateOf(false) }

    // Liquid Glass trays
    var showFormatTray by remember { mutableStateOf(false) }
    var showQuickMenu by remember { mutableStateOf(false) }
    var showZoomWheel by remember { mutableStateOf(false) }

    // Focus reticle state
    var focusPoint by remember { mutableStateOf<Offset?>(null) }
    var viewfinderSize by remember { mutableStateOf(IntSize.Zero) }
    var countdownSeconds by remember { mutableIntStateOf(0) }

    val engine = remember {
        Camera2Engine(
            context = context,
            onPhotoSaved = { uri, msg ->
                scope.launch {
                    lastPhotoUri = uri
                    lastThumb = try {
                        context.contentResolver.loadThumbnail(uri, Size(180, 180), null)
                    } catch (_: Exception) { null }
                    uiState = uiState.copy(statusToast = msg)
                    delay(1400)
                    uiState = uiState.copy(statusToast = null)
                }
            },
            onStatusMessage = { msg ->
                scope.launch {
                    uiState = uiState.copy(statusToast = msg)
                    delay(2000)
                    uiState = uiState.copy(statusToast = null)
                }
            }
        )
    }

    LaunchedEffect(Unit) {
        uiState = uiState.copy(hasUltraWide = engine.ultraWideCameraId != null)
    }

    DisposableEffect(Unit) {
        onDispose { engine.stop() }
    }

    fun reopenWithBlur(
        lens: LensChoice = uiState.activeLens,
        format: CaptureFormat = uiState.format,
        res: PhotoResolution = uiState.resolution
    ) {
        scope.launch {
            isTransitioning = true
            uiState = uiState.copy(
                activeLens = lens,
                format = format,
                resolution = res,
                zoomDisplay = lens.displayZoom,
                isAeAfLocked = false
            )
            textureViewRef?.let { tv ->
                if (tv.isAvailable) {
                    engine.openCamera(tv, lens, format, res, uiState.flashMode)
                }
            }
            delay(260)
            isTransitioning = false
        }
    }

    fun triggerCapture() {
        if (uiState.mode != CameraMode.PHOTO) {
            scope.launch {
                uiState = uiState.copy(statusToast = "${uiState.mode.label}: disponible en Fase 2/3")
                delay(1600)
                uiState = uiState.copy(statusToast = null)
            }
            return
        }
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
            engine.capturePhoto()
            delay(110)
            showShutterFlash = false
            shutterPressed = false
        }
    }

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
                // Top-left Format & Resolution Liquid Glass Pill
                Row(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(GlassBg)
                        .border(0.8.dp, GlassBorder, CircleShape)
                        .clickable {
                            soundAndHaptics.tickHaptic()
                            showFormatTray = !showFormatTray
                            showQuickMenu = false
                        }
                        .padding(horizontal = 14.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = uiState.format.label,
                        color = if (uiState.format == CaptureFormat.RAW) AppleYellow else Color.White,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = 0.5.sp
                    )
                    Text(text = "·", color = Color(0x88FFFFFF), fontSize = 12.sp)
                    Text(
                        text = uiState.resolution.label,
                        color = Color.White,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium
                    )
                }

                // Center status / AE-AF Lock badge
                if (uiState.isAeAfLocked) {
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
                        Text(
                            text = "BLOQUEO AE/AF",
                            color = Color.Black,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 0.6.sp
                        )
                    }
                } else if (uiState.statusToast != null) {
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(GlassBg)
                            .border(0.6.dp, GlassBorder, CircleShape)
                            .padding(horizontal = 10.dp, vertical = 4.dp)
                    ) {
                        Text(
                            text = uiState.statusToast!!,
                            color = Color.White,
                            fontSize = 11.sp
                        )
                    }
                }

                // Top-right 6-dot Quick Menu Liquid Glass Pill
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                        .background(if (showQuickMenu) Color(0x33FFD60A) else GlassBg)
                        .border(0.8.dp, if (showQuickMenu) AppleYellow else GlassBorder, CircleShape)
                        .clickable {
                            soundAndHaptics.tickHaptic()
                            showQuickMenu = !showQuickMenu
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

            // VIEWFINDER AREA
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .padding(horizontal = 4.dp)
                    .clip(RoundedCornerShape(24.dp))
                    .background(Color.Black)
                    .onSizeChanged { viewfinderSize = it }
                    .pointerInput(Unit) {
                        detectTapGestures(
                            onTap = { offset ->
                                showFormatTray = false
                                showQuickMenu = false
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
                    },
                contentAlignment = Alignment.Center
            ) {
                // Camera TextureView with aspect ratio framing & Liquid transition blur
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(uiState.aspectRatio.ratio)
                        .clip(RoundedCornerShape(20.dp))
                        .blur(blurRadius)
                ) {
                    AndroidView(
                        factory = { ctx ->
                            TextureView(ctx).apply {
                                surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                                    override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) {
                                        textureViewRef = this@apply
                                        engine.openCamera(
                                            this@apply,
                                            uiState.activeLens,
                                            uiState.format,
                                            uiState.resolution,
                                            uiState.flashMode
                                        )
                                    }
                                    override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) {}
                                    override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean = true
                                    override fun onSurfaceTextureUpdated(st: SurfaceTexture) {}
                                }
                            }
                        },
                        modifier = Modifier.fillMaxSize()
                    )

                    // Rule of thirds subtle grid
                    if (uiState.showGrid) {
                        Canvas(modifier = Modifier.fillMaxSize()) {
                            val lineColor = Color(0x38FFFFFF)
                            val thirdW = size.width / 3f
                            val thirdH = size.height / 3f
                            drawLine(lineColor, Offset(thirdW, 0f), Offset(thirdW, size.height), 1f)
                            drawLine(lineColor, Offset(thirdW * 2f, 0f), Offset(thirdW * 2f, size.height), 1f)
                            drawLine(lineColor, Offset(0f, thirdH), Offset(size.width, thirdH), 1f)
                            drawLine(lineColor, Offset(0f, thirdH * 2f), Offset(size.width, thirdH * 2f), 1f)
                        }
                    }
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
                        fontWeight = FontWeight.Light
                    )
                }

                // Yellow focus reticle
                focusPoint?.let { pt ->
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .offset { IntOffset((pt.x - 36.dp.toPx()).roundToInt(), (pt.y - 36.dp.toPx()).roundToInt()) }
                            .size(72.dp)
                            .border(1.4.dp, AppleYellow, RoundedCornerShape(4.dp))
                    )
                }

                // EXPANDABLE FORMAT & RESOLUTION LIQUID GLASS TRAY
                this@Column.AnimatedVisibility(
                    visible = showFormatTray,
                    enter = fadeIn(),
                    exit = fadeOut(),
                    modifier = Modifier.align(Alignment.TopStart).padding(12.dp)
                ) {
                    Column(
                        modifier = Modifier
                            .clip(RoundedCornerShape(20.dp))
                            .background(Color(0xCC18181A))
                            .border(0.8.dp, GlassBorder, RoundedCornerShape(20.dp))
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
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
                                    Text(
                                        text = fmt.label,
                                        color = if (selected) Color.Black else Color.White,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.SemiBold
                                    )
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
                                    Text(
                                        text = res.label,
                                        color = if (selected) Color.Black else Color.White,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                }
                            }
                        }
                    }
                }

                // EXPANDABLE 6-DOT LIQUID GLASS QUICK MENU
                this@Column.AnimatedVisibility(
                    visible = showQuickMenu,
                    enter = fadeIn(),
                    exit = fadeOut(),
                    modifier = Modifier.align(Alignment.TopEnd).padding(12.dp)
                ) {
                    Column(
                        modifier = Modifier
                            .width(240.dp)
                            .clip(RoundedCornerShape(22.dp))
                            .background(Color(0xCC18181A))
                            .border(0.8.dp, GlassBorder, RoundedCornerShape(22.dp))
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        // Row 1: Flash, Timer, Grid
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            QuickPill(
                                label = "Flash: ${uiState.flashMode.label}",
                                active = uiState.flashMode != FlashMode.OFF
                            ) {
                                val next = FlashMode.entries[(uiState.flashMode.ordinal + 1) % FlashMode.entries.size]
                                uiState = uiState.copy(flashMode = next)
                                engine.setFlashMode(next)
                                soundAndHaptics.tickHaptic()
                            }
                            QuickPill(
                                label = "⏱ ${uiState.timerMode.label}",
                                active = uiState.timerMode != TimerMode.OFF
                            ) {
                                val next = TimerMode.entries[(uiState.timerMode.ordinal + 1) % TimerMode.entries.size]
                                uiState = uiState.copy(timerMode = next)
                                soundAndHaptics.tickHaptic()
                            }
                        }
                        // Row 2: Aspect Ratio & Grid
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            QuickPill(
                                label = uiState.aspectRatio.label,
                                active = uiState.aspectRatio != AspectRatioMode.RATIO_4_3
                            ) {
                                val next = AspectRatioMode.entries[(uiState.aspectRatio.ordinal + 1) % AspectRatioMode.entries.size]
                                uiState = uiState.copy(aspectRatio = next)
                                soundAndHaptics.tickHaptic()
                            }
                            QuickPill(
                                label = if (uiState.showGrid) "Cuadrícula: Sí" else "Cuadrícula: No",
                                active = uiState.showGrid
                            ) {
                                uiState = uiState.copy(showGrid = !uiState.showGrid)
                                soundAndHaptics.tickHaptic()
                            }
                        }
                        // Exposure Slider (±2.0 EV)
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

                // FLOATING ZOOM CONTROLS (BOTTOM OF VIEWFINDER)
                if (uiState.activeLens != LensChoice.FRONT) {
                    Column(
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(bottom = 14.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        // Semicircular / pill zoom slider when expanded
                        this@Column.AnimatedVisibility(visible = showZoomWheel) {
                            Box(
                                modifier = Modifier
                                    .width(240.dp)
                                    .clip(CircleShape)
                                    .background(Color(0xAA161618))
                                    .border(0.8.dp, GlassBorder, CircleShape)
                                    .padding(horizontal = 16.dp, vertical = 2.dp)
                            ) {
                                Slider(
                                    value = uiState.zoomDisplay,
                                    onValueChange = { z ->
                                        val rounded = (z * 10f).roundToInt() / 10f
                                        uiState = uiState.copy(zoomDisplay = rounded)
                                        engine.setZoomRatio(if (uiState.activeLens == LensChoice.ULTRA_WIDE) rounded * 2f else rounded)
                                    },
                                    valueRange = 1.0f..8.0f,
                                    colors = SliderDefaults.colors(
                                        thumbColor = AppleYellow,
                                        activeTrackColor = AppleYellow,
                                        inactiveTrackColor = Color(0x44FFFFFF)
                                    )
                                )
                            }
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
                                        .background(if (isSelected) Color(0x44000000) else Color.Transparent)
                                        .border(
                                            width = if (isSelected) 1.dp else 0.dp,
                                            color = if (isSelected) AppleYellow else Color.Transparent,
                                            shape = CircleShape
                                        )
                                        .pointerInput(lens) {
                                            detectTapGestures(
                                                onTap = {
                                                    soundAndHaptics.tickHaptic()
                                                    if (lens == LensChoice.TELE_2X && uiState.activeLens == LensChoice.MAIN) {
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
                    .padding(top = 14.dp, bottom = 18.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                // Shutter Row: Circular Gallery + Liquid Glass Shutter + Camera Flip
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 32.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    // Circular Gallery Preview (iOS 26 style)
                    Box(
                        modifier = Modifier
                            .size(50.dp)
                            .clip(CircleShape)
                            .background(Color(0xFF1C1C1E))
                            .border(1.dp, GlassBorder, CircleShape)
                            .clickable {
                                lastPhotoUri?.let { uri ->
                                    val intent = Intent(Intent.ACTION_VIEW).apply {
                                        setDataAndType(uri, "image/*")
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
                            Icon(
                                imageVector = Icons.Rounded.PhotoLibrary,
                                contentDescription = "Galería",
                                tint = Color(0x88FFFFFF),
                                modifier = Modifier.size(22.dp)
                            )
                        }
                    }

                    // Liquid Glass Shutter Button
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
                            .clickable { triggerCapture() },
                        contentAlignment = Alignment.Center
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .scale(shutterScale)
                                .clip(CircleShape)
                                .background(
                                    if (uiState.mode == CameraMode.VIDEO || uiState.mode == CameraMode.SLO_MO)
                                        Color(0xFFFF3B30)
                                    else
                                        Color.White
                                )
                        )
                    }

                    // Camera Flip Button (Liquid Glass Circle)
                    Box(
                        modifier = Modifier
                            .size(50.dp)
                            .clip(CircleShape)
                            .background(GlassBg)
                            .border(0.8.dp, GlassBorder, CircleShape)
                            .clickable {
                                soundAndHaptics.tickHaptic()
                                val nextLens = if (uiState.activeLens == LensChoice.FRONT) LensChoice.MAIN else LensChoice.FRONT
                                reopenWithBlur(lens = nextLens)
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Cameraswitch,
                            contentDescription = "Cambiar cámara",
                            tint = Color.White,
                            modifier = Modifier.size(24.dp)
                        )
                    }
                }

                // Clean iOS 26 Mode Switcher (underneath shutter)
                val scrollState = rememberScrollState(initial = 260)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(scrollState)
                        .padding(horizontal = 40.dp),
                    horizontalArrangement = Arrangement.spacedBy(22.dp),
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
                                .clickable {
                                    soundAndHaptics.tickHaptic()
                                    uiState = uiState.copy(mode = mode)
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
