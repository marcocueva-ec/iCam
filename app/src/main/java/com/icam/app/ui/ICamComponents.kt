package com.icam.app.ui

import android.graphics.Bitmap
import android.os.SystemClock
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.icam.app.camera.NightModeSetting
import com.icam.app.camera.PhotographicStyle
import com.icam.app.camera.PortraitLighting
import kotlin.math.*

private val ICamYellow = Color(0xFFFFD60A)
private val ICamRed = Color(0xFFFF3B30)
private val ICamGlassBg = Color(0xCC161618)
private val ICamGlassBorder = Color(0x44FFFFFF)

@Composable
fun SemicircularZoomWheel(
    zoom: Float,
    minZoom: Float,
    maxZoom: Float,
    onZoomChange: (Float) -> Unit,
    onHapticTick: () -> Unit,
    modifier: Modifier = Modifier
) {
    var lastTickStep by remember { mutableIntStateOf((zoom * 10f).roundToInt()) }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(92.dp)
            .clip(RoundedCornerShape(topStart = 90.dp, topEnd = 90.dp))
            .background(Brush.verticalGradient(listOf(Color(0xBB101012), Color(0xEE08080A))))
            .border(0.7.dp, ICamGlassBorder, RoundedCornerShape(topStart = 90.dp, topEnd = 90.dp))
            .pointerInput(zoom, minZoom, maxZoom) {
                detectHorizontalDragGestures { _, dragAmount ->
                    val delta = -dragAmount / 130f
                    val next = (zoom + delta).coerceIn(minZoom, maxZoom)
                    val rounded = (next * 10f).roundToInt() / 10f
                    val step = (rounded * 10f).roundToInt()
                    if (step != lastTickStep) {
                        lastTickStep = step
                        onHapticTick()
                    }
                    onZoomChange(rounded)
                }
            },
        contentAlignment = Alignment.TopCenter
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val cx = size.width / 2f
            val radius = size.width * 0.72f
            val cy = radius + 24.dp.toPx()

            drawLine(
                color = ICamYellow,
                start = Offset(cx, 12.dp.toPx()),
                end = Offset(cx, 28.dp.toPx()),
                strokeWidth = 2.5.dp.toPx(),
                cap = StrokeCap.Round
            )

            val stepCount = 44
            for (i in -stepCount..stepCount) {
                val tickZoom = ((zoom * 10f).roundToInt() + i) / 10f
                if (tickZoom < minZoom - 0.01f || tickZoom > maxZoom + 0.01f) continue
                val angleDeg = -90f + (tickZoom - zoom) * 14f
                if (angleDeg < -122f || angleDeg > -58f) continue

                val rad = Math.toRadians(angleDeg.toDouble())
                val isMajor = abs(tickZoom - tickZoom.roundToInt()) < 0.02f || abs(tickZoom - 0.5f) < 0.02f
                val len = if (isMajor) 14.dp.toPx() else 7.dp.toPx()
                val x1 = cx + (radius * cos(rad)).toFloat()
                val y1 = cy + (radius * sin(rad)).toFloat()
                val x2 = cx + ((radius - len) * cos(rad)).toFloat()
                val y2 = cy + ((radius - len) * sin(rad)).toFloat()

                drawLine(
                    color = if (isMajor) Color.White else Color(0x77FFFFFF),
                    start = Offset(x1, y1),
                    end = Offset(x2, y2),
                    strokeWidth = if (isMajor) 2.dp.toPx() else 1.2.dp.toPx(),
                    cap = StrokeCap.Round
                )
            }
        }

        Text(
            text = "${"%.1f".format(zoom)}x",
            color = ICamYellow,
            fontSize = 15.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(top = 42.dp)
        )
    }
}

