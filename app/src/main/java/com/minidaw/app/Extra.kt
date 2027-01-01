package com.minidaw.app

import androidx.compose.runtime.*
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min

// ===================================================================== Arrangement (состояние UI)
class Place(track: Int, scene: Int, start: Float, len: Float) {
    var track by mutableIntStateOf(track)
    var scene by mutableIntStateOf(scene)
    var start by mutableFloatStateOf(start)
    var len by mutableFloatStateOf(len)
    var off by mutableFloatStateOf(0f)               // смещение внутри клипа (доли) - после разреза ножом вторая половина продолжает клип
    var fade by mutableStateOf(false)                // 5-мс фейд на стыке (Auto-Fade)
    var fadeIn by mutableFloatStateOf(0f)            // визуальный и амплитудный Fade-In (в долях)
    var fadeOut by mutableFloatStateOf(0f)           // визуальный и амплитудный Fade-Out (в долях)
    var muted by mutableStateOf(false)               // Deactivate clip (Ctrl+0)
    var color by mutableIntStateOf(-1)               // свой цвет клипа (индекс палитры); -1 - цвет дорожки
}
class Cue(beat: Float, name: String) { var beat by mutableFloatStateOf(beat); var name by mutableStateOf(name) }
class AutoPt(val beat: Float, val v: Float, val hold: Boolean = false, val curve: Float = 0f)
class Lane(val track: Int, val param: Int) { val pts = mutableStateListOf<AutoPt>() }   // param: 0 vol, 1 pan, 2 sendA, 3 sendB, 4 cutoff
class TakeLane(val track: Int, var name: String) { val places = mutableStateListOf<Place>() }

class ArrState {
    val places = mutableStateListOf<Place>()
    val takeLanes = mutableStateListOf<TakeLane>()   // Take Lanes: дубли записи в петле для компинга
    var takesOpen by mutableStateOf(true)
    val multi = mutableStateListOf<Place>()          // групповое выделение клипов (рамка / Shift+клик)
    val lanes = mutableStateListOf<Lane>()
    var zoom by mutableFloatStateOf(22f)            // dp на долю
    var on by mutableStateOf(false)                  // воспроизведение с таймлайна
    var recording by mutableStateOf(false)           // Global Record
    var selStart by mutableFloatStateOf(0f); var selEnd by mutableFloatStateOf(0f)   // диапазон экспорта (доли)
    var laneParam by mutableIntStateOf(0)
    var autoOpen by mutableStateOf(true)
    var tool by mutableIntStateOf(0)                 // 0 Pointer, 1 Time Sel, 2 Knife, 3 Pencil, 4 Eraser
    var autoMode by mutableIntStateOf(0)             // рисование автоматизации: 0 обычный, 1 Pencil, 2 Spray Can
    var autoFade by mutableStateOf(false)
    var lockEnvelopes by mutableStateOf(false)      // false: автоматизация едет вместе с клипами (как в Ableton Live)
    var stretchEdge by mutableStateOf(false)        // режим Time Stretch при перетаскивании краёв клипа (Touch + Desktop)
    var punchOn by mutableStateOf(false); var punchIn by mutableFloatStateOf(0f); var punchOut by mutableFloatStateOf(16f)
    val cues = mutableStateListOf<Cue>()
    var follow by mutableStateOf(true)   // Follow: окно таймлайна идёт за playhead
    var loopOn by mutableStateOf(false); var loopS by mutableFloatStateOf(0f); var loopE by mutableFloatStateOf(16f)   // Loop Selection
    var selPlace by mutableStateOf<Place?>(null)     // выбранный блок (кнопки точного сдвига)
    var dropTrack by mutableIntStateOf(-1)           // подсветка дорожки-цели при вертикальном перетаскивании
    var selVisA by mutableIntStateOf(-1); var selVisB by mutableIntStateOf(-1)   // диапазон выделенных дорожек (верх..низ)
    var timelineBounds by mutableStateOf(androidx.compose.ui.geometry.Rect.Zero)
    var snap by mutableFloatStateOf(1f)              // шаг привязки (доли)
    val open = HashMap<Int, Pair<Int, Float>>()      // трек -> (сцена, начало) для записи
    fun lane(track: Int, param: Int): Lane = lanes.firstOrNull { it.track == track && it.param == param } ?: Lane(track, param).also { lanes.add(it) }
    fun end(): Float = max(32f, (places.maxOfOrNull { it.start + it.len } ?: 0f) + 16f)
    fun moveAutoRange(trackId: Int, s0: Float, e0: Float, dBeat: Float, toTrackId: Int = trackId) {
        if (lockEnvelopes || (kotlin.math.abs(dBeat) < 1e-4f && trackId == toTrackId)) return
        val span = e0 - s0; if (span <= 1e-4f) return
        val ns0 = max(0f, s0 + dBeat); val ne0 = ns0 + span
        val srcLanes = lanes.filter { it.track == trackId }.toList()
        for (ln in srcLanes) {
            val moved = ln.pts.filter { it.beat >= s0 - 1e-4f && it.beat <= e0 + 1e-4f }
                .map { AutoPt(max(0f, it.beat + dBeat), it.v, it.hold, it.curve) }
            ln.pts.removeAll { it.beat >= s0 - 1e-4f && it.beat <= e0 + 1e-4f }
            val dst = if (toTrackId == trackId) ln else lane(toTrackId, ln.param)
            dst.pts.removeAll { it.beat >= ns0 - 1e-4f && it.beat <= ne0 + 1e-4f }
            dst.pts.addAll(moved)
        }
    }
    fun dupAutoRange(trackId: Int?, s0: Float, e0: Float, span: Float, shiftAfter: Boolean) {
        if (lockEnvelopes || span <= 1e-4f) return
        for (ln in lanes.filter { trackId == null || it.track == trackId }) {
            if (shiftAfter) {
                for (i in ln.pts.indices) {
                    val q = ln.pts[i]; if (q.beat >= e0 - 1e-4f) ln.pts[i] = AutoPt(q.beat + span, q.v, q.hold, q.curve)
                }
            }
            val copies = ln.pts.filter { it.beat >= s0 - 1e-4f && it.beat <= e0 + 1e-4f }
                .map { AutoPt(it.beat + span, it.v, it.hold, it.curve) }
            ln.pts.removeAll { it.beat >= e0 - 1e-4f && it.beat <= e0 + span + 1e-4f && it !in copies }
            ln.pts.addAll(copies)
        }
    }
    fun delAutoRange(trackId: Int?, s0: Float, e0: Float, ripple: Boolean) {
        if (lockEnvelopes || e0 <= s0 + 1e-4f) return
        val span = e0 - s0
        for (ln in lanes.filter { trackId == null || it.track == trackId }) {
            ln.pts.removeAll { it.beat >= s0 - 1e-4f && it.beat <= e0 + 1e-4f }
            if (ripple) {
                for (i in ln.pts.indices) {
                    val q = ln.pts[i]; if (q.beat >= e0 - 1e-4f) ln.pts[i] = AutoPt(max(0f, q.beat - span), q.v, q.hold, q.curve)
                }
            }
        }
    }
}

private data class PlaceSnap(val track: Int, val scene: Int, val start: Float, val len: Float, val off: Float, val fade: Boolean, val fadeIn: Float, val fadeOut: Float, val muted: Boolean, val color: Int = -1)
private val arrSnapMap = java.util.WeakHashMap<ArrState, List<PlaceSnap>>()
private fun ArrState.snapPlaces(): List<PlaceSnap> = places.map { PlaceSnap(it.track, it.scene, it.start, it.len, it.off, it.fade, it.fadeIn, it.fadeOut, it.muted, it.color) }
private fun UiState.restorePlaces(snaps: List<PlaceSnap>) {
    arr.places.clear()
    for (q in snaps) arr.places.add(Place(q.track, q.scene, q.start, q.len).also { it.off = q.off; it.fade = q.fade; it.fadeIn = q.fadeIn; it.fadeOut = q.fadeOut; it.muted = q.muted; it.color = q.color })
    arr.selPlace = null
    arrSnapMap[arr] = snaps
    arrPushRaw()
}
private fun UiState.arrPushRaw() {
    val active = arr.places.filter { !it.muted }
    val p = FloatArray(active.size * 8)
    active.forEachIndexed { i, q -> p[i * 8] = q.track.toFloat(); p[i * 8 + 1] = q.scene.toFloat(); p[i * 8 + 2] = q.start; p[i * 8 + 3] = q.len; p[i * 8 + 4] = q.off; p[i * 8 + 5] = if (q.fade || q.fadeIn > 0.01f || q.fadeOut > 0.01f) 1f else 0f; p[i * 8 + 6] = q.fadeIn; p[i * 8 + 7] = q.fadeOut }
    val l = ArrayList<Float>()
    for (ln in arr.lanes) {
        if (ln.pts.isEmpty()) continue
        val pts = ln.pts.sortedBy { it.beat }.take(256)
        l.add(maxOf(0, ln.track).toFloat()); l.add(ln.param.toFloat()); l.add(pts.size.toFloat())
        for (pt in pts) { l.add(pt.beat); l.add(pt.v); l.add(if (pt.hold) 1f else 0f); l.add(pt.curve) }
    }
    Native.arrPut(p, active.size, l.toFloatArray(), l.size)
}
fun UiState.arrPush() {
    val cur = arr.snapPlaces()
    val prev = arrSnapMap[arr]
    arrSnapMap[arr] = cur
    if (prev != null && prev != cur && !sessionLoading) {
        hist.record("arr:places", "Arrangement", { restorePlaces(prev) }, { restorePlaces(cur) })
    }
    arrPushRaw()
}
fun UiState.arrLoopPush() { Native.arrLoop(arr.loopOn, arr.loopS, arr.loopE) }
fun UiState.arrLoopFromSel() {
    val a = arr; if (a.selEnd - a.selStart < 0.25f) { message = "Выделите диапазон на линейке (протяжка) или протяните полосу Loop внизу линейки"; return }
    a.loopS = max(0f, kotlin.math.round(a.selStart * 4f) / 4f); a.loopE = max(a.loopS + 0.25f, kotlin.math.round(a.selEnd * 4f) / 4f); a.loopOn = true; arrLoopPush()
}
fun UiState.arrAddCue() { val b = if (phBeat > 0.0001f) phBeat else snap[0]; if (arr.cues.none { kotlin.math.abs(it.beat - b) < 0.005f }) arr.cues.add(Cue(max(0f, b), "Cue ${arr.cues.size + 1}")) }
fun UiState.arrPrevCue() { val b = snap[0]; arr.cues.filter { it.beat < b - 0.05f }.maxByOrNull { it.beat }?.let { arrSeek(it.beat) } ?: arrSeek(0f) }
fun UiState.arrNextCue() { val b = snap[0]; arr.cues.filter { it.beat > b + 0.05f }.minByOrNull { it.beat }?.let { arrSeek(it.beat) } }
fun UiState.arrPunchPush() { Native.arrPunch(arr.punchOn, arr.punchIn, arr.punchOut) }
fun UiState.arrSetOn(v: Boolean) { arr.on = v; if (v) { arrLoopPush(); tree.on = false; arr.recording = false; Native.c(Native.OP_ARR_REC, 0); arrPush() }; Native.c(Native.OP_ARR_ON, if (v) 1 else 0) }
fun UiState.arrSetRecord(v: Boolean) {
    if (v) {
        arr.on = false; Native.c(Native.OP_ARR_ON, 0); arr.recording = true; arr.open.clear()
        if (!playing) Native.c(Native.OP_PLAY)
        arrPunchPush(); arrLoopPush()
        Native.c(Native.OP_ARR_REC, 1)   // движок сам открывает блоки для уже играющих клипов на текущей доле
        for (t in tracks) if (t.playing >= 0 && !arr.open.containsKey(t.id)) arr.open[t.id] = t.playing to snap[0]   // подстраховка до прихода событий
    }
    else { arr.recording = false; Native.c(Native.OP_ARR_REC, 0); arrCloseAll(snap[0]); arrPush() }
}
private fun UiState.arrCommitRecordedTake(trackId: Int, scene: Int, startB: Float, endB: Float) {
    val len = endB - startB
    if (len <= 0.05f) return
    val p = Place(trackId, scene, startB, len)
    if (arr.loopOn && arr.loopE > arr.loopS + 0.25f) {
        val existingTakes = arr.takeLanes.filter { it.track == trackId }
        // Если на основной дорожке в этом диапазоне уже есть предыдущий дубль, сохраняем его как Take 1
        if (existingTakes.isEmpty()) {
            val prevOnMain = arr.places.filter { it.track == trackId && it.start < endB - 0.02f && it.start + it.len > startB + 0.02f }
            if (prevOnMain.isNotEmpty()) {
                val t1 = TakeLane(trackId, "Take 1")
                for (q in prevOnMain) t1.places.add(Place(q.track, q.scene, q.start, q.len).also { it.off = q.off; it.fade = q.fade; it.fadeIn = q.fadeIn; it.fadeOut = q.fadeOut; it.color = q.color })
                arr.takeLanes.add(t1)
            }
        }
        val takeNum = arr.takeLanes.count { it.track == trackId } + 1
        val tl = TakeLane(trackId, "Take $takeNum")
        tl.places.add(Place(trackId, scene, startB, len))
        arr.takeLanes.add(tl)
        arr.takesOpen = true
        // Заменяем участок на основной дорожке новым дублем
        arr.places.removeAll { it.track == trackId && it.start >= startB - 0.02f && it.start + it.len <= endB + 0.02f }
    }
    arr.places.add(p)
}
private fun UiState.arrCloseAll(beat: Float) {
    for ((t, o) in arr.open.toList()) arrCommitRecordedTake(t, o.first, o.second, beat)
    arr.open.clear()
}
/** Вызывается из цикла опроса: забирает события Global Record из движка (метки времени ставит аудио-поток). */
fun UiState.arrPollEvents() {
    if (!arr.recording) return
    val ev = FloatArray(96); val n = Native.arrPoll(ev)
    for (i in 0 until n) {
        val t = ev[i * 3].toInt(); val sl = ev[i * 3 + 1].toInt(); val b = ev[i * 3 + 2]
        arr.open.remove(t)?.let { arrCommitRecordedTake(t, it.first, it.second, b) }
        if (sl >= 0) arr.open[t] = sl to b
    }
    // Если идёт запись в петле (Loop Record), отслеживаем заворот плейхеда и фиксируем каждый проход в Take Lane
    if (arr.loopOn && arr.loopE > arr.loopS + 0.25f && arr.open.isNotEmpty()) {
        val curB = snap[0]
        for ((t, o) in arr.open.toList()) {
            if (curB < o.second - 0.25f) {
                arrCommitRecordedTake(t, o.first, o.second, arr.loopE)
                arr.open[t] = o.first to max(arr.loopS, curB)
                arrPushRaw()
            }
        }
    }
}
/** Компинг: поднимает фрагмент [s0, e0] из выбранного TakeLane на основную дорожку, разрезая/заменяя перекрытия с авто-фейдом. */
fun UiState.arrCompTake(t: TrackUi, lane: TakeLane, s0In: Float, e0In: Float) {
    val s0 = min(s0In, e0In); val e0 = max(s0In, e0In)
    if (e0 - s0 < 0.0625f) return
    val hits = lane.places.filter { it.start < e0 - 1e-4f && it.start + it.len > s0 + 1e-4f }
    if (hits.isEmpty()) return
    // Вырезаем окно [s0, e0] на основной дорожке
    val cur = arr.places.filter { it.track == t.id }.toList()
    for (q in cur) {
        val qs = q.start; val qe = q.start + q.len
        if (qe <= s0 + 1e-4f || qs >= e0 - 1e-4f) continue
        arr.places.remove(q)
        if (qs < s0 - 1e-4f) {
            arr.places.add(Place(q.track, q.scene, qs, s0 - qs).also { it.off = q.off; it.fade = true; it.fadeIn = q.fadeIn; it.color = q.color })
        }
        if (qe > e0 + 1e-4f) {
            val cut = e0 - qs
            arr.places.add(Place(q.track, q.scene, e0, qe - e0).also { it.off = q.off + cut; it.fade = true; it.fadeOut = q.fadeOut; it.color = q.color })
        }
    }
    // Вставляем фрагменты дубля в окно [s0, e0]
    for (h in hits) {
        val cs = max(s0, h.start); val ce = min(e0, h.start + h.len)
        if (ce - cs <= 1e-4f) continue
        val cut = cs - h.start
        arr.places.add(Place(t.id, h.scene, cs, ce - cs).also { it.off = h.off + cut; it.fade = true; it.color = h.color })
    }
    arrPush()
}
fun UiState.arrRecordAuto(trackId: Int, param: Int, v: Float) {
    if (!arr.recording || !playing || param > 3) return
    val ln = arr.lane(trackId, param); val b = snap[0]
    val last = ln.pts.lastOrNull(); if (last != null && abs(last.beat - b) < 0.12f) ln.pts[ln.pts.size - 1] = AutoPt(b, v) else if (ln.pts.size < 64) ln.pts.add(AutoPt(b, v))
}
fun UiState.arrAddClip(t: TrackUi, scene: Int, at: Float) {
    val len = t.clips[scene].lenBeats; if (len <= 0f) return
    arr.places.add(Place(t.id, scene, at, len)); arrPush()
}
fun UiState.arrSeek(beat: Float) { Native.c(Native.OP_SEEK, 0, 0, 0, max(0f, beat)); if (arr.on) arrPush() }

