package com.icam.app.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowForward
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.icam.app.camera.PhotographicStyle
import com.icam.app.camera.PortraitLighting
import kotlin.math.*

private val ICamYellow = Color(0xFFFFD60A)
private val ICamGlassBg = Color(0xCC161618)
private val ICamGlassBorder = Color(0x44FFFFFF)

/**
 * Authentic iPhone semicircular zoom dial with tick marks and 0.1x haptic feedback.
 */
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
            .background(
                Brush.verticalGradient(listOf(Color(0xBB101012), Color(0xEE08080A)))
            )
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

            // Center yellow indicator needle
            drawLine(
                color = ICamYellow,
                start = Offset(cx, 12.dp.toPx()),
                end = Offset(cx, 28.dp.toPx()),
                strokeWidth = 2.5.dp.toPx(),
                cap = StrokeCap.Round
            )

            // Draw radial tick marks rotating with zoom value
            val stepCount = 44
            for (i in -stepCount..stepCount) {
                val tickZoom = ((zoom * 10f).roundToInt() + i) / 10f
                if (tickZoom < minZoom - 0.01f || tickZoom > maxZoom + 0.01f) continue
                val angleDeg = -90f + (tickZoom - zoom) * 14f
                if (angleDeg < -122f || angleDeg > -58f) continue

                val rad = Math.toRadians(angleDeg.toDouble())
                val isMajor = abs(tickZoom - tickZoom.roundToInt()) < 0.02f || abs(tickZoom - 0.5f) < 0.02f
                val len = if (isMajor) 14.dp.toPx() else 7.dp.toPx()
                val rOuter = radius
                val rInner = radius - len

                val x1 = cx + (rOuter * cos(rad)).toFloat()
                val y1 = cy + (rOuter * sin(rad)).toFloat()
                val x2 = cx + (rInner * cos(rad)).toFloat()
                val y2 = cy + (rInner * sin(rad)).toFloat()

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

/**
 * iPhone 17 Photographic Styles control panel with interactive 2D Tone & Color pad.
 */
@Composable
fun PhotographicStylesSheet(
    selectedStyle: PhotographicStyle,
    tone: Float,
    color: Float,
    onStyleSelect: (PhotographicStyle) -> Unit,
    onPadChange: (Float, Float) -> Unit,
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
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Header
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "ESTILOS FOTOGRÁFICOS · ${selectedStyle.label.uppercase()}",
                color = Color.White,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 0.6.sp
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

        // Preset strip
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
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

        // 2D Tone (Y) & Color (X) Pad
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(132.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(Color(0xFF0E0E10))
                    .border(0.8.dp, ICamGlassBorder, RoundedCornerShape(16.dp))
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
                    // Dotted Apple-style grid
                    val grid = 5
                    for (ix in 1 until grid) {
                        for (iy in 1 until grid) {
                            drawCircle(
                                color = Color(0x44FFFFFF),
                                radius = 2.dp.toPx(),
                                center = Offset(size.width * ix / grid, size.height * iy / grid)
                            )
                        }
                    }
                    // Center crosshairs
                    drawLine(Color(0x33FFFFFF), Offset(size.width / 2f, 0f), Offset(size.width / 2f, size.height), 1f)
                    drawLine(Color(0x33FFFFFF), Offset(0f, size.height / 2f), Offset(size.width, size.height / 2f), 1f)

                    // Active dot
                    val px = ((color + 1f) / 2f) * size.width
                    val py = ((1f - tone) / 2f) * size.height
                    drawCircle(color = Color(0x44FFD60A), radius = 14.dp.toPx(), center = Offset(px, py))
                    drawCircle(color = ICamYellow, radius = 6.dp.toPx(), center = Offset(px, py))
                }
            }

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text("TONO", color = Color(0x99FFFFFF), fontSize = 10.sp, fontWeight = FontWeight.Bold)
                Text(
                    text = "${if (tone >= 0) "+" else ""}${(tone * 100).roundToInt()}",
                    color = ICamYellow,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Text("COLOR", color = Color(0x99FFFFFF), fontSize = 10.sp, fontWeight = FontWeight.Bold)
                Text(
                    text = "${if (color >= 0) "+" else ""}${(color * 100).roundToInt()}",
                    color = ICamYellow,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }
    }
}

/**
 * Portrait Mode aperture (f/1.4 - f/16) & Lighting controls.
 */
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
            Text(
                text = "ƒ/${"%.1f".format(fStop)}",
                color = ICamYellow,
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold
            )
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

/**
 * Guided iPhone-style Panorama bar with yellow center line and live sweep progress.
 */
@Composable
fun PanoramaGuideBar(
    isCapturing: Boolean,
    progress: Float,
    previewSlices: List<Bitmap>,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 18.dp),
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
            // Live miniature strip of captured slices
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
            // Yellow guide line
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(1.5.dp)
                    .background(ICamYellow)
            )
            // Moving sweep arrow
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = (progress * 220f).dp.coerceAtMost(240.dp)),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(28.dp)
                        .clip(CircleShape)
                        .background(if (isCapturing) ICamYellow else Color(0xCCFFFFFF)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.ArrowForward,
                        contentDescription = null,
                        tint = Color.Black,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }
        Text(
            text = if (isCapturing) "Mueve suavemente a la derecha (${(progress * 100).roundToInt()}%)"
            else "Toca el obturador y gira a la derecha",
            color = Color.White,
            fontSize = 11.sp,
            fontWeight = FontWeight.Medium,
            modifier = Modifier
                .clip(CircleShape)
                .background(Color(0x99000000))
                .padding(horizontal = 12.dp, vertical = 4.dp)
        )
    }
}

/**
 * Subtle horizon leveler that turns Apple Yellow when level (0°).
 */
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

        // Fixed outer reference ticks
        drawLine(Color(0x66FFFFFF), Offset(cx - 52.dp.toPx(), cy), Offset(cx - 42.dp.toPx(), cy), 1.5.dp.toPx())
        drawLine(Color(0x66FFFFFF), Offset(cx + 42.dp.toPx(), cy), Offset(cx + 52.dp.toPx(), cy), 1.5.dp.toPx())

        // Dynamic horizon line
        drawLine(
            color = color,
            start = Offset(cx - dx, cy - dy),
            end = Offset(cx + dx, cy + dy),
            strokeWidth = if (isLevel) 2.2.dp.toPx() else 1.4.dp.toPx(),
            cap = StrokeCap.Round
        )
    }
}