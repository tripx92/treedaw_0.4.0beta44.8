package com.minidaw.app

import kotlinx.coroutines.launch

import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.*

private const val LOW = 24      // C1
private const val HIGH = 96     // C7
private val BLACK = setOf(1, 3, 6, 8, 10)
private val NOTE_NAMES = arrayOf("C", "C#", "D", "D#", "E", "F", "F#", "G", "G#", "A", "A#", "B")

/** Вид пианоролла: масштаб (px на долю / px на строку), прокрутка и данные, нужные жестам (обновляются при каждой перекомпоновке). */
private class RollView {
    var rev by mutableIntStateOf(0)          // любое изменение вида увеличивает rev: перерисовываются только холсты, перекомпоновки нет
    var bw: Float = 0f; set(x) { if (x != field) { field = x; rev++ } }
    var rh: Float = 0f; set(x) { if (x != field) { field = x; rev++ } }
    var sx: Float = 0f; set(x) { if (x != field) { field = x; rev++ } }
    var sy: Float = 0f; set(x) { if (x != field) { field = x; rev++ } }
    var w: Float = 1f; set(x) { if (x != field) { field = x; rev++ } }
    var h: Float = 1f; set(x) { if (x != field) { field = x; rev++ } }
    var ps: Float = -1f; set(x) { if (x != field) { field = x; rev++ } }   // предпросмотр Start/End/Loop при перетаскивании флажков
    var pe: Float = -1f; set(x) { if (x != field) { field = x; rev++ } }
    var pl: Float = -1f; set(x) { if (x != field) { field = x; rev++ } }
    var pq: Float = -1f; set(x) { if (x != field) { field = x; rev++ } }   // предпросмотр Loop End (абсолютные доли)
    var lasso: Rect? = null; set(r) { field = r; rev++ }
    var span = 8f; var len = 4f; var startB = 0f; var grid = 0.25f; var mask = 0xFFF; var fold = false; var mode = 0; var dens = 1f
    var rows = IntArray(HIGH - LOW) { HIGH - 1 - it }; var rowOf = IntArray(128) { if (it in LOW until HIGH) HIGH - 1 - it else -1 }
    fun clamp() { sx = sx.coerceIn(0f, max(0f, span * bw - w)); sy = sy.coerceIn(0f, max(0f, rows.size * rh - h)) }
    fun rowAt(y: Float): Int = floor((y + sy) / rh).toInt().coerceIn(0, rows.size - 1)
    fun beatAt(x: Float): Float = (x + sx) / bw
    fun snap(b: Float): Float = if (!ClipGrid.snap) b else Math.round(b / grid) * grid
    fun floorSnap(b: Float): Float = if (!ClipGrid.snap) b else floor(b / grid + 1e-4f) * grid
    fun inKey(p: Int): Boolean = ((mask shr (((p % 12) + 12) % 12)) and 1) == 1
}

/** Один палец ведёт жест: возвращает 0, когда палец отпущен, 1 - когда пришёл второй палец (жест становится масштабированием). */
private suspend fun AwaitPointerEventScope.track(id: PointerId, onMove: (Offset) -> Unit): Int {
    while (true) {
        val e = awaitPointerEvent()
        if (e.changes.count { it.pressed } >= 2) return 1
        val c = e.changes.firstOrNull { it.id == id } ?: return 0
        if (c.changedToUp() || !c.pressed) return 0
        c.consume(); onMove(c.position)
    }
}

/** Ожидание намерения: 0 - долгое нажатие, 1 - тап (палец отпущен), 2 - начало перетаскивания, 3 - пришёл второй палец. */
private suspend fun AwaitPointerEventScope.intent(down: PointerInputChange, slop: Float, longMs: Long, allowLong: Boolean): Int {
    val r = withTimeoutOrNull(if (allowLong) longMs else 1_000_000L) {
        var res = -1
        while (res < 0) {
            val e = awaitPointerEvent()
            if (e.changes.count { it.pressed } >= 2) { res = 3; break }
            val c = e.changes.firstOrNull { it.id == down.id }
            if (c == null || c.changedToUp() || !c.pressed) { res = 1; break }
            if ((c.position - down.position).getDistance() > slop) res = 2
        }
        res
    }
    return r ?: 0
}

/** Масштабирование двумя пальцами по двум осям: ширина долей по горизонтали, высота клавиш по вертикали; центр щипка тянет вид (панорама). */
private suspend fun AwaitPointerEventScope.pinch(v: RollView) {
    var init = false; var bw0 = 0f; var rh0 = 0f; var sx0 = 0f; var sy0 = 0f; var spx0 = 1f; var spy0 = 1f; var ab = 0f; var ar = 0f
    val d = v.dens
    while (true) {
        val e = awaitPointerEvent(); val pr = e.changes.filter { it.pressed }
        if (pr.isEmpty()) return
        pr.forEach { it.consume() }
        if (pr.size < 2) { init = false; continue }
        val a = pr[0].position; val b = pr[1].position
        val cx = (a.x + b.x) / 2f; val cy = (a.y + b.y) / 2f; val spx = abs(a.x - b.x); val spy = abs(a.y - b.y)
        if (!init) { init = true; bw0 = v.bw; rh0 = v.rh; sx0 = v.sx; sy0 = v.sy; spx0 = max(spx, 1f); spy0 = max(spy, 1f); ab = (cx + sx0) / bw0; ar = (cy + sy0) / rh0 }
        val uni = hypot(spx, spy) / max(1f, hypot(spx0, spy0))
        val rx = if (spx0 > 40f * d) spx / spx0 else uni
        val ry = if (spy0 > 40f * d) spy / spy0 else uni
        v.bw = (bw0 * rx).coerceIn(6f * d, 320f * d); v.rh = (rh0 * ry).coerceIn(10f * d, 36f * d)
        v.sx = ab * v.bw - cx; v.sy = ar * v.rh - cy; v.clamp()
    }
}

/** Фолд: только высоты с нотами клипа плюс ноты гаммы вокруг них (или гамма 3 октавы вокруг C4, если нот нет). */
private fun foldRows(notes: List<FloatArray>, inKey: (Int) -> Boolean): IntArray {
    val set = java.util.TreeSet<Int>()
    if (notes.isEmpty()) { for (p in 48..84) if (inKey(p)) set.add(p) }
    else {
        var lo = 127; var hi = 0
        for (n in notes) { val p = n[2].toInt(); set.add(p); lo = min(lo, p); hi = max(hi, p) }
        for (p in max(LOW, lo - 3)..min(HIGH - 1, hi + 3)) if (inKey(p)) set.add(p)
    }
    if (set.isEmpty()) set.add(60)
    return set.descendingSet().toIntArray()
}

/** Пиано-ролл для сенсорного экрана. Draw: тап ставит ноту, протягивание задаёт длину, ручка справа тянет длину, долгое нажатие удаляет. Select: рамка, группа двигается целиком.
 *  Два пальца: масштаб по обеим осям и панорама. Линейка: флажки Start / End / Loop Start, скобка петли, мини-карта внизу. */