@Composable
fun PhotographicStylesSheet(
    selectedStyle: PhotographicStyle,
    tone: Float,
    color: Float,
    palette: Float,
    onStyleSelect: (PhotographicStyle) -> Unit,
    onPadChange: (Float, Float) -> Unit,
    onPaletteChange: (Float) -> Unit,
    onReset: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp)
            .clip(RoundedCornerShape(24.dp))
            .background(ICamGlassBg)
            .border(0.8.dp, ICamGlassBorder, RoundedCornerShape(24.dp))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "TONO ${(tone * 100).roundToInt()}  \u00B7  COLOR ${(color * 100).roundToInt()}  \u00B7  PALETA ${(palette * 100).roundToInt()}",
                color = Color(0xCCFFFFFF),
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 0.4.sp
            )
            Row(
                modifier = Modifier
                    .clip(CircleShape)
                    .background(Color(0x28FFFFFF))
                    .clickable { onReset() }
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Icon(Icons.Rounded.Refresh, contentDescription = "Reset", tint = ICamYellow, modifier = Modifier.size(13.dp))
                Text("Reset", color = ICamYellow, fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            PhotographicStyle.entries.forEach { st ->
                val active = st == selectedStyle
                Box(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(if (active) ICamYellow else Color(0x28FFFFFF))
                        .clickable { onStyleSelect(st) }
                        .padding(horizontal = 12.dp, vertical = 6.dp)
                ) {
                    Text(
                        text = st.label,
                        color = if (active) Color.Black else Color.White,
                        fontSize = 11.sp,
                        fontWeight = if (active) FontWeight.Bold else FontWeight.Medium
                    )
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(126.dp)
                    .clip(RoundedCornerShape(18.dp))
                    .background(Brush.verticalGradient(listOf(Color(0xFF4A403A), Color(0xFF1A1715))))
                    .border(0.8.dp, ICamGlassBorder, RoundedCornerShape(18.dp))
                    .pointerInput(Unit) {
                        detectDragGestures { change, _ ->
                            change.consume()
                            val nx = ((change.position.x / size.width) * 2f - 1f).coerceIn(-1f, 1f)
                            val ny = (1f - (change.position.y / size.height) * 2f).coerceIn(-1f, 1f)
                            onPadChange(ny, nx)
                        }
                    }
            ) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val grid = 7
                    for (ix in 1 until grid) {
                        for (iy in 1 until grid) {
                            drawCircle(
                                color = Color(0x55FFFFFF),
                                radius = 1.6.dp.toPx(),
                                center = Offset(size.width * ix / grid, size.height * iy / grid)
                            )
                        }
                    }
                    val px = ((color + 1f) / 2f) * size.width
                    val py = ((1f - tone) / 2f) * size.height
                    drawCircle(color = Color(0x44FFFFFF), radius = 14.dp.toPx(), center = Offset(px, py))
                    drawCircle(color = Color.White, radius = 6.5.dp.toPx(), center = Offset(px, py))
                }
            }

            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(selectedStyle.label, color = ICamYellow, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                Text(selectedStyle.description, color = Color(0xBBFFFFFF), fontSize = 11.sp, lineHeight = 14.sp)
                Spacer(Modifier.height(4.dp))
                Text("PALETA", color = Color(0x99FFFFFF), fontSize = 10.sp, fontWeight = FontWeight.Bold)
                Slider(
                    value = palette,
                    onValueChange = onPaletteChange,
                    valueRange = 0f..1f,
                    modifier = Modifier.height(28.dp),
                    colors = SliderDefaults.colors(
                        thumbColor = Color.White,
                        activeTrackColor = ICamYellow,
                        inactiveTrackColor = Color(0x44FFFFFF)
                    )
                )
            }
        }
    }
}

@Composable
fun PortraitControlBar(
    fStop: Float,
    lighting: PortraitLighting,
    onFStopChange: (Float) -> Unit,
    onLightingChange: (PortraitLighting) -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .clip(RoundedCornerShape(20.dp))
            .background(Color(0xB8141416))
            .border(0.7.dp, ICamGlassBorder, RoundedCornerShape(20.dp))
            .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            PortraitLighting.entries.forEach { light ->
                val active = lighting == light
                Box(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(if (active) ICamYellow else Color(0x28FFFFFF))
                        .clickable { onLightingChange(light) }
                        .padding(horizontal = 9.dp, vertical = 4.dp)
                ) {
                    Text(
                        text = light.label,
                        color = if (active) Color.Black else Color.White,
                        fontSize = 10.sp,
                        fontWeight = if (active) FontWeight.Bold else FontWeight.Medium
                    )
                }
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(text = "\u0192/${"%.1f".format(fStop)}", color = ICamYellow, fontSize = 12.sp, fontWeight = FontWeight.Bold)
            Slider(
                value = fStop,
                onValueChange = onFStopChange,
                valueRange = 1.4f..16.0f,
                modifier = Modifier.weight(1f).height(26.dp),
                colors = SliderDefaults.colors(
                    thumbColor = ICamYellow,
                    activeTrackColor = ICamYellow,
                    inactiveTrackColor = Color(0x44FFFFFF)
                )
            )
        }
    }
}

