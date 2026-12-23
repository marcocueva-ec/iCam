package com.icam.app.ui

import android.app.Activity
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.media.MediaPlayer
import android.os.Build
import android.provider.MediaStore
import android.util.Size
import android.widget.VideoView
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.icam.app.camera.GalleryItem
import com.icam.app.data.CinematicMetadataStore
import com.icam.app.data.LivePhotoStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val GalYellow = Color(0xFFFFD60A)
private val GalGlass = Color(0xAA1C1C1E)

@Composable
fun GalleryScreen(onClose: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var items by remember { mutableStateOf<List<GalleryItem>>(emptyList()) }
    var selectedItem by remember { mutableStateOf<GalleryItem?>(null) }
    var editingCineItem by remember { mutableStateOf<GalleryItem?>(null) }
    var editingPhotoItem by remember { mutableStateOf<GalleryItem?>(null) }
    var refreshKey by remember { mutableIntStateOf(0) }

    val deleteLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) { res ->
        if (res.resultCode == Activity.RESULT_OK) {
            selectedItem?.let {
                CinematicMetadataStore.delete(context, it.displayName)
                LivePhotoStore.delete(context, it.displayName)
            }
            selectedItem = null
            refreshKey++
        }
    }

    LaunchedEffect(refreshKey) {
        items = withContext(Dispatchers.IO) { queryICamMedia(context) }
    }

    fun deleteMedia(item: GalleryItem) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val pi = MediaStore.createDeleteRequest(context.contentResolver, listOf(item.uri))
                deleteLauncher.launch(IntentSenderRequest.Builder(pi.intentSender).build())
            } else {
                context.contentResolver.delete(item.uri, null, null)
                CinematicMetadataStore.delete(context, item.displayName)
                LivePhotoStore.delete(context, item.displayName)
                selectedItem = null
                refreshKey++
            }
        } catch (_: Exception) {
            scope.launch(Dispatchers.IO) {
                try {
                    context.contentResolver.delete(item.uri, null, null)
                    CinematicMetadataStore.delete(context, item.displayName)
                    LivePhotoStore.delete(context, item.displayName)
                    withContext(Dispatchers.Main) {
                        selectedItem = null
                        refreshKey++
                    }
                } catch (_: Exception) {}
            }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .systemBarsPadding()
    ) {
        when {
            editingCineItem != null -> {
                CinematicEditorScreen(
                    item = editingCineItem!!,
                    onCancel = { editingCineItem = null },
                    onExported = { _, _ ->
                        editingCineItem = null
                        selectedItem = null
                        refreshKey++
                    }
                )
            }
            editingPhotoItem != null -> {
                PhotoEditorScreen(
                    item = editingPhotoItem!!,
                    onCancel = { editingPhotoItem = null },
                    onSaved = {
                        editingPhotoItem = null
                        selectedItem = null
                        refreshKey++
                    }
                )
            }
            selectedItem == null -> {
                Column(modifier = Modifier.fillMaxSize()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(Color(0xFF1C1C1E))
                                .clickable { onClose() }
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(Icons.Rounded.ArrowBackIosNew, contentDescription = "Volver", tint = Color(0xFF0A84FF), modifier = Modifier.size(15.dp))
                            Text("C\u00E1mara", color = Color(0xFF0A84FF), fontSize = 14.sp, fontWeight = FontWeight.Medium)
                        }
                        Column(horizontalAlignment = Alignment.End) {
                            Text("Galer\u00EDa iCam", color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.Bold)
                            Text("${items.size} elementos", color = Color(0xFF8E8E93), fontSize = 11.sp)
                        }
                    }

                    if (items.isEmpty()) {
                        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Icon(Icons.Rounded.PhotoLibrary, contentDescription = null, tint = Color(0x55FFFFFF), modifier = Modifier.size(48.dp))
                                Text("A\u00FAn no hay fotos ni videos en iCam", color = Color(0x88FFFFFF), fontSize = 14.sp)
                            }
                        }
                    } else {
                        LazyVerticalGrid(
                            columns = GridCells.Fixed(3),
                            contentPadding = PaddingValues(2.dp),
                            horizontalArrangement = Arrangement.spacedBy(2.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                            modifier = Modifier.fillMaxSize()
                        ) {
                            items(items, key = { it.uri.toString() }) { item ->
                                GalleryGridTile(item = item, onClick = { selectedItem = item })
                            }
                        }
                    }
                }
            }
            else -> {
                GalleryDetailViewer(
                    item = selectedItem!!,
                    onBack = { selectedItem = null },
                    onEditCinematic = { editingCineItem = selectedItem },
                    onEditPhoto = { editingPhotoItem = selectedItem },
                    onDelete = { deleteMedia(selectedItem!!) }
                )
            }
        }
    }
}

