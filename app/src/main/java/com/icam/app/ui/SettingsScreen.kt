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
                Text("C\u00E1mara", color = IosBlue, fontSize = 14.sp, fontWeight = FontWeight.Medium)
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
            // 1. GRABAR VIDEO Y MODO CINE
            SettingsSection(
                "GRABAR VIDEO Y MODO CINE",
                "4K a 30 fps ofrece fluidez diaria y 4K a 24 fps aporta desenfoque de movimiento cinematogr\u00E1fico. El blur en vivo previsualiza la profundidad de campo en Modo Cine."
            ) {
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
                ToggleRow("Desenfoque en vivo (Modo Cine)", settings.liveCinematicBlur) {
                    onUpdate(settings.copy(liveCinematicBlur = it))
                }
                RowDivider()
                ToggleRow("Estabilizaci\u00F3n mejorada", settings.enhancedStabilization) {
                    onUpdate(settings.copy(enhancedStabilization = it))
                }
                RowDivider()
                ToggleRow("Video HDR (HEVC)", settings.hdrVideo) {
                    onUpdate(settings.copy(hdrVideo = it))
                }
                RowDivider()
                ToggleRow("Bloquear c\u00E1mara al grabar", settings.lockCameraInVideo) {
                    onUpdate(settings.copy(lockCameraInVideo = it))
                }
                RowDivider()
                ToggleRow("Bloquear balance de blancos", settings.lockWhiteBalance) {
                    onUpdate(settings.copy(lockWhiteBalance = it))
                }
                RowDivider()
                ToggleRow("Video Log (perfil plano)", settings.proResLogMode) {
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

            // 3. FOTOGRAFIA COMPUTACIONAL (SMART HDR, NOCHE, LIVE, RETRATO AUTO)
            SettingsSection(
                "FOTOGRAF\u00CDA INTELIGENTE",
                "Smart HDR fusiona 3 exposiciones para proteger cielos y levantar sombras. Retrato autom\u00E1tico muestra el bot\u00F3n \u0192 cuando detecta personas en modo Foto."
            ) {
                ToggleRow("Smart HDR (fusi\u00F3n 3 exposiciones)", settings.smartHdrEnabled) {
                    onUpdate(settings.copy(smartHdrEnabled = it))
                }
                RowDivider()
                ToggleRow("Modo Noche autom\u00E1tico", settings.nightModeAuto) {
                    onUpdate(settings.copy(nightModeAuto = it))
                }
                RowDivider()
                ToggleRow("Live Photos", settings.livePhotosEnabled) {
                    onUpdate(settings.copy(livePhotosEnabled = it))
                }
                RowDivider()
                ToggleRow("Retrato autom\u00E1tico en modo Foto", settings.autoPortraitInPhoto) {
                    onUpdate(settings.copy(autoPortraitInPhoto = it))
                }
            }

            // 4. FORMATOS Y PRORAW
            SettingsSection(
                "FORMATOS",
                "Alta eficiencia guarda en HEIF. El control de ProRAW permite disparar en DNG crudo de sensor completo sin postprocesado."
            ) {
                RadioRow("Alta eficiencia (HEIF)", settings.defaultFormat == CaptureFormat.HEIF) {
                    onUpdate(settings.copy(defaultFormat = CaptureFormat.HEIF, lastFormat = CaptureFormat.HEIF))
                }
                RowDivider()
                RadioRow("M\u00E1s compatible (JPG)", settings.defaultFormat == CaptureFormat.JPEG) {
                    onUpdate(settings.copy(defaultFormat = CaptureFormat.JPEG, lastFormat = CaptureFormat.JPEG))
                }
                RowDivider()
                ToggleRow("Control de ProRAW y resoluci\u00F3n", settings.proRawControlEnabled) {
                    onUpdate(settings.copy(proRawControlEnabled = it))
                }
                RowDivider()
                RadioRow("Resoluci\u00F3n base: 12 MP (R\u00E1pido)", settings.defaultResolution == PhotoResolution.MP12) {
                    onUpdate(settings.copy(defaultResolution = PhotoResolution.MP12, lastResolution = PhotoResolution.MP12))
                }
                RowDivider()
                RadioRow("Resoluci\u00F3n base: 50 MP (Sensor completo)", settings.defaultResolution == PhotoResolution.MP50) {
                    onUpdate(settings.copy(defaultResolution = PhotoResolution.MP50, lastResolution = PhotoResolution.MP50))
                }
            }

            // 5. CAMARA FUSION
            SettingsSection(
                "C\u00C1MARA FUSI\u00D3N",
                "Toca el bot\u00F3n 1x para alternar entre los lentes virtuales del sensor principal (24 mm, 28 mm y 35 mm)."
            ) {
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

            // 6. CONSERVAR CONFIGURACION
            SettingsSection("CONSERVAR CONFIGURACI\u00D3N") {
                ToggleRow("Modo de c\u00E1mara", settings.preserveCameraMode) {
                    onUpdate(settings.copy(preserveCameraMode = it))
                }
                RowDivider()
                ToggleRow("Estilos fotogr\u00E1ficos", settings.preserveStyle) {
                    onUpdate(settings.copy(preserveStyle = it))
                }
                RowDivider()
                ToggleRow("Control de ProRAW y resoluci\u00F3n", settings.preserveProRaw) {
                    onUpdate(settings.copy(preserveProRaw = it))
                }
                RowDivider()
                ToggleRow("Ajuste de exposici\u00F3n", settings.preserveExposure) {
                    onUpdate(settings.copy(preserveExposure = it))
                }
            }

            // 7. COMPOSICION Y LENTE
            SettingsSection(
                "COMPOSICI\u00D3N Y LENTE",
                "Desactivar 'Voltear c\u00E1mara frontal' evita que los textos salgan invertidos en selfies. Mant\u00E9n pulsado el bot\u00F3n de 6 puntos para abrir estos ajustes al instante."
            ) {
                ToggleRow("Cuadr\u00EDcula", settings.showGrid) {
                    onUpdate(settings.copy(showGrid = it))
                }
                RowDivider()
                ToggleRow("Nivel horizontal y cenital", settings.showLevel) {
                    onUpdate(settings.copy(showLevel = it))
                }
                RowDivider()
                ToggleRow("Voltear c\u00E1mara frontal", settings.mirrorFrontCamera) {
                    onUpdate(settings.copy(mirrorFrontCamera = it))
                }
                RowDivider()
                ToggleRow("R\u00E1faga con subir volumen", settings.volumeUpBurst) {
                    onUpdate(settings.copy(volumeUpBurst = it))
                }
                RowDivider()
                ToggleRow("Control Macro (bot\u00F3n flor)", settings.macroControl) {
                    onUpdate(settings.copy(macroControl = it))
                }
                RowDivider()
                ToggleRow("Correcci\u00F3n de lente", settings.lensCorrection) {
                    onUpdate(settings.copy(lensCorrection = it))
                }
            }

            // 8. INDICADORES
            SettingsSection("INDICADORES") {
                ToggleRow("Indicador de Flash", settings.showFlashIndicator) {
                    onUpdate(settings.copy(showFlashIndicator = it))
                }
                RowDivider()
                ToggleRow("Indicador de Estilos Fotogr\u00E1ficos", settings.showStyleIndicator) {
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