@Composable
fun NightModeSelectorTray(
    selected: NightModeSetting,
    onSelect: (NightModeSetting) -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .clip(RoundedCornerShape(20.dp))
            .background(ICamGlassBg)
            .border(0.8.dp, ICamGlassBorder, RoundedCornerShape(20.dp))
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Icon(Icons.Rounded.NightsStay, contentDescription = null, tint = ICamYellow, modifier = Modifier.size(15.dp))
                Text("MODO NOCHE", color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.6.sp)
            }
            Text(
                text = if (selected == NightModeSetting.OFF) "Desactivado" else "Apilado ${selected.frameCount} tomas",
                color = ICamYellow,
                fontSize = 10.sp,
                fontWeight = FontWeight.SemiBold
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            NightModeSetting.entries.forEach { opt ->
                val active = opt == selected
                Box(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(if (active) ICamYellow else Color(0x28FFFFFF))
                        .clickable { onSelect(opt) }
                        .padding(horizontal = 12.dp, vertical = 6.dp)
                ) {
                    Text(
                        text = opt.label,
                        color = if (active) Color.Black else Color.White,
                        fontSize = 11.sp,
                        fontWeight = if (active) FontWeight.Bold else FontWeight.Medium
                    )
                }
            }
        }
    }
}

@Composable
fun NightModeCaptureOverlay(
    remainingSeconds: Int,
    modifier: Modifier = Modifier
) {
    Box(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        // Subtle steadiness crosshair
        Canvas(modifier = Modifier.size(64.dp)) {
            val cx = size.width / 2f
            val cy = size.height / 2f
            val arm = 18.dp.toPx()
            drawLine(ICamYellow, Offset(cx - arm, cy), Offset(cx + arm, cy), 1.8.dp.toPx(), StrokeCap.Round)
            drawLine(ICamYellow, Offset(cx, cy - arm), Offset(cx, cy + arm), 1.8.dp.toPx(), StrokeCap.Round)
        }
        Column(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = 18.dp)
                .clip(CircleShape)
                .background(Color(0xCC000000))
                .border(0.8.dp, ICamYellow, CircleShape)
                .padding(horizontal = 14.dp, vertical = 6.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = "Mant\u00E9n firme \u00B7 ${remainingSeconds.coerceAtLeast(1)} s",
                color = ICamYellow,
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold
            )
        }
    }
}

@Composable
fun PanoramaGuideBar(
    isCapturing: Boolean,
    progress: Float,
    previewSlices: List<Bitmap>,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier.fillMaxWidth().padding(horizontal = 18.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(64.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(Color(0x99000000))
                .border(0.8.dp, Color(0x66FFFFFF), RoundedCornerShape(8.dp)),
            contentAlignment = Alignment.CenterStart
        ) {
            Row(modifier = Modifier.fillMaxHeight()) {
                previewSlices.forEach { bmp ->
                    Image(
                        bitmap = bmp.asImageBitmap(),
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.width(12.dp).fillMaxHeight()
                    )
                }
            }
            Box(modifier = Modifier.fillMaxWidth().height(1.5.dp).background(ICamYellow))
            Row(
                modifier = Modifier.fillMaxWidth().padding(start = (progress * 220f).dp.coerceAtMost(240.dp)),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier.size(28.dp).clip(CircleShape).background(if (isCapturing) ICamYellow else Color(0xCCFFFFFF)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.Rounded.ArrowForward, contentDescription = null, tint = Color.Black, modifier = Modifier.size(18.dp))
                }
            }
        }
        Text(
            text = if (isCapturing) "Mueve suavemente a la derecha (${(progress * 100).roundToInt()}%)"
            else "Toca el obturador y gira a la derecha",
            color = Color.White,
            fontSize = 11.sp,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.clip(CircleShape).background(Color(0x99000000)).padding(horizontal = 12.dp, vertical = 4.dp)
        )
    }
}