@Composable
fun PianoRoll(ui: UiState, t: TrackUi, s: Int, readOnly: Boolean, modifier: Modifier = Modifier) {
    val clip = t.clips[s]; val len = max(0.25f, clip.lenBeats); val startB = clip.info[4].coerceIn(0f, max(0f, len - 0.25f))
    val lsB = clip.info[22].coerceIn(0f, max(0f, len - 0.25f)); val loopOn = clip.info[17] > 0.5f
    val leB0 = if (clip.info[25] > lsB + 0.25f && clip.info[25] < len - 1e-4f) clip.info[25] else len
    val brTap = remember { LongArray(1) { Long.MIN_VALUE / 2 } }
    val dens = LocalDensity.current.density
    val notes = remember(t.id, s, clip.info[1], clip.code, ui.noteRev) { mutableStateListOf<FloatArray>().also { l ->
        val buf = FloatArray(512 * 9); val n = Native.getNotes(t.id, s, buf); for (i in 0 until n) l.add(floatArrayOf(buf[i * 9], buf[i * 9 + 1], buf[i * 9 + 2], buf[i * 9 + 3], buf[i * 9 + 4], buf[i * 9 + 5], buf[i * 9 + 6], buf[i * 9 + 7], buf[i * 9 + 8])) } }
    val v = remember(t.id, s) { RollView() }
    val sel = remember(notes) { mutableStateListOf<Int>() }
    val grid = ClipGrid.step()
    var mode by remember { mutableIntStateOf(1) }
    var fold by remember(t.id) { mutableStateOf(false) }
    var scaleOnly by remember(t.id) { mutableStateOf(false) }
    var laneMode by remember { mutableIntStateOf(0) }   // 0 скрыто, 1 Velocity + Range, 2 Probability, 3 MPE Expressions
    var exprMode by remember { mutableIntStateOf(0) }   // 0 Pitch Bend (-24..+24 st), 1 Slide CC74 (0..127), 2 Pressure (0..127)
    var toolsOpen by remember { mutableStateOf(false) }
    var saved by remember(notes) { mutableStateOf(notes.map { it.copyOf() }) }
    var lastLen by remember { mutableFloatStateOf(0.5f) }
    val mask = remember(ui.keyScale, ui.keyRoot) { Native.theoryScaleMask(ui.keyScale, ui.keyRoot) }
    // параметры, которые читают жесты
    v.dens = dens; v.len = len; v.startB = startB; v.grid = grid; v.mask = mask; v.fold = fold; v.mode = mode
    if (v.bw == 0f) { v.bw = 44f * dens; v.rh = 15f * dens }
    var maxEnd = 0f; for (n in notes) maxEnd = max(maxEnd, n[0] + n[1])
    v.span = max(max(len, maxEnd), 4f) + 16f
    val rows = remember(fold, scaleOnly, saved, mask) {
        if (fold) foldRows(saved) { v.inKey(it) }
        else if (scaleOnly) { val used = saved.map { it[2].toInt() }.toSet(); (HIGH - 1 downTo LOW).filter { v.inKey(it) || it in used }.toIntArray() }
        else IntArray(HIGH - LOW) { HIGH - 1 - it } }
    v.rows = rows; val rowOf = remember(rows) { IntArray(128) { -1 }.also { a -> rows.forEachIndexed { i, p -> a[p] = i } } }; v.rowOf = rowOf
    LaunchedEffect(t.id, s) { v.sy = max(0f, rowOf[72].let { if (it < 0) 0 else it } * v.rh - v.h / 2f); v.clamp() }
    LaunchedEffect(fold, scaleOnly) { v.clamp() }
    v.clamp()

    fun snapPitch(p: Int): Int {
        val q = p.coerceIn(LOW, HIGH - 1); if (!ui.scaleLock) return q
        var d = 0; while (d < 7) { if (v.inKey(q + d) && q + d < HIGH) return q + d; if (v.inKey(q - d) && q - d >= LOW) return q - d; d++ }
        return q
    }
    fun push(list: List<FloatArray>) { val f = FloatArray(list.size * 9); list.forEachIndexed { i, n -> for (k in 0..8) f[i * 9 + k] = if (k < n.size) n[k] else when (k) { 4 -> 100f; 7, 8 -> 64f; else -> 0f } }; Native.setClipNotes(t.id, s, f, list.size, len) }
    fun commit() {
        if (readOnly) return
        val after = notes.map { it.copyOf() }; val before = saved
        push(after); ui.syncNotesToStrudel(t, s, after, len); ui.noteRev++
        if (before.map { it.toList() } != after.map { it.toList() }) ui.hist.record("c:${t.id}:$s:notes", "${t.name} ${s + 1}: Notes",
            { push(before); notes.clear(); notes.addAll(before.map { it.copyOf() }); sel.clear() }, { push(after); notes.clear(); notes.addAll(after.map { it.copyOf() }); sel.clear() })
        saved = after
    }
    fun movePitch(p: Int, dRows: Int, single: Boolean): Int {
        if (v.fold) { val ri = v.rowOf[p]; return if (ri < 0) p else v.rows[(ri + dRows).coerceIn(0, v.rows.size - 1)] }
        val q = (p - dRows).coerceIn(LOW, HIGH - 1); return if (single) snapPitch(q) else q
    }
    fun hit(x: Float, y: Float): Int {
        val b = v.beatAt(x); val p = v.rows[v.rowAt(y)]; val tol = 6f * dens / v.bw
        return notes.indices.lastOrNull { val n = notes[it]; n[2].toInt() == p && b >= n[0] - tol * 0.3f && b <= n[0] + n[1] + tol } ?: -1
    }
    fun noteWith(src: FloatArray, st: Float = src[0], du: Float = src[1], pt: Float = src[2], vel: Float = src[3]): FloatArray =
        FloatArray(9) { k -> when (k) { 0 -> st; 1 -> du; 2 -> pt; 3 -> vel; else -> if (k < src.size) src[k] else when (k) { 4 -> 100f; 7, 8 -> 64f; else -> 0f } } }
    fun selOrAll(): List<Int> = if (sel.isNotEmpty()) sel.toList() else notes.indices.toList()
    // MIDI Tools: генератор заменяет/дополняет клип, трансформация заменяет выделенные (или все) ноты; одна запись Undo на применение
    fun runTool(op: Int, prm: FloatArray, gen: Boolean, add: Boolean) {
        if (readOnly) return
        val idx = if (gen) emptyList() else selOrAll()
        val inp = FloatArray(max(1, idx.size) * 4); idx.forEachIndexed { k, i -> for (j in 0..3) inp[k * 4 + j] = notes[i][j] }
        val out = FloatArray(512 * 4)
        val m = Native.midiTool(op, inp, idx.size, prm, mask, len, out)
        if (gen) { if (!add) notes.clear() } else for (i in idx.sortedDescending()) notes.removeAt(i)
        val room = max(0, 512 - notes.size)
        for (k in 0 until min(m, room)) notes.add(floatArrayOf(out[k * 4], out[k * 4 + 1], out[k * 4 + 2], out[k * 4 + 3]))
        sel.clear(); commit()
    }
    val ink = remember(dens) { android.graphics.Paint().apply { isAntiAlias = true; textSize = 10f * dens; color = 0xFFCDEBF2.toInt() } }
    val keyLight = remember(dens) { android.graphics.Paint().apply { isAntiAlias = true; textSize = 8f * dens; color = 0xFFCDEBF2.toInt() } }
    val noteLbl = remember(dens) { android.graphics.Paint().apply { isAntiAlias = true; textSize = 9f * dens; color = 0xFF000000.toInt(); typeface = android.graphics.Typeface.DEFAULT_BOLD } }
    val dark = remember(dens) { android.graphics.Paint().apply { isAntiAlias = true; textSize = 8f * dens; color = 0xFF000000.toInt() } }

    Column(modifier.background(Pal.bg)) {
        // ---- компактная панель инструментов пиано-ролла
        Row(Modifier.fillMaxWidth().background(Pal.panel).padding(horizontal = 4.dp, vertical = 2.dp).horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            if (!readOnly) {
                Btn("DRAW", mode == 0, Modifier.width(50.dp).height(22.dp), Pal.orange) { mode = 0; sel.clear() }
                Btn("SELECT", mode == 1, Modifier.width(58.dp).height(22.dp), Pal.blue) { mode = 1 }
                Box(Modifier.width(1.dp).height(18.dp).background(Pal.line))
            }
            Btn("FOLD", fold, Modifier.width(44.dp).height(22.dp), Pal.green) { fold = !fold }
            Btn("SCALE", scaleOnly, Modifier.width(52.dp).height(22.dp), Pal.green) { scaleOnly = !scaleOnly }
            Btn("VEL", laneMode == 1, Modifier.width(38.dp).height(22.dp), Pal.yellow) { laneMode = if (laneMode == 1) 0 else 1 }
            Btn("PROB", laneMode == 2, Modifier.width(44.dp).height(22.dp), Pal.blue) { laneMode = if (laneMode == 2) 0 else 2 }
            Btn("EXPR", laneMode == 3, Modifier.width(44.dp).height(22.dp), Pal.green) { laneMode = if (laneMode == 3) 0 else 3 }
            if (!readOnly) Btn("TOOLS", toolsOpen, Modifier.width(50.dp).height(22.dp), Pal.orange) { toolsOpen = !toolsOpen }
            Box(Modifier.width(1.dp).height(18.dp).background(Pal.line))
            Btn("LOCK", ui.scaleLock, Modifier.width(44.dp).height(22.dp), Pal.green) { ui.scaleLock = !ui.scaleLock }
            if (!readOnly) {
                Btn("FIT", false, Modifier.width(34.dp).height(22.dp)) { for (i in notes.indices) { val nn = notes[i]; notes[i] = noteWith(nn, pt = snapPitch(nn[2].toInt()).toFloat()) }; commit() }
                Btn("Legato", false, Modifier.width(48.dp).height(22.dp), Pal.orange) {
                    val idx = selOrAll().sortedBy { notes[it][0] }
                    for (k in idx.indices) {
                        val i = idx[k]; val nn = notes[i]
                        val nextStart = if (k + 1 < idx.size) notes[idx[k + 1]][0] else len
                        val newDur = (nextStart - nn[0]).coerceAtLeast(0.0625f)
                        notes[i] = nn.copyOf().also { it[1] = newDur }
                    }
                    commit()
                }
                Btn("Humanize", false, Modifier.width(56.dp).height(22.dp), Pal.blue) {
                    for (i in selOrAll()) {
                        val nn = notes[i]; val dt = (kotlin.random.Random.nextFloat() - 0.5f) * 0.06f; val dv = kotlin.random.Random.nextInt(-10, 11)
                        notes[i] = nn.copyOf().also { it[0] = (nn[0] + dt).coerceIn(0f, max(0f, len - 0.0625f)); it[3] = (nn[3] + dv).coerceIn(1f, 127f) }
                    }
                    commit()
                }
                Btn("Strum", false, Modifier.width(44.dp).height(22.dp), Pal.orange) {
                    val idx = selOrAll().sortedWith(compareBy({ notes[it][0] }, { notes[it][2] }))
                    var k = 0
                    while (k < idx.size) {
                        var j = k + 1; while (j < idx.size && abs(notes[idx[j]][0] - notes[idx[k]][0]) < 0.04f) j++
                        if (j - k > 1) for (m in k until j) { val id = idx[m]; val nn = notes[id]; notes[id] = nn.copyOf().also { it[0] = (nn[0] + (m - k) * 0.04f).coerceIn(0f, max(0f, len - 0.0625f)) } }
                        k = j
                    }
                    commit()
                }
                Btn("÷2", false, Modifier.width(30.dp).height(22.dp)) {
                    for (i in selOrAll()) { val nn = notes[i]; notes[i] = noteWith(nn, st = nn[0] * 0.5f, du = (nn[1] * 0.5f).coerceAtLeast(0.0625f)) }
                    commit()
                }
                Btn("×2", false, Modifier.width(30.dp).height(22.dp)) {
                    for (i in selOrAll()) { val nn = notes[i]; notes[i] = noteWith(nn, st = nn[0] * 2f, du = nn[1] * 2f) }
                    commit()
                }
                if (mode == 1) {
                    Btn("ALL", false, Modifier.width(36.dp).height(28.dp)) { sel.clear(); sel.addAll(notes.indices.toList()) }
                    if (sel.isNotEmpty()) {
                        Text("${sel.size}", fontSize = 10.sp, color = Pal.text)
                        // Nudge Bar: крупные кнопки с повтором при удержании; шаг = сетка (Grid), высота ±1 полутон или ступень гаммы
                        fun shift(dt: Float, dl: Float, dp: Int) {
                            for (i in sel) { val n = notes[i]; var p = n[2].toInt()
                                if (dp != 0) { var q = p + dp; while (ui.scaleLock && q in LOW until HIGH && !v.inKey(q)) q += dp; p = q.coerceIn(LOW, HIGH - 1) }
                                notes[i] = noteWith(n, st = max(0f, n[0] + dt), du = max(0.0625f, n[1] + dl), pt = p.toFloat()) }
                            commit()
                        }
                        val nb = Modifier.width(46.dp).height(32.dp)
                        HoldBtn("◀", nb, { shift(-grid, 0f, 0) }, { shift(-grid, 0f, 0) }); HoldBtn("▶", nb, { shift(grid, 0f, 0) }, { shift(grid, 0f, 0) })
                        HoldBtn("Len−", nb, { shift(0f, -grid, 0) }, { shift(0f, -grid, 0) }); HoldBtn("Len+", nb, { shift(0f, grid, 0) }, { shift(0f, grid, 0) })
                        HoldBtn("▼", nb, { shift(0f, 0f, -1) }, { shift(0f, 0f, -1) }); HoldBtn("▲", nb, { shift(0f, 0f, 1) }, { shift(0f, 0f, 1) })
                        Btn("−12", false, Modifier.width(40.dp).height(28.dp)) { for (i in sel) { val n = notes[i]; notes[i] = noteWith(n, pt = (n[2] - 12f).coerceAtLeast(LOW.toFloat())) }; commit() }
                        Btn("+12", false, Modifier.width(40.dp).height(28.dp)) { for (i in sel) { val n = notes[i]; notes[i] = noteWith(n, pt = (n[2] + 12f).coerceAtMost((HIGH - 1).toFloat())) }; commit() }
                        Btn("Legato", false, Modifier.width(54.dp).height(28.dp), Pal.green) {
                            val o = sel.sortedBy { notes[it][0] }
                            for (k in 0 until o.size - 1) { val a = notes[o[k]]; val nx = notes[o[k + 1]][0]; if (nx > a[0] + 1e-4f) notes[o[k]] = noteWith(a, du = max(0.0625f, nx - a[0])) }
                            commit()
                        }
                        Btn("Quantize", false, Modifier.width(64.dp).height(28.dp), Pal.orange) {
                            for (i in sel) { val n = notes[i]; notes[i] = noteWith(n, st = max(0f, v.snap(n[0])), du = max(grid, v.snap(n[1]))) }; commit()
                        }
                        Btn("÷2", false, Modifier.width(34.dp).height(28.dp)) {
                            val lo = sel.minOf { notes[it][0] }
                            for (i in sel) { val n = notes[i]; notes[i] = noteWith(n, st = lo + (n[0] - lo) * 0.5f, du = max(0.03125f, n[1] * 0.5f)) }; commit()
                        }
                        Btn("×2", false, Modifier.width(34.dp).height(28.dp)) {
                            val lo = sel.minOf { notes[it][0] }
                            for (i in sel) { val n = notes[i]; notes[i] = noteWith(n, st = lo + (n[0] - lo) * 2f, du = n[1] * 2f) }; commit()
                        }
                        Btn("Rev", false, Modifier.width(38.dp).height(28.dp)) {
                            val lo = sel.minOf { notes[it][0] }; val hi = sel.maxOf { notes[it][0] + notes[it][1] }
                            for (i in sel) { val n = notes[i]; notes[i] = noteWith(n, st = max(0f, lo + hi - (n[0] + n[1]))) }; commit()
                        }
                        Btn("Inv", false, Modifier.width(36.dp).height(28.dp)) {
                            val lo = sel.minOf { notes[it][2] }; val hi = sel.maxOf { notes[it][2] }
                            for (i in sel) { val n = notes[i]; notes[i] = noteWith(n, pt = (lo + hi - n[2]).coerceIn(LOW.toFloat(), (HIGH - 1).toFloat())) }; commit()
                        }
                        Btn("Dup", false, Modifier.width(36.dp).height(28.dp), Pal.green) {
                            val a = sel.toList(); val lo = a.minOf { notes[it][0] }; val hi = a.maxOf { notes[it][0] + notes[it][1] }; val sh = max(grid, ceil((hi - lo) / grid) * grid)
                            if (notes.size + a.size <= 512) { val ns = ArrayList<Int>(); for (i in a) { val n = notes[i]; notes.add(noteWith(n, st = n[0] + sh)); ns.add(notes.size - 1) }; sel.clear(); sel.addAll(ns); commit() }
                        }
                        Btn("Del", false, Modifier.width(36.dp).height(28.dp), Pal.red) { for (i in sel.sortedDescending()) notes.removeAt(i); sel.clear(); commit() }
                    }
                }
            }
        }
        if (toolsOpen && !readOnly) MidiToolsPanel(ui, sel.isNotEmpty(), { a, b, c, d -> runTool(a, b, c, d) })
        // ---- линейка: бары, скобка петли, флажки Start / End + контекстное меню правого клика Ableton Live 11
        var rulerMenuOpen by remember(t.id, s) { mutableStateOf(false) }
        var rulerMenuBeat by remember(t.id, s) { mutableFloatStateOf(0f) }
        Row(Modifier.fillMaxWidth().height(44.dp)) {
            Box(Modifier.width(42.dp).fillMaxHeight().background(Pal.panel2), contentAlignment = Alignment.Center) { Text(Notes.names[ui.keyRoot], color = Pal.orange, fontSize = 10.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold) }
            Box(Modifier.weight(1f).fillMaxHeight()) {
            Canvas(Modifier.fillMaxSize().background(Pal.panel)
                .mouseButtons(
                    onSecondary = { o ->
                        if (!readOnly) {
                            rulerMenuBeat = max(0f, v.snap(v.beatAt(o.x))).coerceIn(0f, len)
                            rulerMenuOpen = true
                        }
                    },
                    onWheel = { dy, pos ->
                        val d = v.dens; val old = v.bw; val nb = (old * (if (dy < 0f) 1.16f else 1f / 1.16f)).coerceIn(6f * d, 320f * d)
                        val beat = (pos.x + v.sx) / old; v.bw = nb; v.sx = beat * nb - pos.x; v.clamp(); true
                    }
                )
                .pointerInput(notes, readOnly) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false); val d = v.dens
                    val sB = if (v.ps >= 0f) v.ps else v.startB; val eB = if (v.pe >= 0f) v.pe else v.len
                    val lB = if (v.pl >= 0f) v.pl else t.clips[s].info[22].coerceIn(0f, max(0f, eB - 0.25f))
                    val px = down.position.x; val py = down.position.y; fun fx(b: Float) = b * v.bw - v.sx
                    val c1 = t.clips[s]; val ls1 = c1.info[22]; val lE = if (v.pq >= 0f) v.pq else (if (c1.info[25] > ls1 + 0.25f && c1.info[25] < v.len - 1e-4f) c1.info[25] else v.len)
                    var which = 0   // 1 Start, 2 End, 3 Loop Start, 4 Loop End, 5 вся петля
                    if (!readOnly) {
                        if (py < 22f * d) {
                            val hw = 40f * d
                            if (px >= fx(lB) - 12f * d && px <= fx(lB) + hw) which = 3
                            else if (px >= fx(lE) - hw && px <= fx(lE) + 8f * d) which = 4
                            else if (px > fx(lB) && px < fx(lE)) which = 5
                        }
                        else { if (px >= fx(sB) - 14f * d && px <= fx(sB) + 30f * d) which = 1 else if (px >= fx(eB) - 30f * d && px <= fx(eB) + 14f * d) which = 2 }
                    }
                    if (which == 0) {
                        var lx = px; var ly = py; var movedRuler = false; val dt = down.uptimeMillis
                        val r = track(down.id) { p ->
                            if (abs(p.x - px) > 4f * d || abs(p.y - py) > 4f * d) movedRuler = true
                            val dy = p.y - ly
                            if (abs(dy) > 0.2f) {
                                val anchor = (down.position.x + v.sx) / v.bw
                                val zf = kotlin.math.exp((dy / (75f * d)).toDouble()).toFloat()
                                v.bw = (v.bw * zf).coerceIn(6f * d, 320f * d)
                                v.sx = anchor * v.bw - down.position.x
                            }
                            v.sx -= p.x - lx; lx = p.x; ly = p.y; v.clamp()
                        }
                        if (r == 0 && !movedRuler) {
                            if (dt - brTap[0] < 320L && !readOnly) {
                                val st = v.snap(v.beatAt(px)).coerceIn(0f, max(0f, lE - 0.25f))
                                ui.setClip(t, s, Native.C_START, st); Native.c(Native.OP_LAUNCH, t.id, s, 0); brTap[0] = Long.MIN_VALUE / 2
                            } else brTap[0] = dt
                        }
                        if (r == 1) pinch(v); return@awaitEachGesture
                    }
                    down.consume()
                    if (which >= 4) {   // Loop End / перенос всей петли (с синхронным сдвигом Start, как в Live 11)
                        val span = lE - lB; var nl = lB; var ne = lE; val dt = down.uptimeMillis
                        val r = track(down.id) { p ->
                            if (which == 4) ne = max(0f, v.snap(v.beatAt(p.x))).coerceIn(lB + 0.25f, eB)
                            else { nl = max(0f, v.snap(lB + (p.x - px) / v.bw)).coerceIn(0f, max(0f, eB - span)); ne = nl + span; v.pl = nl }
                            v.pq = ne
                        }
                        v.pl = -1f; v.pq = -1f
                        if (r == 0 && (nl != lB || ne != lE)) {
                            if (which == 5) {
                                if (abs(sB - lB) < 0.02f) ui.setClip(t, s, Native.C_START, (sB + (nl - lB)).coerceIn(0f, max(0f, ne - 0.25f)))
                                ui.setClip(t, s, Native.C_LSTART, nl)
                            }
                            ui.setClip(t, s, Native.C_LEND, if (ne >= eB - 1e-4f) 0f else ne)
                        } else if (r == 0) { if (dt - brTap[0] < 320L) { ui.setClip(t, s, Native.C_LOOP, if (loopOn) 0f else 1f); brTap[0] = Long.MIN_VALUE / 2 } else brTap[0] = dt }
                        if (r == 1) pinch(v)
                        return@awaitEachGesture
                    }
                    val off = when (which) { 1 -> fx(sB) - px; 2 -> fx(eB) - px; else -> fx(lB) - px }
                    var cs = sB; var ce = eB; var cl = lB
                    val r = track(down.id) { p ->
                        val b = max(0f, v.snap(v.beatAt(p.x + off)))
                        when (which) {
                            1 -> cs = b.coerceIn(0f, max(0f, lE - 0.25f))
                            2 -> { ce = b.coerceIn(0.25f, 512f); cl = min(cl, ce - 0.25f); cs = min(cs, ce - 0.25f) }
                            else -> cl = b.coerceIn(0f, max(0f, lE - 0.25f))
                        }
                        v.ps = cs; v.pe = ce; v.pl = cl
                    }
                    if (r == 0 && (cs != sB || ce != eB || cl != lB)) {
                        if (ce != eB) ui.setClipLen(t, s, ce)
                        if (cs != sB) ui.setClip(t, s, Native.C_START, cs)
                        if (cl != lB) ui.setClip(t, s, Native.C_LSTART, cl)
                    }
                    v.ps = -1f; v.pe = -1f; v.pl = -1f
                    if (r == 1) pinch(v)
                }
            }) {
                v.rev; val d = v.dens; val w = size.width; val h = size.height
                val sB = if (v.ps >= 0f) v.ps else startB; val eB = if (v.pe >= 0f) v.pe else len; val lB = if (v.pl >= 0f) v.pl else lsB
                fun fx(b: Float) = b * v.bw - v.sx
                drawLine(Pal.line, Offset(0f, h / 2f), Offset(w, h / 2f), 1f)
                ink.color = if (Pal.live) 0xFF141414.toInt() else 0xFFCDEBF2.toInt()
                val barPx = 4f * v.bw; var every = 1; while (barPx * every < 54f * d) every *= 2
                var bar = floor(v.sx / barPx).toInt().coerceAtLeast(0)
                while (bar * barPx - v.sx < w) { if (bar % every == 0) { val x = bar * barPx - v.sx; drawLine(Pal.line, Offset(x, 0f), Offset(x, h), 1f); drawContext.canvas.nativeCanvas.drawText(bbsText(bar * 4f), x + 3f * d, h - 5f * d, ink) }; bar++ }
                // скобка петли в стиле Ableton Live 11 (цвет дорожки при активном Loop)
                val lE = if (v.pq >= 0f) v.pq else leB0
                val bc = if (loopOn) Pal.trackColor(t.color) else Color(0xFF8A8A8A)
                drawRect(bc.copy(alpha = if (loopOn) 0.55f else 0.3f), Offset(fx(lB), 3f * d), Size(max(2f, fx(lE) - fx(lB)), 16f * d))
                drawRect(bc, Offset(fx(lB), 3f * d), Size(min(22f * d, max(2f, (fx(lE) - fx(lB)) / 2f)), 16f * d))
                drawRect(bc, Offset(fx(lE) - min(22f * d, max(2f, (fx(lE) - fx(lB)) / 2f)), 3f * d), Size(min(22f * d, max(2f, (fx(lE) - fx(lB)) / 2f)), 16f * d))
                drawLine(Color.Black.copy(alpha = 0.7f), Offset(fx(lB) + 4f * d, 6f * d), Offset(fx(lB) + 4f * d, 16f * d), 1.5f * d)
                drawLine(Color.Black.copy(alpha = 0.7f), Offset(fx(lE) - 4f * d, 6f * d), Offset(fx(lE) - 4f * d, 16f * d), 1.5f * d)
                fun flag(x: Float, y: Float, c: Color, label: String, right: Boolean) {
                    val fw = 22f * d; val fh = 16f * d; val x0 = if (right) x else x - fw
                    drawRect(c, Offset(x0, y), Size(fw, fh)); drawLine(c, Offset(x, y), Offset(x, h), 2f * d)
                    drawContext.canvas.nativeCanvas.drawText(label, x0 + 6f * d, y + 12f * d, dark)
                }
                flag(fx(sB), 25f * d, Pal.orange, "▶", true); flag(fx(eB), 25f * d, Pal.red, "◀", false)
                if (t.playing == s) { val pr = ui.prog(t.id); ui.frame; val x = fx(pr * len); drawLine(Pal.red, Offset(x, 0f), Offset(x, h), 2f) }
            }
            androidx.compose.material3.DropdownMenu(expanded = rulerMenuOpen, onDismissRequest = { rulerMenuOpen = false }) {
                androidx.compose.material3.DropdownMenuItem(text = { Text(L("Set 1.1.1 Here (${bbsText(rulerMenuBeat)})", "Set 1.1.1 Here (${bbsText(rulerMenuBeat)})"), fontSize = 12.sp) }, onClick = {
                    rulerMenuOpen = false
                    if (rulerMenuBeat > 0.01f) {
                        for (i in notes.indices) { val n = notes[i]; notes[i] = noteWith(n, st = max(0f, n[0] - rulerMenuBeat)) }
                        notes.removeAll { it[0] < 0f }
                        val nl = max(0.25f, len - rulerMenuBeat)
                        ui.setClipLen(t, s, nl); ui.setClip(t, s, Native.C_START, 0f); ui.setClip(t, s, Native.C_LSTART, 0f); commit()
                    }
                })
                androidx.compose.material3.DropdownMenuItem(text = { Text(L("Старт клипа здесь (${bbsText(rulerMenuBeat)})", "Start Clip Here (${bbsText(rulerMenuBeat)})"), fontSize = 12.sp) }, onClick = {
                    rulerMenuOpen = false; ui.setClip(t, s, Native.C_START, rulerMenuBeat.coerceIn(0f, max(0f, leB0 - 0.25f)))
                })
                androidx.compose.material3.DropdownMenuItem(text = { Text(L("Запустить отсюда", "Play From Here"), fontSize = 12.sp) }, onClick = {
                    rulerMenuOpen = false; ui.setClip(t, s, Native.C_START, rulerMenuBeat.coerceIn(0f, max(0f, leB0 - 0.25f))); Native.c(Native.OP_LAUNCH, t.id, s, 0)
                })
                androidx.compose.material3.DropdownMenuItem(text = { Text(L("Начало петли здесь (Loop Start)", "Set Loop Start Here"), fontSize = 12.sp) }, onClick = {
                    rulerMenuOpen = false; ui.setClip(t, s, Native.C_LSTART, rulerMenuBeat.coerceIn(0f, max(0f, leB0 - 0.25f)))
                })
                androidx.compose.material3.DropdownMenuItem(text = { Text(L("Конец петли здесь (Loop End)", "Set Loop End Here"), fontSize = 12.sp) }, onClick = {
                    rulerMenuOpen = false; val v2 = rulerMenuBeat.coerceIn(lsB + 0.25f, len); ui.setClip(t, s, Native.C_LEND, if (v2 >= len - 1e-4f) 0f else v2)
                })
                androidx.compose.material3.DropdownMenuItem(text = { Text(L("Квантизировать все (Quantize)", "Quantize All Notes"), fontSize = 12.sp) }, onClick = {
                    rulerMenuOpen = false; for (i in notes.indices) { val n = notes[i]; notes[i] = noteWith(n, st = max(0f, v.snap(n[0])), du = max(grid, v.snap(n[1]))) }; commit()
                })
                androidx.compose.material3.DropdownMenuItem(text = { Text(L("Обрезать клип (Crop)", "Crop Clip"), fontSize = 12.sp) }, onClick = {
                    rulerMenuOpen = false; ui.cropClip(t, s)
                })
            }
            }
        }
        // ---- обзорная полоса MIDI-клипа (Ableton Live 11 Clip Overview)
        Canvas(Modifier.fillMaxWidth().height(16.dp).background(Color(0xFF3A3A3A)).border(0.6.dp, Pal.line)
            .pointerInput(t.id, s, len) {
                detectTapGestures(
                    onDoubleTap = { if (v.w > 1f) { v.bw = (v.w / max(0.25f, len)).coerceIn(6f * v.dens, 320f * v.dens); v.sx = 0f; v.clamp() } },
                    onTap = { pos ->
                        val frac = (pos.x / size.width.toFloat().coerceAtLeast(1f)).coerceIn(0f, 1f)
                        val visB = if (v.bw > 0.1f) v.w / v.bw else len
                        v.sx = (frac * len - visB * 0.5f) * v.bw; v.clamp()
                    }
                )
            }
            .pointerInput(t.id, s, len) {
                var mode = 0; var sStartB = 0f; var sEndB = len; var acc = 0f
                detectHorizontalDragGestures(
                    onDragStart = { pos ->
                        val w = size.width.toFloat().coerceAtLeast(1f)
                        val visB = if (v.bw > 0.1f) v.w / v.bw else len
                        val curS = (v.sx / v.bw.coerceAtLeast(1f)).coerceIn(0f, len)
                        val curE = (curS + visB).coerceIn(curS + 0.1f, len)
                        val x0 = (curS / len) * w; val x1 = (curE / len) * w; val ed = 12.dp.toPx()
                        sStartB = curS; sEndB = curE; acc = 0f
                        mode = when {
                            abs(pos.x - x0) <= ed -> 1
                            abs(pos.x - x1) <= ed -> 2
                            pos.x in x0..x1 -> 0
                            else -> { val c = (pos.x / w).coerceIn(0f, 1f) * len; sStartB = (c - visB * 0.5f).coerceIn(0f, max(0f, len - visB)); sEndB = sStartB + visB; v.sx = sStartB * v.bw; v.clamp(); 0 }
                        }
                    },
                    onHorizontalDrag = { cg, dx ->
                        cg.consume(); acc += dx
                        val dB = (acc / size.width.toFloat().coerceAtLeast(1f)) * len
                        when (mode) {
                            1 -> { val nS = (sStartB + dB).coerceIn(0f, sEndB - 0.25f); val nV = (sEndB - nS).coerceAtLeast(0.25f); if (v.w > 1f) { v.bw = (v.w / nV).coerceIn(6f * v.dens, 320f * v.dens); v.sx = nS * v.bw; v.clamp() } }
                            2 -> { val nE = (sEndB + dB).coerceIn(sStartB + 0.25f, len); val nV = (nE - sStartB).coerceAtLeast(0.25f); if (v.w > 1f) { v.bw = (v.w / nV).coerceIn(6f * v.dens, 320f * v.dens); v.sx = sStartB * v.bw; v.clamp() } }
                            else -> { val visB = if (v.bw > 0.1f) v.w / v.bw else len; v.sx = (sStartB + dB).coerceIn(0f, max(0f, len - visB)) * v.bw; v.clamp() }
                        }
                    }
                )
            }) {
            v.rev; val w = size.width; val h = size.height; val L = max(0.25f, len)
            for (n in notes) {
                val x0 = (n[0] / L) * w; val nw = ((n[1] / L) * w).coerceAtLeast(2f)
                val ny = ((1f - n[2].coerceIn(0f, 127f) / 127f) * (h - 3f)).coerceIn(1f, h - 2f)
                drawRect(t.colorC.copy(alpha = 0.85f), Offset(x0, ny), Size(nw, 2f))
            }
            if (loopOn) drawRect(Pal.orange, Offset((lsB / L) * w, 0f), Size(((leB0 - lsB) / L) * w, 2.dp.toPx()))
            val visB = if (v.bw > 0.1f) v.w / v.bw else L
            val vx0 = ((v.sx / v.bw.coerceAtLeast(1f)) / L).coerceIn(0f, 1f) * w
            val vx1 = (((v.sx / v.bw.coerceAtLeast(1f)) + visB) / L).coerceIn(0f, 1f) * w
            drawRect(Color.White.copy(alpha = 0.16f), Offset(vx0, 0f), Size((vx1 - vx0).coerceAtLeast(6f), h))
            drawRect(Color.White, Offset(vx0, 0f), Size((vx1 - vx0).coerceAtLeast(6f), h), style = Stroke(1.3.dp.toPx()))
        }
        // ---- клавиши + сетка нот
        Row(Modifier.weight(1f).fillMaxWidth()) {
            var heldKey by remember(t.id) { mutableIntStateOf(-1) }
            Canvas(Modifier.width(42.dp).fillMaxHeight().pointerInput(t.id) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    var lx = down.position.x; var ly = down.position.y
                    var zoomMode = false
                    fun pitchAtY(y: Float): Int {
                        val ri = v.rowAt(y).coerceIn(0, (v.rows.size - 1).coerceAtLeast(0))
                        return v.rows.getOrElse(ri) { 60 }
                    }
                    fun playKey(np: Int) {
                        if (np == heldKey) return
                        if (heldKey >= 0) Native.c(Native.OP_NOTE_OFF, t.id, heldKey, 0)
                        heldKey = np
                        if (np >= 0) Native.c(Native.OP_NOTE_ON, t.id, np, 108)
                    }
                    playKey(pitchAtY(down.position.y))
                    val r = track(down.id) { p ->
                        val dx = p.x - lx; val dy = p.y - ly
                        if (!zoomMode && abs(p.x - down.position.x) > 10f * v.dens && abs(p.x - down.position.x) > abs(p.y - down.position.y) * 1.3f) {
                            zoomMode = true
                            playKey(-1)
                        }
                        if (zoomMode) {
                            val anchorRow = (down.position.y + v.sy) / v.rh
                            val zf = kotlin.math.exp((dx / (60f * v.dens)).toDouble()).toFloat()
                            v.rh = (v.rh * zf).coerceIn(10f * v.dens, 36f * v.dens)
                            v.sy = anchorRow * v.rh - down.position.y
                            v.sy -= dy
                            v.clamp()
                        } else {
                            playKey(pitchAtY(p.y))
                        }
                        lx = p.x; ly = p.y
                    }
                    if (heldKey >= 0) {
                        val rel = heldKey
                        heldKey = -1
                        ui.scope.launch { kotlinx.coroutines.delay(180); Native.c(Native.OP_NOTE_OFF, t.id, rel, 0) }
                    }
                    if (r == 1) pinch(v)
                }
            }) {
                v.rev; val d = v.dens; val kw = size.width
                for (ri in 0 until v.rows.size) {
                    val y = ri * v.rh - v.sy; if (y > size.height || y + v.rh < 0f) continue
                    val p = v.rows[ri]; val pc = p % 12
                    val black = pc in BLACK
                    val isHeld = p == heldKey
                    // Ableton Live 11 двухъярусная клавиатура: белая подложка + чёрная клавиша на левых 62%
                    drawRect(if (isHeld) Pal.orange else Color(0xFFECEFF1), Offset(0f, y), Size(kw, v.rh))
                    if (black) {
                        drawRect(if (isHeld) Color(0xFFFF6D00) else Color(0xFF1A1D22), Offset(0f, y), Size(kw * 0.62f, v.rh))
                        drawLine(Color.Black.copy(alpha = 0.45f), Offset(kw * 0.62f, y + v.rh * 0.5f), Offset(kw, y + v.rh * 0.5f), 1f)
                    }
                    drawLine(Color(0xFF8C929A), Offset(0f, y + v.rh), Offset(kw, y + v.rh), 1f)
                    drawLine(Color(0xFF60666E), Offset(kw - 1f, y), Offset(kw - 1f, y + v.rh), 1f)
                    if (pc == 0 || pc == ui.keyRoot || v.rh > 21f * d) {
                        val lblX = if (black && v.rh <= 21f * d) kw * 0.65f else 3f * d
                        drawContext.canvas.nativeCanvas.drawText(NOTE_NAMES[pc] + "${p / 12 - 1}", lblX, y + v.rh * 0.72f, if (black && lblX < kw * 0.62f && !isHeld) keyLight else dark)
                    }
                    if (v.inKey(p)) {
                        val tonic = pc == ui.keyRoot; val bw2 = if (tonic) 5f * d else 3.5f * d
                        drawRect(if (tonic) Pal.orange else Color(0xFF00B8D4), Offset(kw - bw2 - 1f, y + 1f), Size(bw2, max(2f, v.rh - 2f)))
                    }
                }
            }
            val noteTapTime = remember { LongArray(1) { Long.MIN_VALUE / 2 } }
            val noteTapPos = remember { FloatArray(2) }
            fun resizeZonePx(nw: Float, d: Float): Float = if (nw <= 24f * d) max(7f * d, nw * 0.40f) else (nw * 0.28f).coerceIn(10f * d, 16f * d)
            Canvas(Modifier.weight(1f).fillMaxHeight().onSizeChanged { v.w = it.width.toFloat(); v.h = it.height.toFloat(); v.clamp() }
                .mouseButtons(
                    onSecondary = { o -> if (!readOnly) { val i = hit(o.x, o.y); if (i >= 0) { notes.removeAt(i); sel.clear(); commit() } } },
                    onMiddleDrag = { d -> v.sx -= d.x; v.sy -= d.y; v.clamp() },
                    onWheelX = { dx, _ -> v.sx += dx * v.bw * 1.5f; v.clamp(); true },
                    onWheel = { dy, pos ->
                        if (MouseMods.alt && !readOnly) {
                            val idx = hit(pos.x, pos.y)
                            val targets = if (sel.isNotEmpty()) sel.toList() else if (idx >= 0) listOf(idx) else emptyList()
                            if (targets.isNotEmpty()) {
                                val step = if (dy < 0f) 5f else -5f
                                for (k in targets) if (k in notes.indices) notes[k][3] = (notes[k][3] + step).coerceIn(1f, 127f)
                                commit()
                            }
                        } else if (MouseMods.ctrl && MouseMods.shift) {
                            val d = v.dens; val old = v.rh; val nrh = (old * (if (dy < 0f) 1.16f else 1f / 1.16f)).coerceIn(10f * d, 36f * d)
                            val row = (pos.y + v.sy) / old; v.rh = nrh; v.sy = row * nrh - pos.y; v.clamp()
                        } else if (MouseMods.ctrl) {
                            val d = v.dens; val old = v.bw; val nb = (old * (if (dy < 0f) 1.16f else 1f / 1.16f)).coerceIn(6f * d, 320f * d)
                            val beat = (pos.x + v.sx) / old; v.bw = nb; v.sx = beat * nb - pos.x; v.clamp()
                        } else if (MouseMods.shift) {
                            v.sx += dy * v.bw * 1.5f; v.clamp()
                        } else {
                            v.sy += dy * v.rh * 3f; v.clamp()
                        }
                        true
                    },
                    hover = { o, _ -> val i = hit(o.x, o.y)
                        if (i < 0) { if (!readOnly && abs(o.x - (len * v.bw - v.sx)) <= 10f * v.dens) Cursors.resizeH else null } else { val n = notes[i]; val nx = n[0] * v.bw - v.sx; val nw = n[1] * v.bw
                            if (!readOnly && o.x >= nx + nw - resizeZonePx(nw, v.dens)) Cursors.resizeH else Cursors.hand } })
                .pointerInput(notes, readOnly) {
                    val slop = viewConfiguration.touchSlop; val longMs = viewConfiguration.longPressTimeoutMillis
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false); val id = down.id; val d = v.dens
                        if (readOnly) { var lx = down.position.x; var ly = down.position.y; val r = track(id) { p -> v.sx -= p.x - lx; v.sy -= p.y - ly; lx = p.x; ly = p.y; v.clamp() }; if (r == 1) pinch(v); return@awaitEachGesture }
                        val i = hit(down.position.x, down.position.y)
                        if (i < 0 && abs(down.position.x - (len * v.bw - v.sx)) <= 12f * d) { down.consume(); var ce = len; val r = track(id) { p -> ce = max(0.25f, v.snap(v.beatAt(p.x))).coerceIn(0.25f, 512f); v.pe = ce }; if (r == 0 && ce != len) ui.setClipLen(t, s, ce); v.pe = -1f; if (r == 1) pinch(v); return@awaitEachGesture }
                        fun qSnap(b: Float) = if (MouseMods.alt) max(0f, b) else v.snap(b)
                        fun qFloor(b: Float) = if (MouseMods.alt) max(0f, b) else v.floorSnap(b)
                        val isDbl = (down.uptimeMillis - noteTapTime[0] < 320L) && hypot(down.position.x - noteTapPos[0], down.position.y - noteTapPos[1]) < 16f * d
                        noteTapTime[0] = down.uptimeMillis; noteTapPos[0] = down.position.x; noteTapPos[1] = down.position.y
                        if (i < 0) {
                            if (v.mode == 0 || isDbl) {
                                sel.clear()
                                if (notes.size < 512) {
                                    val st = qFloor(v.beatAt(down.position.x)).coerceIn(0f, 511f)
                                    val p = snapPitch(v.rows[v.rowAt(down.position.y)])
                                    ClipGrid.cursor = st
                                    notes.add(floatArrayOf(st, v.grid, p.toFloat(), 100f, 100f, 0f, 0f, 64f, 64f))
                                    val ni = notes.size - 1; sel.add(ni); v.rev++
                                    val r = track(id) { q ->
                                        val endB = qSnap(v.beatAt(q.x))
                                        val nl = if (MouseMods.alt) max(0.03125f, endB - st) else max(v.grid, endB - st)
                                        val np = snapPitch(v.rows[v.rowAt(q.y)])
                                        notes[ni] = noteWith(notes[ni], du = nl, pt = np.toFloat())
                                        lastLen = nl; v.rev++
                                    }
                                    if (r == 1) { notes.removeAt(ni); sel.clear(); pinch(v) } else commit()
                                }
                                noteTapTime[0] = Long.MIN_VALUE / 2
                            } else {
                                val baseSel = if (MouseMods.shift) sel.toList() else emptyList()
                                when (intent(down, slop, longMs, false)) {
                                    1 -> { if (!MouseMods.shift) sel.clear(); ClipGrid.cursor = max(0f, v.snap(v.beatAt(down.position.x))).coerceIn(0f, len) }
                                    2 -> {
                                        val a = down.position
                                        val r = track(id) { q ->
                                            val rc = Rect(min(a.x, q.x), min(a.y, q.y), max(a.x, q.x), max(a.y, q.y)); v.lasso = rc
                                            sel.clear(); sel.addAll(baseSel)
                                            for (k in notes.indices) { val n = notes[k]; val ri = v.rowOf[n[2].toInt()]; if (ri < 0) continue
                                                val x0 = n[0] * v.bw - v.sx; val y0 = ri * v.rh - v.sy
                                                if (x0 + n[1] * v.bw >= rc.left && x0 <= rc.right && y0 + v.rh >= rc.top && y0 <= rc.bottom && k !in sel) sel.add(k) }
                                        }
                                        v.lasso = null; if (r == 1) pinch(v)
                                    }
                                    3 -> pinch(v)
                                }
                            }
                            return@awaitEachGesture
                        }
                        // касание существующей ноты
                        if (v.mode == 0 || isDbl) {
                            notes.removeAt(i); sel.clear(); commit()
                            noteTapTime[0] = Long.MIN_VALUE / 2
                            return@awaitEachGesture
                        }
                        if (MouseMods.shift) {
                            if (i in sel) sel.remove(i) else sel.add(i)
                        } else if (i !in sel) {
                            sel.clear(); sel.add(i)
                        }
                        if (MouseMods.ctrl && sel.isNotEmpty() && notes.size + sel.size <= 512) {
                            val dupIdxs = ArrayList<Int>()
                            for (si in sel) { notes.add(notes[si].copyOf()); dupIdxs.add(notes.size - 1) }
                            sel.clear(); sel.addAll(dupIdxs)
                        }
                        val idxs = if (sel.isNotEmpty()) sel.toList() else listOf(i)
                        val anchorIdx = if (MouseMods.ctrl && idxs.isNotEmpty()) idxs.last() else i
                        val origs = idxs.map { notes[it].copyOf() }; val n0 = notes[anchorIdx].copyOf()
                        val noteX = n0[0] * v.bw - v.sx; val noteW = n0[1] * v.bw
                        val resize = down.position.x >= noteX + noteW - resizeZonePx(noteW, d)
                        when (intent(down, slop, longMs, false)) {
                            2 -> {
                                val r = track(id) { q ->
                                    val dxB = (q.x - down.position.x) / v.bw
                                    if (resize) {
                                        for ((k, ix) in idxs.withIndex()) {
                                            val o = origs[k]
                                            val nl = if (MouseMods.alt) max(0.03125f, o[1] + dxB) else max(v.grid, v.snap(o[1] + dxB))
                                            notes[ix] = noteWith(o, du = nl)
                                        }
                                        lastLen = notes[anchorIdx][1]; v.rev++
                                    } else {
                                        var ds = if (MouseMods.alt) dxB else (v.snap(n0[0] + dxB) - n0[0]); val minS = origs.minOf { it[0] }; if (minS + ds < 0f) ds = -minS
                                        val dRows = Math.round((q.y - down.position.y) / v.rh)
                                        for ((k, ix) in idxs.withIndex()) { val o = origs[k]; notes[ix] = noteWith(o, st = o[0] + ds, pt = movePitch(o[2].toInt(), dRows, idxs.size == 1).toFloat()) }
                                        v.rev++
                                    }
                                }
                                if (r == 1) { for ((k, ix) in idxs.withIndex()) notes[ix] = origs[k]; pinch(v) } else commit()
                            }
                            3 -> pinch(v)
                        }
                    }
                }) {
                v.rev; val d = v.dens; val w = size.width; val h = size.height
                val sB = if (v.ps >= 0f) v.ps else startB; val eB = if (v.pe >= 0f) v.pe else len; val lB = if (v.pl >= 0f) v.pl else lsB
                // строки в единой визуальной системе с Audio Clip (светлая подложка #E4E4E4 в теме Live)
                for (ri in 0 until v.rows.size) {
                    val y = ri * v.rh - v.sy; if (y > h || y + v.rh < 0f) continue
                    val p = v.rows[ri]; val pc = p % 12
                    val rowCol = if (Pal.live) {
                        when {
                            pc == ui.keyRoot -> Color(0xFFD8DFEA)
                            v.inKey(p) -> Color(0xFFE6E6E6)
                            pc in BLACK -> Color(0xFFD2D2D2)
                            else -> Color(0xFFDFDFDF)
                        }
                    } else {
                        when {
                            pc == ui.keyRoot -> Pal.orange.copy(alpha = 0.22f)
                            v.inKey(p) -> Color(0xFF1D242E)
                            pc in BLACK -> Color(0xFF0E1217)
                            else -> Color(0xFF131820)
                        }
                    }
                    drawRect(rowCol, Offset(0f, y), Size(w, v.rh))
                    val sepCol = if (Pal.live) Color.Black.copy(alpha = if (pc == 0) 0.22f else 0.08f) else Color.White.copy(alpha = if (pc == 0) 0.16f else 0.05f)
                    drawLine(sepCol, Offset(0f, y + v.rh), Offset(w, y + v.rh), if (pc == 0) 1.2f else 0.8f)
                }
                // сетка: такты, четверти и доли выбранного шага ClipGrid
                var step = v.grid.coerceAtLeast(0.03125f)
                while (step * v.bw < 9f * d && step < 32f) step *= 2f
                var b = floor(v.sx / v.bw / step) * step
                while (b * v.bw - v.sx < w) {
                    val x = b * v.bw - v.sx; val bar = abs(b / 4f - round(b / 4f)) < 1e-3f; val beat = abs(b - round(b)) < 1e-3f
                    val lineCol = if (Pal.live) {
                        when {
                            bar -> Color(0xFF4A4A4A)
                            beat -> Color(0xFF8C8C8C)
                            else -> Color(0xFFB8B8B8)
                        }
                    } else {
                        when {
                            bar -> Pal.orange.copy(alpha = 0.72f)
                            beat -> Color.White.copy(alpha = 0.24f)
                            else -> Color.White.copy(alpha = 0.08f)
                        }
                    }
                    drawLine(lineCol, Offset(x, 0f), Offset(x, h), if (bar) 1.5f else if (beat) 1.1f else 0.8f); b += step
                }
                // затемнение вне региона Start..End и до Loop Start (первый проход)
                val xs = sB * v.bw - v.sx; val xe = eB * v.bw - v.sx; val xl = lB * v.bw - v.sx
                if (xs > 0f) drawRect(Color.Black.copy(alpha = 0.45f), Offset(0f, 0f), Size(min(w, xs), h))
                if (xe < w) drawRect(Color.Black.copy(alpha = 0.45f), Offset(max(0f, xe), 0f), Size(w - max(0f, xe), h))
                if (loopOn && xl > xs) drawRect(Color.White.copy(alpha = 0.06f), Offset(max(0f, xs), 0f), Size(max(0f, min(w, xl) - max(0f, xs)), h))
                drawLine(Pal.green, Offset(xs, 0f), Offset(xs, h), 2f); drawLine(Pal.red, Offset(xe, 0f), Offset(xe, h), 2f)
                if (loopOn && xl > xs + 1f) drawLine(Pal.blue, Offset(xl, 0f), Offset(xl, h), 2f)
                // ноты в стиле Ableton Live 11: цвет трека, внутренний индикатор Velocity и чёткая рамка
                val baseNoteCol = if (readOnly) Pal.green else Pal.trackColor(t.color)
                for ((ni, n) in notes.withIndex()) {
                    val ri = v.rowOf[n[2].toInt()]; if (ri < 0) continue
                    val nx = n[0] * v.bw - v.sx; val ny = ri * v.rh - v.sy + 1f; val nw = max(4f, n[1] * v.bw - 1f); val nh = max(2f, v.rh - 2f)
                    if (nx > w || nx + nw < 0f || ny > h || ny + v.rh < 0f) continue
                    val velNorm = (n[3] / 127f).coerceIn(0.15f, 1f)
                    val a = 0.45f + velNorm * 0.55f
                    drawRect(baseNoteCol.copy(alpha = a), Offset(nx, ny), Size(nw, nh))
                    if (nh >= 8f * d && nw >= 8f * d) {
                        drawRect(Color.Black.copy(alpha = 0.35f), Offset(nx + 2f, ny + nh - 3.5f * d), Size((nw - 4f).coerceAtLeast(1f) * velNorm, 2f * d))
                    }
                    drawRect(Color.Black.copy(alpha = 0.55f), Offset(nx, ny), Size(nw, nh), style = Stroke(1f))
                    if (!readOnly && nw > 10f * d) { val hw = min(5f * d, nw * 0.25f); drawRect(Color.White.copy(alpha = 0.28f), Offset(nx + nw - hw, ny + 1f), Size(hw, nh - 2f)) }
                    val prob = if (n.size > 4) n[4] else 100f
                    if (prob < 99.5f && nw > 6f * d) {
                        val ts = min(7f * d, min(nw * 0.45f, nh * 0.7f))
                        drawPath(androidx.compose.ui.graphics.Path().apply { moveTo(nx + nw, ny); lineTo(nx + nw - ts, ny); lineTo(nx + nw, ny + ts); close() }, Color.White.copy(alpha = 0.9f))
                    }
                    if (v.rh >= 12f * d && nw > 18f * d) { val cv = drawContext.canvas.nativeCanvas; cv.save(); cv.clipRect(nx, ny, nx + nw, ny + v.rh); cv.drawText(NOTE_NAMES[n[2].toInt() % 12] + (n[2].toInt() / 12 - 1), nx + 3f * d, ny + v.rh * 0.66f, noteLbl); cv.restore() }
                    if (ni in sel) drawRect(Color.White, Offset(nx, ny), Size(nw, nh), style = Stroke(2f))
                }
                v.lasso?.let { drawRect(Pal.blue.copy(alpha = 0.2f), it.topLeft, it.size); drawRect(Pal.blue, it.topLeft, it.size, style = Stroke(2f)) }
                if (ClipGrid.cursor >= 0f) { val cx = ClipGrid.cursor * v.bw - v.sx; if (cx in 0f..w) { drawLine(Color(0xFFFF5500), Offset(cx, 0f), Offset(cx, h), 2f); drawCircle(Color(0xFFFF5500), 4.5f * d, Offset(cx, 6f * d)) } }
                if (t.playing == s) { val pr = ui.prog(t.id); ui.frame; val x = (pr * len) * v.bw - v.sx; drawLine(Pal.red, Offset(x, 0f), Offset(x, h), 2f) }
            }
        }
        // ---- шторка Velocity (+ Velocity Range) и Probability (0..100%)
        if (laneMode > 0) Row(Modifier.fillMaxWidth().height(80.dp)) {
            Column(Modifier.width(46.dp).fillMaxHeight().background(Pal.panel).padding(2.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.SpaceEvenly) {
                Text(when (laneMode) { 1 -> "VEL"; 2 -> "PROB"; else -> listOf("BEND", "SLIDE", "PRESS")[exprMode] }, fontSize = 8.sp, color = when (laneMode) { 1 -> Pal.yellow; 2 -> Pal.blue; else -> Pal.green })
                if (!readOnly && laneMode == 1) {
                    val curVr = selOrAll().firstOrNull()?.let { if (notes[it].size > 5) notes[it][5].toInt() else 0 } ?: 0
                    Btn("±${curVr}", curVr > 0, Modifier.fillMaxWidth().height(22.dp), Pal.orange) {
                        val nextVr = when { curVr < 10 -> 12; curVr < 24 -> 25; curVr < 40 -> 40; else -> 0 }
                        for (k in selOrAll()) { val n = notes[k]; val ext = FloatArray(9) { idx -> if (idx < n.size) n[idx] else when (idx) { 4 -> 100f; 7, 8 -> 64f; else -> 0f } }; ext[5] = nextVr.toFloat(); notes[k] = ext }
                        commit()
                    }
                } else if (!readOnly && laneMode == 2) {
                    Btn("Rand", false, Modifier.fillMaxWidth().height(22.dp), Pal.blue) {
                        for (k in selOrAll()) { val n = notes[k]; val ext = FloatArray(9) { idx -> if (idx < n.size) n[idx] else when (idx) { 4 -> 100f; 7, 8 -> 64f; else -> 0f } }; ext[4] = (35 + kotlin.random.Random.nextInt(66)).toFloat(); notes[k] = ext }
                        commit()
                    }
                } else if (laneMode == 3) {
                    Btn(listOf("Bnd", "Sld", "Prs")[exprMode], true, Modifier.fillMaxWidth().height(20.dp), Pal.green) { exprMode = (exprMode + 1) % 3 }
                    if (!readOnly) Btn("Rst", false, Modifier.fillMaxWidth().height(20.dp)) {
                        for (k in selOrAll()) { val n = notes[k]; val ext = FloatArray(9) { idx -> if (idx < n.size) n[idx] else when (idx) { 4 -> 100f; 7, 8 -> 64f; else -> 0f } }; ext[6] = 0f; ext[7] = 64f; ext[8] = 64f; notes[k] = ext }
                        commit()
                    }
                }
            }
            Canvas(Modifier.weight(1f).fillMaxHeight().background(Pal.panel).pointerInput(notes, readOnly, laneMode) {
                if (readOnly) return@pointerInput
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false); val hh = size.height.toFloat(); val rad = 10f * v.dens
                    fun apply(x0: Float, x1: Float, y: Float) {
                        val frac = (1f - y / hh).coerceIn(0f, 1f)
                        val lo = min(x0, x1) - rad; val hi = max(x0, x1) + rad
                        for (k in notes.indices) {
                            if (sel.isNotEmpty() && k !in sel) continue
                            val n = notes[k]; val nx = n[0] * v.bw - v.sx
                            if (nx in lo..hi) {
                                val ext = FloatArray(9) { idx -> if (idx < n.size) n[idx] else when (idx) { 4 -> 100f; 7, 8 -> 64f; else -> 0f } }
                                when (laneMode) {
                                    1 -> ext[3] = (frac * 127f).roundToInt().coerceIn(1, 127).toFloat()
                                    2 -> ext[4] = (frac * 100f).roundToInt().coerceIn(0, 100).toFloat()
                                    else -> when (exprMode) {
                                        0 -> ext[6] = ((frac * 2f - 1f) * 24f).roundToInt().coerceIn(-24, 24).toFloat()
                                        1 -> ext[7] = (frac * 127f).roundToInt().coerceIn(0, 127).toFloat()
                                        else -> ext[8] = (frac * 127f).roundToInt().coerceIn(0, 127).toFloat()
                                    }
                                }
                                notes[k] = ext
                            }
                        }
                    }
                    var lx = down.position.x; apply(lx, lx, down.position.y); down.consume()
                    val r = track(down.id) { p -> apply(lx, p.x, p.y); lx = p.x }
                    commit(); if (r == 1) pinch(v)
                }
            }) {
                v.rev; val w = size.width; val h = size.height; val d = v.dens
                drawLine(Pal.line, Offset(0f, h / 2f), Offset(w, h / 2f), 1f)
                for ((ni, n) in notes.withIndex()) {
                    val x = n[0] * v.bw - v.sx; if (x < -6f || x > w + 6f) continue
                    val inSel = ni in sel
                    if (laneMode == 1) {
                        val vn = (n[3] / 127f).coerceIn(0f, 1f)
                        val vr = (if (n.size > 5) abs(n[5]) / 127f else 0f).coerceIn(0f, 1f)
                        val topY = h - 4f * d - vn * (h - 10f * d)
                        val col = if (inSel) Color.White else Pal.orange.copy(alpha = 0.45f + 0.55f * vn)
                        if (vr > 0.005f) {
                            val yLo = (topY + vr * (h - 10f * d)).coerceAtMost(h - 2f * d)
                            val yHi = (topY - vr * (h - 10f * d)).coerceAtLeast(2f * d)
                            drawRect(col.copy(alpha = 0.28f), Offset(x - 1.5f * d, yHi), Size(7f * d, (yLo - yHi).coerceAtLeast(2f)))
                        }
                        drawLine(col, Offset(x + 2f * d, h), Offset(x + 2f * d, topY), 2f * d)
                        drawCircle(col, 4f * d, Offset(x + 2f * d, topY))
                    } else if (laneMode == 2) {
                        val pn = ((if (n.size > 4) n[4] else 100f) / 100f).coerceIn(0f, 1f)
                        val topY = h - 4f * d - pn * (h - 10f * d)
                        val col = if (inSel) Color.White else Pal.blue.copy(alpha = 0.45f + 0.55f * pn)
                        drawLine(col, Offset(x + 2f * d, h), Offset(x + 2f * d, topY), 2f * d)
                        drawCircle(col, 4f * d, Offset(x + 2f * d, topY))
                    } else {
                        val raw = when (exprMode) {
                            0 -> ((if (n.size > 6) n[6] else 0f) / 24f).coerceIn(-1f, 1f) * 0.5f + 0.5f
                            1 -> ((if (n.size > 7) n[7] else 64f) / 127f).coerceIn(0f, 1f)
                            else -> ((if (n.size > 8) n[8] else 64f) / 127f).coerceIn(0f, 1f)
                        }
                        val topY = h - 4f * d - raw * (h - 10f * d)
                        val baseY = if (exprMode == 0) h / 2f else h
                        val col = if (inSel) Color.White else Pal.green.copy(alpha = 0.55f + 0.45f * abs(raw - 0.5f))
                        drawLine(col, Offset(x + 2f * d, baseY), Offset(x + 2f * d, topY), 2.2f * d)
                        drawCircle(col, 4f * d, Offset(x + 2f * d, topY))
                    }
                }
            }
        }
        // ---- мини-карта
        Row(Modifier.fillMaxWidth().height(22.dp)) {
            Spacer(Modifier.width(34.dp))
            Canvas(Modifier.weight(1f).fillMaxHeight().background(Pal.panel).pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false); val w = size.width.toFloat()
                    fun go(x: Float) { v.sx = x / w * v.span * v.bw - v.w / 2f; v.clamp() }
                    go(down.position.x); down.consume(); track(down.id) { p -> go(p.x) }
                }
            }) {
                v.rev; val w = size.width; val h = size.height; val sc = w / v.span
                drawRect(Color.Black.copy(alpha = 0.35f), Offset(0f, 0f), Size(len * sc, h))
                val lo = (HIGH - LOW).toFloat()
                for (n in notes) drawRect(Pal.orange, Offset(n[0] * sc, ((HIGH - 1 - n[2]).coerceIn(0f, lo) / lo) * (h - 2f)), Size(max(1.5f, n[1] * sc), 2f))
                drawRect(Color.White.copy(alpha = 0.18f), Offset(v.sx / v.bw * sc, 0f), Size(v.w / v.bw * sc, h)); drawRect(Color.White, Offset(v.sx / v.bw * sc, 0f), Size(v.w / v.bw * sc, h), style = Stroke(1.5f))
            }
        }
    }
}
