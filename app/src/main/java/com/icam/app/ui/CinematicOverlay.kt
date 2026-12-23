package com.icam.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.icam.app.camera.*

private val CineYellow = Color(0xFFFFD60A)
private val CineGlassBg = Color(0xCC141416)
private val CineGlassBorder = Color(0x44FFFFFF)

/**
 * Draws authentic iPhone Cinematic Mode face tracking corner brackets and Rack Focus target box.
 */
@Composable
fun CinematicFaceTrackingOverlay(
    faces: List<TrackedFace>,
    focusTarget: FocusTargetType,
    focusX: Float,
    focusY: Float,
    isTrackingLocked: Boolean,
    modifier: Modifier = Modifier
) {
    Box(modifier = modifier.fillMaxSize()) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height

            // Draw detected face corner brackets
            faces.forEach { face ->
                val l = face.left * w
                val t = face.top * h
                val r = face.right * w
                val b = face.bottom * h
                val boxW = (r - l).coerceAtLeast(36.dp.toPx())
                val boxH = (b - t).coerceAtLeast(36.dp.toPx())
                val cornerLen = (minOf(boxW, boxH) * 0.26f).coerceIn(10.dp.toPx(), 24.dp.toPx())

                val color = if (face.isPrimaryFocus) CineYellow else Color(0xCCFFFFFF)
                val stroke = if (face.isPrimaryFocus) {
                    if (face.isLocked) 3.dp.toPx() else 2.2.dp.toPx()
                } else {
                    1.4.dp.toPx()
                }

                // Top-Left corner
                drawLine(color, Offset(l, t), Offset(l + cornerLen, t), stroke, StrokeCap.Round)
                drawLine(color, Offset(l, t), Offset(l, t + cornerLen), stroke, StrokeCap.Round)
                // Top-Right corner
                drawLine(color, Offset(r, t), Offset(r - cornerLen, t), stroke, StrokeCap.Round)
                drawLine(color, Offset(r, t), Offset(r, t + cornerLen), stroke, StrokeCap.Round)
                // Bottom-Left corner
                drawLine(color, Offset(l, b), Offset(l + cornerLen, b), stroke, StrokeCap.Round)
                drawLine(color, Offset(l, b), Offset(l, b - cornerLen), stroke, StrokeCap.Round)
                // Bottom-Right corner
                drawLine(color, Offset(r, b), Offset(r - cornerLen, b), stroke, StrokeCap.Round)
                drawLine(color, Offset(r, b), Offset(r, b - cornerLen), stroke, StrokeCap.Round)

                // Extra inner lock ticks when tracking is locked on this face
                if (face.isLocked) {
                    val pad = 5.dp.toPx()
                    val innerLen = cornerLen * 0.55f
                    drawLine(CineYellow, Offset(l + pad, t + pad), Offset(l + pad + innerLen, t + pad), 1.4.dp.toPx())
                    drawLine(CineYellow, Offset(r - pad, t + pad), Offset(r - pad - innerLen, t + pad), 1.4.dp.toPx())
                    drawLine(CineYellow, Offset(l + pad, b - pad), Offset(l + pad + innerLen, b - pad), 1.4.dp.toPx())
                    drawLine(CineYellow, Offset(r - pad, b - pad), Offset(r - pad - innerLen, b - pad), 1.4.dp.toPx())
                }
            }

            // Draw yellow Rack Focus box when focused on background or an object point
            if (focusTarget == FocusTargetType.BACKGROUND || focusTarget == FocusTargetType.POINT || faces.isEmpty()) {
                val cx = focusX.coerceIn(0.08f, 0.92f) * w
                val cy = focusY.coerceIn(0.08f, 0.92f) * h
                val half = 34.dp.toPx()
                val l = cx - half
                val t = cy - half
                val r = cx + half
                val b = cy + half
                val corner = 14.dp.toPx()
                val stroke = if (isTrackingLocked) 2.6.dp.toPx() else 1.8.dp.toPx()

                drawLine(CineYellow, Offset(l, t), Offset(l + corner, t), stroke, StrokeCap.Round)
                drawLine(CineYellow, Offset(l, t), Offset(l, t + corner), stroke, StrokeCap.Round)
                drawLine(CineYellow, Offset(r, t), Offset(r - corner, t), stroke, StrokeCap.Round)
                drawLine(CineYellow, Offset(r, t), Offset(r, t + corner), stroke, StrokeCap.Round)
                drawLine(CineYellow, Offset(l, b), Offset(l + corner, b), stroke, StrokeCap.Round)
                drawLine(CineYellow, Offset(l, b), Offset(l, b - corner), stroke, StrokeCap.Round)
                drawLine(CineYellow, Offset(r, b), Offset(r - corner, b), stroke, StrokeCap.Round)
                drawLine(CineYellow, Offset(r, b), Offset(r, b - corner), stroke, StrokeCap.Round)
            }
        }

        // Top subtle tracking / Rack Focus badge inside viewfinder
        val badgeText = when {
            isTrackingLocked && focusTarget == FocusTargetType.SUBJECT -> "SEGUIMIENTO BLOQUEADO"
            isTrackingLocked -> "FOCO BLOQUEADO"
            focusTarget == FocusTargetType.BACKGROUND -> "FOCO EN FONDO"
            faces.any { it.isPrimaryFocus } -> "SIGUIENDO SUJETO"
            else -> null
        }

        if (badgeText != null) {
            Row(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 10.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(if (isTrackingLocked) CineYellow else Color(0xAA000000))
                    .padding(horizontal = 9.dp, vertical = 3.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                if (isTrackingLocked) {
                    Icon(
                        imageVector = Icons.Rounded.Lock,
                        contentDescription = null,
                        tint = Color.Black,
                        modifier = Modifier.size(11.dp)
                    )
                }
                Text(
                    text = badgeText,
                    color = if (isTrackingLocked) Color.Black else CineYellow,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 0.6.sp
                )
            }
        }
    }
}