// ===================================================================== Strudel
class StrudelResult(val error: String, val lenBeats: Float, val notes: FloatArray, val count: Int, val spans: IntArray, val hdr: FloatArray)

private val sliderRx = Regex("slider\\(\\s*([-+0-9.]+)\\s*,\\s*[-+0-9.]+\\s*,\\s*[-+0-9.]+\\s*\\)")
private val vizRx = Regex("\\.(?:scope|pianoroll|punchcard)\\(\\s*\\)")
fun strudelPreprocess(code: String): String {
    val s1 = sliderRx.replace(code) { m -> m.groupValues[1].padEnd(m.value.length, ' ') }
    return vizRx.replace(s1) { m -> " ".repeat(m.value.length) }
}

fun strudelCompile(code: String): StrudelResult {
    val out = FloatArray(16 + 2048 + 1024)
    val err = Native.strudelCompile(strudelPreprocess(code), out)
    val cnt = out[11].toInt().coerceIn(0, 512)
    val spans = IntArray(cnt * 2) { out[16 + 2048 + it].toInt() }
    return StrudelResult(err, out[1], out.copyOfRange(16, 16 + cnt * 4), cnt, spans, out.copyOfRange(0, 16))
}
private fun cutNorm(hz: Float) = (ln(hz.coerceIn(20f, 20000f) / 20f) / ln(1000f)).coerceIn(0f, 1f)

/** Компилирует Strudel-код и кладёт результат в слот как MIDI-клип. Возвращает текст ошибки или "". */
fun UiState.syncNotesToStrudel(t: TrackUi, s: Int, notes: List<FloatArray>, len: Float) {
    val c = t.clips.getOrNull(s) ?: return
    if (c.code.isEmpty()) return
    val names = arrayOf("c","cs","d","ds","e","f","fs","g","gs","a","as","b")
    fun midiName(m: Int): String { val p = m.coerceIn(0, 127); return "${names[p % 12]}${p / 12 - 1}" }
    val steps = Math.round(len * 4f).coerceIn(1, 64)
    val slots = Array(steps) { ArrayList<String>() }
    for (n in notes) {
        val st = Math.round((n[0] / len) * steps.toFloat()).coerceIn(0, steps - 1)
        slots[st].add(midiName(Math.round(n[2])))
    }
    val seq = slots.joinToString(" ") { grp -> when { grp.isEmpty() -> "~"; grp.size == 1 -> grp[0]; else -> "[${grp.joinToString(",")}]" } }
    val dotIdx = c.code.indexOf(").")
    val tail = if (dotIdx >= 0) c.code.substring(dotIdx + 1) else ""
    c.code = "note(\"$seq\")$tail"
}

fun UiState.runStrudel(t: TrackUi, s: Int, code: String): String {
    if (!t.isInst) return "Strudel works on MIDI tracks (use +MIDI)"
    val r = strudelCompile(code); if (r.error.isNotEmpty()) return r.error
    val voice = r.hdr[2].toInt()
    if (voice >= 0 && t.instType != voice) setInstType(t, voice)
    else if (voice < 0 && t.instType < 0) setInstType(t, 0)
    hist.purge("c:${t.id}:$s:"); Native.setClipNotes(t.id, s, r.notes, r.count, r.lenBeats)
    val c = t.clips[s]
    // Strudel-паттерн привязан к глобальной фазе такта: новый код-клип стартует в режиме Synced, чтобы перезапуск не сбивал сетку других дорожек
    if (c.code.isEmpty()) setClip(t, s, Native.C_LEGATO, 2f)
    c.code = code; if (c.name.isEmpty() || c.name.startsWith("MIDI") || c.name.startsWith("Strudel")) c.name = "Strudel ${s + 1}"
    scope.launch { delay(80); val a = FloatArray(32); if (Native.getClipInfo(t.id, s, a)) c.info = a }
    val lpf = r.hdr[4]; val hpf = r.hdr[5]
    if (r.hdr[6] > 0.5f) {   // lpf(sine.range(a,b)) -> LFO (слот 0) на срез канального фильтра
        val lo = r.hdr[7].coerceAtLeast(20f); val hi = r.hdr[8].coerceAtLeast(lo + 1f)
        setTrack(t, Native.T_STRIP, 1f); setTrack(t, Native.T_CUT, cutNorm(Math.sqrt((lo * hi).toDouble()).toFloat()))
        val beats = (r.hdr[9] * 4f).coerceIn(0.125f, 16f); val tbl = floatArrayOf(16f, 8f, 4f, 2f, 1f, 0.5f, 0.25f, 0.125f)
        var bi = 0; for (i in tbl.indices) if (abs(tbl[i] - beats) < abs(tbl[bi] - beats)) bi = i
        setMod(t, 0, 0, 1f); setMod(t, 0, 1, bi / 7f); setMod(t, 0, 2, r.hdr[10]); setMod(t, 0, 3, 1f)
        setRoute(t, 0, 0, 5, 0, 0, ((cutNorm(hi) - cutNorm(lo)) / 2f).coerceIn(0f, 1f))
    } else if (lpf > 0f) { clearRoute(t, 0); setTrack(t, Native.T_STRIP, 1f); setTrack(t, Native.T_CUT, cutNorm(lpf)) }
    else if (hpf > 0f) { clearRoute(t, 0); setTrack(t, Native.T_STRIP, 2f); setTrack(t, Native.T_CUT, cutNorm(hpf)) }
    return ""
}

// ===================================================================== Split Stems
fun UiState.splitStems(src: TrackUi, scene: Int) {
    val clip = src.clips[scene]; if (clip.type != 1) { message = "Select an audio clip first"; return }
    val names = listOf("Drums", "Bass", "Vocals", "Other"); val dst = ArrayList<TrackUi>()
    for (n in names) { val t = addTrack(0, src.parent) ?: return; t.name = "${src.name} $n"; t.color = src.color + dst.size + 1; dst.add(t) }
    val info = clip.info.copyOf(); busy = true
    scope.launch {
        delay(250)
        hist.clear(); val ok = withContext(Dispatchers.Default) { Native.splitStems(src.id, scene, IntArray(4) { dst[it].id }) }
        if (!ok) message = "Split failed" else {
            delay(250)
            for (t in dst) {   // тот же Warp / темп / длина, что у исходника
                for (p in intArrayOf(Native.C_WARP, Native.C_BPM, Native.C_LEN, Native.C_LOOP)) { val i = CLIP_IDX[p] ?: continue; setClip(t, scene, p, info[i]) }
                t.clips[scene].name = t.name
            }
        }
        busy = false
    }
}

