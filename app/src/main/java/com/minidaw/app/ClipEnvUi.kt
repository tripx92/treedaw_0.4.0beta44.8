package com.minidaw.app

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.*

/** Clip Envelopes: точка (доля клипа, значение, натяжение сегмента до следующей точки -1..1). */
class EnvPtUi(val beat: Float, val value: Float, val curve: Float = 0f)
/** target: 1 Transposition, 2 Clip Gain, 3 Track Vol, 4 Pan, 5 Send A, 6 Send B, 7 Instrument(param), 8 FX(slot, param). */
class EnvLaneUi(var target: Int, var slot: Int = 0, var param: Int = 0, var linked: Boolean = true, var loopLen: Float = 4f) {
    val pts = mutableStateListOf<EnvPtUi>()
    fun copy() = EnvLaneUi(target, slot, param, linked, loopLen).also { n -> pts.forEach { n.pts.add(EnvPtUi(it.beat, it.value, it.curve)) } }
}

private val ENV_BASE_TARGETS = listOf(1 to "Transposition", 2 to "Clip Gain", 3 to "Track Vol", 4 to "Track Pan", 5 to "Send A", 6 to "Send B")
private val envShapeNames = listOf("Shape", "Sine", "Tri", "Saw ↗", "Saw ↘", "Square", "Ramp ↗", "Ramp ↘", "Random")
private val envLoopPresets = listOf(0.25f to "1/4b", 0.5f to "1/2b", 1f to "1b", 2f to "2b", 4f to "4b", 8f to "8b", 16f to "16b")
private fun buildEnvTargets(t: TrackUi, clipType: Int = 1): List<Triple<Int, Int, String>> {
    val out = ArrayList<Triple<Int, Int, String>>()
    for ((tg, nm) in ENV_BASE_TARGETS) {
        if (clipType == 2 && tg == 2) continue
        val label = if (clipType == 2 && tg == 1) "Pitch / Transpose" else nm
        out.add(Triple(tg, 0, label))
    }
    if (t.isInst) out.add(Triple(7, 0, "Inst: ${Names.inst.getOrNull(t.instType) ?: "Synth"}"))
    for (sl in 0 until 32) {
        val ft = t.cfg[fxTypeIdx(sl)].toInt()
        if (ft >= 0) out.add(Triple(8, sl, "FX${sl + 1}: ${Names.fx.getOrNull(ft) ?: "FX"}"))
    }
    return out
}
private fun envParamNames(t: TrackUi, l: EnvLaneUi): List<String> = when (l.target) {
    7 -> Names.instParams.getOrNull(t.instType) ?: List(16) { "P${it + 1}" }
    8 -> { val ft = t.cfg[fxTypeIdx(l.slot.coerceIn(0, 31))].toInt(); Names.fxParams.getOrNull(ft)?.takeIf { it.isNotEmpty() } ?: List(8) { "P${it + 1}" } }
    else -> emptyList()
}
private fun range(target: Int): Pair<Float, Float> = when (target) { 1 -> -24f to 24f; 2 -> -24f to 24f; else -> -1f to 1f }
private fun unit(target: Int) = when (target) { 1 -> " st"; 2 -> " dB"; else -> "" }
private fun laneName(t: TrackUi, l: EnvLaneUi): String {
    val base = when (l.target) {
        in 1..6 -> ENV_BASE_TARGETS[l.target - 1].second
        7 -> "Inst"
        8 -> { val ft = t.cfg[fxTypeIdx(l.slot.coerceIn(0, 31))].toInt(); "FX${l.slot + 1} ${Names.fx.getOrNull(ft) ?: ""}".trim() }
        else -> "Env"
    }
    val pn = envParamNames(t, l).getOrNull(l.param)
    return if (pn != null) "$base: $pn" else if (l.target == 7 || l.target == 8) "$base P${l.param + 1}" else base
}

