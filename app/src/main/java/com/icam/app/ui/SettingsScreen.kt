package com.icam.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowBackIosNew
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.icam.app.camera.*

private val IosBg = Color(0xFF000000)
private val IosCard = Color(0xFF1C1C1E)
private val IosDivider = Color(0xFF2C2C2E)
private val IosGreen = Color(0xFF34C759)
private val IosBlue = Color(0xFF0A84FF)
private val IosSecondary = Color(0xFF8E8E93)

@Composable
fun SettingsScreen(
    settings: ICamSettings,
    onUpdate: (ICamSettings) -> Unit,
    onClose: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(IosBg)
            .systemBarsPadding()
    ) {
        // iOS Top Navigation Bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                modifier = Modifier
                    .clip(CircleShape)
                    .background(IosCard)
                    .clickable { onClose() }
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Icon(Icons.Rounded.ArrowBackIosNew, contentDescription = "Volver", tint = IosBlue, modifier = Modifier.size(15.dp))
                Text("Cámara", color = IosBlue, fontSize = 14.sp, fontWeight = FontWeight.Medium)
            }
            Spacer(Modifier.width(16.dp))
            Text("Ajustes de iCam", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold)
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp)
        ) {
            // 1. GRABAR VIDEO
            SettingsSection("GRABAR VIDEO", "Se recomienda 4K a 30 fps para movimiento natural o 4K a 24 fps para tomas estáticas cinematográficas.") {
                VideoQuality.entries.forEachIndexed { idx, q ->
                    RadioRow(
                        title = when (q) {
                            VideoQuality.UHD_4K_24 -> "4K a 24 fps (Cine)"
                            VideoQuality.UHD_4K_30 -> "4K a 30 fps (Recomendado)"
                            VideoQuality.FHD_30 -> "1080p HD a 30 fps"
                            VideoQuality.FHD_60 -> "1080p HD a 60 fps"
                        },
                        selected = settings.videoQuality == q,
                        onClick = { onUpdate(settings.copy(videoQuality = q)) }
                    )
                    if (idx < VideoQuality.entries.lastIndex) RowDivider()
                }
                RowDivider()
                ToggleRow("Estabilización mejorada", settings.enhancedStabilization) {
                    onUpdate(settings.copy(enhancedStabilization = it))
                }
                RowDivider()
                ToggleRow("Video HDR (HEVC)", settings.hdrVideo) {
                    onUpdate(settings.copy(hdrVideo = it))
                }
                RowDivider()
                ToggleRow("Bloquear cámara al grabar", settings.lockCameraInVideo) {
                    onUpdate(settings.copy(lockCameraInVideo = it))
                }
                RowDivider()
                ToggleRow("Bloquear balance de blancos", settings.lockWhiteBalance) {
                    onUpdate(settings.copy(lockWhiteBalance = it))
                }
                RowDivider()
                ToggleRow("Apple Log / Video plano", settings.proResLogMode) {
                    onUpdate(settings.copy(proResLogMode = it))
                }
            }

            // 2. GRABAR SONIDO
            SettingsSection("GRABAR SONIDO") {
                AudioRecordMode.entries.forEachIndexed { idx, mode ->
                    RadioRow(mode.label, settings.audioMode == mode) {
                        onUpdate(settings.copy(audioMode = mode))
                    }
                    if (idx < AudioRecordMode.entries.lastIndex) RowDivider()
                }
            }

            // 3. FORMATOS Y PRORAW
            SettingsSection("FORMATOS", "Alta eficiencia guarda en HEIF. El control de ProRAW permite disparar en DNG crudo de sensor completo (50 MP o 12 MP) sin postprocesado.") {
                RadioRow("Alta eficiencia (HEIF)", settings.defaultFormat == CaptureFormat.HEIF) {
                    onUpdate(settings.copy(defaultFormat = CaptureFormat.HEIF, lastFormat = CaptureFormat.HEIF))
                }
                RowDivider()
                RadioRow("Más compatible (JPG)", settings.defaultFormat == CaptureFormat.JPEG) {
                    onUpdate(settings.copy(defaultFormat = CaptureFormat.JPEG, lastFormat = CaptureFormat.JPEG))
                }
                RowDivider()
                ToggleRow("Control de ProRAW y resolución", settings.proRawControlEnabled) {
                    onUpdate(settings.copy(proRawControlEnabled = it))
                }
                RowDivider()
                RadioRow("Resolución base: 12 MP (Rápido)", settings.defaultResolution == PhotoResolution.MP12) {
                    onUpdate(settings.copy(defaultResolution = PhotoResolution.MP12, lastResolution = PhotoResolution.MP12))
                }
                RowDivider()
                RadioRow("Resolución base: 50 MP (Sensor completo)", settings.defaultResolution == PhotoResolution.MP50) {
                    onUpdate(settings.copy(defaultResolution = PhotoResolution.MP50, lastResolution = PhotoResolution.MP50))
                }
            }

            // 4. CÁMARA FUSIÓN (24mm / 28mm / 35mm)
            SettingsSection("CÁMARA FUSIÓN", "Toca el botón 1x para alternar entre los lentes virtuales del sensor principal (24 mm, 28 mm y 35 mm).") {
                ToggleRow("Lente 28 mm (1.2x)", settings.fusion28mmEnabled) {
                    onUpdate(settings.copy(fusion28mmEnabled = it))
                }
                RowDivider()
                ToggleRow("Lente 35 mm (1.5x)", settings.fusion35mmEnabled) {
                    onUpdate(settings.copy(fusion35mmEnabled = it))
                }
                RowDivider()
                FusionFocal.entries.forEachIndexed { idx, focal ->
                    RadioRow("Predeterminado: ${focal.mmLabel} (${focal.zoom}x)", settings.defaultFusionFocal == focal) {
                        onUpdate(settings.copy(defaultFusionFocal = focal))
                    }
                    if (idx < FusionFocal.entries.lastIndex) RowDivider()
                }
            }

            // 5. CONSERVAR CONFIGURACIÓN
            SettingsSection("CONSERVAR CONFIGURACIÓN", "Mantiene tus últimos ajustes activos al cerrar y volver a abrir iCam.") {
                ToggleRow("Modo de cámara", settings.preserveCameraMode) {
                    onUpdate(settings.copy(preserveCameraMode = it))
                }
                RowDivider()
                ToggleRow("Estilos fotográficos", settings.preserveStyle) {
                    onUpdate(settings.copy(preserveStyle = it))
                }
                RowDivider()
                ToggleRow("Control de ProRAW y resolución", settings.preserveProRaw) {
                    onUpdate(settings.copy(preserveProRaw = it))
                }
                RowDivider()
                ToggleRow("Ajuste de exposición", settings.preserveExposure) {
                    onUpdate(settings.copy(preserveExposure = it))
                }
            }

            // 6. COMPOSICIÓN Y LENTE
            SettingsSection("COMPOSICIÓN Y LENTE", "Mantener desactivado 'Voltear cámara frontal' evita que los textos salgan invertidos en selfies.") {
                ToggleRow("Cuadrícula", settings.showGrid) {
                    onUpdate(settings.copy(showGrid = it))
                }
                RowDivider()
                ToggleRow("Nivel horizontal", settings.showLevel) {
                    onUpdate(settings.copy(showLevel = it))
                }
                RowDivider()
                ToggleRow("Voltear cámara frontal", settings.mirrorFrontCamera) {
                    onUpdate(settings.copy(mirrorFrontCamera = it))
                }
                RowDivider()
                ToggleRow("Ráfaga con subir volumen", settings.volumeUpBurst) {
                    onUpdate(settings.copy(volumeUpBurst = it))
                }
                RowDivider()
                ToggleRow("Control Macro (botón flor)", settings.macroControl) {
                    onUpdate(settings.copy(macroControl = it))
                }
                RowDivider()
                ToggleRow("Corrección de lente", settings.lensCorrection) {
                    onUpdate(settings.copy(lensCorrection = it))
                }
            }

            // 7. INDICADORES (iOS 26)
            SettingsSection("INDICADORES") {
                ToggleRow("Indicador de Flash", settings.showFlashIndicator) {
                    onUpdate(settings.copy(showFlashIndicator = it))
                }
                RowDivider()
                ToggleRow("Indicador de Estilos Fotográficos", settings.showStyleIndicator) {
                    onUpdate(settings.copy(showStyleIndicator = it))
                }
            }

            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun SettingsSection(
    title: String,
    footer: String? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            text = title,
            color = IosSecondary,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.padding(start = 14.dp)
        )
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .background(IosCard),
            content = content
        )
        if (footer != null) {
            Text(
                text = footer,
                color = IosSecondary,
                fontSize = 11.sp,
                lineHeight = 15.sp,
                modifier = Modifier.padding(horizontal = 14.dp)
            )
        }
    }
}

@Composable
private fun ToggleRow(title: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onCheckedChange(!checked) }
            .padding(horizontal = 16.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(title, color = Color.White, fontSize = 15.sp, modifier = Modifier.weight(1f))
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Color.White,
                checkedTrackColor = IosGreen,
                uncheckedThumbColor = Color.White,
                uncheckedTrackColor = Color(0xFF39393D),
                uncheckedBorderColor = Color.Transparent
            )
        )
    }
}

@Composable
private fun RadioRow(title: String, selected: Boolean, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onClick() }
            .padding(horizontal = 16.dp, vertical = 13.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(title, color = Color.White, fontSize = 15.sp, modifier = Modifier.weight(1f))
        if (selected) {
            Icon(Icons.Rounded.Check, contentDescription = "Seleccionado", tint = IosBlue, modifier = Modifier.size(18.dp))
        }
    }
}

@Composable
private fun RowDivider() {
    HorizontalDivider(
        modifier = Modifier.padding(start = 16.dp),
        thickness = 0.6.dp,
        color = IosDivider
    )
}