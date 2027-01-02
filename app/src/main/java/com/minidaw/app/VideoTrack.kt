package com.minidaw.app

import android.content.Context
import android.net.Uri
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.ImageBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.WeakHashMap

var videoFrameDecoder: ((ByteArray) -> ImageBitmap?)? = null

val VIDEO_EXTENSIONS = setOf("mp4", "mkv", "mov", "avi", "webm")

fun isVideoFileName(name: String): Boolean =
    name.substringAfterLast('.', "").lowercase() in VIDEO_EXTENSIONS

private val cachedFfmpegPath: String? by lazy {
    listOf(
        "ffmpeg", "ffmpeg.exe", "/usr/bin/ffmpeg", "/usr/local/bin/ffmpeg",
        "/opt/homebrew/bin/ffmpeg", "C:\\ffmpeg\\bin\\ffmpeg.exe",
        File(System.getProperty("user.dir"), "ffmpeg.exe").absolutePath,
        File(System.getProperty("user.dir"), "ffmpeg").absolutePath,
        File(System.getProperty("user.home"), "ffmpeg/bin/ffmpeg.exe").absolutePath,
        File(System.getProperty("user.home"), ".treedaw/ffmpeg").absolutePath
    ).firstOrNull { bin ->
        runCatching {
            val p = ProcessBuilder(bin, "-version").redirectErrorStream(true).start()
            p.inputStream.readBytes(); p.waitFor() == 0
        }.getOrDefault(false)
    }
}

fun hasDesktopFfmpeg(): Boolean = cachedFfmpegPath != null

data class VideoClipItem(
    val id: Long = System.nanoTime(),
    val name: String,
    val sourcePath: String,
    val startBeat: Float,
    val lenBeats: Float,
    val offsetSec: Float = 0f,
    val muted: Boolean = false,
    val srcSec: Float = 0f          // длительность источника (0 = неизвестна): предел правой подрезки
)

class VideoTrackController {
    val clips = mutableStateListOf<VideoClipItem>()
    var muted by mutableStateOf(false)
    var windowOpen by mutableStateOf(false)
    var fullscreen by mutableStateOf(false)
    var winX by mutableFloatStateOf(780f)
    var winY by mutableFloatStateOf(90f)
    var selectedClipId by mutableStateOf<Long?>(null)
    var interacting by mutableStateOf(false)     // идёт перетаскивание / подрезка клипа: окно видео не декодирует кадры (дебаунс)
    var syncFree by mutableStateOf(false)        // Sync: Arr (привязка к транспорту) / Free (свободный просмотр)
    var freeSec by mutableFloatStateOf(0f)       // позиция в режиме Free (секунды источника)

    fun addClip(name: String, sourcePath: String, startBeat: Float = 0f, lenBeats: Float = 16f, srcSec: Float = 0f) {
        val clip = VideoClipItem(name = name, sourcePath = sourcePath, startBeat = startBeat.coerceAtLeast(0f), lenBeats = lenBeats.coerceAtLeast(0.25f), srcSec = srcSec)
        clips.add(clip); selectedClipId = clip.id; windowOpen = true
        if (videoFrameDecoder != null) ensureDesktopFrameCache(sourcePath)
    }

    fun splitAtBeat(beat: Float, bpm: Float = 120f) {
        val idx = clips.indexOfFirst { beat > it.startBeat + 0.05f && beat < it.startBeat + it.lenBeats - 0.05f }
        if (idx < 0) return
        val c = clips[idx]; val leftBeats = beat - c.startBeat; val rightBeats = c.lenBeats - leftBeats
        val leftSec = leftBeats * 60f / bpm.coerceAtLeast(1f)
        clips[idx] = c.copy(lenBeats = leftBeats)
        clips.add(idx + 1, c.copy(id = System.nanoTime(), startBeat = beat, lenBeats = rightBeats, offsetSec = c.offsetSec + leftSec))
    }

    fun removeClip(id: Long) { clips.removeAll { it.id == id }; if (selectedClipId == id) selectedClipId = clips.firstOrNull()?.id }
    fun activeClipAt(beat: Float): VideoClipItem? = if (muted) null else clips.lastOrNull { !it.muted && beat >= it.startBeat && beat < it.startBeat + it.lenBeats }
}

private val videoControllers = WeakHashMap<UiState, VideoTrackController>()
val UiState.videoTrack: VideoTrackController get() = synchronized(videoControllers) { videoControllers.getOrPut(this) { VideoTrackController() } }