@Composable
fun HorizonLevelOverlay(tiltDegrees: Float, modifier: Modifier = Modifier) {
    val isLevel = abs(tiltDegrees) < 1.5f
    val color = if (isLevel) ICamYellow else Color(0xAAFFFFFF)
    Canvas(modifier = modifier.size(width = 120.dp, height = 24.dp)) {
        val cy = size.height / 2f
        val cx = size.width / 2f
        val rad = Math.toRadians(tiltDegrees.coerceIn(-25f, 25f).toDouble())
        val half = 36.dp.toPx()
        val dx = (half * cos(rad)).toFloat()
        val dy = (half * sin(rad)).toFloat()

        drawLine(Color(0x66FFFFFF), Offset(cx - 52.dp.toPx(), cy), Offset(cx - 42.dp.toPx(), cy), 1.5.dp.toPx())
        drawLine(Color(0x66FFFFFF), Offset(cx + 42.dp.toPx(), cy), Offset(cx + 52.dp.toPx(), cy), 1.5.dp.toPx())
        drawLine(
            color = color,
            start = Offset(cx - dx, cy - dy),
            end = Offset(cx + dx, cy + dy),
            strokeWidth = if (isLevel) 2.2.dp.toPx() else 1.4.dp.toPx(),
            cap = StrokeCap.Round
        )
    }
}

/**
 * Authentic iPhone top-down dual crosshair leveler (white fixed cross + yellow moving cross).
 * Merges into a single crisp yellow cross when perfectly parallel to the ground/table.
 */
@Composable
fun ZenithDualCrosshairOverlay(
    dxNorm: Float,
    dyNorm: Float,
    modifier: Modifier = Modifier
) {
    val dist = hypot(dxNorm.toDouble(), dyNorm.toDouble()).toFloat()
    val isAligned = dist < 0.045f

    Canvas(modifier = modifier.size(110.dp)) {
        val cx = size.width / 2f
        val cy = size.height / 2f
        val arm = 16.dp.toPx()
        val maxShift = 38.dp.toPx()

        // Fixed center reference cross
        val refColor = if (isAligned) ICamYellow else Color(0xCCFFFFFF)
        val refStroke = if (isAligned) 2.4.dp.toPx() else 1.5.dp.toPx()
        drawLine(refColor, Offset(cx - arm, cy), Offset(cx + arm, cy), refStroke, StrokeCap.Round)
        drawLine(refColor, Offset(cx, cy - arm), Offset(cx, cy + arm), refStroke, StrokeCap.Round)

        // Dynamic yellow gravity cross
        if (!isAligned) {
            val mx = cx + (dxNorm * maxShift).coerceIn(-maxShift, maxShift)
            val my = cy + (dyNorm * maxShift).coerceIn(-maxShift, maxShift)
            drawLine(ICamYellow, Offset(mx - arm, my), Offset(mx + arm, my), 2.dp.toPx(), StrokeCap.Round)
            drawLine(ICamYellow, Offset(mx, my - arm), Offset(mx, my + arm), 2.dp.toPx(), StrokeCap.Round)
        }
    }
}

/**
 * iPhone QuickTake Liquid Glass Shutter Button:
 * - Photo mode: Tap = Photo, Hold = QuickTake Video, Drag Right = Lock Video, Drag Left = Burst.
 * - Video/Cine/Slo-Mo/Time-Lapse/Pano: Tap = Start/Stop with smooth red square morph.
 */