/** Упаковка в формат движка: [nLanes, {target, slot, param, linked, loopLen, nPts, {beat, value, curve}*}*]. */
fun packEnv(lanes: List<EnvLaneUi>): FloatArray {
    val ls = lanes.filter { it.pts.isNotEmpty() }.take(8)
    val out = ArrayList<Float>(); out.add(ls.size.toFloat())
    for (l in ls) {
        val p = l.pts.sortedBy { it.beat }.take(64)
        out.add(l.target.toFloat()); out.add(l.slot.toFloat()); out.add(l.param.toFloat()); out.add(if (l.linked) 1f else 0f); out.add(l.loopLen); out.add(p.size.toFloat())
        for (q in p) { out.add(q.beat); out.add(q.value); out.add(q.curve) }
    }
    return out.toFloatArray()
}
fun UiState.pushEnv(t: TrackUi, s: Int) { Native.clipEnvPut(t.id, s, packEnv(t.clips[s].env)) }

fun envToJson(lanes: List<EnvLaneUi>): JSONArray {
    val a = JSONArray()
    for (l in lanes) {
        val o = JSONObject(); o.put("target", l.target); o.put("slot", l.slot); o.put("param", l.param); o.put("linked", l.linked); o.put("loopLen", l.loopLen.toDouble())
        val p = JSONArray(); for (q in l.pts) p.put(JSONArray().put(q.beat.toDouble()).put(q.value.toDouble()).put(q.curve.toDouble())); o.put("pts", p); a.put(o)
    }
    return a
}
fun envFromJson(a: JSONArray?): List<EnvLaneUi> {
    val out = ArrayList<EnvLaneUi>(); if (a == null) return out
    for (i in 0 until min(8, a.length())) {
        val o = a.optJSONObject(i) ?: continue
        val l = EnvLaneUi(o.optInt("target", 1).coerceIn(1, 8), o.optInt("slot", 0).coerceIn(0, 31), o.optInt("param", 0).coerceIn(0, 15), o.optBoolean("linked", true), o.optDouble("loopLen", 4.0).toFloat())
        val p = o.optJSONArray("pts")
        if (p != null) for (j in 0 until min(64, p.length())) { val q = p.optJSONArray(j) ?: continue; l.pts.add(EnvPtUi(q.optDouble(0).toFloat(), q.optDouble(1).toFloat(), q.optDouble(2, 0.0).toFloat())) }
        out.add(l)
    }
    return out
}

object EnvUi { var open by mutableStateOf(false) }

/** Форма сегмента - зеркало cenv::shape из ClipEnv.h. */
private fun envShape(t: Float, k: Float): Float = if (k > 1e-4f) t.pow(1f + 3f * k) else if (k < -1e-4f) 1f - (1f - t).pow(1f - 3f * k) else t
private fun envAt(l: EnvLaneUi, x0: Float): Float {
    val p = l.pts.sortedBy { it.beat }; if (p.isEmpty()) return 0f
    val x = if (!l.linked && l.loopLen > 0.0625f) x0 % l.loopLen else x0
    if (x <= p.first().beat) return p.first().value; if (x >= p.last().beat) return p.last().value
    for (i in 1 until p.size) if (x <= p[i].beat) { val a = p[i - 1]; val b = p[i]; val d = b.beat - a.beat; return if (d < 1e-6f) b.value else a.value + (b.value - a.value) * envShape((x - a.beat) / d, a.curve) }
    return p.last().value
}