@Composable
private fun GalleryGridTile(item: GalleryItem, onClick: () -> Unit) {
    val context = LocalContext.current
    val thumb by produceState<Bitmap?>(initialValue = null, key1 = item.uri) {
        value = withContext(Dispatchers.IO) {
            try {
                context.contentResolver.loadThumbnail(item.uri, Size(320, 320), null)
            } catch (_: Exception) { null }
        }
    }

    Box(
        modifier = Modifier
            .aspectRatio(1f)
            .background(Color(0xFF141416))
            .clickable { onClick() }
    ) {
        if (thumb != null) {
            Image(
                bitmap = thumb!!.asImageBitmap(),
                contentDescription = item.displayName,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        }

        val highlightBadge = item.badge == "RAW" || item.badge == "CINE" || item.badge == "NOCHE" || item.badge == "HDR"
        Box(
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(5.dp)
                .clip(RoundedCornerShape(4.dp))
                .background(if (item.badge == "CINE") GalYellow else Color(0xAA000000))
                .padding(horizontal = 5.dp, vertical = 2.dp)
        ) {
            Text(
                text = item.badge,
                color = when {
                    item.badge == "CINE" -> Color.Black
                    highlightBadge -> GalYellow
                    else -> Color.White
                },
                fontSize = 9.sp,
                fontWeight = FontWeight.Bold
            )
        }

        if (item.isVideo) {
            val totalSec = (item.durationMs / 1000L).coerceAtLeast(1L)
            Text(
                text = "%d:%02d".format(totalSec / 60, totalSec % 60),
                color = Color.White,
                fontSize = 10.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(5.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .background(Color(0xAA000000))
                    .padding(horizontal = 5.dp, vertical = 2.dp)
            )
        }
    }
}

@Composable
private fun GalleryDetailViewer(
    item: GalleryItem,
    onBack: () -> Unit,
    onEditCinematic: () -> Unit,
    onEditPhoto: () -> Unit,
    onDelete: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var showInfo by remember { mutableStateOf(false) }

    var scale by remember(item.uri) { mutableFloatStateOf(1f) }
    var offset by remember(item.uri) { mutableStateOf(Offset.Zero) }

    var playbackSpeed by remember(item.uri) { mutableFloatStateOf(1.0f) }
    var mediaPlayerRef by remember(item.uri) { mutableStateOf<MediaPlayer?>(null) }
    var isPlaying by remember(item.uri) { mutableStateOf(true) }
    var videoViewRef by remember(item.uri) { mutableStateOf<VideoView?>(null) }

    // Live Photo state
    val hasLive = remember(item.uri) { !item.isVideo && LivePhotoStore.hasLivePhoto(context, item.displayName) }
    var isPlayingLive by remember(item.uri) { mutableStateOf(false) }
    var liveFrameBmp by remember(item.uri) { mutableStateOf<Bitmap?>(null) }

    val fullBitmap by produceState<Bitmap?>(initialValue = null, key1 = item.uri) {
        if (!item.isVideo) {
            value = withContext(Dispatchers.IO) {
                try {
                    val src = ImageDecoder.createSource(context.contentResolver, item.uri)
                    ImageDecoder.decodeBitmap(src) { decoder, info, _ ->
                        val maxDim = maxOf(info.size.width, info.size.height)
                        if (maxDim > 2200) {
                            decoder.setTargetSampleSize((maxDim / 1800).coerceAtLeast(2))
                        }
                    }
                } catch (_: Exception) {
                    try {
                        context.contentResolver.loadThumbnail(item.uri, Size(1440, 1440), null)
                    } catch (_: Exception) { null }
                }
            }
        }
    }

    fun playLiveSequence() {
        if (!hasLive || isPlayingLive) return
        scope.launch {
            isPlayingLive = true
            val frames = withContext(Dispatchers.IO) { LivePhotoStore.loadFrames(context, item.displayName) }
            if (frames.isNotEmpty()) {
                for (f in frames) {
                    liveFrameBmp = f
                    delay(100)
                }
                delay(120)
                liveFrameBmp = null
                withContext(Dispatchers.IO) { frames.forEach { it.recycle() } }
            }
            isPlayingLive = false
        }
    }

    Box(modifier = Modifier.fillMaxSize().background(Color.Black)) {
        if (item.isVideo) {
            AndroidView(
                factory = { ctx ->
                    VideoView(ctx).apply {
                        setVideoURI(item.uri)
                        setOnPreparedListener { mp ->
                            mp.isLooping = true
                            mediaPlayerRef = mp
                            try { mp.playbackParams = mp.playbackParams.setSpeed(playbackSpeed) } catch (_: Exception) {}
                            start()
                            isPlaying = true
                        }
                        videoViewRef = this
                    }
                },
                modifier = Modifier.fillMaxSize().align(Alignment.Center)
            )
        } else {
            val shown = liveFrameBmp ?: fullBitmap
            if (shown != null) {
                Image(
                    bitmap = shown.asImageBitmap(),
                    contentDescription = item.displayName,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .fillMaxSize()
                        .pointerInput(Unit) {
                            detectTransformGestures { _, pan, zoom, _ ->
                                scale = (scale * zoom).coerceIn(1f, 5f)
                                offset = if (scale > 1f) offset + pan else Offset.Zero
                            }
                        }
                        .graphicsLayer(
                            scaleX = scale,
                            scaleY = scale,
                            translationX = offset.x,
                            translationY = offset.y
                        )
                )
            }
        }

        // Top Bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.TopCenter)
                .background(Color(0x99000000))
                .padding(horizontal = 14.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .background(GalGlass)
                    .clickable { onBack() },
                contentAlignment = Alignment.Center
            ) {
                Icon(Icons.Rounded.ArrowBackIosNew, contentDescription = "Atr\u00E1s", tint = Color.White, modifier = Modifier.size(16.dp))
            }

            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(item.displayName, color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                val dateStr = SimpleDateFormat("dd MMM yyyy \u00B7 HH:mm", Locale.getDefault()).format(Date(item.dateAddedSec * 1000L))
                Text(dateStr, color = Color(0xAAFFFFFF), fontSize = 10.sp)
            }

            if (item.isVideo) {
                Box(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(if (item.isCinematic) GalYellow else GalGlass)
                        .border(0.7.dp, if (item.isCinematic) GalYellow else Color(0x44FFFFFF), CircleShape)
                        .clickable {
                            videoViewRef?.pause()
                            onEditCinematic()
                        }
                        .padding(horizontal = 10.dp, vertical = 5.dp)
                ) {
                    Text(
                        text = if (item.isCinematic) "Editar CINE" else "Cine \u0192",
                        color = if (item.isCinematic) Color.Black else GalYellow,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            } else {
                val isRaw = item.displayName.endsWith(".dng", ignoreCase = true)
                if (!isRaw) {
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(GalGlass)
                            .border(0.7.dp, Color(0x44FFFFFF), CircleShape)
                            .clickable { onEditPhoto() }
                            .padding(horizontal = 12.dp, vertical = 5.dp)
                    ) {
                        Text("Editar", color = GalYellow, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    }
                } else {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(GalYellow)
                            .padding(horizontal = 8.dp, vertical = 4.dp)
                    ) {
                        Text("RAW", color = Color.Black, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }

        // LIVE Photo Play Pill (top-left below header)
        if (hasLive) {
            Row(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(top = 64.dp, start = 14.dp)
                    .clip(CircleShape)
                    .background(if (isPlayingLive) GalYellow else GalGlass)
                    .border(0.7.dp, if (isPlayingLive) GalYellow else Color(0x55FFFFFF), CircleShape)
                    .clickable { playLiveSequence() }
                    .padding(horizontal = 10.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.MotionPhotosOn,
                    contentDescription = "LIVE",
                    tint = if (isPlayingLive) Color.Black else GalYellow,
                    modifier = Modifier.size(14.dp)
                )
                Text(
                    text = if (isPlayingLive) "REPRODUCIENDO LIVE" else "LIVE \u00B7 Tocar",
                    color = if (isPlayingLive) Color.Black else Color.White,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }

        // Video Playback & Slow-Mo Speedometer (100% / 50% / 30% / 25%)
        if (item.isVideo) {
            Row(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 84.dp)
                    .clip(CircleShape)
                    .background(GalGlass)
                    .border(0.7.dp, Color(0x44FFFFFF), CircleShape)
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                    contentDescription = "Play/Pause",
                    tint = Color.White,
                    modifier = Modifier
                        .size(26.dp)
                        .clickable {
                            videoViewRef?.let { vv ->
                                if (vv.isPlaying) { vv.pause(); isPlaying = false }
                                else { vv.start(); isPlaying = true }
                            }
                        }
                )
                listOf(1.0f to "100%", 0.5f to "50%", 0.3f to "30%", 0.25f to "25%").forEach { (spd, lbl) ->
                    val selected = playbackSpeed == spd
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(if (selected) GalYellow else Color(0x28FFFFFF))
                            .clickable {
                                playbackSpeed = spd
                                try {
                                    mediaPlayerRef?.let { mp ->
                                        mp.playbackParams = mp.playbackParams.setSpeed(spd)
                                    }
                                } catch (_: Exception) {}
                            }
                            .padding(horizontal = 8.dp, vertical = 4.dp)
                    ) {
                        Text(lbl, color = if (selected) Color.Black else Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }

        if (showInfo) {
            Column(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(start = 16.dp, end = 16.dp, bottom = 78.dp)
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(18.dp))
                    .background(Color(0xEE1C1C1E))
                    .border(0.7.dp, Color(0x44FFFFFF), RoundedCornerShape(18.dp))
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                val mb = item.sizeBytes / (1024.0 * 1024.0)
                Text(item.displayName, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                Text("Formato: ${item.badge} (${item.mimeType})", color = Color(0xCCFFFFFF), fontSize = 12.sp)
                Text("Dimensiones: ${item.width} \u00D7 ${item.height} px", color = Color(0xCCFFFFFF), fontSize = 12.sp)
                Text("Tama\u00F1o: ${"%.2f".format(mb)} MB \u00B7 Carpeta: DCIM/iCam", color = Color(0xCCFFFFFF), fontSize = 12.sp)
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.BottomCenter)
                .background(Color(0xB3000000))
                .padding(horizontal = 36.dp, vertical = 14.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Rounded.Share,
                contentDescription = "Compartir",
                tint = Color.White,
                modifier = Modifier.size(24.dp).clickable {
                    val shareIntent = Intent(Intent.ACTION_SEND).apply {
                        type = item.mimeType
                        putExtra(Intent.EXTRA_STREAM, item.uri)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    context.startActivity(Intent.createChooser(shareIntent, "Compartir con"))
                }
            )
            Icon(
                imageVector = Icons.Rounded.Info,
                contentDescription = "Info",
                tint = if (showInfo) GalYellow else Color.White,
                modifier = Modifier.size(24.dp).clickable { showInfo = !showInfo }
            )
            Icon(
                imageVector = Icons.Rounded.Delete,
                contentDescription = "Eliminar",
                tint = Color(0xFFFF453A),
                modifier = Modifier.size(24.dp).clickable { onDelete() }
            )
        }
    }
}

private fun queryICamMedia(context: Context): List<GalleryItem> {
    val result = mutableListOf<GalleryItem>()

    fun queryCollection(collectionUri: android.net.Uri, isVideo: Boolean) {
        val projection = arrayOf(
            MediaStore.MediaColumns._ID,
            MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.MIME_TYPE,
            MediaStore.MediaColumns.DATE_ADDED,
            MediaStore.MediaColumns.SIZE,
            MediaStore.MediaColumns.WIDTH,
            MediaStore.MediaColumns.HEIGHT,
            MediaStore.MediaColumns.RELATIVE_PATH,
            if (isVideo) MediaStore.Video.Media.DURATION else MediaStore.MediaColumns.SIZE
        )
        val selection = "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?"
        val args = arrayOf("%iCam%")
        try {
            context.contentResolver.query(
                collectionUri,
                projection,
                selection,
                args,
                "${MediaStore.MediaColumns.DATE_ADDED} DESC"
            )?.use { c ->
                val idCol = c.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
                val nameCol = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
                val mimeCol = c.getColumnIndexOrThrow(MediaStore.MediaColumns.MIME_TYPE)
                val dateCol = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_ADDED)
                val sizeCol = c.getColumnIndexOrThrow(MediaStore.MediaColumns.SIZE)
                val wCol = c.getColumnIndexOrThrow(MediaStore.MediaColumns.WIDTH)
                val hCol = c.getColumnIndexOrThrow(MediaStore.MediaColumns.HEIGHT)
                val durCol = if (isVideo) c.getColumnIndex(MediaStore.Video.Media.DURATION) else -1

                while (c.moveToNext()) {
                    val id = c.getLong(idCol)
                    val uri = ContentUris.withAppendedId(collectionUri, id)
                    result.add(
                        GalleryItem(
                            uri = uri,
                            displayName = c.getString(nameCol) ?: "iCam",
                            mimeType = c.getString(mimeCol) ?: if (isVideo) "video/mp4" else "image/jpeg",
                            isVideo = isVideo,
                            dateAddedSec = c.getLong(dateCol),
                            sizeBytes = c.getLong(sizeCol),
                            width = c.getInt(wCol),
                            height = c.getInt(hCol),
                            durationMs = if (isVideo && durCol >= 0) c.getLong(durCol) else 0L
                        )
                    )
                }
            }
        } catch (_: Exception) {}
    }

    queryCollection(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, isVideo = false)
    queryCollection(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, isVideo = true)
    return result.sortedByDescending { it.dateAddedSec }
}