// ===================================================================== JSON-сессия
private val voiceNames = Names.inst
fun UiState.sessionToJson(): String {
    val root = JSONObject(); root.put("format", "treedaw-1"); root.put("bpm", bpm.toDouble()); root.put("quant", project[1].toInt()); root.put("scenes", sceneCount); root.put("keyRoot", keyRoot); root.put("keyScale", keyScale); root.put("scaleLock", scaleLock)
    root.put("sceneColors", JSONArray().apply { for (s in 0 until sceneCount) put(sceneColors.getOrElse(s) { -1 }) })
    root.put("sceneFollowAct", JSONArray().apply { for (s in 0 until sceneCount) put(sceneFollowAct.getOrElse(s) { 0 }) })
    root.put("sceneFollowBars", JSONArray().apply { for (s in 0 until sceneCount) put(sceneFollowBars.getOrElse(s) { 4 }) })
    root.put("sceneFollowActB", JSONArray().apply { for (s in 0 until sceneCount) put(sceneFollowActB.getOrElse(s) { 0 }) })
    root.put("sceneFollowChance", JSONArray().apply { for (s in 0 until sceneCount) put(sceneFollowChance.getOrElse(s) { 100 }) })
    root.put("retEnvA", JSONArray().apply { for (s in 0 until sceneCount) put(retEnvs[0].getOrElse(s) { 0 }) })
    root.put("retEnvB", JSONArray().apply { for (s in 0 until sceneCount) put(retEnvs[1].getOrElse(s) { 0 }) })
    root.put("master", JSONObject().put("vol", project[10].toDouble()).put("lim", project[14] > 0.5f).put("ceil", project[13].toDouble()).put("clip", project[19] > 0.5f).put("drive", project[52].toDouble()).put("swing", project[53].toDouble()).put("groove", project[54].toInt()).put("gamt", project[55].toDouble()).put("gbase", project[57].toInt()).put("gquant", project[58].toDouble()).put("grand", project[59].toDouble()).put("gvel", project[60].toDouble()).put("xfc", project[56].toInt()).put("mfx", JSONArray().also { a -> val f = FloatArray(48); Native.masterFx(f); for (x in f) a.put(x.toDouble()) }))
    val tr = JSONArray()
    for (t in tracks) {
        val o = JSONObject(); val c = t.cfg
        o.put("id", t.id); o.put("name", t.name); o.put("kind", when (t.type) { 2 -> "group"; 1 -> "midi"; else -> "audio" }); o.put("parent", t.parent)
        o.put("voice", if (t.isInst) voiceNames.getOrElse(t.instType) { "Analog Poly" } else "")
        if (t.isInst) { val ip = JSONArray(); for (q in 0 until 16) ip.put(c[25 + q].toDouble()); o.put("instP", ip) }
        if (t.isInst && t.instType == 7) {
            val wa = JSONArray(); for (q in 0 until Wt.N) wa.put(t.wtX[q].toDouble()); o.put("wtExt", wa)
            val wt = JSONArray(); for (q in Wt.BUILTIN until Wt.SLOTS) { val all = wtReadAll(t, q) ?: continue; wt.put(JSONObject().put("slot", q).put("name", t.wtName[q]).put("raw", wtToB64(all))) }
            o.put("wtTabs", wt)
            o.put("wtSmp", JSONArray().apply { for (q in 0 until 4) if (t.wtSmp[q].isNotEmpty()) put(JSONObject().put("slot", q).put("src", t.wtSmp[q])) })
        }
        if (t.isInst && t.instType == 9) { val ga = JSONArray(); for (q in 0 until Gn.NG) ga.put(t.wtX[q].toDouble()); ga.put(t.wtX[Gn.SEEDID].toDouble()); o.put("genome", ga) }
        if (t.isInst && t.instType == 13) { o.put("grav", JSONObject().put("preset", gravSynthPresets[t.id] ?: 0).put("anchor", gravSynthAnchors[t.id] ?: false)) }
        harmony[t.id]?.let { h ->
            val st = FloatArray(64); Native.harmStepGet(t.id, st)
            o.put("harmony", JSONObject().put("on", h.on).put("ext", h.ext).put("voicing", h.voicing).put("mode", h.mode).put("arpDir", h.arpDir).put("rate", h.rate).put("strum", h.strum.toDouble()).put("gate", h.gate.toDouble())
                .put("vl", h.vl).put("borrow", h.borrow).put("beats", h.beats).put("prog", JSONArray().apply { h.prog.forEach { put(it) } })
                .put("stepOn", st[48] > 0.5f).put("stepLen", st[49].toInt().coerceIn(1, 16))
                .put("stepGate", JSONArray().apply { for (q in 0 until 16) put(st[q].toInt().coerceIn(0, 3)) })
                .put("stepVel", JSONArray().apply { for (q in 0 until 16) put(st[16 + q].toDouble()) })
                .put("stepPitch", JSONArray().apply { for (q in 0 until 16) put(kotlin.math.round(st[32 + q]).toInt()) }))
        }
        if (t.isInst && t.instType == 10) { val da = FloatArray(Wt.N); if (Native.instExt(t.id, da)) { val ja = JSONArray(); for (q in 0 until Ds.PADS * Ds.PN) ja.put(da[q].toDouble()); o.put("dsExt", ja) } }
        if (t.isInst && t.instType == 8) { val pa = JSONArray(); for (q in 0 until PS_N) pa.put(t.wtX[q].toDouble()); o.put("psExt", pa) }
        if (t.isInst && t.instType == 11) { val va = FloatArray(Wt.N); if (Native.instExt(t.id, va)) { val ja = JSONArray(); for (q in 0 until 96) ja.put(va[q].toDouble()); o.put("vxExt", ja) } }
        if (t.isInst && t.instType == 12) { val sa = FloatArray(Wt.N); if (Native.instExt(t.id, sa)) { val ja = JSONArray(); for (q in 0 until 200) ja.put(sa[q].toDouble()); o.put("slcExt", ja) }; o.put("slcSmp", JSONArray().apply { for (q in 0 until 4) if (t.wtSmp[q].isNotEmpty()) put(JSONObject().put("slot", q).put("src", t.wtSmp[q])) }) }
        t.samplerFrom?.let { sf -> o.put("sampler", JSONArray().apply { sf.forEach { put(it) } }) }
        if (t.sampleSrc.isNotEmpty()) { o.put("sampleSrc", t.sampleSrc); o.put("sampleRoot", t.sampleRoot) }
        o.put("gain", c[3].toDouble()); o.put("pan", c[4].toDouble()); o.put("mute", c[7] < 0.5f); o.put("solo", c[8] > 0.5f)
        if (t.frozen) o.put("frozen", true); if (t.frozenBy >= 0) o.put("frozenBy", t.frozenBy); if (t.frozenOf >= 0) o.put("frozenOf", t.frozenOf)
        if (c[173] != 0f) o.put("delayMs", c[173].toDouble()); if (c[174] > 0.5f || c[175] > 0.5f) o.put("sendPre", JSONArray().put(c[174] > 0.5f).put(c[175] > 0.5f))
        o.put("send", c[5].toDouble()); o.put("sendB", c[6].toDouble()); o.put("xf", c[9].toInt()); o.put("color", t.color)
        val inSrc = c[817].toInt(); val outDst = if (c[819] > 0.5f) -2 else c[818].toInt()
        if (inSrc != -1) o.put("inSrc", inSrc)
        if (outDst != -1) o.put("outDst", outDst)
        if (t.macroNames.withIndex().any { (i, n) -> n != "Macro ${i + 1}" }) o.put("macroNames", JSONArray().apply { t.macroNames.forEach { put(it) } })
        if (c[808] > 0.5f) { val pk = c[811].toInt(); o.put("chains", JSONObject().put("on", true).put("sel", c[809].toDouble()).put("idx", c[810].toInt()).put("names", JSONArray().apply { t.chainNames.forEach { put(it) } }).put("list", JSONArray().apply { for (q in 0 until 4) put(JSONObject().put("fl", (pk shr (q * 3)) and 7).put("vol", c[812 + q].toDouble()).put("pan", c[816 + q].toDouble()).put("lo", c[712 + q].toInt()).put("hi", c[716 + q].toInt())) })) }
        if (t.macroSnaps.any { it != null }) o.put("macroSnaps", JSONArray().apply { t.macroSnaps.forEach { sn -> put(if (sn == null) JSONObject.NULL else JSONArray().apply { sn.forEach { v -> put(v.toDouble()) } }) } })
        // эффекты FX1..32 (тип, bypass, параметры, расширенные параметры сайдчейна и Studio EQ 248), канальная полоса, модуляторы и маршруты
        val fxa = JSONArray()
        for (s in 0 until 32) {
            val ty = c[fxTypeIdx(s)].toInt(); if (ty < 0) { fxa.put(JSONObject.NULL); continue }
            fxa.put(JSONObject().put("t", ty).put("on", c[fxOnIdx(s)] > 0.5f).put("p", JSONArray().apply { for (q in 0 until 8) put(c[fxParamIdx(s, q)].toDouble()) }).put("x", JSONArray().apply { for (q in 0 until 8) put(c[fxExtIdx(s, q)].toDouble()) }).also { jo ->
                if (ty == 28) jo.put("gp", gravFxPresets[t.id.toLong() * 16L + s] ?: 0)
                if (ty >= 18) { val pq = ty == PRO_EQ_TYPE; val lim = if (pq) maxOf(Pq.STATE_N, 248) else 136; val b = FloatArray(lim); Native.fxExt(t.id, s, b); if (pq) b[Pq.G_SOLO] = 0f; jo.put("xm", JSONArray().apply { for (q in 0 until (if (pq) lim else 126)) put(b[q].toDouble()) }) }
            })
        }
        o.put("fx", fxa); o.put("strip", JSONArray().apply { for (q in 12..15) put(c[q].toDouble()) })
        o.put("mods", JSONArray().apply {
            for (s in 0 until 4) {
                val stBuf = FloatArray(20); Native.modStepGet(t.id, s, stBuf)
                put(JSONObject()
                    .put("base", JSONArray().apply { for (q in 0 until 5) put(c[80 + s * 13 + q].toDouble()) })
                    .put("steps", JSONArray().apply { for (q in 0 until 16) put(stBuf[q].toDouble()) })
                    .put("stepCount", stBuf[16].toInt().let { if (it in 1..16) it else 16 })
                    .put("stepSmooth", stBuf[17].toInt().coerceIn(0, 3)))
            }
        })
        o.put("macros", JSONArray().apply { for (m in 0 until 8) put(c[720 + m].toDouble()) })
        o.put("routes", JSONArray().apply { for (r in 0 until 24) { val rb = routeBase(r); put(JSONArray().apply { for (q in 0 until 5) put(c[rb + q].toDouble()) }) } })
        val clips = JSONArray()
        for (s in 0 until sceneCount) {
            val k = t.clips[s]; if (k.empty) continue; val i = k.info
            val co = JSONObject(); co.put("scene", s); co.put("name", k.name); co.put("len", i[1].toDouble())
            co.put("type", if (k.code.isNotEmpty()) "strudel" else if (k.type == 2) "midi" else "audio")
            co.put("gain", i[6].toDouble()); co.put("transpose", i[7].toDouble()); co.put("warp", i[8].toInt()); co.put("launch", i[9].toInt())
            co.put("action", i[12].toInt()); co.put("actionB", i[13].toInt()); co.put("chance", i[14].toInt()); co.put("repeats", i[15].toInt())
            co.put("legato", i[10].toInt()); co.put("launchQ", i[11].toInt()); co.put("release", i[16].toInt()); co.put("loop", i[17].toInt()); co.put("reverse", i[18].toInt())
            co.put("detune", i[19].toDouble()); co.put("start", i[4].toDouble()); co.put("env", i[20].toInt()); co.put("envDepth", i[21].toDouble())
            co.put("loopStart", i[22].toDouble()); co.put("fade", i[23].toDouble()); co.put("fadeIn", i[24].toDouble()); co.put("loopEnd", i[25].toDouble())
            co.put("warpEnv", i[26].toDouble()); co.put("warpBeatsMode", i[27].toDouble()); co.put("warpFormants", i[28].toDouble()); co.put("warpProEnv", i[29].toDouble())
            if (k.env.isNotEmpty()) co.put("envelopes", envToJson(k.env))
            if (k.code.isNotEmpty()) co.put("code", k.code)
            if (k.type == 1) {
                co.put("src", k.src); co.put("fileName", srcFileName(k.src)); co.put("srcBpm", i[2].toDouble())
                if (k.src.isEmpty()) {   // клип без исходного файла: сохраняем буфер в WAV внутри папки проекта
                    if (k.wav.isEmpty() || k.wavFrames != k.frames) {
                        val a = Native.clipAudio(t.id, s, k.frames)
                        if (a != null) { val name = "clip_" + t.id + "_" + s + "_" + System.currentTimeMillis() + ".wav"; ProjectSamples.writeWav(java.io.File(ProjectSamples.dir(this), name), a, a.size / 2, 48000); k.wav = name; k.wavFrames = k.frames }
                    }
                    if (k.wav.isNotEmpty()) co.put("wav", k.wav)
                }
            }
            if (k.type == 2 && k.code.isEmpty()) {
                val buf = FloatArray(512 * 9); val n = Native.getNotes(t.id, s, buf); val na = JSONArray()
                for (j in 0 until n) {
                    val ja = JSONArray().put(buf[j * 9].toDouble()).put(buf[j * 9 + 1].toDouble()).put(buf[j * 9 + 2].toInt()).put(buf[j * 9 + 3].toInt())
                    val pr = buf[j * 9 + 4].toInt(); val vr = buf[j * 9 + 5].toInt()
                    val bd = buf[j * 9 + 6].toInt(); val sl = buf[j * 9 + 7].toInt(); val ps = buf[j * 9 + 8].toInt()
                    if (bd != 0 || sl != 64 || ps != 64) ja.put(pr).put(vr).put(bd).put(sl).put(ps)
                    else if (pr != 100 || vr != 0) ja.put(pr).put(vr)
                    na.put(ja)
                }
                co.put("notes", na)
                if (k.info[30] > 0.5f) { val sd = FloatArray(Seq.PACK); if (Native.seqGet(t.id, s, sd) > 0) co.put("seq", seqToJson(sd)) }
            }
            clips.put(co)
        }
        o.put("clips", clips); tr.put(o)
    }
    root.put("tracks", tr)
    val ar = JSONArray(); for (p in arr.places) ar.put(JSONArray().put(p.track).put(p.scene).put(p.start.toDouble()).put(p.len.toDouble()).put(p.off.toDouble()).put(if (p.fade) 1 else 0).put(if (p.muted) 1 else 0).put(p.fadeIn.toDouble()).put(p.fadeOut.toDouble()).put(p.color))
    val al = JSONArray(); for (ln in arr.lanes) { if (ln.pts.isEmpty()) continue; val pa = JSONArray(); for (q in ln.pts) pa.put(JSONArray().put(q.beat.toDouble()).put(q.v.toDouble()).put(if (q.hold) 1 else 0)); al.put(JSONObject().put("track", ln.track).put("param", ln.param).put("pts", pa)) }
    root.put("arrLanes", al)
    val cu = JSONArray(); for (c in arr.cues) cu.put(JSONObject().put("beat", c.beat.toDouble()).put("name", c.name)); root.put("cues", cu)
    root.put("punch", JSONArray().put(if (arr.punchOn) 1 else 0).put(arr.punchIn.toDouble()).put(arr.punchOut.toDouble())).put("autoFade", arr.autoFade).put("loop", JSONArray().put(if (arr.loopOn) 1 else 0).put(arr.loopS.toDouble()).put(arr.loopE.toDouble()))
    val tla = JSONArray()
    for (tl in arr.takeLanes) {
        val tlp = JSONArray()
        for (p in tl.places) tlp.put(JSONArray().put(p.track).put(p.scene).put(p.start.toDouble()).put(p.len.toDouble()).put(p.off.toDouble()).put(if (p.fade) 1 else 0).put(if (p.muted) 1 else 0).put(p.fadeIn.toDouble()).put(p.fadeOut.toDouble()).put(p.color))
        tla.put(JSONObject().put("track", tl.track).put("name", tl.name).put("places", tlp))
    }
    root.put("takeLanes", tla); root.put("takesOpen", arr.takesOpen)
    root.put("arrangement", ar); root.put("tree", treeToJson()); root.put("treeOn", tree.on); root.put("midiMap", midiMapToJson())
    return root.toString(1)
}