fun UiState.loadVideoFromBrowser(entryName: String, docIdOrUri: Any?) {
    loadVideoFile(entryName, docIdOrUri, selectedTrack, snap[0].coerceAtLeast(0f))
}

fun UiState.loadVideoFile(entryName: String, docIdOrUri: Any?, targetTrack: TrackUi? = null, atBeat: Float = snap[0].coerceAtLeast(0f)) {
    val startBeat = atBeat.coerceAtLeast(0f)
    scope.launch {
        val resolvedPath = withContext(Dispatchers.IO) { resolveVideoPath(ctx, docIdOrUri, entryName) }
        val fileObj = File(resolvedPath)
        val uri: Uri? = when {
            fileObj.exists() -> Uri.fromFile(fileObj)
            docIdOrUri is Uri -> docIdOrUri
            docIdOrUri != null && docIdOrUri.toString().isNotBlank() -> runCatching { Uri.parse(docIdOrUri.toString()) }.getOrNull()
            else -> null
        }
        val durSec = withContext(Dispatchers.IO) { probeVideoDurationSec(ctx, uri, resolvedPath) }
        val curBpm = bpm.coerceAtLeast(20f)
        val lenBeats = if (durSec > 0.05) (durSec * curBpm / 60.0).toFloat().coerceAtLeast(0.25f) else 16f
        videoTrack.addClip(name = entryName, sourcePath = resolvedPath, startBeat = startBeat, lenBeats = lenBeats, srcSec = durSec.coerceAtLeast(0.0).toFloat())
        tab = 1
        if (uri == null) { message = L("Видео добавлено: $entryName", "Video added: $entryName"); return@launch }
        val audioDur = withContext(Dispatchers.IO) { AudioDecoder.probeSeconds(ctx, uri) }
        if (audioDur <= 0.05) {
            message = if (videoFrameDecoder != null && !hasDesktopFfmpeg()) L("Видео добавлено (для звука/кадров установите ffmpeg)", "Video added (install ffmpeg for audio/frames)")
                      else L("Видео добавлено (файл без аудиодорожки)", "Video added (no audio stream)")
            return@launch
        }
        val audioTrack: TrackUi = when {
            targetTrack != null && !targetTrack.isGroup && targetTrack.type == 0 -> targetTrack
            selectedTrack != null && !selectedTrack!!.isGroup && selectedTrack!!.type == 0 -> selectedTrack!!
            else -> addTrack(0) ?: run { message = L("Видео добавлено: $entryName", "Video added: $entryName"); return@launch }
        }
        selTrack = audioTrack.id
        val freeSc = (0 until sceneCount).firstOrNull { audioTrack.clips[it].empty } ?: 0
        selScene = freeSc
        val clipTitle = entryName.substringBeforeLast('.')
        loadAudio(audioTrack.id, freeSc, uri) {
            hist.silently {
                setClip(audioTrack, freeSc, Native.C_BPM, curBpm)
                setClip(audioTrack, freeSc, Native.C_WARP, 5f)   // Complex: речь/микс фильма не страдают при смене темпа (как у видео-клипов Live)
                setClipLen(audioTrack, freeSc, lenBeats)
            }
            audioTrack.clips[freeSc].name = clipTitle
            arrTrimRange(audioTrack.id, startBeat, startBeat + lenBeats)
            arr.places.add(Place(audioTrack.id, freeSc, startBeat, lenBeats))
            arrPush()
            message = L("Видео и аудио загружены: $entryName", "Video + audio loaded: $entryName")
        }
    }
}

private fun resolveVideoPath(ctx: Context, docIdOrUri: Any?, fallbackName: String): String {
    val raw = docIdOrUri?.toString().orEmpty()
    if (raw.startsWith("/") && File(raw).exists()) return raw
    if (raw.startsWith("file://")) {
        runCatching { File(java.net.URI(raw)) }.getOrNull()?.takeIf { it.exists() }?.let { return it.absolutePath }
        File(raw.removePrefix("file://")).let { if (it.exists()) return it.absolutePath }
    }
    return runCatching {
        val uri = if (docIdOrUri is Uri) docIdOrUri else Uri.parse(raw)
        val tmpDir = File(System.getProperty("java.io.tmpdir"), "treedaw_video").apply { mkdirs() }
        val out = File(tmpDir, fallbackName.replace(Regex("[^A-Za-z0-9._-]"), "_"))
        if (!out.exists() || out.length() == 0L) ctx.contentResolver.openInputStream(uri)?.use { i -> out.outputStream().use { o -> i.copyTo(o) } }
        if (out.exists() && out.length() > 0L) out.absolutePath else raw
    }.getOrDefault(raw)
}