/**
 * Compact floating telemetry bar for Cinematic Mode Pro (f-stop, Shutter, WB, Log/LUT).
 */
@Composable
fun CinematicQuickBar(
    fStop: Float,
    shutter: ShutterPreset,
    whiteBalance: WhiteBalancePreset,
    logEnabled: Boolean,
    previewLut: Boolean,
    proTrayOpen: Boolean,
    onToggleProTray: () -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .clip(CircleShape)
            .background(if (proTrayOpen) Color(0xDD1C1C1E) else Color(0x99141416))
            .border(0.8.dp, if (proTrayOpen) CineYellow else CineGlassBorder, CircleShape)
            .clickable { onToggleProTray() }
            .padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Icon(
            imageVector = Icons.Rounded.Tune,
            contentDescription = "Pro Cine",
            tint = if (proTrayOpen) CineYellow else Color.White,
            modifier = Modifier.size(15.dp)
        )
        Text(
            text = "Æ’/${"%.1f".format(fStop)}",
            color = CineYellow,
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold
        )
        Text("Â·", color = Color(0x66FFFFFF), fontSize = 11.sp)
        Text(
            text = if (shutter == ShutterPreset.AUTO) "S: Auto" else shutter.label,
            color = if (shutter != ShutterPreset.AUTO) CineYellow else Color.White,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold
        )
        Text("Â·", color = Color(0x66FFFFFF), fontSize = 11.sp)
        Text(
            text = whiteBalance.label,
            color = if (whiteBalance != WhiteBalancePreset.AUTO) CineYellow else Color.White,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold
        )
        if (logEnabled) {
            Text("Â·", color = Color(0x66FFFFFF), fontSize = 11.sp)
            Text(
                text = if (previewLut) "LOG+LUT" else "LOG",
                color = CineYellow,
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold
            )
        }
    }
}

/**
 * Full Cinematic Mode Pro Control Sheet (Depth f/2.0-f/16, Shutter Speed, Kelvin WB, Log & Preview LUT).
 */