/** Применяет сохранённые параметры клипа (после того, как клип точно лежит в движке). */
private fun UiState.applyClipJson(t: TrackUi, s: Int, co: JSONObject) {
    if (co.optString("type") == "audio" && co.has("len")) hist.silently { setClip(t, s, Native.C_LEN, co.optDouble("len").toFloat()) }
    for ((p, key) in listOf(Native.C_GAIN to "gain", Native.C_TRANSPOSE to "transpose", Native.C_WARP to "warp", Native.C_LMODE to "launch", Native.C_ACTA to "action", Native.C_ACTB to "actionB", Native.C_CHANCE to "chance", Native.C_REPEATS to "repeats",
        Native.C_LEGATO to "legato", Native.C_LQ to "launchQ", Native.C_RELEASE to "release", Native.C_LOOP to "loop", Native.C_REVERSE to "reverse",
        Native.C_DETUNE to "detune", Native.C_START to "start", Native.C_ENV to "env", Native.C_ENVD to "envDepth",
        Native.C_LSTART to "loopStart", Native.C_FADE to "fade", Native.C_FADEIN to "fadeIn", Native.C_LEND to "loopEnd",
        Native.C_BENV to "warpEnv", Native.C_BMODE to "warpBeatsMode", Native.C_FORM to "warpFormants", Native.C_PENV to "warpProEnv"))
        if (co.has(key)) hist.silently { setClip(t, s, p, co.optDouble(key).toFloat()) }
    if (co.optString("type") == "audio" && co.has("srcBpm") && co.optString("src").isNotEmpty()) hist.silently { setClip(t, s, Native.C_BPM, co.optDouble("srcBpm").toFloat()) }
    t.clips[s].name = co.optString("name", t.clips[s].name)
    co.optJSONArray("envelopes")?.let { a -> val c = t.clips[s]; c.env.clear(); c.env.addAll(envFromJson(a)); pushEnv(t, s) }
}

/** Применяет сохранённый эффект слота (тип, параметры, ext, bypass). setType = false: только параметры (повторный проход). */
private fun UiState.applyFxJson(t: TrackUi, sl: Int, fo: JSONObject, pendingSc: MutableList<IntArray>, setType: Boolean) {
    val ty = fo.optInt("t", 0)
    if (setType) Native.setEffect(t.id, sl, ty)
    if (ty == 28 && fo.has("gp")) gravFxPresets[t.id.toLong() * 16L + sl] = fo.optInt("gp", 0).coerceIn(0, 49)
    val pa = fo.optJSONArray("p"); val xa = fo.optJSONArray("x")
    if (pa != null) for (q in 0 until minOf(8, pa.length())) setFx(t, sl, q, pa.optDouble(q).toFloat())
    if (xa != null) for (q in 0 until minOf(8, xa.length())) {
        val v = xa.optDouble(q).toFloat()
        if (q == 0 && (ty == 1 || ty == 11) && v >= 1f) { if (setType) pendingSc.add(intArrayOf(t.id, sl, 0, v.toInt() - 1)) } else setFxExt(t, sl, q, v)
    }
    val lim = if (ty == PRO_EQ_TYPE) maxOf(Pq.STATE_N, 248) else 126
    fo.optJSONArray("xm")?.let { xm ->
        for (q in 0 until minOf(lim, xm.length())) {
            val v = xm.optDouble(q).toFloat()
            val isScSrc = (ty == 18 && q == 93) || (ty == PRO_EQ_TYPE && q == Pq.G_SCSRC)
            if (isScSrc && v >= 1f) { if (setType) pendingSc.add(intArrayOf(t.id, sl, q, v.toInt() - 1)) } else setFxExt(t, sl, q, v)
        }
    }
    if (ty == 21) setFxExt(t, sl, 5, 0f)   // Hold Repeat никогда не восстанавливается зажатым
    bypassFx(t, sl, fo.optBoolean("on", true))
}