@Composable
fun ClipEnvEditor(ui: UiState, t: TrackUi, s: Int, clip: ClipUi) {
    val lanes = clip.env
    var cur by remember(t.id, s) { mutableIntStateOf(0) }
    var draw by remember { mutableStateOf(false) }
    val len = max(0.25f, clip.lenBeats)
    if (cur >= lanes.size) cur = max(0, lanes.size - 1)
    val lane = lanes.getOrNull(cur)
    Column(Modifier.fillMaxWidth().background(Pal.panel2).padding(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("∿", color = Pal.orange, fontSize = 16.sp)
            lanes.forEachIndexed { i, l -> Btn(laneName(t, l), i == cur, Modifier.widthIn(min = 84.dp).height(28.dp), Pal.orange) { cur = i } }
            if (lanes.size < 8) Btn("+ Lane", false, Modifier.width(64.dp).height(28.dp), Pal.green) {
                val l = EnvLaneUi(if (clip.type == 1 && lanes.none { it.target == 1 }) 1 else 2)
                l.pts.add(EnvPtUi(0f, 0f)); l.pts.add(EnvPtUi(len, 0f)); lanes.add(l); cur = lanes.lastIndex; ui.pushEnv(t, s)
            }
            if (lane != null) {
                Btn("Delete", false, Modifier.width(56.dp).height(28.dp), Pal.red) { lanes.removeAt(cur); ui.pushEnv(t, s) }
                Btn("Clear", false, Modifier.width(48.dp).height(28.dp)) { lane.pts.clear(); lane.pts.add(EnvPtUi(0f, 0f)); lane.pts.add(EnvPtUi(len, 0f)); ui.pushEnv(t, s) }
                Btn("✎ Draw", draw, Modifier.width(64.dp).height(28.dp), Pal.yellow) { draw = !draw }
                Btn(if (lane.linked) "Linked" else "Unlinked", lane.linked, Modifier.width(72.dp).height(28.dp), Pal.blue) { lane.linked = !lane.linked; if (!lane.linked && lane.loopLen <= 0.25f) lane.loopLen = len; lanes[cur] = lane.copy(); ui.pushEnv(t, s) }
                if (!lane.linked) {
                    val pIdx = envLoopPresets.indexOfFirst { abs(it.first - lane.loopLen) < 0.02f }.coerceAtLeast(0)
                    Chooser(envLoopPresets.map { it.second }, pIdx, { i -> lane.loopLen = envLoopPresets[i].first; lanes[cur] = lane.copy(); ui.pushEnv(t, s) }, Modifier.width(56.dp).height(28.dp))
                    Btn("÷2", false, Modifier.width(34.dp).height(28.dp)) { lane.loopLen = max(0.25f, lane.loopLen / 2f); lanes[cur] = lane.copy(); ui.pushEnv(t, s) }
                    Btn("×2", false, Modifier.width(34.dp).height(28.dp)) { lane.loopLen = min(64f, lane.loopLen * 2f); lanes[cur] = lane.copy(); ui.pushEnv(t, s) }
                    Text(String.format(java.util.Locale.US, "%.2f", lane.loopLen) + L(" дол.", " beats"), color = Pal.dim, fontSize = 10.sp)
                }
            }
        }
        if (lane != null) {
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                val tOpts = buildEnvTargets(t, clip.type)
                val tIdx = tOpts.indexOfFirst { it.first == lane.target && (lane.target != 8 || it.second == lane.slot) }.coerceAtLeast(0)
                Chooser(tOpts.map { it.third }, tIdx, { i -> val sel = tOpts.getOrNull(i); if (sel != null) { lane.target = sel.first; lane.slot = sel.second; if (lane.target < 7) lane.param = 0; lanes[cur] = lane.copy(); ui.pushEnv(t, s) } }, Modifier.width(136.dp).height(28.dp))
                if (lane.target == 7 || lane.target == 8) {
                    val pList = envParamNames(t, lane)
                    Chooser(pList, lane.param.coerceIn(0, max(0, pList.size - 1)), { lane.param = it; lanes[cur] = lane.copy(); ui.pushEnv(t, s) }, Modifier.width(116.dp).height(28.dp))
                }
                Chooser(envShapeNames, 0, { sh ->
                    if (sh > 0) {
                        val sp = if (lane.linked) len else max(0.25f, lane.loopLen)
                        val (rLo, rHi) = range(lane.target)
                        fun mv(u: Float) = rLo + u.coerceIn(0f, 1f) * (rHi - rLo)
                        lane.pts.clear()
                        val gen = when (sh) {
                            1 -> (0..16).map { k -> val f = k / 16f; EnvPtUi(f * sp, mv(0.5f - 0.5f * cos(f * 2.0 * Math.PI).toFloat())) }
                            2 -> listOf(EnvPtUi(0f, mv(0f)), EnvPtUi(sp * 0.5f, mv(1f)), EnvPtUi(sp, mv(0f)))
                            3 -> listOf(EnvPtUi(0f, mv(0f)), EnvPtUi(sp - 0.01f, mv(1f)), EnvPtUi(sp, mv(0f)))
                            4 -> listOf(EnvPtUi(0f, mv(1f)), EnvPtUi(sp - 0.01f, mv(0f)), EnvPtUi(sp, mv(1f)))
                            5 -> listOf(EnvPtUi(0f, mv(1f)), EnvPtUi(sp * 0.49f, mv(1f)), EnvPtUi(sp * 0.5f, mv(0f)), EnvPtUi(sp, mv(0f)))
                            6 -> listOf(EnvPtUi(0f, mv(0f), -0.45f), EnvPtUi(sp, mv(1f)))
                            7 -> listOf(EnvPtUi(0f, mv(1f), 0.45f), EnvPtUi(sp, mv(0f)))
                            else -> (0..8).flatMap { k -> val v = mv(kotlin.random.Random.nextFloat()); val b0 = k / 8f * sp; val b1 = (k + 1) / 8f * sp; if (k < 8) listOf(EnvPtUi(b0, v), EnvPtUi(max(b0 + 0.005f, b1 - 0.005f), v)) else listOf(EnvPtUi(sp, v)) }
                        }
                        lane.pts.addAll(gen); lanes[cur] = lane.copy(); ui.pushEnv(t, s)
                    }
                }, Modifier.width(74.dp).height(28.dp))
                Text(L("тап: точка · тап по точке / ПКМ: удалить · колесо над точкой: значение · тяните точку · тяните сегмент: изгиб", "tap: add point · tap a point / right-click: remove · wheel over a point: value · drag point · drag segment: bend"), color = Pal.dim, fontSize = 9.sp)
            }
            val (lo, hi) = range(lane.target)
            val selPts = remember(t.id, s, cur) { mutableStateListOf<Int>() }
            var hoverPt by remember(t.id, s, cur) { mutableIntStateOf(-1) }
            var hoverSeg by remember(t.id, s, cur) { mutableIntStateOf(-1) }
            var activePt by remember(t.id, s, cur) { mutableIntStateOf(-1) }
            var lasso by remember(t.id, s, cur) { mutableStateOf<Rect?>(null) }
            var rangeA by remember(t.id, s, cur) { mutableFloatStateOf(-1f) }
            var rangeB by remember(t.id, s, cur) { mutableFloatStateOf(-1f) }
            val ver = lanes.size + lane.pts.size + selPts.size + hoverPt + hoverSeg + activePt + lane.pts.sumOf { (it.beat * 1000.0 + it.value * 1000.0 + it.curve * 10000.0) }
            var cw by remember { mutableStateOf(1f) }; var chh by remember { mutableStateOf(1f) }
            fun nearPt(p: Offset, rad: Float): Int {
                var bi = -1; var bd = rad
                for ((i, q) in lane.pts.withIndex()) { val d = (Offset(q.beat / len * cw, (hi - q.value) / (hi - lo) * chh) - p).getDistance(); if (d < bd) { bd = d; bi = i } }
                return bi
            }
            fun segAt(p: Offset, tolY: Float): Int {
                val b = (p.x / cw * len).coerceIn(0f, len)
                if (abs(p.y - (hi - envAt(lane, b)) / (hi - lo) * chh) > tolY) return -1
                val sp = lane.pts.sortedBy { it.beat }
                for (i in 0 until sp.size - 1) if (b >= sp[i].beat && b <= sp[i + 1].beat) return lane.pts.indexOf(sp[i])
                return -1
            }
            Canvas(Modifier.fillMaxWidth().height(130.dp).background(Color(0xFF0E1014))
                .onSizeChanged { cw = max(1, it.width).toFloat(); chh = max(1, it.height).toFloat() }
                .mouseButtons(
                    onSecondary = { p -> val i = nearPt(p, 24f); if (i >= 0 && lane.pts.size > 1) { lane.pts.removeAt(i); selPts.clear(); ui.pushEnv(t, s) } },
                    hover = { p, _ -> val hp = nearPt(p, 20f); hoverPt = hp; hoverSeg = if (hp < 0) segAt(p, 16f) else -1
                        when { hp >= 0 -> Cursors.hand; hoverSeg >= 0 -> Cursors.resizeV; else -> null } },
                    onWheel = { dy, p ->
                        val targets = if (selPts.isNotEmpty()) selPts.toList() else nearPt(p, 24f).let { if (it >= 0) listOf(it) else emptyList() }
                        if (targets.isEmpty()) false else {
                            val k = if (MouseMods.shift || MouseMods.alt) 0.002f else 0.025f
                            for (i in targets) if (i in lane.pts.indices) { val q = lane.pts[i]; lane.pts[i] = EnvPtUi(q.beat, (q.value - dy * k * (hi - lo)).coerceIn(lo, hi), q.curve) }
                            ui.pushEnv(t, s); true
                        }
                    })
                .pointerInput(lane, len, draw) {
                    fun xB(x: Float) = (x / size.width.coerceAtLeast(1) * len).coerceIn(0f, len)
                    fun bX(b: Float) = b / len * size.width
                    fun yV(y: Float) = hi - (y / size.height) * (hi - lo)
                    fun vY(v: Float) = (hi - v) / (hi - lo) * size.height
                    fun snapX(b: Float) = if (ClipGrid.snap && !MouseMods.alt) (Math.round(b / ClipGrid.step()) * ClipGrid.step()).coerceIn(0f, len) else b
                    fun snapV(v: Float): Float { val c = v.coerceIn(lo, hi); return if (lane.target == 1 && ClipGrid.snap && !MouseMods.alt) Math.round(c).toFloat() else c }
                    fun nearest(p: Offset): Int { var bi = -1; var bd = 18.dp.toPx(); for ((i, q) in lane.pts.withIndex()) { val d = (Offset(bX(q.beat), vY(q.value)) - p).getDistance(); if (d < bd) { bd = d; bi = i } }; return bi }
                    detectTapGestures { p ->
                        val i = nearest(p)
                        if (i >= 0) {
                            if (MouseMods.shift) { if (i in selPts) selPts.remove(i) else selPts.add(i) }
                            else if (lane.pts.size > 1) { lane.pts.removeAt(i); selPts.clear(); ui.pushEnv(t, s) }
                        } else if (lane.pts.size < 64) {
                            val b = snapX(xB(p.x))
                            if (draw || abs(p.y - vY(envAt(lane, b))) <= 22.dp.toPx()) {
                                lane.pts.add(EnvPtUi(b, snapV(yV(p.y)))); selPts.clear(); selPts.add(lane.pts.lastIndex); rangeA = -1f; rangeB = -1f; ui.pushEnv(t, s)
                            } else { selPts.clear(); rangeA = -1f; rangeB = -1f }
                        }
                    }
                }
                .pointerInput(lane, len, draw) {
                    fun xB(x: Float) = (x / size.width.coerceAtLeast(1) * len).coerceIn(0f, len)
                    fun bX(b: Float) = b / len * size.width
                    fun yV(y: Float) = hi - (y / size.height) * (hi - lo)
                    fun vY(v: Float) = (hi - v) / (hi - lo) * size.height
                    fun snapX(b: Float) = if (ClipGrid.snap && !MouseMods.alt) (Math.round(b / ClipGrid.step()) * ClipGrid.step()).coerceIn(0f, len) else b
                    fun snapV(v: Float): Float { val c = v.coerceIn(lo, hi); return if (lane.target == 1 && ClipGrid.snap && !MouseMods.alt) Math.round(c).toFloat() else c }
                    var mode = 0; var idx = -1; var segA = -1; var segB = -1; var y0 = 0f; var x0 = 0f; var k0 = 0f; var vA0 = 0f; var vB0 = 0f
                    var origPts = emptyList<Pair<Int, EnvPtUi>>(); var rangeCreated = false
                    detectDragGestures(onDragStart = { p ->
                        mode = 0; idx = -1; segA = -1; segB = -1; rangeCreated = false; y0 = p.y; x0 = p.x
                        var bd = 18.dp.toPx()
                        for ((i, q) in lane.pts.withIndex()) { val d = (Offset(bX(q.beat), vY(q.value)) - p).getDistance(); if (d < bd) { bd = d; idx = i } }
                        if (idx >= 0) {
                            mode = 1; activePt = idx
                            if (idx !in selPts) { selPts.clear(); selPts.add(idx) }
                            origPts = selPts.mapNotNull { it.takeIf { it in lane.pts.indices }?.let { ix -> ix to lane.pts[ix] } }
                            return@detectDragGestures
                        }
                        val b = xB(p.x)
                        if (!draw && rangeA >= 0f && rangeB > rangeA + 1e-3f && b in rangeA..rangeB && abs(p.y - vY(envAt(lane, b))) <= 24.dp.toPx()) {
                            mode = 3; vA0 = envAt(lane, (rangeA + rangeB) * 0.5f); return@detectDragGestures
                        }
                        if (!draw && abs(p.y - vY(envAt(lane, b))) <= 18.dp.toPx()) {
                            val sp = lane.pts.sortedBy { it.beat }
                            for (i in 0 until sp.size - 1) if (b >= sp[i].beat && b <= sp[i + 1].beat) {
                                segA = lane.pts.indexOf(sp[i]); segB = lane.pts.indexOf(sp[i + 1])
                                k0 = sp[i].curve; vA0 = sp[i].value; vB0 = sp[i + 1].value; mode = 2; activePt = segA; break
                            }
                            if (mode == 2) return@detectDragGestures
                        }
                        if (draw) {
                            mode = 1
                            if (lane.pts.size < 64) { lane.pts.add(EnvPtUi(snapX(b), snapV(yV(p.y)))); idx = lane.pts.lastIndex; activePt = idx }
                        } else { mode = 4; selPts.clear(); rangeA = -1f; rangeB = -1f }
                    }, onDragEnd = { activePt = -1; lasso = null; ui.pushEnv(t, s) }, onDragCancel = { activePt = -1; lasso = null; ui.pushEnv(t, s) }) { ch, _ ->
                        ch.consume(); val p = ch.position
                        when (mode) {
                            1 -> if (idx in lane.pts.indices) {
                                if (draw) {
                                    val b = snapX(xB(p.x)); val ex = lane.pts.indexOfFirst { abs(it.beat - b) < 1e-4f }; val nv = snapV(yV(p.y))
                                    if (ex >= 0) { lane.pts[ex] = EnvPtUi(b, nv, lane.pts[ex].curve); idx = ex; activePt = ex }
                                    else if (lane.pts.size < 64) { lane.pts.add(EnvPtUi(b, nv)); idx = lane.pts.lastIndex; activePt = idx }
                                } else if (origPts.isNotEmpty()) {
                                    val anchor = origPts.firstOrNull { it.first == idx }?.second ?: origPts[0].second
                                    val db = snapX(xB(p.x)) - anchor.beat; val dv = snapV(yV(p.y)) - anchor.value
                                    for ((ix, o) in origPts) if (ix in lane.pts.indices) lane.pts[ix] = EnvPtUi((o.beat + db).coerceIn(0f, len), (o.value + dv).coerceIn(lo, hi), o.curve)
                                }
                            }
                            2 -> if (segA in lane.pts.indices && segB in lane.pts.indices) {
                                val qA = lane.pts[segA]; val qB = lane.pts[segB]
                                if (MouseMods.alt) {
                                    val up = (y0 - p.y) / size.height * 4f
                                    lane.pts[segA] = EnvPtUi(qA.beat, qA.value, (k0 + (if (qB.value >= qA.value) -up else up)).coerceIn(-1f, 1f))
                                } else {
                                    val dv = (y0 - p.y) / size.height * (hi - lo)
                                    lane.pts[segA] = EnvPtUi(qA.beat, snapV(vA0 + dv), qA.curve); lane.pts[segB] = EnvPtUi(qB.beat, snapV(vB0 + dv), qB.curve)
                                }
                            }
                            3 -> {
                                val nv = snapV(vA0 + (y0 - p.y) / size.height * (hi - lo))
                                val eps = min(0.01f, (rangeB - rangeA) * 0.1f)
                                if (!rangeCreated && lane.pts.size <= 60) {
                                    val vLeft = envAt(lane, rangeA); val vRight = envAt(lane, rangeB)
                                    lane.pts.removeAll { it.beat in (rangeA - eps)..(rangeB + eps) }
                                    lane.pts.add(EnvPtUi(rangeA, vLeft)); lane.pts.add(EnvPtUi(rangeA + eps, nv))
                                    lane.pts.add(EnvPtUi(rangeB - eps, nv)); lane.pts.add(EnvPtUi(rangeB, vRight))
                                    rangeCreated = true
                                } else for (i in lane.pts.indices) { val b = lane.pts[i].beat; if (b in (rangeA + eps * 0.5f)..(rangeB - eps * 0.5f)) lane.pts[i] = EnvPtUi(b, nv, lane.pts[i].curve) }
                            }
                            4 -> {
                                val rc = Rect(min(x0, p.x), min(y0, p.y), max(x0, p.x), max(y0, p.y)); lasso = rc
                                rangeA = snapX(xB(rc.left)); rangeB = snapX(xB(rc.right))
                                selPts.clear()
                                for ((i, q) in lane.pts.withIndex()) if (bX(q.beat) in rc.left..rc.right && vY(q.value) in rc.top..rc.bottom) selPts.add(i)
                            }
                        }
                    }
                }
            ) {
                @Suppress("UNUSED_VARIABLE") val rv = ver
                val w = size.width; val h = size.height
                fun vY(v: Float) = (hi - v) / (hi - lo) * h
                // сетка по долям клипа и нулевая линия
                val gs = ClipGrid.step(); var b = 0f
                while (b <= len + 1e-4f) { val x = b / len * w; val bar = abs(b % 4f) < 1e-4f; drawLine(if (bar) Color(0xFF4A505E) else Color(0xFF22262E), Offset(x, 0f), Offset(x, h), 1f); b += if (gs * w / len < 6f) 1f else gs }
                drawLine(Color(0xFF3A3F4A), Offset(0f, vY(0f)), Offset(w, vY(0f)), 1f)
                if (!lane.linked && lane.loopLen > 0.0625f) { if (lane.loopLen < len) drawRect(Color.Black.copy(alpha = 0.36f), Offset(lane.loopLen / len * w, 0f), androidx.compose.ui.geometry.Size((1f - lane.loopLen / len) * w, h)); var xb = lane.loopLen; while (xb < len) { drawLine(Pal.yellow.copy(alpha = 0.85f), Offset(xb / len * w, 0f), Offset(xb / len * w, h), 2f); xb += lane.loopLen } }
                val zeroY = vY(0f).coerceIn(0f, h)
                if (rangeA >= 0f && rangeB > rangeA + 1e-3f) {
                    val rx0 = rangeA / len * w; val rx1 = rangeB / len * w
                    drawRect(Pal.blue.copy(alpha = 0.16f), Offset(rx0, 0f), Size(rx1 - rx0, h))
                    drawLine(Pal.blue.copy(alpha = 0.7f), Offset(rx0, 0f), Offset(rx0, h), 1.5f)
                    drawLine(Pal.blue.copy(alpha = 0.7f), Offset(rx1, 0f), Offset(rx1, h), 1.5f)
                }
                val path = Path(); val fillPath = Path(); val n = 240
                fillPath.moveTo(0f, zeroY)
                for (i in 0..n) {
                    val x = i / n.toFloat() * len; val px = x / len * w; val y = vY(envAt(lane, x))
                    if (i == 0) path.moveTo(px, y) else path.lineTo(px, y)
                    fillPath.lineTo(px, y)
                }
                fillPath.lineTo(w, zeroY); fillPath.close()
                drawPath(fillPath, Pal.orange.copy(alpha = 0.22f))
                drawPath(path, Pal.orange, style = Stroke(2.4f))
                if (hoverSeg in lane.pts.indices) {
                    val sp = lane.pts.sortedBy { it.beat }
                    val si = sp.indexOf(lane.pts[hoverSeg])
                    if (si >= 0 && si + 1 < sp.size) {
                        val a = sp[si]; val b2 = sp[si + 1]; val segPath = Path()
                        for (k in 0..32) { val f = k / 32f; val bx = a.beat + (b2.beat - a.beat) * f; val vy = vY(envAt(lane, bx)); if (k == 0) segPath.moveTo(bx / len * w, vy) else segPath.lineTo(bx / len * w, vy) }
                        drawPath(segPath, Color.White.copy(alpha = 0.85f), style = Stroke(3.2f))
                    }
                }
                val tp = android.graphics.Paint().apply { isAntiAlias = true; textSize = 20f; color = android.graphics.Color.argb(220, 230, 230, 230) }
                for ((i, q) in lane.pts.withIndex()) {
                    val c = Offset(q.beat / len * w, vY(q.value))
                    val isSel = i in selPts; val isHot = (i == hoverPt || i == activePt)
                    drawCircle(Color.Black, if (isHot) 11f else 9f, c)
                    drawCircle(if (isSel) Pal.blue else Pal.orange, if (isHot) 8.5f else 6.5f, c)
                    if (isSel || isHot) drawCircle(Color.White, if (isHot) 9.5f else 7.5f, c, style = Stroke(1.8f))
                }
                val badgeIdx = when { activePt in lane.pts.indices -> activePt; hoverPt in lane.pts.indices -> hoverPt; else -> -1 }
                if (badgeIdx >= 0) {
                    val q = lane.pts[badgeIdx]
                    val lbl = if (lane.target == 1 || lane.target == 2) String.format(java.util.Locale.US, "%+.1f%s", q.value, unit(lane.target)) else String.format(java.util.Locale.US, "%+.2f", q.value)
                    val bx = (q.beat / len * w + 12f).coerceIn(4f, max(4f, w - 76f))
                    val by = (vY(q.value) - 10f).coerceIn(20f, max(20f, h - 8f))
                    drawRect(Color(0xE6141820), Offset(bx - 4f, by - 16f), Size(70f, 20f))
                    drawContext.canvas.nativeCanvas.drawText(lbl, bx, by, tp)
                }
                lasso?.let { drawRect(Pal.blue.copy(alpha = 0.2f), it.topLeft, it.size); drawRect(Pal.blue, it.topLeft, it.size, style = Stroke(1.8f)) }
                if (t.playing == s) {
                    ui.frame
                    val pr = ui.prog(t.id).coerceIn(0f, 1f)
                    val px = pr * w; val py = vY(envAt(lane, pr * len))
                    drawLine(Pal.red, Offset(px, 0f), Offset(px, h), 2f)
                    drawCircle(Pal.red, 5f, Offset(px, py))
                }
                drawContext.canvas.nativeCanvas.drawText(String.format(java.util.Locale.US, "%+.0f%s", hi, unit(lane.target)), 4f, 20f, tp)
                drawContext.canvas.nativeCanvas.drawText(String.format(java.util.Locale.US, "%+.0f%s", lo, unit(lane.target)), 4f, h - 6f, tp)
            }
        } else Text(L("Нет кривых. «+ Lane» создаёт огибающую; по умолчанию Clip → Transposition.", "No envelopes. “+ Lane” adds one; the default is Clip → Transposition."), color = Pal.dim, fontSize = 11.sp, modifier = Modifier.padding(6.dp))
    }
}
