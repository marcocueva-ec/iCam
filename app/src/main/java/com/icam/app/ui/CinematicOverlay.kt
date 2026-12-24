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
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.GpsFixed
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Icon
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
private val CineOrange = Color(0xFFFF9F0A)
private val CineGlassBg = Color(0xCC141416)
private val CineGlassBorder = Color(0x44FFFFFF)

/**
 * User-initiated Manual Tracking Lock Overlay.
 * Draws crisp yellow tracking corners ONLY when the user explicitly locks onto a target.
 */
@Composable
fun ManualTrackingOverlay(
    target: TrackedTargetBox?,
    isArmed: Boolean,
    onReleaseLock: () -> Unit,
    modifier: Modifier = Modifier
) {
    Box(modifier = modifier.fillMaxSize()) {
        if (target != null) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val w = size.width
                val h = size.height
                val l = target.left * w
                val t = target.top * h
                val r = target.right * w
                val b = target.bottom * h
                val boxW = (r - l).coerceAtLeast(52.dp.toPx())
                val boxH = (b - t).coerceAtLeast(52.dp.toPx())
                val cornerLen = (minOf(boxW, boxH) * 0.28f).coerceIn(12.dp.toPx(), 24.dp.toPx())

                val color = if (target.isLost) CineOrange else CineYellow
                val stroke = 2.6.dp.toPx()

                // Outer tracking corner brackets
                drawLine(color, Offset(l, t), Offset(l + cornerLen, t), stroke, StrokeCap.Round)
                drawLine(color, Offset(l, t), Offset(l, t + cornerLen), stroke, StrokeCap.Round)
                drawLine(color, Offset(r, t), Offset(r - cornerLen, t), stroke, StrokeCap.Round)
                drawLine(color, Offset(r, t), Offset(r, t + cornerLen), stroke, StrokeCap.Round)
                drawLine(color, Offset(l, b), Offset(l + cornerLen, b), stroke, StrokeCap.Round)
                drawLine(color, Offset(l, b), Offset(l, b - cornerLen), stroke, StrokeCap.Round)
                drawLine(color, Offset(r, b), Offset(r - cornerLen, b), stroke, StrokeCap.Round)
                drawLine(color, Offset(r, b), Offset(r, b - cornerLen), stroke, StrokeCap.Round)

                // Center lock crosshair dot
                val cx = (l + r) * 0.5f
                val cy = (t + b) * 0.5f
                val arm = 5.dp.toPx()
                drawLine(color, Offset(cx - arm, cy), Offset(cx + arm, cy), 1.4.dp.toPx(), StrokeCap.Round)
                drawLine(color, Offset(cx, cy - arm), Offset(cx, cy + arm), 1.4.dp.toPx(), StrokeCap.Round)
            }
        }

        val pillText = when {
            target != null && target.isLost -> "REENFOCANDO OBJETIVO"
            target != null -> "TRACKING LOCK"
            isArmed -> "TOCA UN OBJETO PARA SEGUIR"
            else -> null
        }

        if (pillText != null) {
            Row(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 10.dp)
                    .clip(CircleShape)
                    .background(if (target != null) CineYellow else Color(0xCC000000))
                    .border(0.8.dp, CineYellow, CircleShape)
                    .clickable { onReleaseLock() }
                    .padding(horizontal = 10.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.GpsFixed,
                    contentDescription = null,
                    tint = if (target != null) Color.Black else CineYellow,
                    modifier = Modifier.size(12.dp)
                )
                Text(
                    text = pillText,
                    color = if (target != null) Color.Black else CineYellow,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 0.5.sp
                )
                if (target != null) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "Soltar",
                        tint = Color.Black,
                        modifier = Modifier.size(12.dp)
                    )
                }
            }
        }
    }
}

@Composable
fun CinematicQuickBar(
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
            text = if (shutter == ShutterPreset.AUTO) "Shutter: Auto" else shutter.label,
            color = if (shutter != ShutterPreset.AUTO) CineYellow else Color.White,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold
        )
        Text("\u00B7", color = Color(0x66FFFFFF), fontSize = 11.sp)
        Text(
            text = whiteBalance.label,
            color = if (whiteBalance != WhiteBalancePreset.AUTO) CineYellow else Color.White,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold
        )
        if (logEnabled) {
            Text("\u00B7", color = Color(0x66FFFFFF), fontSize = 11.sp)
            Text(
                text = if (previewLut) "LOG+LUT" else "LOG",
                color = CineYellow,
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold
            )
        }
    }
}

@Composable
fun CinematicProControlTray(
    shutter: ShutterPreset,
    whiteBalance: WhiteBalancePreset,
    logEnabled: Boolean,
    previewLut: Boolean,
    isRecording: Boolean,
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
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("OBTURACI\u00D3N (SHUTTER)", color = Color(0x99FFFFFF), fontSize = 9.sp, fontWeight = FontWeight.Bold)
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

        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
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
                    text = if (previewLut) "Preview LUT: S\u00CD" else "Preview LUT: NO",
                    color = if (logEnabled && previewLut) CineYellow else Color(0x88FFFFFF),
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }
    }
}