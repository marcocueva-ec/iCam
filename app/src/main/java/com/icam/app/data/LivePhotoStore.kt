package com.icam.app.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.File
import java.io.FileOutputStream

object LivePhotoStore {

    private fun dirFor(context: Context, displayName: String): File {
        val root = File(context.filesDir, "live_photos").apply { mkdirs() }
        val safe = displayName.substringBeforeLast(".").replace(Regex("[^a-zA-Z0-9_-]"), "_")
        return File(root, safe)
    }

    fun saveFrames(context: Context, displayName: String, frames: List<Bitmap>) {
        if (frames.size < 3) return
        try {
            val dir = dirFor(context, displayName)
            if (dir.exists()) dir.deleteRecursively()
            dir.mkdirs()
            frames.forEachIndexed { idx, bmp ->
                val outFile = File(dir, "f_%02d.jpg".format(idx))
                FileOutputStream(outFile).use { fos ->
                    bmp.compress(Bitmap.CompressFormat.JPEG, 78, fos)
                }
            }
        } catch (_: Exception) {}
    }

    fun hasLivePhoto(context: Context, displayName: String): Boolean {
        val dir = dirFor(context, displayName)
        return dir.exists() && (dir.listFiles()?.size ?: 0) >= 3
    }

    fun loadFrames(context: Context, displayName: String): List<Bitmap> {
        val dir = dirFor(context, displayName)
        if (!dir.exists()) return emptyList()
        val files = dir.listFiles()?.sortedBy { it.name } ?: return emptyList()
        val list = mutableListOf<Bitmap>()
        for (f in files) {
            val bmp = try { BitmapFactory.decodeFile(f.absolutePath) } catch (_: Exception) { null }
            if (bmp != null) list.add(bmp)
        }
        return list
    }

    fun delete(context: Context, displayName: String) {
        try {
            val dir = dirFor(context, displayName)
            if (dir.exists()) dir.deleteRecursively()
        } catch (_: Exception) {}
    }
}