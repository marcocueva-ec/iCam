package com.icam.app.ui

import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.util.Size
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.icam.app.camera.*
import com.icam.app.processing.ImageProcessor
import com.icam.app.utils.SoundAndHaptics
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

private val PeYellow = Color(0xFFFFD60A)
private val PeGlass = Color(0xCC1C1C1E)
private val PeBorder = Color(0x44FFFFFF)

private enum class EditorTab(val label: String) {
    ADJUST("Ajustar"),
    STYLES("Estilos"),
    PORTRAIT("Retrato \u0192"),
    CROP("Recortar")
}

private enum class AdjustParam(val label: String) {
    EXPOSURE("Exposici\u00F3n"),
    CONTRAST("Contraste"),
    SHADOWS("Sombras"),
    HIGHLIGHTS("Luces"),
    WARMTH("Calidez"),
    SATURATION("Saturaci\u00F3n")
}

@Composable
fun PhotoEditorScreen(
    item: GalleryItem,
    onCancel: () -> Unit,
    onSaved: (Uri) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val soundAndHaptics = remember { SoundAndHaptics(context) }

    var params by remember(item.uri) { mutableStateOf(PhotoEditParams()) }
    var activeTab by remember { mutableStateOf(EditorTab.ADJUST) }
    var activeAdjust by remember { mutableStateOf(AdjustParam.EXPOSURE) }

    var previewSource by remember(item.uri) { mutableStateOf<Bitmap?>(null) }
    var renderedPreview by remember(item.uri) { mutableStateOf<Bitmap?>(null) }
    var isSaving by remember { mutableStateOf(false) }

    // Load compact working source for responsive real-time preview
    LaunchedEffect(item.uri) {
        previewSource = withContext(Dispatchers.IO) {
            try {
                val src = ImageDecoder.createSource(context.contentResolver, item.uri)
                ImageDecoder.decodeBitmap(src) { decoder, info, _ ->
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    val maxDim = maxOf(info.size.width, info.size.height)
                    if (maxDim > 1100) {
                        decoder.setTargetSampleSize((maxDim / 960).coerceAtLeast(2))
                    }
                }
            } catch (_: Exception) {
                try {
                    context.contentResolver.loadThumbnail(item.uri, Size(960, 960), null)
                } catch (_: Exception) { null }
            }
        }
    }

    // Re-render preview whenever any parameter changes
    LaunchedEffect(previewSource, params) {
        val src = previewSource ?: return@LaunchedEffect
        renderedPreview = withContext(Dispatchers.Default) {
            ImageProcessor.renderEditedPhoto(src, params)
        }
    }

    fun saveFullResolution() {
        if (isSaving) return
        isSaving = true
        scope.launch(Dispatchers.Default) {
            val fullSrc = try {
                val src = ImageDecoder.createSource(context.contentResolver, item.uri)
                ImageDecoder.decodeBitmap(src) { decoder, info, _ ->
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    val maxDim = maxOf(info.size.width, info.size.height)
                    if (maxDim > 3200) {
                        decoder.setTargetSampleSize((maxDim / 2800).coerceAtLeast(2))
                    }
                }
            } catch (_: Exception) {
                previewSource
            }

            if (fullSrc != null) {
                val edited = ImageProcessor.renderEditedPhoto(fullSrc, params)
                if (fullSrc !== previewSource) fullSrc.recycle()
                val preferHeif = item.displayName.endsWith(".heic", ignoreCase = true)
                val saved = ImageProcessor.saveBitmapToGallery(context, edited, preferHeif = preferHeif, prefix = "ICAM_EDIT")
                edited.recycle()
                withContext(Dispatchers.Main) {
                    isSaving = false
                    if (saved != null) {
                        soundAndHaptics.shutterHaptic()
                        onSaved(saved.first)
                    }
                }
            } else {
                withContext(Dispatchers.Main) { isSaving = false }
            }
        }
    }

    val currentAdjustValue = when (activeAdjust) {
        AdjustParam.EXPOSURE -> params.exposure
        AdjustParam.CONTRAST -> params.contrast
        AdjustParam.SHADOWS -> params.shadows
        AdjustParam.HIGHLIGHTS -> params.highlights
        AdjustParam.WARMTH -> params.warmth
        AdjustParam.SATURATION -> params.saturation
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .systemBarsPadding()
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Top Bar: Cancelar Â· Restablecer Â· Listo
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Cancelar",
                    color = Color(0xCCFFFFFF),
                    fontSize = 14.sp,
                    modifier = Modifier
                        .clip(CircleShape)
                        .clickable(enabled = !isSaving) { onCancel() }
                        .padding(horizontal = 8.dp, vertical = 6.dp)
                )

                Row(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(PeGlass)
                        .border(0.7.dp, PeBorder, CircleShape)
                        .clickable(enabled = !isSaving) {
                            soundAndHaptics.tickHaptic()
                            params = PhotoEditParams()
                        }
                        .padding(horizontal = 10.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Icon(Icons.Rounded.Refresh, contentDescription = null, tint = PeYellow, modifier = Modifier.size(14.dp))
                    Text("Original", color = PeYellow, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                }

                Box(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(PeYellow)
                        .clickable(enabled = !isSaving) { saveFullResolution() }
                        .padding(horizontal = 14.dp, vertical = 6.dp)
                ) {
                    Text("Listo", color = Color.Black, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                }
            }

            // Live Edited Photo Canvas
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .padding(horizontal = 10.dp)
                    .clip(RoundedCornerShape(18.dp))
                    .background(Color(0xFF0C0C0E)),
                contentAlignment = Alignment.Center
            ) {
                if (renderedPreview != null) {
                    Image(
                        bitmap = renderedPreview!!.asImageBitmap(),
                        contentDescription = "Foto editada",
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    CircularProgressIndicator(color = PeYellow, modifier = Modifier.size(30.dp))
                }
            }

            // Tool Control Deck
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                when (activeTab) {
                    EditorTab.ADJUST -> {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp)
                                .clip(RoundedCornerShape(20.dp))
                                .background(PeGlass)
                                .border(0.7.dp, PeBorder, RoundedCornerShape(20.dp))
                                .padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                AdjustParam.entries.forEach { ap ->
                                    val selected = ap == activeAdjust
                                    Box(
                                        modifier = Modifier
                                            .clip(CircleShape)
                                            .background(if (selected) PeYellow else Color(0x28FFFFFF))
                                            .clickable {
                                                soundAndHaptics.tickHaptic()
                                                activeAdjust = ap
                                            }
                                            .padding(horizontal = 11.dp, vertical = 6.dp)
                                    ) {
                                        Text(
                                            text = ap.label,
                                            color = if (selected) Color.Black else Color.White,
                                            fontSize = 11.sp,
                                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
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
                                    text = "${if (currentAdjustValue >= 0) "+" else ""}${(currentAdjustValue * 100).roundToInt()}",
                                    color = PeYellow,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.width(38.dp)
                                )
                                Slider(
                                    value = currentAdjustValue,
                                    onValueChange = { v ->
                                        val s = (v * 20f).roundToInt() / 20f
                                        params = when (activeAdjust) {
                                            AdjustParam.EXPOSURE -> params.copy(exposure = s)
                                            AdjustParam.CONTRAST -> params.copy(contrast = s)
                                            AdjustParam.SHADOWS -> params.copy(shadows = s)
                                            AdjustParam.HIGHLIGHTS -> params.copy(highlights = s)
                                            AdjustParam.WARMTH -> params.copy(warmth = s)
                                            AdjustParam.SATURATION -> params.copy(saturation = s)
                                        }
                                    },
                                    valueRange = -1f..1f,
                                    modifier = Modifier.weight(1f).height(28.dp),
                                    colors = SliderDefaults.colors(
                                        thumbColor = PeYellow,
                                        activeTrackColor = PeYellow,
                                        inactiveTrackColor = Color(0x44FFFFFF)
                                    )
                                )
                            }
                        }
                    }

                    EditorTab.STYLES -> {
                        PhotographicStylesSheet(
                            selectedStyle = params.style,
                            tone = params.styleTone,
                            color = params.styleColor,
                            palette = params.stylePalette,
                            onStyleSelect = {
                                soundAndHaptics.tickHaptic()
                                params = params.copy(style = it)
                            },
                            onPadChange = { t, c -> params = params.copy(styleTone = t, styleColor = c) },
                            onPaletteChange = { p -> params = params.copy(stylePalette = p) },
                            onReset = {
                                soundAndHaptics.tickHaptic()
                                params = params.copy(
                                    style = PhotographicStyle.STANDARD,
                                    styleTone = 0f,
                                    styleColor = 0f,
                                    stylePalette = 0.75f
                                )
                            }
                        )
                    }

                    EditorTab.PORTRAIT -> {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Box(
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .background(if (params.portraitEnabled) PeYellow else PeGlass)
                                    .border(0.8.dp, if (params.portraitEnabled) PeYellow else PeBorder, CircleShape)
                                    .clickable {
                                        soundAndHaptics.tickHaptic()
                                        params = params.copy(portraitEnabled = !params.portraitEnabled)
                                    }
                                    .padding(horizontal = 16.dp, vertical = 6.dp)
                            ) {
                                Text(
                                    text = if (params.portraitEnabled) "Desenfoque Retrato: ACTIVO" else "Activar Retrato \u0192",
                                    color = if (params.portraitEnabled) Color.Black else PeYellow,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                            if (params.portraitEnabled) {
                                PortraitControlBar(
                                    fStop = params.portraitFStop,
                                    lighting = params.portraitLighting,
                                    onFStopChange = { params = params.copy(portraitFStop = (it * 10f).roundToInt() / 10f) },
                                    onLightingChange = {
                                        soundAndHaptics.tickHaptic()
                                        params = params.copy(portraitLighting = it)
                                    }
                                )
                            }
                        }
                    }

                    EditorTab.CROP -> {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp)
                                .clip(RoundedCornerShape(18.dp))
                                .background(PeGlass)
                                .border(0.7.dp, PeBorder, RoundedCornerShape(18.dp))
                                .padding(12.dp),
                            horizontalArrangement = Arrangement.SpaceEvenly
                        ) {
                            val opts: List<Pair<String, AspectRatioMode?>> = listOf(
                                "Original" to null,
                                "4:3" to AspectRatioMode.RATIO_4_3,
                                "16:9" to AspectRatioMode.RATIO_16_9,
                                "1:1" to AspectRatioMode.RATIO_1_1
                            )
                            opts.forEach { (lbl, aspect) ->
                                val selected = params.cropAspect == aspect
                                Box(
                                    modifier = Modifier
                                        .clip(CircleShape)
                                        .background(if (selected) PeYellow else Color(0x28FFFFFF))
                                        .clickable {
                                            soundAndHaptics.tickHaptic()
                                            params = params.copy(cropAspect = aspect)
                                        }
                                        .padding(horizontal = 14.dp, vertical = 7.dp)
                                ) {
                                    Text(
                                        text = lbl,
                                        color = if (selected) Color.Black else Color.White,
                                        fontSize = 12.sp,
                                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
                                    )
                                }
                            }
                        }
                    }
                }

                // Bottom Tab Selector
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.SpaceEvenly
                ) {
                    EditorTab.entries.forEach { tab ->
                        val selected = tab == activeTab
                        Box(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(if (selected) Color(0x33FFD60A) else Color.Transparent)
                                .border(if (selected) 0.7.dp else 0.dp, if (selected) PeYellow else Color.Transparent, CircleShape)
                                .clickable {
                                    soundAndHaptics.tickHaptic()
                                    activeTab = tab
                                }
                                .padding(horizontal = 12.dp, vertical = 6.dp)
                        ) {
                            Text(
                                text = tab.label,
                                color = if (selected) PeYellow else Color(0xAAFFFFFF),
                                fontSize = 12.sp,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
                            )
                        }
                    }
                }
            }
        }

        if (isSaving) {
            Box(
                modifier = Modifier.fillMaxSize().background(Color(0xAA000000)),
                contentAlignment = Alignment.Center
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    CircularProgressIndicator(color = PeYellow)
                    Text("Guardando edici\u00F3n...", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}