fun UiState.loadSessionJson(text: String) {
    val root = try { JSONObject(text) } catch (e: Exception) { message = "Bad session file"; return }
    projectGen++; sessionLoading = true
    hist.clear()
    Native.c(Native.OP_STOP, 1)
    for (t in tracks.toList()) Native.c(Native.OP_TRK_DELETE, t.id)
    tracks.clear(); harmony.clear(); arr.places.clear(); arr.takeLanes.clear(); arr.lanes.clear(); arr.cues.clear(); tree.nodes.clear(); tree.on = false; selTrack = -1
    scope.launch {
      try {
        delay(120)
        setBpm(root.optDouble("bpm", 120.0).toFloat()); setQuant(root.optInt("quant", 5)); sceneCount = max(5, root.optInt("scenes", 8)).coerceAtMost(Native.MAX_SCENES)
        sceneColors = IntArray(Native.MAX_SCENES) { -1 }.also { arrSc -> root.optJSONArray("sceneColors")?.let { ja -> for (i in 0 until minOf(ja.length(), Native.MAX_SCENES)) arrSc[i] = ja.optInt(i, -1) } }
        sceneFollowAct = IntArray(Native.MAX_SCENES) { 0 }.also { a -> root.optJSONArray("sceneFollowAct")?.let { ja -> for (i in 0 until minOf(ja.length(), Native.MAX_SCENES)) a[i] = ja.optInt(i, 0) } }
        sceneFollowBars = IntArray(Native.MAX_SCENES) { 4 }.also { a -> root.optJSONArray("sceneFollowBars")?.let { ja -> for (i in 0 until minOf(ja.length(), Native.MAX_SCENES)) a[i] = ja.optInt(i, 4).coerceIn(1, 64) } }
        sceneFollowActB = IntArray(Native.MAX_SCENES) { 0 }.also { a -> root.optJSONArray("sceneFollowActB")?.let { ja -> for (i in 0 until minOf(ja.length(), Native.MAX_SCENES)) a[i] = ja.optInt(i, 0).coerceIn(0, 8) } }
        sceneFollowChance = IntArray(Native.MAX_SCENES) { 100 }.also { a -> root.optJSONArray("sceneFollowChance")?.let { ja -> for (i in 0 until minOf(ja.length(), Native.MAX_SCENES)) a[i] = ja.optInt(i, 100).coerceIn(0, 100) } }
        for (si in 0 until Native.MAX_SCENES) setSceneFollow(si, sceneFollowAct[si], sceneFollowBars[si], sceneFollowActB[si], sceneFollowChance[si])
        val rA = root.optJSONArray("retEnvA"); val rB = root.optJSONArray("retEnvB")
        for (si in 0 until Native.MAX_SCENES) { setRetEnv(0, si, rA?.optInt(si, 0) ?: 0); setRetEnv(1, si, rB?.optInt(si, 0) ?: 0) }
        root.optJSONObject("master")?.let { m -> setMaster(0, m.optDouble("vol", 0.85).toFloat()); setMaster(3, if (m.optBoolean("lim", true)) 1f else 0f); setMaster(2, m.optDouble("ceil", -0.2).toFloat()); setMaster(8, m.optDouble("drive", 0.0).toFloat()); setMaster(7, if (m.optBoolean("clip", false)) 1f else 0f); setMaster(9, m.optDouble("swing", 50.0).toFloat()); setMaster(10, m.optInt("groove", 0).toFloat()); setMaster(11, m.optDouble("gamt", 0.0).toFloat()); setMaster(13, m.optInt("gbase", 1).toFloat()); setMaster(14, m.optDouble("gquant", 0.0).toFloat()); setMaster(15, m.optDouble("grand", 0.0).toFloat()); setMaster(16, m.optDouble("gvel", 1.0).toFloat()); setMaster(12, m.optInt("xfc", 0).toFloat()) }
        root.optJSONObject("master")?.optJSONArray("mfx")?.let { a -> for (i in 0 until minOf(a.length(), 48)) { val v = a.optDouble(i).toFloat(); if (i in 0..7) setMfx(0, i, v) else if (i in 16..26) setMfx(1, i - 16, v) } }   // Master Clipper / Limiter
        keyRoot = root.optInt("keyRoot", 5).coerceIn(0, 11); keyScale = root.optInt("keyScale", 1).coerceIn(0, 12); scaleLock = root.optBoolean("scaleLock", true)
        val ta = root.optJSONArray("tracks") ?: JSONArray()
        val list = (0 until ta.length()).map { ta.getJSONObject(it) }.sortedBy { if (it.optString("kind") == "group") 0 else 1 }
        val idMap = HashMap<Int, Int>()
        val samplerJobs = ArrayList<Triple<Int, TrackUi, IntArray>>()
        val pendingSc = ArrayList<IntArray>()   // сайдчейн-источники: id дорожек известны только после создания всех
        for (o in list) {
            val kind = o.optString("kind", "audio"); val type = when (kind) { "group" -> 2; "midi" -> 1; else -> 0 }
            val par = idMap[o.optInt("parent", -1)] ?: -1
            val t = addTrack(type, par) ?: break; idMap[o.optInt("id", t.id)] = t.id
            t.name = o.optString("name", t.name); t.color = o.optInt("color", t.color)
            o.optJSONArray("macroNames")?.let { a -> for (i in 0 until minOf(4, a.length())) t.macroNames[i] = a.optString(i, t.macroNames[i]) }
            o.optJSONArray("macroSnaps")?.let { a -> for (i in 0 until minOf(8, a.length())) { val sn = a.optJSONArray(i); t.macroSnaps[i] = if (sn == null || sn.length() < 4) null else FloatArray(4) { k -> sn.optDouble(k).toFloat() } } }
            if (type == 1) { val v = o.opt("voice"); val vi = if (v is Number) v.toInt() else voiceNames.indexOf(v?.toString() ?: ""); setInstType(t, if (vi >= 0) vi else 0) }
            setTrack(t, Native.T_VOL, o.optDouble("gain", 0.85).toFloat()); setTrack(t, Native.T_PAN, o.optDouble("pan", 0.0).toFloat())
            setTrack(t, Native.T_ACTIVE, if (o.optBoolean("mute", false)) 0f else 1f); setTrack(t, Native.T_SOLO, if (o.optBoolean("solo", false)) 1f else 0f)
            setTrack(t, Native.T_SENDA, o.optDouble("send", 0.0).toFloat()); setTrack(t, Native.T_SENDB, o.optDouble("sendB", 0.0).toFloat()); setTrack(t, Native.T_XF, o.optInt("xf", 1).toFloat())
            delay(60)
            o.optJSONArray("fx")?.let { fa -> for (sl in 0 until minOf(32, fa.length())) { val fo = fa.optJSONObject(sl) ?: continue; applyFxJson(t, sl, fo, pendingSc, true) } }
            o.optJSONArray("strip")?.let { sa -> if (sa.length() >= 4) { setTrack(t, Native.T_STRIP, sa.optDouble(0).toFloat()); setTrack(t, Native.T_CUT, sa.optDouble(1).toFloat()); setTrack(t, Native.T_RES, sa.optDouble(2).toFloat()); setTrack(t, Native.T_DRIVE, sa.optDouble(3).toFloat()) } }
            o.optJSONArray("mods")?.let { ma ->
                for (sl in 0 until minOf(4, ma.length())) {
                    val mo = ma.optJSONObject(sl)
                    if (mo != null) {
                        mo.optJSONArray("base")?.let { ba -> for (q in 0 until minOf(5, ba.length())) setMod(t, sl, q, ba.optDouble(q).toFloat()) }
                        if (mo.has("stepCount")) setMod(t, sl, 5, mo.optInt("stepCount", 16).coerceIn(1, 16).toFloat())
                        if (mo.has("stepSmooth")) setMod(t, sl, 6, mo.optInt("stepSmooth", 0).coerceIn(0, 3).toFloat())
                        mo.optJSONArray("steps")?.let { sa -> for (q in 0 until minOf(16, sa.length())) setMod(t, sl, 10 + q, sa.optDouble(q).toFloat()) }
                    } else {
                        val m = ma.optJSONArray(sl) ?: continue; if (m.length() < 13) continue
                        for (q in 0 until 5) setMod(t, sl, q, m.optDouble(q).toFloat()); for (q in 5 until 13) setMod(t, sl, 10 + (q - 5), m.optDouble(q).toFloat())
                    }
                }
            }
            o.optJSONArray("routes")?.let { ra -> for (r in 0 until minOf(24, ra.length())) { val q = ra.optJSONArray(r) ?: continue; if (q.length() >= 5 && q.optDouble(1) > 0.5) setRoute(t, r, q.optInt(0), q.optInt(1), q.optInt(2), q.optInt(3), q.optDouble(4).toFloat()) } }
            o.optJSONArray("macros")?.let { ma -> for (m in 0 until minOf(8, ma.length())) setMacro(t, m, ma.optDouble(m, 0.0).toFloat()) }
            o.optJSONArray("macroNames")?.let { na -> for (m in 0 until minOf(8, na.length())) { val nm = na.optString(m); if (nm.isNotEmpty()) t.macroNames[m] = nm } }
            val ipArr = o.optJSONArray("instP")
            if (ipArr != null && type == 1) { for (q in 0 until minOf(16, ipArr.length())) setInst(t, q, ipArr.optDouble(q).toFloat()) }
            o.optJSONArray("wtExt")?.takeIf { type == 1 && t.instType == 7 }?.let { wa ->
                val tabs = o.optJSONArray("wtTabs") ?: JSONArray()
                for (j in 0 until tabs.length()) {
                    val tj = tabs.getJSONObject(j); val sl = tj.optInt("slot", 8)
                    try {
                        if (tj.has("raw")) wtWriteAll(this@loadSessionJson, t, sl, wtFromB64(tj.optString("raw")), tj.optString("name", "Table"))
                        else importTable(t, sl, android.net.Uri.parse(tj.optString("src")), tj.optInt("mode", 0))
                    } catch (_: Throwable) {}
                }
                for (q in 0 until minOf(Wt.N, wa.length())) if (q != Wt.TAB_A && q != Wt.TAB_B) setExt(t, q, wa.optDouble(q).toFloat())
                if (tabs.length() > 0) delay(300)
                o.optJSONArray("wtSmp")?.let { sm -> for (j in 0 until sm.length()) { val so = sm.optJSONObject(j) ?: continue; val src = so.optString("src"); if (src.isNotEmpty()) loadWtSample(t.id, so.optInt("slot", 0), android.net.Uri.parse(src), fromSession = true) } }
                setExt(t, Wt.TAB_A, wa.optDouble(Wt.TAB_A).toFloat()); setExt(t, Wt.TAB_B, wa.optDouble(Wt.TAB_B, 1.0).toFloat())
            }
            o.optJSONArray("genome")?.takeIf { type == 1 && t.instType == 9 && it.length() > Gn.NG }?.let { ga -> delay(60); setExt(t, Gn.SEEDID, ga.optDouble(Gn.NG).toFloat()); for (q in 0 until Gn.NG) setExt(t, q, ga.optDouble(q).toFloat()); refreshExt(t) }
            o.optJSONObject("grav")?.takeIf { type == 1 && t.instType == 13 }?.let { go ->
                val pr = go.optInt("preset", 0).coerceIn(0, 369); val anc = go.optBoolean("anchor", pr in 270..369)
                gravSynthPresets[t.id] = pr; gravSynthAnchors[t.id] = anc; Native.c(Native.OP_INST_SET, t.id, 16, 0, if (anc) 1f else 0f, 0f)
            }
            o.optJSONObject("harmony")?.let { ho -> val h = hs(t); h.on = ho.optBoolean("on", false); h.ext = ho.optInt("ext", 1); h.voicing = ho.optInt("voicing", 0); h.mode = ho.optInt("mode", 0); h.arpDir = ho.optInt("arpDir", 0); h.rate = ho.optInt("rate", 1)
                h.strum = ho.optDouble("strum", 40.0).toFloat(); h.gate = ho.optDouble("gate", 0.8).toFloat(); h.vl = ho.optBoolean("vl", true); h.borrow = ho.optBoolean("borrow", false); h.beats = ho.optInt("beats", 4)
                ho.optJSONArray("prog")?.let { pa -> for (q in 0 until minOf(8, pa.length())) h.prog[q] = pa.optInt(q, -1) }
                delay(60); hxPushAll(t)
                if (ho.has("stepOn")) Native.c(Native.OP_HARM_SET, t.id, 16, 0, if (ho.optBoolean("stepOn", false)) 1f else 0f)
                if (ho.has("stepLen")) Native.c(Native.OP_HARM_SET, t.id, 17, 0, ho.optInt("stepLen", 16).coerceIn(1, 16).toFloat())
                ho.optJSONArray("stepGate")?.let { ga -> for (q in 0 until minOf(16, ga.length())) Native.c(Native.OP_HARM_SET, t.id, 32 + q, 0, ga.optInt(q, 2).coerceIn(0, 3).toFloat()) }
                ho.optJSONArray("stepVel")?.let { va -> for (q in 0 until minOf(16, va.length())) Native.c(Native.OP_HARM_SET, t.id, 48 + q, 0, va.optDouble(q, 0.85).toFloat().coerceIn(0.05f, 1f)) }
                ho.optJSONArray("stepPitch")?.let { pa -> for (q in 0 until minOf(16, pa.length())) Native.c(Native.OP_HARM_SET, t.id, 64 + q, 0, pa.optInt(q, 0).coerceIn(-24, 24).toFloat()) }
            }
            o.optJSONArray("dsExt")?.takeIf { type == 1 && t.instType == 10 }?.let { da -> delay(60); for (q in 0 until minOf(Ds.PADS * Ds.PN, da.length())) setExt(t, q, da.optDouble(q).toFloat()) }
            o.optJSONArray("psExt")?.takeIf { type == 1 && t.instType == 8 }?.let { pa -> delay(60); for (q in 0 until minOf(PS_N, pa.length())) setExt(t, q, pa.optDouble(q).toFloat()) }
            o.optJSONArray("vxExt")?.takeIf { type == 1 && t.instType == 11 }?.let { va -> delay(60); for (q in 0 until minOf(96, va.length())) setExt(t, q, va.optDouble(q).toFloat()) }
            if (type == 1 && t.instType == 12) { o.optJSONArray("slcSmp")?.let { sm -> for (j in 0 until sm.length()) { val so = sm.optJSONObject(j) ?: continue; val sl = so.optInt("slot", 0).coerceIn(0, 3); val src = so.optString("src"); if (src.isNotEmpty()) { t.wtSmp[sl] = src; setExt(t, 0, sl.toFloat()); loadInstSample(t.id, android.net.Uri.parse(src), 60); delay(120) } } }; o.optJSONArray("slcExt")?.let { sa -> delay(80); for (q in 0 until minOf(200, sa.length())) setExt(t, q, sa.optDouble(q).toFloat()); refreshExt(t) } }
            o.optString("sampleSrc").takeIf { it.isNotEmpty() }?.let { loadInstSample(t.id, android.net.Uri.parse(it), o.optInt("sampleRoot", 60)) }
            o.optJSONObject("chains")?.let { co -> setChainParam(t, 20, if (co.optBoolean("on", false)) 1f else 0f); setChainParam(t, 21, co.optDouble("sel", 0.0).toFloat()); setChainParam(t, 22, co.optInt("idx", 0).toFloat()); co.optJSONArray("names")?.let { na -> for (q in 0 until minOf(4, na.length())) t.chainNames[q] = na.optString(q, "Chain ${q + 1}") }; co.optJSONArray("list")?.let { la -> for (q in 0 until minOf(4, la.length())) { val jo = la.getJSONObject(q); setChainParam(t, 32 + q, jo.optInt("fl", 0).toFloat()); setChainParam(t, 24 + q, jo.optDouble("vol", 0.85).toFloat()); setChainParam(t, 28 + q, jo.optDouble("pan", 0.0).toFloat()); setChainParam(t, 36 + q, jo.optInt("lo", 0).toFloat()); setChainParam(t, 40 + q, jo.optInt("hi", 127).toFloat()) } } }
            o.optJSONArray("sampler")?.let { sa -> samplerJobs.add(Triple(o.optInt("id", t.id), t, IntArray(sa.length()) { sa.getInt(it) })) }
            val ca = o.optJSONArray("clips") ?: JSONArray()
            for (j in 0 until ca.length()) {
                val co = ca.getJSONObject(j); val s = co.optInt("scene", -1); if (s < 0 || s >= Native.MAX_SCENES) continue
                when (co.optString("type")) {
                    "strudel" -> runStrudel(t, s, co.optString("code"))
                    "midi" -> {
                        val na = co.optJSONArray("notes") ?: JSONArray(); val d = FloatArray(na.length() * 9)
                        for (k in 0 until na.length()) {
                            val n = na.getJSONArray(k)
                            for (q in 0..3) d[k * 9 + q] = n.getDouble(q).toFloat()
                            d[k * 9 + 4] = if (n.length() > 4) n.optDouble(4, 100.0).toFloat() else 100f
                            d[k * 9 + 5] = if (n.length() > 5) n.optDouble(5, 0.0).toFloat() else 0f
                            d[k * 9 + 6] = if (n.length() > 6) n.optDouble(6, 0.0).toFloat() else 0f
                            d[k * 9 + 7] = if (n.length() > 7) n.optDouble(7, 64.0).toFloat() else 64f
                            d[k * 9 + 8] = if (n.length() > 8) n.optDouble(8, 64.0).toFloat() else 64f
                        }
                        val so = co.optJSONObject("seq")
                        if (so != null) Native.seqPut(t.id, s, seqFromJson(so), co.optDouble("len", 4.0).toFloat())   // Step Sequencer клип (старые сессии этого поля не имеют)
                        else Native.setClipNotes(t.id, s, d, na.length(), co.optDouble("len", 4.0).toFloat())
                        t.clips[s].name = co.optString("name", "MIDI")
                    }
                    "audio" -> {
                        val u = co.optString("src"); val w = co.optString("wav")
                        if (u.isNotEmpty()) {
                            val ru = withContext(Dispatchers.IO) { resolveSource(u, co.optString("fileName")) }
                            if (ru == null) { message = L("Файл недоступен: ", "File not found: ") + co.optString("fileName", u); continue }
                            loadAudio(t.id, s, ru) { applyClipJson(t, s, co) }; continue
                        }
                        else if (w.isNotEmpty()) {
                            val r = withContext(Dispatchers.IO) { ProjectSamples.readWav(java.io.File(ProjectSamples.dir(this@loadSessionJson), w)) }
                            if (r == null) message = "Sample file missing: $w"
                            else { Native.setClipAudio(t.id, s, r.first, r.second, 2, r.third, (co.optDouble("len", 4.0) / 4.0).toFloat()); t.clips[s].name = co.optString("name", "Audio"); t.clips[s].wav = w }
                        }
                    }
                }
                delay(40)
                applyClipJson(t, s, co)
            }
        }
        val ar = root.optJSONArray("arrangement")
        if (ar != null) for (i in 0 until ar.length()) { val p = ar.getJSONArray(i); val tid = idMap[p.getInt(0)] ?: continue; arr.places.add(Place(tid, p.getInt(1), p.getDouble(2).toFloat(), p.getDouble(3).toFloat()).also { q -> q.off = p.optDouble(4, 0.0).toFloat(); q.fade = p.optInt(5, 0) != 0; q.muted = p.optInt(6, 0) != 0; q.fadeIn = p.optDouble(7, 0.0).toFloat(); q.fadeOut = p.optDouble(8, 0.0).toFloat(); q.color = p.optInt(9, -1) }) }
        arr.takesOpen = root.optBoolean("takesOpen", true)
        root.optJSONArray("takeLanes")?.let { tla ->
            for (i in 0 until tla.length()) {
                val tlo = tla.optJSONObject(i) ?: continue
                val tid = idMap[tlo.optInt("track", -1)] ?: continue
                val tl = TakeLane(tid, tlo.optString("name", "Take ${i + 1}"))
                val tlp = tlo.optJSONArray("places")
                if (tlp != null) for (j in 0 until tlp.length()) {
                    val p = tlp.getJSONArray(j)
                    tl.places.add(Place(tid, p.getInt(1), p.getDouble(2).toFloat(), p.getDouble(3).toFloat()).also { q -> q.off = p.optDouble(4, 0.0).toFloat(); q.fade = p.optInt(5, 0) != 0; q.muted = p.optInt(6, 0) != 0; q.fadeIn = p.optDouble(7, 0.0).toFloat(); q.fadeOut = p.optDouble(8, 0.0).toFloat(); q.color = p.optInt(9, -1) })
                }
                arr.takeLanes.add(tl)
            }
        }
        root.optJSONArray("arrLanes")?.let { al ->
            for (i in 0 until al.length()) { val o = al.optJSONObject(i) ?: continue; val tr0 = o.optInt("track", 0); val tid = if (tr0 < 0) -1 else (idMap[tr0] ?: continue)
                val ln = arr.lane(tid, o.optInt("param", 0)); val pa = o.optJSONArray("pts") ?: continue
                for (k in 0 until pa.length()) { val q = pa.optJSONArray(k) ?: continue; ln.pts.add(AutoPt(q.optDouble(0).toFloat(), q.optDouble(1).toFloat(), q.optInt(2, 0) != 0)) } }
        }
        root.optJSONArray("cues")?.let { ca -> for (i in 0 until ca.length()) { val o = ca.optJSONObject(i) ?: continue; arr.cues.add(Cue(o.optDouble("beat").toFloat(), o.optString("name", "Cue"))) } }
        root.optJSONArray("punch")?.let { pu -> if (pu.length() >= 3) { arr.punchOn = pu.optInt(0) != 0; arr.punchIn = pu.optDouble(1).toFloat(); arr.punchOut = pu.optDouble(2).toFloat() } }
        arr.autoFade = root.optBoolean("autoFade", false)
        root.optJSONArray("loop")?.let { lp -> if (lp.length() >= 3) { arr.loopOn = lp.optInt(0) != 0; arr.loopS = lp.optDouble(1).toFloat(); arr.loopE = lp.optDouble(2).toFloat() } }
        // сэмплер-дорожки пересобираются из своих исходных клипов (слайсы и режимы вычисляются заново), затем возвращаются параметры инструмента
        var guard = 0; while (busy && guard++ < 200) delay(50)
        for ((_, nt, sf) in samplerJobs) {
            if (sf.size < 7) continue
            val src = idMap[sf[0]] ?: continue
            Native.clipToSampler(src, sf[1], nt.id, sf[2], sf[3], sf[4], sf[5], sf[6] / 1000f); nt.samplerFrom = intArrayOf(src, sf[1], sf[2], sf[3], sf[4], sf[5], sf[6])
            val ipj = list.firstOrNull { idMap[it.optInt("id", -1)] == nt.id }?.optJSONArray("instP")
            if (ipj != null) for (q in 0 until minOf(16, ipj.length())) setInst(nt, q, ipj.optDouble(q).toFloat())
        }
        for (o in list) {   // Freeze: восстановить связи заморозки и флаги пропуска обработки
            val me = tracks.firstOrNull { it.id == idMap[o.optInt("id", -1)] } ?: continue
            if (o.has("frozenBy")) me.frozenBy = idMap[o.optInt("frozenBy")] ?: -1
            if (o.has("frozenOf")) me.frozenOf = idMap[o.optInt("frozenOf")] ?: -1
            if (o.optBoolean("frozen", false)) setTrack(me, Native.T_FROZEN, 1f)
            if (o.has("delayMs")) setTrack(me, Native.T_DELAY, o.optDouble("delayMs", 0.0).toFloat())
            o.optJSONArray("sendPre")?.let { sp -> for (q in 0 until 2) if (sp.optBoolean(q, false)) setTrack(me, Native.T_PREA + q, 1f) }
            if (o.has("inSrc")) { val raw = o.optInt("inSrc", -1); val mapped = if (raw >= 0) (idMap[raw] ?: -1) else raw; setTrack(me, Native.T_IN_SRC, mapped.toFloat()) }
            if (o.has("outDst")) { val raw = o.optInt("outDst", -1); val mapped = if (raw >= 0) (idMap[raw] ?: -1) else raw; setTrack(me, Native.T_OUT_DST, mapped.toFloat()) }
        }
        for (sc in pendingSc) { val t = tracks.firstOrNull { it.id == sc[0] } ?: continue; val nid = idMap[sc[3]]; setFxExt(t, sc[1], sc[2], if (nid != null) (nid + 1).toFloat() else 0f) }
        treeFromJson(root.optJSONArray("tree"), idMap)
        midiMapFromJson(root.optJSONArray("midiMap"), idMap)
        delay(200); syncAll(false)
        // проверочный проход: команды в кольцо могли потеряться (перегрузка при загрузке) - сверяем с движком и досылаем
        val wantBpm = root.optDouble("bpm", 120.0).toFloat().coerceIn(60f, 200f)
        for (attempt in 0 until 6) {   // сверяем реальный BPM ядра, а не Kotlin-переменную
            val pc = FloatArray(64); Native.projectCfg(pc)
            if (abs(pc[0] - wantBpm) <= 0.01f) break
            Native.c(Native.OP_BPM, f1 = wantBpm); delay(80)
        }
        syncAll(false)
        for (o in list) {
            val t = tracks.firstOrNull { it.id == idMap[o.optInt("id", -1)] } ?: continue
            val fa = o.optJSONArray("fx") ?: continue
            refreshTrack(t)
            for (sl in 0 until minOf(32, fa.length())) {
                val fo = fa.optJSONObject(sl) ?: continue
                val want = fo.optInt("t", 0); var redo = t.cfg[fxTypeIdx(sl)].toInt() != want
                if (redo) { Native.setEffect(t.id, sl, want); delay(60) }
                refreshTrack(t)
                var diff = redo; val pa = fo.optJSONArray("p")
                if (pa != null) for (q in 0 until minOf(8, pa.length())) if (abs(t.cfg[fxParamIdx(sl, q)] - pa.optDouble(q).toFloat()) > 0.001f) diff = true
                if (want == PRO_EQ_TYPE) diff = true
                if (diff) { applyFxJson(t, sl, fo, pendingSc, false); delay(30) }
            }
        }
        for (sc in pendingSc) { val t = tracks.firstOrNull { it.id == sc[0] } ?: continue; val nid = idMap[sc[3]]; setFxExt(t, sc[1], sc[2], if (nid != null) (nid + 1).toFloat() else 0f) }
        arrPush()
      } finally { sessionLoading = false }
    }
}


