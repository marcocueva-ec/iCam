package com.icam.app.data

import android.content.Context
import com.icam.app.camera.CinematicClipMetadata
import com.icam.app.camera.CinematicFocusKeyframe
import com.icam.app.camera.FocusTargetType
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlin.math.abs

data class ResolvedRackFocus(
    val subjectSharpness: Float,
    val backgroundSharpness: Float,
    val focusX: Float,
    val focusY: Float,
    val targetType: FocusTargetType
)

object CinematicMetadataStore {

    private fun safeBase(clipName: String): String =
        clipName.substringBeforeLast(".").replace(Regex("[^a-zA-Z0-9_-]"), "_")

    private fun metaFile(context: Context, clipName: String): File {
        val dir = File(context.filesDir, "cinematic_meta").apply { mkdirs() }
        return File(dir, "${safeBase(clipName)}.json")
    }

    private fun originalsDir(context: Context): File =
        File(context.filesDir, "cinematic_originals").apply { mkdirs() }

    fun saveOriginalCopy(context: Context, clipName: String, srcFile: File): File? {
        return try {
            val dst = File(originalsDir(context), "${safeBase(clipName)}.mp4")
            srcFile.copyTo(dst, overwrite = true)
            dst
        } catch (_: Exception) {
            null
        }
    }

    fun linkOriginalReference(context: Context, newClipName: String, existingOriginalClipName: String) {
        val src = getOriginalFile(context, existingOriginalClipName) ?: return
        try {
            val dst = File(originalsDir(context), "${safeBase(newClipName)}.mp4")
            if (src.absolutePath != dst.absolutePath) {
                src.copyTo(dst, overwrite = true)
            }
        } catch (_: Exception) {}
    }

    fun getOriginalFile(context: Context, clipName: String): File? {
        val f = File(originalsDir(context), "${safeBase(clipName)}.mp4")
        return if (f.exists() && f.length() > 1024L) f else null
    }

    fun save(context: Context, meta: CinematicClipMetadata) {
        try {
            val root = JSONObject().apply {
                put("clipName", meta.clipName)
                put("cinematicEnabled", meta.cinematicEnabled)
                put("fStop", meta.fStop.toDouble())
                put("fps", meta.fps)
                put("isLog", meta.isLog)
                put("durationMs", meta.durationMs)
                val arr = JSONArray()
                meta.keyframes.sortedBy { it.timeMs }.forEach { kf ->
                    arr.put(
                        JSONObject().apply {
                            put("timeMs", kf.timeMs)
                            put("targetType", kf.targetType.name)
                            put("focusX", kf.focusX.toDouble())
                            put("focusY", kf.focusY.toDouble())
                            if (kf.faceId != null) put("faceId", kf.faceId)
                            put("isLocked", kf.isLocked)
                            put("isUserCreated", kf.isUserCreated)
                        }
                    )
                }
                put("keyframes", arr)
            }
            metaFile(context, meta.clipName).writeText(root.toString(2))
        } catch (_: Exception) {}
    }