private fun probeVideoDurationSec(ctx: Context, uri: Uri?, sourcePath: String): Double {
    if (uri != null) { val aDur = runCatching { AudioDecoder.probeSeconds(ctx, uri) }.getOrDefault(-1.0); if (aDur > 0.05) return aDur }
    runCatching {
        val mmrCls = Class.forName("android.media.MediaMetadataRetriever")
        val mmr = mmrCls.getDeclaredConstructor().newInstance()
        try {
            if (sourcePath.isNotBlank() && File(sourcePath).exists()) { mmrCls.getMethod("setDataSource", String::class.java).invoke(mmr, sourcePath) }
            else if (uri != null) { mmrCls.getMethod("setDataSource", Context::class.java, Uri::class.java).invoke(mmr, ctx, uri) }
            else { return@runCatching }
            val durStr = mmrCls.getMethod("extractMetadata", Int::class.javaPrimitiveType).invoke(mmr, 9) as? String
            val ms = durStr?.toLongOrNull() ?: -1L
            if (ms > 0L) return ms / 1000.0
        } finally { runCatching { mmrCls.getMethod("release").invoke(mmr) } }
    }
    val ff = cachedFfmpegPath ?: return -1.0
    if (sourcePath.isBlank() || !File(sourcePath).exists()) return -1.0
    return runCatching {
        val p = ProcessBuilder(ff, "-hide_banner", "-i", sourcePath).redirectErrorStream(true).start()
        val txt = p.inputStream.readBytes().toString(Charsets.UTF_8); p.waitFor()
        val m = Regex("Duration: (\\d+):(\\d+):(\\d+(?:\\.\\d+)?)").find(txt) ?: return -1.0
        m.groupValues[1].toDouble() * 3600.0 + m.groupValues[2].toDouble() * 60.0 + m.groupValues[3].toDouble()
    }.getOrDefault(-1.0)
}

private val frameCacheJobs = java.util.concurrent.ConcurrentHashMap<String, Boolean>()

private fun frameCacheDirFor(sourcePath: String): File {
    val f = File(sourcePath)
    val key = "${f.absolutePath}_${f.length()}_${f.lastModified()}".hashCode().toUInt().toString(16)
    return File(System.getProperty("java.io.tmpdir"), "treedaw_vframes/$key").apply { mkdirs() }
}

private fun ensureDesktopFrameCache(sourcePath: String) {
    val ff = cachedFfmpegPath ?: return
    if (frameCacheJobs.putIfAbsent(sourcePath, true) != null) return
    val dir = frameCacheDirFor(sourcePath)
    if (File(dir, "done.ok").exists()) return
    Thread({
        runCatching {
            val pattern = File(dir, "f_%06d.jpg").absolutePath
            val pb = ProcessBuilder(ff, "-y", "-v", "error", "-t", "900", "-i", sourcePath, "-vf", "fps=24,scale=512:-2", "-q:v", "6", pattern)
            val proc = pb.redirectErrorStream(true).start()
            proc.inputStream.readBytes()
            if (proc.waitFor() == 0) File(dir, "done.ok").writeText("1")
        }
        frameCacheJobs.remove(sourcePath)
    }, "TreeDAW-VideoCache").apply { isDaemon = true }.start()
}

private val frameLru = object : java.util.LinkedHashMap<String, ImageBitmap>(64, 0.75f, true) { override fun removeEldestEntry(e: MutableMap.MutableEntry<String, ImageBitmap>?) = size > 48 }

/** Кадр с LRU-кэшем декодированных битмапов (ключ: файл + номер кадра 24 fps); чтение файлов и декодирование - строго на Dispatchers.IO. */
suspend fun extractVideoFrameBitmap(sourcePath: String, timeSec: Double): ImageBitmap? {
    val key = sourcePath + "#" + (timeSec * 24.0).toInt()
    synchronized(frameLru) { frameLru[key] }?.let { return it }
    val bmp = extractVideoFrameUncached(sourcePath, timeSec)
    if (bmp != null) synchronized(frameLru) { frameLru[key] = bmp }
    return bmp
}

