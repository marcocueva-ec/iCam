package com.icam.app.ui

import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.icam.app.camera.*
import com.icam.app.data.CinematicMetadataStore
import com.icam.app.processing.CinematicEngine
import com.icam.app.utils.SoundAndHaptics
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.roundToInt

private val EditYellow = Color(0xFFFFD60A)
private val EditGlass = Color(0xCC1C1C1E)
private val EditBorder = Color(0x44FFFFFF)

@Composable
fun CinematicEditorScreen(
    item: GalleryItem,
    onCancel: () -> Unit,
    onExported: (Uri, String) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val soundAndHaptics = remember { SoundAndHaptics(context) }

    var durationMs by remember(item.uri) { mutableLongStateOf(item.durationMs.coerceAtLeast(1000L)) }
    var meta by remember(item.uri) {
        mutableStateOf(CinematicMetadataStore.load(context, item.displayName, item.durationMs))
    }

    var currentTimeMs by remember(item.uri) { mutableLongStateOf(0L) }
    var isPlaying by remember(item.uri) { mutableStateOf(false) }
    var isEditingUnlocked by remember(item.uri) { mutableStateOf(true) }
    var showFStopSlider by remember(item.uri) { mutableStateOf(false) }
    var precisionScrub by remember(item.uri) { mutableStateOf(false) }
    var selectedKeyframeTimeMs by remember(item.uri) { mutableStateOf<Long?>(null) }

    var previewBitmap by remember(item.uri) { mutableStateOf<Bitmap?>(null) }
    var detectedFaces by remember(item.uri) { mutableStateOf<List<TrackedFace>>(emptyList()) }
    var filmstripThumbs by remember(item.uri) { mutableStateOf<List<Bitmap>>(emptyList()) }
    var previewSize by remember { mutableStateOf(IntSize.Zero) }
    var timelineWidthPx by remember { mutableFloatStateOf(1f) }

    // Export state
    var isExporting by remember { mutableStateOf(false) }
    var exportProgress by remember { mutableFloatStateOf(0f) }
    var statusMessage by remember { mutableStateOf<String?>(null) }
    val cancelExportFlag = remember { AtomicBoolean(false) }

    // 1. Inspect real duration & build filmstrip thumbnails
    LaunchedEffect(item.uri) {
        val (realDur, thumbs) = withContext(Dispatchers.IO) {
            val retriever = MediaMetadataRetriever()
            var d = item.durationMs
            val strip = mutableListOf<Bitmap>()
            try {
                retriever.setDataSource(context, item.uri)
                val metaDur = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
                if (metaDur != null && metaDur > 0L) d = metaDur
                val safeD = d.coerceAtLeast(1000L)
                val count = 9
                for (i in 0 until count) {
                    val tUs = ((safeD * i) / (count - 1).coerceAtLeast(1)) * 1000L
                    val bmp = retriever.getScaledFrameAtTime(tUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 140, 180)
                    if (bmp != null) strip.add(bmp)
                }
            } catch (_: Exception) {
            } finally {
                try { retriever.release() } catch (_: Exception) {}
            }
            d.coerceAtLeast(1000L) to strip
        }
        durationMs = realDur
        filmstripThumbs = thumbs
        if (meta.durationMs <= 0L) {
            meta = meta.copy(durationMs = realDur)
        }
    }

    // 2. Render live preview frame with depth & Rack Focus whenever time or metadata changes
    LaunchedEffect(item.uri, currentTimeMs, meta.cinematicEnabled, meta.fStop, meta.keyframes) {
        if (isExporting) return@LaunchedEffect
        val (rendered, faces) = withContext(Dispatchers.Default) {
            val raw = CinematicEngine.extractPreviewFrame(context, item.uri, currentTimeMs, maxDim = 760)
                ?: return@withContext (null to emptyList())
            val resolved = CinematicMetadataStore.resolveFocusAt(meta, currentTimeMs)
            val fList = CinematicEngine.detectFacesFromBitmap(
                frame = raw,
                lockedFaceId = null,
                focusX = resolved.focusX,
                focusY = resolved.focusY,
                isFocusOnBackground = resolved.targetType == FocusTargetType.BACKGROUND
            )
            val out = CinematicEngine.renderCinematicFrame(raw, meta, currentTimeMs, useStreamSegmenter = false)
            raw.recycle()
            out to fList
        }
        if (rendered != null) {
            previewBitmap = rendered
            detectedFaces = faces
        }
    }

    // 3. Smooth preview playback loop showing bokeh + Rack Focus transitions
    LaunchedEffect(isPlaying, durationMs) {
        if (!isPlaying) return@LaunchedEffect
        while (isActive && isPlaying) {
            delay(180)
            val next = currentTimeMs + 180L
            if (next >= durationMs) {
                currentTimeMs = 0L
                isPlaying = false
            } else {
                currentTimeMs = next
            }
        }
    }

    fun addKeyframeAt(nx: Float, ny: Float, forcedTarget: FocusTargetType? = null) {
        if (!isEditingUnlocked) {
            scope.launch {
                statusMessage = "Desbloquea la ediciÃ³n para mover el enfoque"
                delay(1500)
                statusMessage = null
            }
            return
        }
        val hitFace = detectedFaces.firstOrNull { f ->
            nx in (f.left - 0.06f)..(f.right + 0.06f) &&
                ny in (f.top - 0.06f)..(f.bottom + 0.06f)
        }
        val target = forcedTarget ?: when {
            hitFace != null -> FocusTargetType.SUBJECT
            detectedFaces.isNotEmpty() -> FocusTargetType.BACKGROUND
            else -> FocusTargetType.POINT
        }
        val fx = hitFace?.centerX ?: nx
        val fy = hitFace?.centerY ?: ny

        val newKf = CinematicFocusKeyframe(
            timeMs = currentTimeMs,
            targetType = target,
            focusX = fx,
            focusY = fy,
            faceId = hitFace?.trackingId,
            isLocked = true,
            isUserCreated = true
        )
        val updatedKfs = CinematicMetadataStore.addOrReplaceKeyframe(meta.keyframes, newKf)
        meta = meta.copy(keyframes = updatedKfs)
        selectedKeyframeTimeMs = currentTimeMs
        soundAndHaptics.tickHaptic()
    }

    fun startExportAndFinish() {
        isPlaying = false
        CinematicMetadataStore.save(context, meta.copy(durationMs = durationMs))
        cancelExportFlag.set(false)
        isExporting = true
        exportProgress = 0f

        scope.launch(Dispatchers.Default) {
            val result = CinematicEngine.exportCinematicVideo(
                context = context,
                sourceUri = item.uri,
                meta = meta.copy(durationMs = durationMs),
                onProgress = { p ->
                    scope.launch(Dispatchers.Main) { exportProgress = p }
                },
                isCancelled = { cancelExportFlag.get() }
            )
            withContext(Dispatchers.Main) {
                isExporting = false
                if (result != null) {
                    soundAndHaptics.shutterHaptic()
                    onExported(result.first, result.second)
                } else if (!cancelExportFlag.get()) {
                    statusMessage = "Error al exportar el video Cine"
                    delay(2000)
                    statusMessage = null
                }
            }
        }
    }

    val activeResolved = remember(meta, currentTimeMs) {
        CinematicMetadataStore.resolveFocusAt(meta, currentTimeMs)
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .systemBarsPadding()
    ) {
        Column(modifier = Modifier.fillMaxSize()) {

            // TOP BAR: Cancelar Â· CINE Toggle Â· Æ’/2.8 Â· Lock Â· Listo
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Cancelar",
                    color = Color(0xCCFFFFFF),
                    fontSize = 14.sp,
                    modifier = Modifier
                        .clip(CircleShape)
                        .clickable(enabled = !isExporting) { onCancel() }
                        .padding(horizontal = 8.dp, vertical = 6.dp)
                )

                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    // Yellow CINE on/off pill
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(if (meta.cinematicEnabled) EditYellow else Color(0x33FFFFFF))
                            .clickable(enabled = !isExporting) {
                                soundAndHaptics.tickHaptic()
                                meta = meta.copy(cinematicEnabled = !meta.cinematicEnabled)
                            }
                            .padding(horizontal = 9.dp, vertical = 4.dp)
                    ) {
                        Text(
                            text = "CINE",
                            color = if (meta.cinematicEnabled) Color.Black else Color.White,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 0.6.sp
                        )
                    }

                    // Aperture f-stop pill
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(if (showFStopSlider) EditYellow else EditGlass)
                            .border(0.7.dp, if (showFStopSlider) EditYellow else EditBorder, CircleShape)
                            .clickable(enabled = !isExporting && meta.cinematicEnabled) {
                                soundAndHaptics.tickHaptic()
                                showFStopSlider = !showFStopSlider
                            }
                            .padding(horizontal = 10.dp, vertical = 5.dp)
                    ) {
                        Text(
                            text = "Æ’/${"%.1f".format(meta.fStop)}",
                            color = if (showFStopSlider) Color.Black else EditYellow,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }

                    // Edit/Tracking Lock icon (Yellow = editable, Grey = locked)
                    Box(
                        modifier = Modifier
                            .size(30.dp)
                            .clip(CircleShape)
                            .background(if (isEditingUnlocked) Color(0x33FFD60A) else Color(0x28FFFFFF))
                            .border(0.7.dp, if (isEditingUnlocked) EditYellow else EditBorder, CircleShape)
                            .clickable(enabled = !isExporting) {
                                soundAndHaptics.tickHaptic()
                                isEditingUnlocked = !isEditingUnlocked
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = if (isEditingUnlocked) Icons.Rounded.CenterFocusStrong else Icons.Rounded.Lock,
                            contentDescription = "Bloqueo de ediciÃ³n",
                            tint = if (isEditingUnlocked) EditYellow else Color(0x99FFFFFF),
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }

                Box(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(EditYellow)
                        .clickable(enabled = !isExporting) { startExportAndFinish() }
                        .padding(horizontal = 14.dp, vertical = 6.dp)
                ) {
                    Text("Listo", color = Color.Black, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                }
            }

            // PREVIEW FRAME AREA (Tap subject or background to add Rack Focus yellow dot)
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .padding(horizontal = 8.dp)
                    .clip(RoundedCornerShape(20.dp))
                    .background(Color(0xFF0C0C0E))
                    .onSizeChanged { previewSize = it }
                    .pointerInput(isEditingUnlocked, currentTimeMs, detectedFaces, meta) {
                        detectTapGestures { offset ->
                            if (previewSize.width > 0 && previewSize.height > 0 && !isExporting) {
                                isPlaying = false
                                val nx = (offset.x / previewSize.width).coerceIn(0.05f, 0.95f)
                                val ny = (offset.y / previewSize.height).coerceIn(0.05f, 0.95f)
                                addKeyframeAt(nx, ny)
                            }
                        }
                    },
                contentAlignment = Alignment.Center
            ) {
                if (previewBitmap != null) {
                    Image(
                        bitmap = previewBitmap!!.asImageBitmap(),
                        contentDescription = "Vista previa Cine",
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxSize()
                    )
                }

                if (meta.cinematicEnabled) {
                    CinematicFaceTrackingOverlay(
                        faces = detectedFaces,
                        focusTarget = activeResolved.targetType,
                        focusX = activeResolved.focusX,
                        focusY = activeResolved.focusY,
                        isTrackingLocked = !isEditingUnlocked
                    )
                }

                if (statusMessage != null) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(bottom = 14.dp)
                            .clip(CircleShape)
                            .background(Color(0xCC000000))
                            .padding(horizontal = 12.dp, vertical = 5.dp)
                    ) {
                        Text(statusMessage!!, color = Color.White, fontSize = 11.sp)
                    }
                }
            }

            // DEPTH SLIDER (f/2.0 .. f/16.0)
            if (showFStopSlider && meta.cinematicEnabled) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 6.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .background(EditGlass)
                        .border(0.7.dp, EditBorder, RoundedCornerShape(16.dp))
                        .padding(horizontal = 14.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text("PROFUNDIDAD", color = Color(0xAAFFFFFF), fontSize = 10.sp, fontWeight = FontWeight.Bold)
                    Slider(
                        value = meta.fStop,
                        onValueChange = { v ->
                            val snapped = (v * 10f).roundToInt() / 10f
                            meta = meta.copy(fStop = snapped)
                        },
                        valueRange = 2.0f..16.0f,
                        modifier = Modifier.weight(1f).height(26.dp),
                        colors = SliderDefaults.colors(
                            thumbColor = EditYellow,
                            activeTrackColor = EditYellow,
                            inactiveTrackColor = Color(0x44FFFFFF)
                        )
                    )
                    Text("Æ’/${"%.1f".format(meta.fStop)}", color = EditYellow, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                }
            }

            // BOTTOM TIMELINE + PLAYBACK + YELLOW KEYFRAME DOTS + TRASH CAN
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                // Controls row: Play/Pause Â· Timestamp Â· Quick Subject/Background Â· Precision Scrub Â· Trash selected dot
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Box(
                            modifier = Modifier
                                .size(34.dp)
                                .clip(CircleShape)
                                .background(EditGlass)
                                .clickable(enabled = !isExporting) { isPlaying = !isPlaying },
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                                contentDescription = "Reproducir",
                                tint = Color.White,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                        Text(
                            text = "${formatMs(currentTimeMs)} / ${formatMs(durationMs)}",
                            color = Color(0xCCFFFFFF),
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium
                        )
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        // Quick Subject / Background Rack Focus pills
                        Box(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(if (activeResolved.targetType == FocusTargetType.SUBJECT) EditYellow else Color(0x28FFFFFF))
                                .clickable(enabled = !isExporting && isEditingUnlocked) {
                                    addKeyframeAt(0.5f, 0.45f, FocusTargetType.SUBJECT)
                                }
                                .padding(horizontal = 9.dp, vertical = 4.dp)
                        ) {
                            Text(
                                "Sujeto",
                                color = if (activeResolved.targetType == FocusTargetType.SUBJECT) Color.Black else Color.White,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        Box(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(if (activeResolved.targetType == FocusTargetType.BACKGROUND) EditYellow else Color(0x28FFFFFF))
                                .clickable(enabled = !isExporting && isEditingUnlocked) {
                                    addKeyframeAt(0.5f, 0.25f, FocusTargetType.BACKGROUND)
                                }
                                .padding(horizontal = 9.dp, vertical = 4.dp)
                        ) {
                            Text(
                                "Fondo",
                                color = if (activeResolved.targetType == FocusTargetType.BACKGROUND) Color.Black else Color.White,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        // Precision scrubbing toggle
                        Box(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(if (precisionScrub) Color(0x33FFD60A) else Color(0x22FFFFFF))
                                .border(0.6.dp, if (precisionScrub) EditYellow else EditBorder, CircleShape)
                                .clickable {
                                    soundAndHaptics.tickHaptic()
                                    precisionScrub = !precisionScrub
                                }
                                .padding(horizontal = 8.dp, vertical = 4.dp)
                        ) {
                            Text(
                                text = if (precisionScrub) "0.25x" else "1x",
                                color = if (precisionScrub) EditYellow else Color(0xAAFFFFFF),
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }

                // Selected Yellow Keyframe Action Bar (Trash Can to delete focus point, just like iPhone)
                val selectedKf = meta.keyframes.firstOrNull { it.timeMs == selectedKeyframeTimeMs }
                if (selectedKf != null) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(Color(0x33FFD60A))
                            .border(0.7.dp, EditYellow, RoundedCornerShape(12.dp))
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        val targetLabel = when (selectedKf.targetType) {
                            FocusTargetType.SUBJECT -> "Sujeto"
                            FocusTargetType.BACKGROUND -> "Fondo"
                            FocusTargetType.POINT -> "Punto personalizado"
                        }
                        Text(
                            text = "Punto de enfoque Â· $targetLabel (${formatMs(selectedKf.timeMs)})",
                            color = EditYellow,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        Row(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(Color(0xFF2C2C2E))
                                .clickable(enabled = !isExporting && isEditingUnlocked) {
                                    soundAndHaptics.tickHaptic()
                                    meta = meta.copy(
                                        keyframes = CinematicMetadataStore.removeKeyframe(meta.keyframes, selectedKf.timeMs)
                                    )
                                    selectedKeyframeTimeMs = null
                                }
                                .padding(horizontal = 10.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(Icons.Rounded.Delete, contentDescription = "Borrar punto", tint = Color(0xFFFF453A), modifier = Modifier.size(15.dp))
                            Text("Borrar", color = Color(0xFFFF453A), fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }

                // FILMSTRIP TIMELINE WITH WHITE PLAYHEAD
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(50.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(Color(0xFF141416))
                        .border(0.7.dp, EditBorder, RoundedCornerShape(10.dp))
                        .onSizeChanged { timelineWidthPx = it.width.toFloat().coerceAtLeast(1f) }
                        .pointerInput(durationMs, precisionScrub) {
                            detectTapGestures { offset ->
                                isPlaying = false
                                val frac = (offset.x / timelineWidthPx).coerceIn(0f, 1f)
                                currentTimeMs = (frac * durationMs).toLong()
                                selectedKeyframeTimeMs = null
                            }
                        }
                        .pointerInput(durationMs, precisionScrub) {
                            detectHorizontalDragGestures { _, dragAmount ->
                                isPlaying = false
                                val sensitivity = if (precisionScrub) 0.25f else 1.0f
                                val deltaMs = ((dragAmount / timelineWidthPx) * durationMs * sensitivity).toLong()
                                currentTimeMs = (currentTimeMs + deltaMs).coerceIn(0L, durationMs)
                            }
                        }
                ) {
                    Row(modifier = Modifier.fillMaxSize()) {
                        filmstripThumbs.forEach { bmp ->
                            Image(
                                bitmap = bmp.asImageBitmap(),
                                contentDescription = null,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.weight(1f).fillMaxHeight()
                            )
                        }
                    }

                    // White Playhead bar
                    val playheadFrac = (currentTimeMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val px = playheadFrac * size.width
                        drawLine(
                            color = Color.White,
                            start = Offset(px, 0f),
                            end = Offset(px, size.height),
                            strokeWidth = 3.dp.toPx()
                        )
                    }
                }

                // YELLOW KEYFRAME DOTS TRACK (Tap any yellow circle to select & delete)
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(26.dp)
                        .pointerInput(meta.keyframes, durationMs, timelineWidthPx) {
                            detectTapGestures { offset ->
                                val tappedMs = ((offset.x / timelineWidthPx).coerceIn(0f, 1f) * durationMs).toLong()
                                val closest = meta.keyframes.minByOrNull { abs(it.timeMs - tappedMs) }
                                if (closest != null && abs(closest.timeMs - tappedMs) < (durationMs * 0.08f).toLong().coerceAtLeast(450L)) {
                                    soundAndHaptics.tickHaptic()
                                    isPlaying = false
                                    currentTimeMs = closest.timeMs
                                    selectedKeyframeTimeMs = closest.timeMs
                                } else {
                                    selectedKeyframeTimeMs = null
                                }
                            }
                        }
                ) {
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val cy = size.height / 2f
                        // Track baseline
                        drawLine(Color(0x33FFFFFF), Offset(0f, cy), Offset(size.width, cy), 1.5.dp.toPx())

                        // Yellow dots for each focus keyframe
                        meta.keyframes.forEach { kf ->
                            val frac = (kf.timeMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
                            val cx = frac * size.width
                            val isSelected = selectedKeyframeTimeMs == kf.timeMs
                            if (isSelected) {
                                drawCircle(Color(0x44FFD60A), radius = 11.dp.toPx(), center = Offset(cx, cy))
                            }
                            drawCircle(
                                color = if (kf.isUserCreated) EditYellow else Color(0xCCFFFFFF),
                                radius = if (isSelected) 6.dp.toPx() else 4.5.dp.toPx(),
                                center = Offset(cx, cy)
                            )
                        }
                    }
                }

                Text(
                    text = "Toca el video para crear un punto amarillo de Rack Focus Â· Toca un punto amarillo para borrarlo",
                    color = Color(0x88FFFFFF),
                    fontSize = 10.sp
                )
            }
        }

        // EXPORTING PROGRESS OVERLAY
        if (isExporting) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color(0xDD000000)),
                contentAlignment = Alignment.Center
            ) {
                Column(
                    modifier = Modifier
                        .width(270.dp)
                        .clip(RoundedCornerShape(22.dp))
                        .background(Color(0xFF1C1C1E))
                        .border(0.8.dp, EditBorder, RoundedCornerShape(22.dp))
                        .padding(20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text("Renderizando Modo Cine", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                    Text(
                        text = "Aplicando Æ’/${"%.1f".format(meta.fStop)} y ${meta.keyframes.size} puntos de enfoque...",
                        color = Color(0xAAFFFFFF),
                        fontSize = 12.sp
                    )
                    LinearProgressIndicator(
                        progress = { exportProgress.coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth().height(6.dp).clip(CircleShape),
                        color = EditYellow,
                        trackColor = Color(0x33FFFFFF)
                    )
                    Text(
                        text = "${(exportProgress * 100).roundToInt()}%",
                        color = EditYellow,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(Color(0x33FFFFFF))
                            .clickable { cancelExportFlag.set(true) }
                            .padding(horizontal = 16.dp, vertical = 6.dp)
                    ) {
                        Text("Cancelar", color = Color.White, fontSize = 12.sp)
                    }
                }
            }
        }
    }
}

private fun formatMs(ms: Long): String {
    val totalSec = (ms / 1000L).coerceAtLeast(0L)
    val tenths = ((ms % 1000L) / 100L).coerceIn(0L, 9L)
    return "%d:%02d.%d".format(totalSec / 60, totalSec % 60, tenths)
}