// ------------------------------------------------------------------ История версий: автосохранение сессии (идея "version history" из списка возможностей Nota; код собственный)
private const val HISTORY_KEEP = 10
private fun historyDir(ui: UiState) = java.io.File(ui.ctx.filesDir, "history").apply { mkdirs() }

/** Сохраняет снимок сессии (только параметры, без аудио) и оставляет последние [HISTORY_KEEP]. Вызывается при уходе приложения в фон. */
fun UiState.autosave() {
    runCatching {
        val d = historyDir(this); val json = sessionToJson()
        val name = "session_" + java.text.SimpleDateFormat("yyyyMMdd_HHmmss", java.util.Locale.US).format(java.util.Date()) + ".json"
        writeAtomic(java.io.File(d, name), json)
        d.listFiles { f -> f.name.startsWith("session_") }?.sortedByDescending { it.name }?.drop(HISTORY_KEEP)?.forEach { it.delete() }
        writeAtomic(java.io.File(d, AUTO_FILE), json)
    }
}

private var autoJob: Job? = null
/** Запускает фоновое автосохранение. Прежний «последний автосейв» предыдущего запуска сначала копируется в историю, чтобы новый пустой проект его не затёр. */
fun UiState.startAutosave() {
    if (autoJob?.isActive == true) return
    runCatching {
        val a = java.io.File(historyDir(this), AUTO_FILE)
        if (a.exists()) { val nm = "session_" + java.text.SimpleDateFormat("yyyyMMdd_HHmmss", java.util.Locale.US).format(java.util.Date(a.lastModified())) + ".json"; val dst = java.io.File(historyDir(this), nm); if (!dst.exists()) { a.copyTo(dst); historyDir(this).listFiles { f -> f.name.startsWith("session_") }?.sortedByDescending { it.name }?.drop(HISTORY_KEEP)?.forEach { it.delete() } } }
    }
    autoJob = scope.launch { while (true) { delay(25_000); if (!busy) autosaveLatest() } }
}

private const val AUTO_FILE = "autosave_latest.json"
private fun writeAtomic(f: java.io.File, text: String) { val tmp = java.io.File(f.parentFile, f.name + ".tmp"); tmp.writeText(text); if (!tmp.renameTo(f)) { f.writeText(text); tmp.delete() } }
private var lastAutoHash = 0

/** Фоновое автосохранение «последнего состояния» (каждые ~25 с, если сессия изменилась): переживает убийство процесса из-за нехватки памяти. JSON собирается на главном потоке, запись на диск - в фоне. */
fun UiState.autosaveLatest() {
    if (sessionLoading) return   // не затираем автосейв полузагруженным проектом
    runCatching {
        val json = sessionToJson(); val h = json.hashCode(); if (h == lastAutoHash) return; lastAutoHash = h
        val f = java.io.File(historyDir(this), AUTO_FILE); scope.launch(Dispatchers.IO) { runCatching { writeAtomic(f, json) } }
    }
}

/** Последние версии, новые первыми: пара (подпись "dd.MM HH:mm", файл). */
fun UiState.historyList(): List<Pair<String, java.io.File>> = runCatching {
    val auto = java.io.File(historyDir(this), AUTO_FILE)
    val head = if (auto.exists()) listOf(("auto " + java.text.SimpleDateFormat("dd.MM HH:mm", java.util.Locale.US).format(java.util.Date(auto.lastModified()))) to auto) else emptyList()
    head + (historyDir(this).listFiles { f -> f.name.startsWith("session_") }?.sortedByDescending { it.name }?.take(HISTORY_KEEP)?.map { f ->
        val n = f.name.removePrefix("session_").removeSuffix(".json")   // yyyyMMdd_HHmmss
        (n.substring(6, 8) + "." + n.substring(4, 6) + " " + n.substring(9, 11) + ":" + n.substring(11, 13)) to f
    } ?: emptyList())
}.getOrDefault(emptyList())

fun UiState.restoreVersion(f: java.io.File) { runCatching { loadSessionJson(f.readText()) }.onFailure { message = "Cannot restore: ${it.message}" } }

/** Режим сэмплера: передаёт аудиоклип в Sampler новой MIDI-дорожки. Для Slice дополнительно пишет MIDI-клип: одна нота на слайс (C1 и выше). */
fun UiState.clipToSampler(t: TrackUi, s: Int, playMode: Int, sliceBy: Int, regions: Int, sens: Float) {
    val c = t.clips[s]
    if (c.type != 1) { message = "Select an audio clip"; return }
    val nt = addTrack(1) ?: return
    nt.name = (if (c.name.isEmpty()) "Sample" else c.name) + " Sampler"
    nt.samplerFrom = intArrayOf(t.id, s, 36, playMode, sliceBy, regions, (sens * 1000f).toInt())
    scope.launch {
        delay(150)
        Native.setInstrument(nt.id, 5)
        delay(80)
        val ok = Native.clipToSampler(t.id, s, nt.id, 36, playMode, sliceBy, regions, sens)
        if (!ok) { message = "Could not create the sampler (is the clip loaded?)"; return@launch }
        if (playMode == 2) {
            val pos = IntArray(64)
            val n = Native.sliceClip(t.id, s, sliceBy, regions, sens, pos)
            val frames = c.frames; val len = c.lenBeats
            if (n > 0 && frames > 0 && len > 0f) {
                val data = FloatArray(n * 4)
                for (k in 0 until n) {
                    val st = pos[k].toFloat() / frames * len
                    val en = (if (k + 1 < n) pos[k + 1] else frames).toFloat() / frames * len
                    data[k * 4] = st; data[k * 4 + 1] = (en - st).coerceAtLeast(0.05f); data[k * 4 + 2] = (36 + k).toFloat(); data[k * 4 + 3] = 110f
                }
                hist.purge("c:${nt.id}:$s:"); Native.setClipNotes(nt.id, s, data, n, len)
                nt.clips[s].name = "Slices ${s + 1}"
            }
        }
        delay(150); refreshTrack(nt); refreshClips()
        message = "Sampler track created (" + (if (playMode == 2) "Slice" else if (playMode == 1) "One-Shot" else "Classic") + ")"
    }
}