private suspend fun extractVideoFrameUncached(sourcePath: String, timeSec: Double): ImageBitmap? = withContext(Dispatchers.IO) {
    if (sourcePath.isBlank() || !File(sourcePath).exists()) return@withContext null
    val dec = videoFrameDecoder
    if (dec == null) {
        return@withContext runCatching {
            val mmrCls = Class.forName("android.media.MediaMetadataRetriever")
            val mmr = mmrCls.getDeclaredConstructor().newInstance()
            try {
                mmrCls.getMethod("setDataSource", String::class.java).invoke(mmr, sourcePath)
                val us = (timeSec.coerceAtLeast(0.0) * 1_000_000.0).toLong()
                val bmp = mmrCls.getMethod("getFrameAtTime", Long::class.javaPrimitiveType, Int::class.javaPrimitiveType).invoke(mmr, us, 2) ?: return@runCatching null
                val asImg = Class.forName("androidx.compose.ui.graphics.AndroidImageBitmap_androidKt").getMethod("asImageBitmap", Class.forName("android.graphics.Bitmap"))
                asImg.invoke(null, bmp) as? ImageBitmap
            } finally { runCatching { mmrCls.getMethod("release").invoke(mmr) } }
        }.getOrNull()
    }
    ensureDesktopFrameCache(sourcePath)
    val dir = frameCacheDirFor(sourcePath)
    val idx = (timeSec.coerceAtLeast(0.0) * 24.0).toInt() + 1
    for (d in 0..12) {
        val cand = File(dir, String.format(java.util.Locale.US, "f_%06d.jpg", (idx - d).coerceAtLeast(1)))
        if (cand.exists() && cand.length() > 0L) {
            val bmp = runCatching { dec(cand.readBytes()) }.getOrNull()
            if (bmp != null) return@withContext bmp
        }
    }
    val ff = cachedFfmpegPath ?: return@withContext null
    runCatching {
        val pb = ProcessBuilder(ff, "-v", "error", "-ss", String.format(java.util.Locale.US, "%.3f", timeSec.coerceAtLeast(0.0)), "-i", sourcePath, "-frames:v", "1", "-vf", "scale=512:-2", "-f", "image2pipe", "-vcodec", "mjpeg", "pipe:1")
        val proc = pb.start(); val bytes = proc.inputStream.readBytes(); proc.waitFor()
        if (bytes.isEmpty()) null else dec(bytes)
    }.getOrNull()
}

suspend fun exportArrangementVideoMp4(ui: UiState, baseName: String, selStartBeat: Float, beats: Double, tailSec: Double): String? = withContext(Dispatchers.IO) {
    val ff = cachedFfmpegPath ?: return@withContext null
    val bpm = ui.bpm.coerceAtLeast(1f).toDouble(); val totalDurSec = (beats * 60.0 / bpm) + tailSec.coerceAtLeast(0.0)
    if (totalDurSec <= 0.05) return@withContext null
    val safeName = baseName.replace(Regex("[^A-Za-z0-9._ -]"), "_").ifBlank { "TreeDAW_video" }
    val outDir = File(System.getProperty("user.home"), "Music/MiniDAW").apply { mkdirs() }
    val wavFile = File(outDir, "$safeName.wav"); val mp4File = File(outDir, "$safeName.mp4")
    val clip = ui.videoTrack.clips.filter { !it.muted && it.startBeat + it.lenBeats > selStartBeat && it.startBeat < selStartBeat + beats.toFloat() }.sortedBy { it.startBeat }.firstOrNull { File(it.sourcePath).exists() } ?: return@withContext null
    val offsetSec = ((selStartBeat - clip.startBeat).coerceAtLeast(0f) * 60.0 / bpm) + clip.offsetSec
    val cmd = mutableListOf(ff, "-y", "-v", "error", "-ss", String.format(java.util.Locale.US, "%.3f", offsetSec), "-t", String.format(java.util.Locale.US, "%.3f", totalDurSec), "-i", clip.sourcePath)
    if (wavFile.exists()) cmd += listOf("-i", wavFile.absolutePath, "-map", "0:v:0", "-map", "1:a:0") else cmd += listOf("-map", "0:v:0")
    cmd += listOf("-c:v", "libx264", "-preset", "veryfast", "-pix_fmt", "yuv420p", "-c:a", "aac", "-b:a", "320k", "-shortest", mp4File.absolutePath)
    val ok = runCatching { val p = ProcessBuilder(cmd).redirectErrorStream(true).start(); p.inputStream.readBytes(); p.waitFor() == 0 && mp4File.exists() && mp4File.length() > 0L }.getOrDefault(false)
    if (ok) mp4File.absolutePath else null
}