@Composable
fun QuickTakeShutterButton(
    isPhotoMode: Boolean,
    isVideoRed: Boolean,
    isRecording: Boolean,
    isQuickTakeHolding: Boolean,
    isBursting: Boolean,
    burstCount: Int,
    onTapAction: () -> Unit,
    onQuickTakeStart: () -> Unit,
    onQuickTakeLock: () -> Unit,
    onQuickTakeStop: () -> Unit,
    onBurstStart: () -> Unit,
    onBurstStop: () -> Unit,
    modifier: Modifier = Modifier
) {
    var isPressed by remember { mutableStateOf(false) }
    var dragOffsetPx by remember { mutableFloatStateOf(0f) }

    val scale by animateFloatAsState(
        targetValue = if (isPressed) 0.90f else 1f,
        animationSpec = tween(90),
        label = "qtScale"
    )
    val innerSize by animateDpAsState(
        targetValue = when {
            isRecording && !isQuickTakeHolding -> 30.dp
            isQuickTakeHolding -> 48.dp
            else -> 62.dp
        },
        animationSpec = tween(140),
        label = "qtInner"
    )

    val showSideRails = isPhotoMode && (isQuickTakeHolding || isBursting)

    Box(
        modifier = modifier.height(82.dp),
        contentAlignment = Alignment.Center
    ) {
        // QuickTake Right Lock Track & Left Burst Track
        if (showSideRails) {
            Row(
                modifier = Modifier
                    .width(214.dp)
                    .height(62.dp)
                    .clip(CircleShape)
                    .background(Color(0x5518181A))
                    .border(0.8.dp, ICamGlassBorder, CircleShape)
                    .padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Rounded.BurstMode,
                    contentDescription = "R\u00E1faga",
                    tint = if (isBursting) ICamYellow else Color(0xAAFFFFFF),
                    modifier = Modifier.size(20.dp)
                )
                Icon(
                    imageVector = Icons.Rounded.Lock,
                    contentDescription = "Bloquear video",
                    tint = if (dragOffsetPx > 60f) ICamYellow else Color(0xAAFFFFFF),
                    modifier = Modifier.size(20.dp)
                )
            }
        }

        // Main Liquid Glass Ring + Core
        Box(
            modifier = Modifier
                .size(78.dp)
                .clip(CircleShape)
                .border(
                    width = 3.5.dp,
                    brush = Brush.linearGradient(listOf(Color.White, Color(0x88FFFFFF), Color.White)),
                    shape = CircleShape
                )
                .pointerInput(isPhotoMode, isRecording) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        val startX = down.position.x
                        val startTime = SystemClock.uptimeMillis()
                        var gestureState = 0 // 0=tap, 1=quicktake holding, 2=burst, 3=quicktake locked
                        isPressed = true
                        dragOffsetPx = 0f

                        while (true) {
                            val event = withTimeoutOrNull(45L) { awaitPointerEvent() }
                            val elapsed = SystemClock.uptimeMillis() - startTime
                            if (event == null) {
                                if (isPhotoMode && !isRecording && gestureState == 0 && elapsed >= 290L) {
                                    gestureState = 1
                                    onQuickTakeStart()
                                }
                                continue
                            }
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            if (!change.pressed) {
                                change.consume()
                                break
                            }
                            val dx = change.position.x - startX
                            if (isPhotoMode && !isRecording) {
                                dragOffsetPx = dx.coerceIn(-95f, 95f)
                                if (gestureState == 0 && dx < -42f) {
                                    gestureState = 2
                                    onBurstStart()
                                } else if (gestureState == 0 && dx > 52f) {
                                    gestureState = 1
                                    onQuickTakeStart()
                                } else if (gestureState == 1 && dx > 78f) {
                                    gestureState = 3
                                    onQuickTakeLock()
                                    break
                                }
                            }
                        }

                        isPressed = false
                        dragOffsetPx = 0f
                        when (gestureState) {
                            0 -> onTapAction()
                            1 -> onQuickTakeStop()
                            2 -> onBurstStop()
                            3 -> {}
                        }
                    }
                },
            contentAlignment = Alignment.Center
        ) {
            val clampedShift = (dragOffsetPx * 0.45f).roundToInt()
            Box(
                modifier = Modifier
                    .offset { IntOffset(clampedShift, 0) }
                    .size(innerSize)
                    .scale(scale)
                    .clip(if (isRecording && !isQuickTakeHolding) RoundedCornerShape(8.dp) else CircleShape)
                    .background(if (isVideoRed || isQuickTakeHolding) ICamRed else Color.White),
                contentAlignment = Alignment.Center
            ) {
                if (isBursting && burstCount > 0) {
                    Text(
                        text = burstCount.toString(),
                        color = Color.Black,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }
    }
}

/**
 * Full-screen warm Retina Flash pulse for Front Selfie Camera.
 */
@Composable
fun RetinaFlashOverlay(visible: Boolean) {
    if (!visible) return
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFFFFF4E4))
    )
}