/** Audio -> MIDI: мелодия (высота тона + атаки) или ударные (Kick 36 / Snare 38 / Hi-Hat 42). Результат - MIDI-клип в той же сцене на новой дорожке. */
fun UiState.audioToMidi(t: TrackUi, s: Int, drums: Boolean, sens: Float, gridIdx: Int, snapToKey: Boolean) {
    val c = t.clips[s]
    if (c.type != 1 || c.frames < 2048) { message = L("Выберите загруженный аудиоклип", "Select a loaded audio clip"); return }
    val grid = floatArrayOf(0f, 0.0625f, 0.125f, 0.25f, 0.5f, 1f)[gridIdx.coerceIn(0, 5)]
    val mask = if (snapToKey && !drums) Native.theoryScaleMask(keyScale, keyRoot) else 0
    scope.launch {
        val out = FloatArray(4 * 512)
        val n = withContext(Dispatchers.Default) { Native.audioToMidi(t.id, s, c.frames, c.lenBeats, if (drums) 1 else 0, sens, grid, mask, out) }
        if (n <= 0) { message = L("Ноты не найдены: попробуйте повысить чувствительность", "No notes found: try a higher sensitivity"); return@launch }
        val nt = addTrack(1) ?: return@launch
        nt.name = (if (c.name.isEmpty()) "Audio" else c.name) + (if (drums) " Drums" else " Melody")
        delay(150); Native.setInstrument(nt.id, if (drums) 4 else 0); delay(80)
        hist.purge("c:${nt.id}:$s:"); Native.setClipNotes(nt.id, s, out, n, c.lenBeats); nt.clips[s].name = nt.name
        delay(120); refreshTrack(nt); refreshClips(); selTrack = nt.id; selScene = s
        message = L("Получено нот: $n", "Notes created: $n")
    }
}

/** Strudel ⌁: превращает кодовый клип в обычный редактируемый MIDI-клип (ноты остаются, исходный код очищается). */
fun UiState.bakeStrudel(t: TrackUi, s: Int) {
    val c = t.clips[s]; if (c.code.isEmpty()) return
    c.code = ""; if (c.name.startsWith("Strudel")) c.name = "MIDI ${s + 1}"
    message = L("Strudel запечён в MIDI: ноты можно править в пианоролле", "Strudel baked to MIDI: notes are now editable in the piano roll")
}
/** Новый Strudel-клип в пустом слоте MIDI-дорожки с базовым паттерном; открывает вкладку CODE. */
fun UiState.newStrudelClip(t: TrackUi, s: Int) {
    selTrack = t.id; selScene = s
    val err = runStrudel(t, s, "note(\"c3 e3 g3 b3\").s(\"sawtooth\")")
    if (err.isNotEmpty()) message = err else tab = 4
}
fun UiState.openStrudelCode(t: TrackUi, s: Int) { selTrack = t.id; selScene = s; tab = 4 }
/** Бейдж ⌁: в узле дерева есть клип с кодом Strudel. */
fun UiState.sectionHasCode(n: SecUi): Boolean = n.places.any { p -> track(p.track)?.clips?.getOrNull(p.scene)?.code?.isNotEmpty() == true }


/** Consolidate: объединяет перекрывающиеся блоки выделенного диапазона (или выбранный блок) дорожки в один цельный клип. */
fun UiState.arrTrimRange(tid: Int, s0: Float, s1: Float) {
    val add = ArrayList<Place>()
    val it = arr.places.iterator()
    while (it.hasNext()) {
        val b = it.next()
        if (b.track != tid || b.start + b.len <= s0 + 0.01f || b.start >= s1 - 0.01f) continue
        val bEnd = b.start + b.len
        if (b.start >= s0 - 0.01f && bEnd <= s1 + 0.01f) { it.remove(); continue }
        if (b.start < s0 - 0.01f && bEnd > s1 + 0.01f) {
            add.add(Place(b.track, b.scene, s1, bEnd - s1).also { it.off = b.off + (s1 - b.start); it.fade = b.fade; it.muted = b.muted })
            b.len = s0 - b.start; continue
        }
        if (b.start < s0 - 0.01f) { b.len = s0 - b.start }
        else { val d = s1 - b.start; b.off += d; b.start = s1; b.len = bEnd - s1 }
    }
    arr.places.addAll(add)
}

fun UiState.arrDuplicatePlace(p: Place) {
    val tg = if (p in arr.multi && arr.multi.size > 1) arr.multi.filter { it.track == p.track }.sortedBy { it.start } else listOf(p)
    val s0 = tg.minOf { it.start }; val s1 = tg.maxOf { it.start + it.len }
    val span = (s1 - s0).coerceAtLeast(0.0625f)
    arrTrimRange(p.track, s1, s1 + span)
    arr.multi.clear()
    for (b in tg) {
        val np = Place(b.track, b.scene, b.start + span, b.len).also {
            it.off = b.off; it.fade = b.fade; it.fadeIn = b.fadeIn; it.fadeOut = b.fadeOut; it.color = b.color; it.muted = b.muted
        }
        arr.places.add(np); arr.multi.add(np); arr.selPlace = np
    }
    arrPush()
}

fun UiState.arrBounceTrack(t: TrackUi, p: Place? = null) {
    if (busy) return
    val grpIds = if (t.isGroup) tracks.filter { it.parent == t.id }.map { it.id }.toSet() else setOf(t.id)
    val trackPlaces = arr.places.filter { it.track in grpIds && !it.muted }
    val multiOnTrack = if (p != null && p in arr.multi && arr.multi.size > 1) arr.multi.filter { it.track in grpIds } else emptyList()
    val hasRange = arr.selEnd - arr.selStart > 0.25f
    val s0 = when { multiOnTrack.isNotEmpty() -> multiOnTrack.minOf { it.start }; hasRange -> arr.selStart; trackPlaces.isNotEmpty() -> trackPlaces.minOf { it.start }; p != null -> p.start; else -> 0f }
    val s1 = when { multiOnTrack.isNotEmpty() -> multiOnTrack.maxOf { it.start + it.len }; hasRange -> arr.selEnd; trackPlaces.isNotEmpty() -> trackPlaces.maxOf { it.start + it.len }; p != null -> p.start + p.len; else -> 4f }
    val span = (s1 - s0).coerceAtLeast(0.25f)
    if (playing) stop(); busy = true
    scope.launch {
        val dst = addTrack(0, t.parent) ?: run { busy = false; return@launch }
        val idx = tracks.indexOf(t); tracks.remove(dst); tracks.add(minOf(tracks.size, idx + 1), dst)
        dst.name = t.name + " (bounce)"; dst.color = t.color
        for ((param, ci) in arrayOf(Native.T_VOL to 3, Native.T_PAN to 4, Native.T_SENDA to 5, Native.T_SENDB to 6, Native.T_XF to 9)) setTrack(dst, param, t.cfg[ci])
        arrPush(); kotlinx.coroutines.delay(120)
        Native.setArrExportStart(s0.toDouble())
        val r = try { kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { Native.bounce2(1, t.id, -2, span.toDouble(), 0.25, true, dst.id, 0, false) } } catch (_: Throwable) { -9 }
        if (r < 0) { deleteTrack(dst); message = L("Bounce Track не удался ($r)", "Bounce Track failed ($r)"); busy = false; return@launch }
        kotlinx.coroutines.delay(120); refreshClips()
        repeat(10) { if (dst.clips[0].type != 1) { kotlinx.coroutines.delay(80); refreshClips() } }
        dst.clips[0].name = t.name + " [Bounce]"; setClip(dst, 0, Native.C_START, 0f)
        val np = Place(dst.id, 0, s0, span)
        arr.places.add(np); arr.selPlace = np; selTrack = dst.id; selScene = 0; arrPush()
        message = L("Дорожка сведена с FX → «${dst.name}»", "Track bounced with FX → “${dst.name}”")
        busy = false
    }
}

fun UiState.arrConsolidate(t: TrackUi, p: Place? = null) {
    val multiOnTrack = if (p != null && p in arr.multi && arr.multi.size > 1) arr.multi.filter { it.track == t.id } else emptyList()
    val hasRange = arr.selEnd - arr.selStart > 0.25f
    val s0 = when { multiOnTrack.isNotEmpty() -> multiOnTrack.minOf { it.start }; hasRange -> arr.selStart; p != null -> p.start; else -> return }
    val s1 = when { multiOnTrack.isNotEmpty() -> multiOnTrack.maxOf { it.start + it.len }; hasRange -> arr.selEnd; p != null -> p.start + p.len; else -> return }
    val span = (s1 - s0).coerceAtLeast(0.25f)
    val free = t.clips.indexOfFirst { it.empty }
    if (free < 0) { message = L("Нет свободного слота сцены на дорожке", "No free scene slot on track"); return }
    val covering = arr.places.filter { it.track == t.id && !it.muted && it.start < s1 - 1e-3f && it.start + it.len > s0 + 1e-3f }
    val srcClip = p?.let { t.clips.getOrNull(it.scene) } ?: covering.firstOrNull()?.let { t.clips.getOrNull(it.scene) }
    val isMidi = (srcClip?.type == 2) || (srcClip == null && t.type == 1)
    if (isMidi) {
        arrPushRaw(); Native.consolidateMidi(t.id, free, s0, s1)
        t.clips[free].name = (srcClip?.name?.ifEmpty { "MIDI" } ?: t.name.ifEmpty { "MIDI" }) + " [Cons]"
        arrTrimRange(t.id, s0, s1); arr.multi.clear()
        val np = Place(t.id, free, s0, span)
        arr.places.add(np); arr.selPlace = np; arr.multi.add(np); arr.selStart = s0; arr.selEnd = s1; arrPush()
        message = L("Клипы объединены (Consolidate)", "Clips consolidated")
    } else {
        if (busy || t.isGroup) return; if (playing) stop(); busy = true
        scope.launch {
            arrPushRaw(); kotlinx.coroutines.delay(80)
            Native.setArrExportStart(s0.toDouble())
            val r = try { kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { Native.bounceDry(1, t.id, -2, span.toDouble(), 0.0, t.id, free, false) } } catch (_: Throwable) { -9 }
            if (r < 0) { message = L("Consolidate не удался ($r)", "Consolidate failed ($r)"); busy = false; return@launch }
            refreshClips()
            repeat(10) { if (t.clips[free].type != 1) { kotlinx.coroutines.delay(60); refreshClips() } }
            t.clips[free].markers.clear(); t.clips[free].mkSaved = emptyList()
            setClip(t, free, Native.C_BPM, bpm)
            setClip(t, free, Native.C_START, 0f)
            setClip(t, free, Native.C_LOOP, 0f)
            setClip(t, free, Native.C_LEND, span)
            t.clips[free].name = (srcClip?.name?.ifEmpty { "Audio" } ?: t.name.ifEmpty { "Audio" }) + " [Cons]"
            arrTrimRange(t.id, s0, s1); arr.multi.clear()
            val np = Place(t.id, free, s0, span)
            arr.places.add(np); arr.selPlace = np; arr.multi.add(np); arr.selStart = s0; arr.selEnd = s1; arrPush()
            message = L("Клипы объединены (Consolidate)", "Clips consolidated"); busy = false
        }
    }
}

/** Consolidate в Session View: рендерит клип слота (Warp/Pitch/Clip Gain или MIDI через инструмент) в аудиоклип [Cons]. */
fun UiState.sessionConsolidate(t: TrackUi, scene: Int) {
    if (busy || t.isGroup || scene !in 0 until sceneCount) return
    val clip = t.clips.getOrNull(scene) ?: return
    val len = clip.lenBeats
    if (clip.empty || len <= 0f) { message = L("Нет клипа для Consolidate", "No clip to consolidate"); return }
    val srcName = clip.name.ifBlank { t.name }
    if (playing) stop()
    busy = true
    scope.launch {
        val newTrack = t.isInst
        val dst: TrackUi
        val dstSlot: Int
        if (newTrack) {
            val d = addTrack(0, t.parent) ?: run { busy = false; return@launch }
            val idx = tracks.indexOf(t); tracks.remove(d); tracks.add(minOf(tracks.size, idx + 1), d)
            d.name = "$srcName [Cons]"; d.color = t.color
            val copyMix = arrayOf(Native.T_VOL to 3, Native.T_PAN to 4, Native.T_SENDA to 5, Native.T_SENDB to 6, Native.T_XF to 9)
            for ((p, ci) in copyMix) setTrack(d, p, t.cfg[ci])
            kotlinx.coroutines.delay(80)
            dst = d; dstSlot = scene
        } else {
            val free = t.clips.indexOfFirst { it.empty }
            dst = t; dstSlot = if (free >= 0) free else scene
        }
        val r = try { kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { Native.bounceDry(1, t.id, scene, len.toDouble(), 0.0, dst.id, dstSlot, false) } } catch (_: Throwable) { -9 }
        if (r < 0) {
            if (newTrack) deleteTrack(dst)
            message = L("Consolidate не удался ($r)", "Consolidate failed ($r)")
            busy = false; return@launch
        }
        refreshClips()
        repeat(10) { if (dst.clips[dstSlot].type != 1) { kotlinx.coroutines.delay(60); refreshClips() } }
        dst.clips[dstSlot].markers.clear(); dst.clips[dstSlot].mkSaved = emptyList()
        setClip(dst, dstSlot, Native.C_START, 0f)
        setClip(dst, dstSlot, Native.C_LOOP, 0f)
        setClip(dst, dstSlot, Native.C_LEND, len)
        dst.clips[dstSlot].name = "$srcName [Cons]"
        selTrack = dst.id; selScene = dstSlot
        message = L("Клип консолидирован → «${dst.name}» [Cons]", "Clip consolidated → “${dst.name}” [Cons]")
        busy = false
    }
}