@Composable
fun CinematicProControlTray(
    fStop: Float,
    shutter: ShutterPreset,
    whiteBalance: WhiteBalancePreset,
    logEnabled: Boolean,
    previewLut: Boolean,
    isRecording: Boolean,
    onFStopChange: (Float) -> Unit,
    onShutterSelect: (ShutterPreset) -> Unit,
    onWhiteBalanceSelect: (WhiteBalancePreset) -> Unit,
    onToggleLog: (Boolean) -> Unit,
    onTogglePreviewLut: (Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp)
            .clip(RoundedCornerShape(22.dp))
            .background(CineGlassBg)
            .border(0.8.dp, CineGlassBorder, RoundedCornerShape(22.dp))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // 1. Depth / Aperture (f/2.0 .. f/16.0)
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Column(modifier = Modifier.width(62.dp)) {
                Text("PROF.", color = Color(0x99FFFFFF), fontSize = 9.sp, fontWeight = FontWeight.Bold)
                Text("Æ’/${"%.1f".format(fStop)}", color = CineYellow, fontSize = 14.sp, fontWeight = FontWeight.Bold)
            }
            Slider(
                value = fStop,
                onValueChange = onFStopChange,
                valueRange = 2.0f..16.0f,
                modifier = Modifier.weight(1f).height(26.dp),
                colors = SliderDefaults.colors(
                    thumbColor = CineYellow,
                    activeTrackColor = CineYellow,
                    inactiveTrackColor = Color(0x44FFFFFF)
                )
            )
        }

        // 2. Shutter Speed (Auto / 1/24 .. 1/250)
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("OBTURACIÃ“N (SHUTTER)", color = Color(0x99FFFFFF), fontSize = 9.sp, fontWeight = FontWeight.Bold)
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                ShutterPreset.entries.forEach { preset ->
                    val selected = shutter == preset
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(if (selected) CineYellow else Color(0x28FFFFFF))
                            .clickable { onShutterSelect(preset) }
                            .padding(horizontal = 10.dp, vertical = 5.dp)
                    ) {
                        Text(
                            text = preset.label,
                            color = if (selected) Color.Black else Color.White,
                            fontSize = 11.sp,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
                        )
                    }
                }
            }
        }

        // 3. White Balance (Auto / Kelvin)
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("BALANCE DE BLANCOS (KELVIN)", color = Color(0x99FFFFFF), fontSize = 9.sp, fontWeight = FontWeight.Bold)
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                WhiteBalancePreset.entries.forEach { wb ->
                    val selected = whiteBalance == wb
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(if (selected) CineYellow else Color(0x28FFFFFF))
                            .clickable { onWhiteBalanceSelect(wb) }
                            .padding(horizontal = 10.dp, vertical = 5.dp)
                    ) {
                        Text(
                            text = wb.label,
                            color = if (selected) Color.Black else Color.White,
                            fontSize = 11.sp,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
                        )
                    }
                }
            }
        }

        // 4. Apple Log + Preview LUT Monitoring
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .clip(CircleShape)
                    .background(if (logEnabled) Color(0x33FFD60A) else Color(0x22FFFFFF))
                    .border(0.8.dp, if (logEnabled) CineYellow else CineGlassBorder, CircleShape)
                    .clickable(enabled = !isRecording) { onToggleLog(!logEnabled) }
                    .padding(vertical = 7.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = if (logEnabled) "Perfil Log: ACTIVO" else "Perfil Log: NO",
                    color = if (logEnabled) CineYellow else Color.White,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
            Box(
                modifier = Modifier
                    .weight(1f)
                    .clip(CircleShape)
                    .background(if (logEnabled && previewLut) Color(0x33FFD60A) else Color(0x22FFFFFF))
                    .border(0.8.dp, if (logEnabled && previewLut) CineYellow else CineGlassBorder, CircleShape)
                    .clickable(enabled = logEnabled) { onTogglePreviewLut(!previewLut) }
                    .padding(vertical = 7.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = if (previewLut) "Preview LUT: SÃ" else "Preview LUT: NO",
                    color = if (logEnabled && previewLut) CineYellow else Color(0x88FFFFFF),
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }
    }
}