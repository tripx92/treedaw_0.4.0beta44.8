package com.minidaw.app

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlin.math.*

/**
 * Sound Similarity «≈»: 16-мерный вектор признаков аудиофайла и сходство 0..100 %.
 * Вектор: [0] log10(длительность, с), [1] crest (RMS/пик), [2] ZCR, [3] центроид, [4] rolloff 85 %, [5..15] 11 L2-нормированных логарифмических полос 40 Гц .. 16 кГц.
 * Центроид и rolloff хранятся как log10(Гц)/4.5. Кэш: cacheDir/sim_index.json (ключ путь + размер + mtime). Всё считается в Dispatchers.Default.
 */
object Similarity {
    const val DIM = 16; private const val NBANDS = 11; private const val FN = 2048

    fun features(pcm: FloatArray, frames: Int, rate: Int, channels: Int = 1): FloatArray = FloatArray(DIM).also { Native.audioFeatures(pcm, frames, channels, rate, it) }
    fun similarity(a: FloatArray, b: FloatArray): Float = Native.audioSimilarity(a, b)

    private fun meta(ctx: Context, uri: Uri): Pair<Long, Long> {
        var size = -1L; var mt = 0L
        runCatching { ctx.contentResolver.query(uri, arrayOf(DocumentsContract.Document.COLUMN_SIZE, DocumentsContract.Document.COLUMN_LAST_MODIFIED), null, null, null)?.use { c ->
            if (c.moveToFirst()) { if (!c.isNull(0)) size = c.getLong(0); if (!c.isNull(1)) mt = c.getLong(1) } } }
        return size to mt
    }
    private fun cacheFile(ctx: Context) = File(ctx.cacheDir, "sim_index.json")
    private fun loadCache(ctx: Context): JSONObject = runCatching { JSONObject(cacheFile(ctx).readText()) }.getOrElse { JSONObject() }

    /** Индекс признаков для файлов [files] (только текущая папка). Блокирующий; вызывать в Dispatchers.Default. */
    fun index(ctx: Context, files: List<Entry>, onProgress: (Int, Int) -> Unit = { _, _ -> }): Map<String, FloatArray> {
        val cache = loadCache(ctx); val out = HashMap<String, FloatArray>(); var dirty = false
        files.forEachIndexed { n, e ->
            val (size, mt) = meta(ctx, e.uri); val key = "${e.uri}|$size|$mt"
            val hit = cache.optJSONArray(key)
            if (hit != null && hit.length() == DIM) out[e.docId] = FloatArray(DIM) { hit.optDouble(it).toFloat() }
            else {
                val d = AudioDecoder.decode(ctx, e.uri, 30)
                if (d != null) {
                    val v = features(d.data, d.frames, d.rate, d.channels); out[e.docId] = v
                    cache.put(key, JSONArray().apply { v.forEach { put(it.toDouble()) } }); dirty = true
                }
            }
            onProgress(n + 1, files.size)
        }
        if (dirty) runCatching { cacheFile(ctx).writeText(cache.toString()) }
        return out
    }
}

/** ≈: проанализировать аудиофайлы только текущей папки и показать % сходства с файлом [ref]. */
fun UiState.browserSimilar(ref: Entry) {
    val b = browser
    val pool = LinkedHashMap<String, Entry>()
    for (e in b.entries) if (!e.isDir) pool[e.docId] = e
    for (kids in LiveBrowserState.expanded.values) for (e in kids) if (!e.isDir) pool[e.docId] = e
    for (e in b.picked) if (!e.isDir) pool[e.docId] = e
    for (e in b.project) if (!e.isDir) pool[e.docId] = e
    pool[ref.docId] = ref
    val files = pool.values.filter { it.name.substringAfterLast('.', "").lowercase().let { x -> x != "mid" && x != "midi" && !isVideoFileName(it.name) } }.toList()
    if (files.isEmpty()) return
    b.simBusy = true; b.simRef = ref.docId; b.simScore.clear()
    scope.launch(Dispatchers.Default) {
        val idx = Similarity.index(ctx, files)
        val r = idx[ref.docId]
        withContext(Dispatchers.Main) {
            b.simScore.clear()
            if (r != null) for (e in files) { val v = idx[e.docId] ?: continue; b.simScore[e.docId] = if (e.docId == ref.docId) 100f else Similarity.similarity(r, v) }
            else { message = "Cannot analyze ${ref.name}"; b.simRef = null }
            b.simBusy = false
        }
    }
}
fun UiState.browserSimilarReset() { val b = browser; b.simRef = null; b.simScore.clear(); b.simBusy = false }