fun rackPresetDir(ui: UiState) = java.io.File(ui.ctx.filesDir, "presets/racks").apply { mkdirs() }
fun listRackPresets(ui: UiState): List<String> = rackPresetDir(ui).listFiles()?.filter { it.extension == "json" }?.map { it.nameWithoutExtension }?.sorted() ?: emptyList()

fun saveRackPreset(ui: UiState, t: TrackUi, name: String) {
    val clean = name.trim().replace(Regex("[^a-zA-Z0-9а-яА-Я _-]"), "").ifEmpty { "Rack Preset" }
    val c = t.cfg; val pk = c[811].toInt()
    val jo = JSONObject().put("name", clean).put("chainsOn", c[808] > 0.5f).put("sel", c[809].toDouble()).put("idx", c[810].toInt())
    jo.put("macros", JSONArray().apply { for (q in 0 until 8) put(c[720 + q].toDouble()) })
    jo.put("macroNames", JSONArray().apply { t.macroNames.forEach { put(it) } })
    jo.put("chainNames", JSONArray().apply { t.chainNames.forEach { put(it) } })
    jo.put("chains", JSONArray().apply { for (q in 0 until 4) put(JSONObject().put("fl", (pk shr (q * 3)) and 7).put("vol", c[812 + q].toDouble()).put("pan", c[816 + q].toDouble()).put("lo", c[712 + q].toInt()).put("hi", c[716 + q].toInt())) })
    jo.put("fx", JSONArray().apply {
        for (s in 0 until 32) {
            val ty = c[fxTypeIdx(s)].toInt(); if (ty < 0) { put(JSONObject.NULL); continue }
            put(JSONObject().put("t", ty).put("on", c[fxOnIdx(s)] > 0.5f).put("p", JSONArray().apply { for (q in 0 until 8) put(c[fxParamIdx(s, q)].toDouble()) }))
        }
    })
    java.io.File(rackPresetDir(ui), "$clean.json").writeText(jo.toString())
    ui.message = L("Пресет стойки сохранён: $clean", "Rack preset saved: $clean")
}

fun loadRackPreset(ui: UiState, t: TrackUi, name: String) {
    val f = java.io.File(rackPresetDir(ui), "$name.json"); if (!f.exists()) return
    val jo = JSONObject(f.readText())
    ui.setChainParam(t, 20, if (jo.optBoolean("chainsOn", false)) 1f else 0f)
    ui.setChainParam(t, 21, jo.optDouble("sel", 0.0).toFloat())
    ui.setChainParam(t, 22, jo.optInt("idx", 0).toFloat())
    jo.optJSONArray("macros")?.let { ma -> for (q in 0 until minOf(8, ma.length())) ui.setMacro(t, q, ma.optDouble(q).toFloat()) }
    jo.optJSONArray("macroNames")?.let { na -> for (q in 0 until minOf(8, na.length())) t.macroNames[q] = na.optString(q, "Macro ${q + 1}") }
    jo.optJSONArray("chainNames")?.let { na -> for (q in 0 until minOf(4, na.length())) t.chainNames[q] = na.optString(q, "Chain ${q + 1}") }
    jo.optJSONArray("chains")?.let { la -> for (q in 0 until minOf(4, la.length())) { val co = la.getJSONObject(q); ui.setChainParam(t, 32 + q, co.optInt("fl", 0).toFloat()); ui.setChainParam(t, 24 + q, co.optDouble("vol", 0.85).toFloat()); ui.setChainParam(t, 28 + q, co.optDouble("pan", 0.0).toFloat()); ui.setChainParam(t, 36 + q, co.optInt("lo", 0).toFloat()); ui.setChainParam(t, 40 + q, co.optInt("hi", 127).toFloat()) } }
    jo.optJSONArray("fx")?.let { fa -> for (s in 0 until minOf(32, fa.length())) { val fo = fa.optJSONObject(s); if (fo == null) ui.setFxType(t, s, -1) else { ui.setFxType(t, s, fo.optInt("t", -1)); ui.bypassFx(t, s, fo.optBoolean("on", true)); fo.optJSONArray("p")?.let { pa -> for (q in 0 until minOf(8, pa.length())) ui.setFx(t, s, q, pa.optDouble(q).toFloat()) } } } }
    ui.message = L("Пресет стойки загружен: $name", "Rack preset loaded: $name")
}

fun slicerPresetDir(ui: UiState) = java.io.File(ui.ctx.filesDir, "presets/slicer").apply { mkdirs() }
fun listSlicerPresets(ui: UiState): List<String> = slicerPresetDir(ui).listFiles()?.filter { it.extension == "json" }?.map { it.nameWithoutExtension }?.sorted() ?: emptyList()

fun saveSlicerPreset(ui: UiState, t: TrackUi, name: String) {
    val clean = name.trim().replace(Regex("[^a-zA-Z0-9а-яА-Я _-]"), "").ifEmpty { "Slicer Preset" }
    val sa = FloatArray(Wt.N); Native.instExt(t.id, sa)
    val jo = JSONObject().put("name", clean)
    jo.put("ext", JSONArray().apply { for (q in 0 until 200) put(sa[q].toDouble()) })
    jo.put("p", JSONArray().apply { for (q in 0 until 8) put(t.cfg[25 + q].toDouble()) })
    jo.put("smp", JSONArray().apply { for (q in 0 until 4) if (t.wtSmp[q].isNotEmpty()) put(JSONObject().put("slot", q).put("src", t.wtSmp[q])) })
    java.io.File(slicerPresetDir(ui), "$clean.json").writeText(jo.toString())
    ui.message = L("Пресет Slicer сохранён: $clean", "Slicer preset saved: $clean")
}

fun loadSlicerPreset(ui: UiState, t: TrackUi, name: String) {
    val f = java.io.File(slicerPresetDir(ui), "$name.json"); if (!f.exists()) return
    val jo = JSONObject(f.readText())
    ui.scope.launch {
        jo.optJSONArray("smp")?.let { sm ->
            for (j in 0 until sm.length()) {
                val so = sm.optJSONObject(j) ?: continue; val sl = so.optInt("slot", 0).coerceIn(0, 3); val src = so.optString("src")
                if (src.isNotEmpty()) { t.wtSmp[sl] = src; ui.setExt(t, 0, sl.toFloat()); ui.loadInstSample(t.id, android.net.Uri.parse(src), 60); delay(100) }
            }
        }
        jo.optJSONArray("p")?.let { pa -> for (q in 0 until minOf(8, pa.length())) ui.setInst(t, q, pa.optDouble(q).toFloat()) }
        jo.optJSONArray("ext")?.let { ea -> for (q in 0 until minOf(200, ea.length())) ui.setExt(t, q, ea.optDouble(q).toFloat()); ui.refreshExt(t) }
        ui.message = L("Пресет Slicer загружен: $name", "Slicer preset loaded: $name")
    }
}

fun gravSynthPresetDir(ui: UiState) = java.io.File(ui.ctx.filesDir, "presets/grav_synth").apply { mkdirs() }
fun listGravSynthPresets(ui: UiState): List<String> = gravSynthPresetDir(ui).listFiles()?.filter { it.extension == "json" }?.map { it.nameWithoutExtension }?.sorted() ?: emptyList()

fun saveGravSynthPreset(ui: UiState, t: TrackUi, name: String) {
    val clean = name.trim().replace(Regex("[^a-zA-Z0-9а-яА-Я _-]"), "").ifEmpty { "GravSynth Preset" }
    val jo = JSONObject().put("name", clean).put("anchor", gravSynthAnchors[t.id] ?: false)
    jo.put("p", JSONArray().apply { for (q in 0 until 16) put(t.cfg[25 + q].toDouble()) })
    java.io.File(gravSynthPresetDir(ui), "$clean.json").writeText(jo.toString())
    ui.message = L("Пресет GravSynth сохранён: $clean", "GravSynth preset saved: $clean")
}

fun loadGravSynthPreset(ui: UiState, t: TrackUi, name: String) {
    val f = java.io.File(gravSynthPresetDir(ui), "$name.json"); if (!f.exists()) return
    val jo = JSONObject(f.readText())
    val anc = jo.optBoolean("anchor", false)
    gravSynthAnchors[t.id] = anc
    Native.c(Native.OP_INST_SET, t.id, 16, 0, if (anc) 1f else 0f, 0f)
    jo.optJSONArray("p")?.let { pa -> for (q in 0 until minOf(16, pa.length())) ui.setInst(t, q, pa.optDouble(q).toFloat()) }
    ui.message = L("Пресет GravSynth загружен: $name", "GravSynth preset loaded: $name")
}

fun gravFxPresetDir(ui: UiState) = java.io.File(ui.ctx.filesDir, "presets/grav_fx").apply { mkdirs() }
fun listGravFxPresets(ui: UiState): List<String> = gravFxPresetDir(ui).listFiles()?.filter { it.extension == "json" }?.map { it.nameWithoutExtension }?.sorted() ?: emptyList()

fun saveGravFxPreset(ui: UiState, t: TrackUi, slot: Int, name: String) {
    val clean = name.trim().replace(Regex("[^a-zA-Z0-9а-яА-Я _-]"), "").ifEmpty { "GravFX Preset" }
    val jo = JSONObject().put("name", clean)
    jo.put("p", JSONArray().apply { for (q in 0 until 8) put(t.cfg[fxParamIdx(slot, q)].toDouble()) })
    java.io.File(gravFxPresetDir(ui), "$clean.json").writeText(jo.toString())
    ui.message = L("Пресет GravFX сохранён: $clean", "GravFX preset saved: $clean")
}

fun loadGravFxPreset(ui: UiState, t: TrackUi, slot: Int, name: String) {
    val f = java.io.File(gravFxPresetDir(ui), "$name.json"); if (!f.exists()) return
    val jo = JSONObject(f.readText())
    jo.optJSONArray("p")?.let { pa -> for (q in 0 until minOf(8, pa.length())) ui.setFx(t, slot, q, pa.optDouble(q).toFloat()) }
    ui.message = L("Пресет GravFX загружен: $name", "GravFX preset loaded: $name")
}

fun genomePresetDir(ui: UiState) = java.io.File(ui.ctx.filesDir, "presets/genome").apply { mkdirs() }
fun listGenomePresets(ui: UiState): List<String> = genomePresetDir(ui).listFiles()?.filter { it.extension == "json" }?.map { it.nameWithoutExtension }?.sorted() ?: emptyList()

fun saveGenomePreset(ui: UiState, t: TrackUi, name: String) {
    val clean = name.trim().replace(Regex("[^a-zA-Z0-9а-яА-Я _-]"), "").ifEmpty { "Genome Preset" }
    val jo = JSONObject().put("name", clean).put("seed", t.wtX[Gn.SEEDID].toDouble())
    jo.put("genes", JSONArray().apply { for (q in 0 until Gn.NG) put(t.wtX[q].toDouble()) })
    jo.put("p", JSONArray().apply { for (q in 0 until 8) put(t.cfg[25 + q].toDouble()) })
    java.io.File(genomePresetDir(ui), "$clean.json").writeText(jo.toString())
    ui.message = L("Пресет Genome сохранён: $clean", "Genome preset saved: $clean")
}

fun loadGenomePreset(ui: UiState, t: TrackUi, name: String) {
    val f = java.io.File(genomePresetDir(ui), "$name.json"); if (!f.exists()) return
    val jo = JSONObject(f.readText())
    if (jo.has("seed")) ui.setExt(t, Gn.SEEDID, jo.optDouble("seed", 1.0).toFloat())
    jo.optJSONArray("genes")?.let { ga -> for (q in 0 until minOf(Gn.NG, ga.length())) ui.setExt(t, q, ga.optDouble(q).toFloat()) }
    jo.optJSONArray("p")?.let { pa -> for (q in 0 until minOf(8, pa.length())) ui.setInst(t, q, pa.optDouble(q).toFloat()) }
    ui.refreshExt(t)
    ui.message = L("Пресет Genome загружен: $name", "Genome preset loaded: $name")
}

object BrowserDrag {
    var entry by mutableStateOf<Entry?>(null)
    var pos by mutableStateOf(androidx.compose.ui.geometry.Offset.Zero)
    var hoverTrack by mutableIntStateOf(-1)
    var hoverBeat by mutableFloatStateOf(-1f)
}