    fun load(context: Context, clipName: String, fallbackDurationMs: Long = 0L): CinematicClipMetadata {
        val file = metaFile(context, clipName)
        if (!file.exists()) {
            return CinematicClipMetadata(
                clipName = clipName,
                cinematicEnabled = true,
                fStop = 2.8f,
                fps = 24,
                isLog = false,
                durationMs = fallbackDurationMs,
                keyframes = listOf(
                    CinematicFocusKeyframe(
                        timeMs = 0L,
                        targetType = FocusTargetType.SUBJECT,
                        focusX = 0.5f,
                        focusY = 0.45f,
                        isUserCreated = false
                    )
                )
            )
        }
        return try {
            val json = JSONObject(file.readText())
            val arr = json.optJSONArray("keyframes") ?: JSONArray()
            val list = mutableListOf<CinematicFocusKeyframe>()
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                val target = try {
                    FocusTargetType.valueOf(obj.optString("targetType", FocusTargetType.SUBJECT.name))
                } catch (_: Exception) {
                    FocusTargetType.SUBJECT
                }
                list.add(
                    CinematicFocusKeyframe(
                        timeMs = obj.optLong("timeMs", 0L),
                        targetType = target,
                        focusX = obj.optDouble("focusX", 0.5).toFloat(),
                        focusY = obj.optDouble("focusY", 0.45).toFloat(),
                        faceId = if (obj.has("faceId")) obj.optInt("faceId") else null,
                        isLocked = obj.optBoolean("isLocked", false),
                        isUserCreated = obj.optBoolean("isUserCreated", true)
                    )
                )
            }
            CinematicClipMetadata(
                clipName = json.optString("clipName", clipName),
                cinematicEnabled = json.optBoolean("cinematicEnabled", true),
                fStop = json.optDouble("fStop", 2.8).toFloat(),
                fps = json.optInt("fps", 24),
                isLog = json.optBoolean("isLog", false),
                durationMs = json.optLong("durationMs", fallbackDurationMs),
                keyframes = list.sortedBy { it.timeMs }
            )
        } catch (_: Exception) {
            CinematicClipMetadata(clipName = clipName, durationMs = fallbackDurationMs)
        }
    }

    fun delete(context: Context, clipName: String) {
        try { metaFile(context, clipName).delete() } catch (_: Exception) {}
        try { File(originalsDir(context), "${safeBase(clipName)}.mp4").delete() } catch (_: Exception) {}
    }

    fun addOrReplaceKeyframe(
        current: List<CinematicFocusKeyframe>,
        newKf: CinematicFocusKeyframe,
        mergeWindowMs: Long = 350L
    ): List<CinematicFocusKeyframe> {
        val filtered = current.filter { abs(it.timeMs - newKf.timeMs) > mergeWindowMs }
        return (filtered + newKf).sortedBy { it.timeMs }
    }

    fun removeKeyframe(
        current: List<CinematicFocusKeyframe>,
        targetTimeMs: Long
    ): List<CinematicFocusKeyframe> {
        return current.filterNot { it.timeMs == targetTimeMs }.sortedBy { it.timeMs }
    }

    fun resolveFocusAt(meta: CinematicClipMetadata, timeMs: Long): ResolvedRackFocus {
        if (!meta.cinematicEnabled) {
            return ResolvedRackFocus(1f, 1f, 0.5f, 0.5f, FocusTargetType.SUBJECT)
        }
        val sorted = meta.keyframes.sortedBy { it.timeMs }
        if (sorted.isEmpty()) {
            return ResolvedRackFocus(1f, 0f, 0.5f, 0.45f, FocusTargetType.SUBJECT)
        }

        val activeIdx = sorted.indexOfLast { it.timeMs <= timeMs }.coerceAtLeast(0)
        val curr = sorted[activeIdx]
        val prev = if (activeIdx > 0) sorted[activeIdx - 1] else curr

        val transitionMs = 450f
        val elapsed = (timeMs - curr.timeMs).coerceAtLeast(0L).toFloat()
        val rawT = if (activeIdx == 0) 1f else (elapsed / transitionMs).coerceIn(0f, 1f)
        val t = rawT * rawT * (3f - 2f * rawT)

        val prevSubj = if (prev.targetType == FocusTargetType.BACKGROUND) 0f else 1f
        val currSubj = if (curr.targetType == FocusTargetType.BACKGROUND) 0f else 1f
        val subjSharp = prevSubj + (currSubj - prevSubj) * t
        val bgSharp = 1f - subjSharp

        val fx = prev.focusX + (curr.focusX - prev.focusX) * t
        val fy = prev.focusY + (curr.focusY - prev.focusY) * t

        return ResolvedRackFocus(
            subjectSharpness = subjSharp,
            backgroundSharpness = bgSharp,
            focusX = fx,
            focusY = fy,
            targetType = curr.targetType
        )
    }
}