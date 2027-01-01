package com.minidaw.app

import androidx.compose.foundation.gestures.*

import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Те же правила отображения, что и в движке (warpSrcBeat): клип-доля -> доля исходника. */
fun warpMap(markers: List<Pair<Float, Float>>, start: Float, cb: Float): Float {
    var pa = 0f; var pb = start
    for (m in markers.sortedBy { it.first }) {
        if (cb < m.first) { val d = m.first - pa; return if (d > 1e-6f) pb + (m.second - pb) * (cb - pa) / d else m.second }
        pa = m.first; pb = m.second
    }
    return pb + (cb - pa)
}

@Composable
fun ClipWarpView(ui: UiState) {
    val t = ui.selectedTrack; val s = ui.selScene
    var inspector by remember { mutableStateOf(true) }
    var tools by remember { mutableStateOf(false) }
    var sliceDlg by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().background(Pal.bg).padding(2.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        if (t == null || s < 0 || s >= ui.sceneCount) { Text("Select a clip in SESSION", color = Pal.dim, fontSize = 12.sp); return@Column }
        val clip = t.clips[s]
        Row(Modifier.fillMaxWidth().height(28.dp).background(Pal.panel2, RoundedCornerShape(3.dp)).padding(horizontal = 3.dp).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(3.dp), verticalAlignment = Alignment.CenterVertically) {
            Btn(if (inspector) "◀" else "▶", inspector, Modifier.width(24.dp).height(22.dp), Pal.orange) { inspector = !inspector }
            Box(Modifier.width(6.dp).height(14.dp).background(Pal.trackColor(t.color), RoundedCornerShape(1.dp)))
            Text("${t.id + 1} ${t.name} · ${if (clip.empty) "empty" else clip.name}", color = Pal.text, fontSize = 11.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold, maxLines = 1, softWrap = false)
            if (!clip.empty && clip.type == 1) Text("48kHz · ${String.format(java.util.Locale.US, "%.1f", clip.info[2])} BPM", color = Pal.dim, fontSize = 9.sp, maxLines = 1, softWrap = false)
            Btn(if (ui.playing) "■" else "▶", ui.playing, Modifier.width(28.dp).height(22.dp), Pal.green) { ui.togglePlay() }
            if (!clip.empty) {
                UndoRedoButtons(ui, 22)
                Chooser(ClipGrid.NAMES, ClipGrid.idx, { ClipGrid.idx = it }, Modifier.width(64.dp).height(22.dp))
                Btn("Snap", ClipGrid.snap, Modifier.width(42.dp).height(22.dp), Pal.orange) { ClipGrid.snap = !ClipGrid.snap }
                if (clip.type == 1) {
                    Btn("▼ WARP", ClipGrid.warpEdit, Modifier.width(58.dp).height(22.dp), Pal.yellow) { ClipGrid.warpEdit = !ClipGrid.warpEdit }
                    Btn("Crop", false, Modifier.width(42.dp).height(22.dp)) { ui.cropClip(t, s) }
                    Btn("Slice", false, Modifier.width(42.dp).height(22.dp), Pal.green) { sliceDlg = true }
                    Btn("Stems", false, Modifier.width(46.dp).height(22.dp), Pal.orange) { ui.splitStems(t, s) }
                }
                if (clip.type == 2 && clip.code.isNotEmpty()) Btn(L("Код ↗", "Code ↗"), false, Modifier.width(54.dp).height(22.dp), Pal.blue) { ui.tab = 4 }
                if (clip.type == 2 && clip.code.isEmpty() && clip.info[30] < 0.5f) Btn("→ Step", false, Modifier.width(48.dp).height(22.dp), Pal.blue) { ui.midiToSeq(t, s) }
                Btn(if (tools) "◀ Tools" else "Tools ▶", tools, Modifier.width(60.dp).height(22.dp), Pal.blue) { tools = !tools }
                Btn("Dup", false, Modifier.width(36.dp).height(22.dp)) { ui.duplicateClip(t, s) }
                Btn("Del", false, Modifier.width(34.dp).height(22.dp), Pal.red) { ui.deleteClip(t, s) }
            } else {
                Btn("Load audio…", false, Modifier.width(88.dp).height(22.dp)) { ui.requestLoad(t, s) }
                if (t.isInst) Btn("New MIDI", false, Modifier.width(70.dp).height(22.dp), Pal.green) { ui.newMidiClip(t, s) }
                if (t.isInst) Btn("New Step", false, Modifier.width(70.dp).height(22.dp), Pal.green) { ui.newStepSeqClip(t, s) }
            }
        }
        if (clip.empty) { SceneParams(ui, s); return@Column }
        if (sliceDlg && clip.type == 1) SliceToKitDialog(ui, t, s) { sliceDlg = false }
        if (EnvUi.open) ClipEnvEditor(ui, t, s, clip)
        Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            if (inspector) Live11Inspector(ui, t, s, clip, Modifier.fillMaxHeight().clipToBounds())
            if (tools) {
                Column(Modifier.width(196.dp).fillMaxHeight().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (clip.type == 1) { SamplerSection(ui, t, s, clip); AudioToMidiSection(ui, t, s) }
                    SceneParams(ui, s)
                }
            }
            if (clip.type == 2 && clip.info[30] > 0.5f) StepSeqEditor(ui, t, s, Modifier.weight(1f).fillMaxHeight())
            else if (clip.type == 2) PianoRoll(ui, t, s, false, Modifier.weight(1f).fillMaxHeight().clipToBounds())
            else if (clip.type == 1) WaveEditor(ui, t, s, clip, Modifier.weight(1f).fillMaxHeight().clipToBounds())
        }
    }
}

/** Ableton-style диалог Slice to New MIDI / Drum Kit Track. */
@Composable
private fun SliceToKitDialog(ui: UiState, t: TrackUi, s: Int, onClose: () -> Unit) {
    var sliceBy by remember { mutableIntStateOf(0) }   // 0 Transients, 1 Beat (1/4), 2 Eighth (1/8), 3 Sixteenth (1/16), 4 Equal Regions
    var regions by remember { mutableIntStateOf(16) }
    var sens by remember { mutableFloatStateOf(0.55f) }
    val modes = listOf(L("Транзиенты (Transients)", "Transients"), L("1/4 ноты (Beats)", "1/4 Note"), L("1/8 ноты (Eighths)", "1/8 Note"), L("1/16 ноты (Sixteenths)", "1/16 Note"), L("Равные доли (Regions)", "Equal Regions"))
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onClose,
        title = { Text(L("Нарезать в Drum Kit (Slice to MIDI)", "Slice to New MIDI Track"), fontSize = 14.sp, color = Pal.orange) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(L("Режим нарезки:", "Create one slice per:"), fontSize = 11.sp, color = Pal.dim)
                Chooser(modes, sliceBy, { sliceBy = it }, Modifier.fillMaxWidth())
                if (sliceBy == 0) {
                    ParamRow(L("Чувствительность", "Sensitivity"), sens, "${(sens * 100).roundToInt()}%", { sens = it }, Pal.green)
                } else if (sliceBy == 4) {
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(L("Слайсов:", "Slices:"), fontSize = 11.sp, color = Pal.dim, modifier = Modifier.width(64.dp))
                        for (cnt in intArrayOf(4, 8, 16, 32)) Btn("$cnt", regions == cnt, Modifier.weight(1f).height(26.dp), Pal.orange) { regions = cnt }
                    }
                }
                Text(L("Создаст новую MIDI-дорожку со сэмплером (C1 и выше) и готовым MIDI-клипом.", "Creates a new MIDI track with Sampler (C1+) and a matching MIDI clip."), fontSize = 10.sp, color = Pal.dim)
            }
        },
        confirmButton = {
            Btn("OK", true, Modifier.width(72.dp).height(22.dp), Pal.green) {
                ui.clipToSampler(t, s, 2, sliceBy, regions, sens)
                onClose()
            }
        },
        dismissButton = { Btn(L("Отмена", "Cancel"), false, Modifier.width(76.dp).height(22.dp)) { onClose() } }
    )
}

/** Обратное отображение: доля исходника -> доля клипа (по тем же Warp-маркерам). */
fun warpInv(markers: List<Pair<Float, Float>>, start: Float, sb: Float): Float {
    var pa = 0f; var pb = start
    for (m in markers.sortedBy { it.first }) {
        if (sb < m.second) { val d = m.second - pb; return if (abs(d) > 1e-6f) pa + (sb - pb) * (m.first - pa) / d else m.first }
        pa = m.first; pb = m.second
    }
    return pa + (sb - pb)
}

private val GREY = Color(0xFF9A9A9A)

/** warpMap без повторной сортировки: маркеры уже отсортированы (вызывается для каждого пикселя волны). */
private fun wmS(sorted: List<Pair<Float, Float>>, start: Float, cb: Float): Float {
    var pa = 0f; var pb = start
    for (m in sorted) {
        if (cb < m.first) { val d = m.first - pa; return if (d > 1e-6f) pb + (m.second - pb) * (cb - pa) / d else m.second }
        pa = m.first; pb = m.second
    }
    return pb + (cb - pa)
}

/** Шаг линий сетки (доли): самый мелкий, при котором линии не ближе 18 px - по этой же сетке привязываются маркеры и курсор. */
private fun gridStep(ppb: Float): Float {
    for (st in floatArrayOf(1f / 256, 1f / 128, 1f / 64, 1f / 32, 1f / 16, 1f / 8, 0.25f, 0.5f, 1f, 2f, 4f, 8f, 16f)) if (st * ppb >= 18f) return st
    return 32f
}
private fun fmtBeat(b: Float): String {
    val sixteenths = Math.round(max(0f, b) * 4f)
    val bar = sixteenths / 16 + 1
    val beat = (sixteenths % 16) / 4 + 1
    val sub = (sixteenths % 4) + 1
    return "$bar.$beat.$sub"
}
private val labelPaint = android.graphics.Paint().apply { isAntiAlias = true; textSize = 22f }

/** Контекст жестов: значения, меняющиеся при перерисовке, читаются через rememberUpdatedState, чтобы жест не прерывался. */
private class WaveCtx(val len: Float, val start: Float, val srcBeats: Float, val trBeats: List<Float>, val hitPx: Float, val rulerPx: Float, val loopSt: Float = -1f, val ls: Float = 0f, val le: Float = 0f, val isAudio: Boolean = true)

@Composable
private fun WaveEditor(ui: UiState, t: TrackUi, s: Int, clip: ClipUi, modifier: Modifier = Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
    val dens = LocalDensity.current
    var zoom by remember(t.id, s) { mutableFloatStateOf(1f) }          // 1..128
    var vs by remember(t.id, s) { mutableFloatStateOf(0f) }            // доля клипа у левого края окна
    var sel by remember(t.id, s) { mutableIntStateOf(-1) }
    var selB by remember(t.id, s) { mutableIntStateOf(0) }   // активная граница: 1 Start, 2 End, 3 Loop Start, 4 Loop End (кнопки ◀ ▶ двигают её)
    var cursor by remember(t.id, s) { mutableFloatStateOf(-1f) }       // курсор правки (доли клипа), -1 = нет
    SideEffect { ClipGrid.cursor = cursor }
    val len = max(0.25f, clip.lenBeats); val start = clip.info[4]; val srcBpm = max(20f, clip.info[2]); val frames = max(1, clip.frames)
    val srcFpb = 60f * 48000f / srcBpm
    val srcBeats = frames / srcFpb
    val loopOn = clip.info[17] > 0.5f; val loopSt = if (clip.type == 1 && loopOn && clip.info[17] > 0.5f) clip.info[22].coerceIn(0f, max(0f, len - 0.25f)) else -1f
    // Loop Brace: Loop Start .. Loop End внутри клипа (Loop End = 0 в движке = конец клипа)
    val lsB = if (clip.type == 1) clip.info[22].coerceIn(0f, max(0f, len - 0.25f)) else 0f
    val leB = if (clip.type == 1 && clip.info[25] > lsB + 0.25f && clip.info[25] < len - 1e-4f) clip.info[25] else len
    val trBeats = remember(t.id, s, clip.info[3], clip.info[2], ui.tick / 30) { val buf = FloatArray(64); val n = Native.getTransients(t.id, s, buf); List(n) { buf[it] / srcFpb } }
    val hitPx = with(dens) { 28.dp.toPx() }; val rulerPx = with(dens) { 44.dp.toPx() }   // двухъярусная линейка: верх 22 dp — Loop Brace, низ 22 dp — Start / End
    val ctx by rememberUpdatedState(WaveCtx(len, start, srcBeats, trBeats, hitPx, rulerPx, loopSt, lsB, leB, clip.type == 1))
    val tapT = remember { LongArray(1) { Long.MIN_VALUE / 2 } }; val tapX = remember { FloatArray(1) }   // время и x прошлого тапа (двойной тап)
    fun maxViewLen() = max(len * 2f, len + 16f)
    fun clampView() { vs = vs.coerceIn(0f, max(0f, maxViewLen() - len / zoom)) }
    LaunchedEffect(len, zoom) { clampView() }
    /** Как в Ableton: первый маркер сопровождается якорем в начале клипа (0 -> Start), а конец звука жёстко привязан к концу клипа (len -> srcEnd), чтобы сдвиг любого маркера не создавал хвост за End. */
    fun needsStartAnchor(newFirst: Float) = clip.type == 1 && newFirst > 0.016f && clip.markers.none { it.first < 0.016f }
    fun needsEndAnchor() = clip.type == 1 && clip.markers.none { it.first > len - 0.02f }
    fun anchorsNeeded(newFirst: Float) = (if (needsStartAnchor(newFirst)) 1 else 0) + (if (needsEndAnchor()) 1 else 0)
    fun ensureAnchor(newFirst: Float) {
        if (clip.type != 1) return
        if (needsEndAnchor()) { val endSrc = wmS(clip.markers.sortedBy { it.first }, start, len); clip.markers.add(len to endSrc) }   // конец исходника фиксируется ДО правки маркеров
        if (needsStartAnchor(newFirst)) clip.markers.add(0f to start)
        clip.markers.sortBy { it.first }
    }
    fun needsAnchor(newFirst: Float) = needsStartAnchor(newFirst)
    fun mkLo(i: Int) = clip.markers.getOrNull(i - 1)?.first?.plus(0.015625f) ?: 0f          // первый маркер может стоять ровно в 0
    fun mkHi(i: Int) = clip.markers.getOrNull(i + 1)?.first?.minus(0.015625f) ?: len        // последний - ровно в конце клипа
    fun nudgeBoundary(d: Float) {
        when (selB) {
            1 -> ui.setClip(t, s, Native.C_START, (start + d).coerceIn(0f, max(0f, srcBeats - 0.25f)))
            2 -> ui.setClipLen(t, s, max(0.25f, Math.round((len + d) * 16f) / 16f))
            3 -> ui.setClip(t, s, Native.C_LSTART, (lsB + d).coerceIn(0f, max(0f, leB - 0.25f)))
            4 -> { val v = (leB + d).coerceIn(lsB + 0.25f, len); ui.setClip(t, s, Native.C_LEND, if (v >= len - 1e-4f) 0f else v) }
        }
    }
    fun nudge(d: Float) {
        if (sel !in clip.markers.indices) { nudgeBoundary(d); return }
        val i = sel; if (i !in clip.markers.indices) return
        val m = clip.markers[i]; clip.markers[i] = (m.first + d).coerceIn(mkLo(i), max(mkLo(i), mkHi(i))) to m.second; ui.pushMarkers(t, s)
    }
    fun addMarkerAt(cbIn: Float) {
        val cb = cbIn.coerceIn(0f, len)
        if (clip.markers.any { abs(it.first - cb) < 0.0156f }) { sel = clip.markers.indexOfFirst { abs(it.first - cb) < 0.0156f }; return }
        if (clip.markers.size + 1 + anchorsNeeded(cb) > 64) { ui.message = L("Максимум 64 маркеров", "Maximum 64 markers"); return }
        ensureAnchor(cb)
        clip.markers.add(cb to wmS(clip.markers.sortedBy { it.first }, start, cb)); clip.markers.sortBy { it.first }
        sel = clip.markers.indexOfFirst { abs(it.first - cb) < 1e-4f }; ui.pushMarkers(t, s)
    }
    val ovWave = remember(t.id, s, frames) { FloatArray(256 * 2).also { Native.waveformRange(t.id, s, 0, frames, 256, it) } }
    Canvas(Modifier.fillMaxWidth().height(18.dp).background(Color(0xFF3A3A3A)).border(0.6.dp, Pal.line)
        .pointerInput(t.id, s, len) {
            detectTapGestures(
                onDoubleTap = { zoom = 1f; vs = 0f },
                onTap = { pos ->
                    val frac = (pos.x / size.width.toFloat().coerceAtLeast(1f)).coerceIn(0f, 1f)
                    val vlNow = len / zoom
                    vs = (frac * maxViewLen() - vlNow * 0.5f).coerceIn(0f, max(0f, maxViewLen() - vlNow))
                }
            )
        }
        .pointerInput(t.id, s, len) {
            var mode = 0; var sVs = 0f; var sEnd = len; var acc = 0f
            detectHorizontalDragGestures(
                onDragStart = { pos ->
                    val w = size.width.toFloat().coerceAtLeast(1f)
                    val vlNow = len / zoom
                    val x0 = (vs / len) * w; val x1 = ((vs + vlNow) / len) * w
                    val ed = 12.dp.toPx()
                    sVs = vs; sEnd = vs + vlNow; acc = 0f
                    mode = when {
                        abs(pos.x - x0) <= ed -> 1
                        abs(pos.x - x1) <= ed -> 2
                        pos.x in x0..x1 -> 0
                        else -> {
                            val c = (pos.x / w).coerceIn(0f, 1f) * len
                            sVs = (c - vlNow * 0.5f).coerceIn(0f, max(0f, len - vlNow))
                            sEnd = sVs + vlNow; vs = sVs; 0
                        }
                    }
                },
                onHorizontalDrag = { cg, dx ->
                    cg.consume(); acc += dx
                    val dB = (acc / size.width.toFloat().coerceAtLeast(1f)) * len
                    when (mode) {
                        1 -> { val nVs = (sVs + dB).coerceIn(0f, sEnd - len / 128f); val nVl = (sEnd - nVs).coerceAtLeast(len / 128f); zoom = (len / nVl).coerceIn(0.25f, 128f); vs = nVs }
                        2 -> { val nEnd = (sEnd + dB).coerceIn(sVs + len / 128f, len); val nVl = (nEnd - sVs).coerceAtLeast(len / 128f); zoom = (len / nVl).coerceIn(0.25f, 128f); vs = sVs.coerceIn(0f, max(0f, len - len / zoom)) }
                        else -> { val vlNow = len / zoom; vs = (sVs + dB).coerceIn(0f, max(0f, len - vlNow)) }
                    }
                }
            )
        }) {
        val w = size.width; val h = size.height; val midY = h * 0.5f
        for (i in 0 until 256) {
            val x = (i / 256f) * w; val bw = (w / 256f).coerceAtLeast(1f)
            val lo = ovWave[i * 2].coerceIn(-1f, 1f); val hi = ovWave[i * 2 + 1].coerceIn(-1f, 1f)
            drawRect(t.colorC.copy(alpha = 0.78f), Offset(x, midY - hi * midY * 0.85f), androidx.compose.ui.geometry.Size(bw, ((hi - lo) * midY * 0.85f).coerceAtLeast(1f)))
        }
        if (loopOn) drawRect(Pal.orange, Offset((lsB / len) * w, 0f), androidx.compose.ui.geometry.Size(((leB - lsB) / len) * w, 2.dp.toPx()))
        val vlNow = len / zoom; val vx0 = (vs / len) * w; val vx1 = ((vs + vlNow) / len) * w
        drawRect(Color.White.copy(alpha = 0.16f), Offset(vx0, 0f), androidx.compose.ui.geometry.Size((vx1 - vx0).coerceAtLeast(6f), h))
        drawRect(Color.White, Offset(vx0, 0f), androidx.compose.ui.geometry.Size((vx1 - vx0).coerceAtLeast(6f), h), style = androidx.compose.ui.graphics.drawscope.Stroke(1.3.dp.toPx()))
    }
    var ctxMenuOpen by remember(t.id, s) { mutableStateOf(false) }
    var ctxBeat by remember(t.id, s) { mutableFloatStateOf(0f) }
    BoxWithConstraints(Modifier.fillMaxWidth().weight(1f).heightIn(min = 56.dp).background(Pal.panel)) {
        val boxW = maxWidth
        Canvas(Modifier.fillMaxSize()
            .mouseButtons(
                onSecondary = { o ->
                    val W = with(dens) { boxW.toPx() }.coerceAtLeast(1f)
                    val ppbNow = W / (len / zoom)
                    val rawB = vs + o.x / ppbNow
                    val st = if (ClipGrid.snap) { val g = if (ClipGrid.idx != 0) ClipGrid.step() else min(gridStep(ppbNow), 0.25f); Math.round(rawB / g) * g } else rawB
                    ctxBeat = st.coerceIn(0f, len)
                    cursor = ctxBeat
                    ctxMenuOpen = true
                },
                onMiddleDrag = { d -> val W = with(dens) { boxW.toPx() }.coerceAtLeast(1f); vs -= d.x / (W / (len / zoom)); clampView() },
                onWheelX = { dx, _ -> vs += dx * (len / zoom) * 0.15f; clampView(); true },
                onWheel = { dy, pos ->
                    val W = with(dens) { boxW.toPx() }.coerceAtLeast(1f)
                    val oldPpb = W / (len / zoom)
                    if (MouseMods.shift) {
                        vs += dy * 0.5f; clampView()
                    } else {
                        val anchor = vs + pos.x / oldPpb
                        val zf = if (dy < 0f) 1.18f else 1f / 1.18f
                        zoom = (zoom * zf).coerceIn(0.25f, 128f)
                        val newPpb = W / (len / zoom)
                        vs = anchor - pos.x / newPpb
                        clampView()
                    }
                    true
                }
            )
            .pointerInput(t.id, s) {
            val slop = viewConfiguration.touchSlop; val longMs = viewConfiguration.longPressTimeoutMillis
            awaitEachGesture {
                val c0 = ctx
                val down = awaitFirstDown(requireUnconsumed = false)
                val W = size.width.toFloat()
                fun ppbNow(): Float = W / (ctx.len / zoom)
                fun xOf(b: Float): Float = (b - vs) * ppbNow()
                fun bOf(x: Float): Float = vs + x / ppbNow()
                fun snapB(b: Float): Float { if (!ClipGrid.snap) return b; val st = if (ClipGrid.idx != 0) ClipGrid.step() else min(gridStep(ppbNow()), 0.25f); return (Math.round(b / st) * st) }
                val warpActive = c0.isAudio && (ClipGrid.warpEdit || clip.info[8] > 0.5f)
                val ms0 = clip.markers.toList()
                fun nearMarker(x: Float): Int? { val i = ms0.indices.minByOrNull { abs(xOf(ms0[it].first) - x) } ?: return null; return if (abs(xOf(ms0[i].first) - x) < c0.hitPx / 2) i else null }
                val inRuler = down.position.y < c0.rulerPx
                var mi: Int? = if (inRuler || !warpActive) null else nearMarker(down.position.x)   // Warp-маркеры живут ниже линейки
                var createdFromTr = false
                if (mi != null && needsAnchor(clip.markers[mi].first) && clip.markers.size < 64) { clip.markers.add(0, 0f to start); mi += 1 }
                if (mi == null && !inRuler && warpActive) {
                    val sm = ms0.sortedBy { it.first }
                    val cand = c0.trBeats.map { it to warpInv(sm, c0.start, it) }.filter { it.second >= 0f && it.second <= c0.len }
                    val tb = cand.minByOrNull { abs(xOf(it.second) - down.position.x) }?.takeIf { abs(xOf(it.second) - down.position.x) < c0.hitPx / 2 }
                    if (tb != null && clip.markers.size + 1 + anchorsNeeded(tb.second) <= 64) {
                        ensureAnchor(tb.second)
                        clip.markers.add(tb.second to tb.first); clip.markers.sortBy { it.first }
                        mi = clip.markers.indexOfFirst { abs(it.first - tb.second) < 1e-4f }.takeIf { it >= 0 }
                        if (mi != null) { createdFromTr = true; ui.pushMarkers(t, s) }
                    }
                }
                val inBrace = inRuler && down.position.y < c0.rulerPx / 2f
                val xl = xOf(c0.ls); val xr = xOf(c0.le); val xs = xOf(c0.start); val hh = with(dens) { 22.dp.toPx() }; val px = down.position.x
                val mode = when {
                    mi != null -> 1
                    c0.isAudio && inBrace && abs(px - xl) <= hh && abs(px - xl) <= abs(px - xr) -> 4        // левый край скобки: Loop Start
                    c0.isAudio && inBrace && abs(px - xr) <= hh -> 5                                          // правый край: Loop End
                    c0.isAudio && inBrace && px > xl && px < xr -> 6                                          // середина: двигает всю петлю (+ Start если привязан)
                    inRuler && !inBrace && px in (xs - with(dens) { 14.dp.toPx() })..(xs + with(dens) { 30.dp.toPx() }) -> 2     // нижний ярус: флажок Start на реальной позиции
                    inRuler && !inBrace && px in (xOf(c0.len) - with(dens) { 30.dp.toPx() })..(xOf(c0.len) + with(dens) { 14.dp.toPx() }) -> 3   // нижний ярус: End
                    inRuler -> 7
                    else -> 0
                }
                val selAtDown = sel
                if (mi != null) { sel = mi; selB = 0 } else if (mode in 2..5) { selB = mode - 1; sel = -1 }
                val ppbDown = ppbNow(); val baseStart = c0.start; val baseLen = c0.len; val baseLs = max(0f, c0.ls); val baseLe = c0.le; val baseMarkers = clip.markers.toList()
                val baseMkPos = if (mi != null && mi in clip.markers.indices) clip.markers[mi] else (0f to 0f)
                var moved = false; var pinch = false; var longFired = false
                var lastT = down.uptimeMillis
                var ex = down.position.x; var lpx = down.position.x; var lpt = down.uptimeMillis   // «эффективный» x: медленное движение пальца идёт с коэффициентом 0.25 (Fine Drag)
                while (true) {
                    val left = longMs - (lastT - down.uptimeMillis)
                    val ev = if (!moved && !pinch && !longFired && (mode == 0 || mode == 1)) {
                        if (left <= 0L) null else withTimeoutOrNull(left) { awaitPointerEvent() }
                    } else awaitPointerEvent()
                    if (ev == null) {
                        longFired = true
                        if (!warpActive) continue
                        val cb = bOf(down.position.x); val i = clip.markers.indices.minByOrNull { abs(clip.markers[it].first - cb) }
                        if (i != null && abs(xOf(clip.markers[i].first) - down.position.x) < c0.hitPx / 2) { clip.markers.removeAt(i); sel = -1; ui.pushMarkers(t, s) }
                        continue
                    }
                    lastT = ev.changes.first().uptimeMillis
                    val pressed = ev.changes.count { it.pressed }
                    if (pressed == 0) {
                        if (!moved && !pinch && !longFired) {
                            val pos = down.position; val now = lastT; val cc = ctx
                            val dbl = now - tapT[0] < 320L && abs(pos.x - tapX[0]) < slop * 4f
                            tapT[0] = now; tapX[0] = pos.x
                            val ms = clip.markers.toList()
                            if (mode in 4..6) { if (dbl) { ui.setClip(t, s, Native.C_LOOP, if (clip.info[17] > 0.5f) 0f else 1f); tapT[0] = Long.MIN_VALUE / 2 } }
                            else if (mode == 7) {
                                cursor = snapB(bOf(pos.x)).coerceIn(0f, cc.len)
                                if (dbl) { ui.setClip(t, s, Native.C_START, cursor); Native.c(Native.OP_LAUNCH, t.id, s, 0); tapT[0] = Long.MIN_VALUE / 2 }
                            }
                            else if (mi != null) { if (!createdFromTr && dbl && mi in clip.markers.indices) { clip.markers.removeAt(mi); sel = -1; ui.pushMarkers(t, s); tapT[0] = Long.MIN_VALUE / 2 } else sel = mi }
                            else if (dbl) {
                                val cb = snapB(bOf(pos.x)).coerceIn(0f, cc.len)
                                if (c0.isAudio && ms.none { abs(xOf(it.first) - pos.x) < cc.hitPx / 2 }) { addMarkerAt(cb); tapT[0] = Long.MIN_VALUE / 2 }
                            } else { sel = -1; cursor = snapB(bOf(pos.x)).coerceIn(0f, cc.len) }
                        }
                        if (mode == 1 && moved) ui.pushMarkers(t, s)
                        ev.changes.forEach { it.consume() }
                        break
                    }
                    if (pressed >= 2) {          // щипок: масштаб вокруг центра пальцев + прокрутка
                        pinch = true
                        val zf = ev.calculateZoom(); val cen = ev.calculateCentroid(useCurrent = true); val prevCen = ev.calculateCentroid(useCurrent = false)
                        if (cen.isSpecified && prevCen.isSpecified) {
                            val old = ppbNow(); val anchor = vs + prevCen.x / old
                            if (zf != 1f) zoom = (zoom * zf).coerceIn(0.25f, 128f)
                            vs = anchor - cen.x / ppbNow(); clampView()
                        }
                        ev.changes.forEach { it.consume() }
                        continue
                    }
                    val ch = ev.changes.firstOrNull { it.pressed } ?: continue
                    if (!moved && (ch.position - down.position).getDistance() > slop) moved = true
                    run { val dxp = ch.position.x - lpx; val mul = if (MouseMods.shift && MouseMods.alt) 0.2f else 1f
                        if (moved) ex += dxp * mul else ex = ch.position.x; lpx = ch.position.x; lpt = ch.uptimeMillis }
                    if (moved || pinch) {
                        when {
                            pinch -> { vs -= ch.positionChange().x / ppbNow(); clampView() }
                            mode == 1 && mi != null && mi in clip.markers.indices -> {
                                if (MouseMods.shift) {
                                    val srcLo = clip.markers.getOrNull(mi - 1)?.second?.plus(0.01f) ?: 0f
                                    val srcHi = clip.markers.getOrNull(mi + 1)?.second?.minus(0.01f) ?: max(srcLo, c0.srcBeats)
                                    val dSrc = -(ex - down.position.x) / ppbDown
                                    clip.markers[mi] = baseMkPos.first to (baseMkPos.second + dSrc).coerceIn(srcLo, max(srcLo, srcHi))
                                    ui.pushMarkers(t, s)
                                } else {
                                    val lo = mkLo(mi); val hi = max(lo, mkHi(mi)); val raw = bOf(ex); val cb = if (MouseMods.alt) raw else snapB(raw)
                                    clip.markers[mi] = cb.coerceIn(lo, hi) to clip.markers[mi].second; ui.pushMarkers(t, s)
                                }
                            }
                            mode == 2 -> { val dx = (ex - down.position.x) / ppbDown; val v = snapB(baseStart + dx); ui.setClip(t, s, Native.C_START, v.coerceIn(0f, max(0f, ctx.le - 0.25f))) }
                            mode == 4 -> { val dx = (ex - down.position.x) / ppbDown; ui.setClip(t, s, Native.C_LSTART, snapB(baseLs + dx).coerceIn(0f, max(0f, baseLe - 0.25f))) }
                            mode == 5 -> { val dx = (ex - down.position.x) / ppbDown; val v = max(baseLs + 0.25f, snapB(baseLe + dx)); if (v > ctx.len + 1e-4f) { ui.setClipLen(t, s, v); ui.setClip(t, s, Native.C_LEND, 0f) } else ui.setClip(t, s, Native.C_LEND, if (v >= ctx.len - 1e-4f) 0f else v) }
                            mode == 6 -> {   // перенос петли целиком с синхронным сдвигом Start (как в Ableton Live 11)
                                val dx = (ex - down.position.x) / ppbDown; val span = baseLe - baseLs
                                val nl = snapB(baseLs + dx).coerceIn(0f, max(0f, ctx.len - span)); val ne = nl + span
                                val dLoop = nl - baseLs
                                if (abs(baseStart - baseLs) < 0.02f) ui.setClip(t, s, Native.C_START, (baseStart + dLoop).coerceIn(0f, max(0f, ne - 0.25f)))
                                ui.setClip(t, s, Native.C_LSTART, nl); ui.setClip(t, s, Native.C_LEND, if (ne >= ctx.len - 1e-4f) 0f else ne)
                            }
                            mode == 3 -> {
                                val rawNewLen = max(0.25f, snapB(baseLen + (ex - down.position.x) / ppbDown))
                                if (c0.isAudio && (ClipGrid.warpEdit || baseMarkers.isNotEmpty())) ui.stretchClipEnd(t, s, baseLen, baseMarkers, rawNewLen)
                                else ui.setClipLen(t, s, rawNewLen)
                                clampView()
                            }
                            mode == 7 -> {
                                val dch = ch.positionChange()
                                if (abs(dch.y) > 0.1f) {
                                    val anchor = vs + down.position.x / ppbNow()
                                    val zf = kotlin.math.exp((dch.y / 70f).toDouble()).toFloat()
                                    zoom = (zoom * zf).coerceIn(0.25f, 128f)
                                    vs = anchor - down.position.x / ppbNow()
                                }
                                vs -= dch.x / ppbNow()
                                clampView()
                            }
                            else -> { vs -= ch.positionChange().x / ppbNow(); clampView() }
                        }
                        ch.consume()
                    }
                }
            }
        }) {
            if (t.playing == s) ui.frame else ui.tick   // при воспроизведении - покадрово (плавный плейхед), иначе 30 Гц
            val W = size.width; val H = size.height; val top = rulerPx; val body = H - top - 6f; val mid = top + body / 2
            val vl = len / zoom; val ppb = W / vl
            val ms = clip.markers.toList().sortedBy { it.first }
            fun xOf(b: Float) = (b - vs) * ppb
            // детализация волны: берём диапазон кадров, видимый в окне (в единой шкале клипа 0..len)
            val fa = (min(wmS(ms, 0f, vs), wmS(ms, 0f, vs + vl)) * srcFpb).toInt().coerceIn(0, frames - 1)
            val fb = (max(wmS(ms, 0f, vs), wmS(ms, 0f, vs + vl)) * srcFpb).toInt().coerceIn(fa + 1, frames)
            val nb = min(4096, fb - fa).coerceAtLeast(1)
            val wave = ClipWaveCache.get(t.id, s, fa, fb, nb, frames)
            drawRect(Pal.panel2.copy(alpha = 0.55f), Offset(0f, 0f), androidx.compose.ui.geometry.Size(W, top))
            drawLine(Pal.line, Offset(0f, top / 2f), Offset(W, top / 2f), 1f)
            // светлая подложка активной области клипа 0..len (до сетки, чтобы линии сетки были видны поверх неё!)
            drawRect(Color(0xFFE4E4E4), Offset(max(0f, (0f - vs) * ppb), top), androidx.compose.ui.geometry.Size((min(W, (len - vs) * ppb) - max(0f, (0f - vs) * ppb)).coerceAtLeast(0f), H - 6f - top))
            // сетка и подписи поверх подложки (как в Ableton Live 11)
            val gs = ClipGrid.drawStep(ppb, gridStep(ppb)); val labelEvery = max(1, Math.ceil((54f / ppb / gs).toDouble()).toInt())
            var gi = Math.floor((vs / gs).toDouble()).toInt()
            while (gi * gs <= vs + vl + gs) {
                val b = gi * gs; val x = xOf(b)
                if (b >= -1e-4f) {
                    val bar = abs(b % 4f) < 1e-4f; val beat = abs(b - Math.round(b)) < 1e-4f
                    val lc = when {
                        bar -> Color(0xFF4A4A4A)
                        beat -> Color(0xFF8C8C8C)
                        else -> Color(0xFFB8B8B8)
                    }
                    drawLine(lc, Offset(x, top), Offset(x, H - 6f), if (bar) 1.4f else 1f)
                    if (gi % labelEvery == 0) { labelPaint.color = if (Pal.live) android.graphics.Color.argb(235, 18, 18, 18) else android.graphics.Color.argb(200, 230, 230, 230); drawContext.canvas.nativeCanvas.drawText(fmtBeat(b), x + 3f, top - 8f, labelPaint) }
                }
                gi++
            }
            // форма волны через Warp-маркеры
            var px = 0
            while (px < W.toInt()) {
                val s0 = wmS(ms, 0f, vs + px / ppb) * srcFpb; val s1 = wmS(ms, 0f, vs + (px + 1) / ppb) * srcFpb
                val b0 = (((min(s0, s1) - fa) / (fb - fa).toFloat()) * nb).toInt().coerceIn(0, nb - 1); val b1 = (((max(s0, s1) - fa) / (fb - fa).toFloat()) * nb).toInt().coerceIn(b0, nb - 1)
                val beatHere = vs + px / ppb
                val silentIntro = ms.isNotEmpty() && beatHere < ms[0].first - 1e-4f && ms[0].second <= 1e-5f
                if (beatHere >= 0f && beatHere <= len && !silentIntro) {
                    var mn = 1f; var mx = -1f; for (b in b0..min(b1, b0 + 24)) { mn = min(mn, wave[b * 2].coerceIn(-1f, 1f)); mx = max(mx, wave[b * 2 + 1].coerceIn(-1f, 1f)) }
                    if (mx >= mn) drawLine(Color.Black, Offset(px.toFloat(), mid - mx * body / 2 * 0.95f), Offset(px.toFloat(), mid - mn * body / 2 * 0.95f - 1f), 1f)
                }
                px++
            }
            // серые метки транзиентов
            for (tb in trBeats) {
                val cb = warpInv(ms, 0f, tb); if (cb < 0.001f || cb > len - 0.001f) continue
                if (ms.any { abs(it.first - cb) < 0.02f }) continue
                val xx = xOf(cb); if (xx < -8f || xx > W + 8f) continue
                drawLine(GREY.copy(alpha = 0.55f), Offset(xx, top + 2f), Offset(xx, H - 6f), 1.5f)
                val tw = hitPx * 0.32f; val tri = androidx.compose.ui.graphics.Path().apply { moveTo(xx - tw, top - 2f); lineTo(xx + tw, top - 2f); lineTo(xx, top + 14f); close() }; drawPath(tri, GREY.copy(alpha = 0.8f))
            }
            // жёлтые треугольники ▼ - закреплённые Warp-маркеры (с направляющей по всей высоте волны)
            for ((i, m) in clip.markers.toList().withIndex()) {
                val xx = xOf(m.first); if (xx < -hitPx || xx > W + hitPx) continue
                val tw = hitPx * 0.32f; val th = 16f
                drawLine(Pal.yellow, Offset(xx, top - 2f), Offset(xx, H - 6f), if (i == sel) 3f else 2f)
                val tri = androidx.compose.ui.graphics.Path().apply { moveTo(xx - tw, top - 2f); lineTo(xx + tw, top - 2f); lineTo(xx, top - 2f + th); close() }
                drawPath(tri, Pal.yellow)
                if (i == sel) {
                    drawPath(tri, Color.White, style = androidx.compose.ui.graphics.drawscope.Stroke(2.5f))
                    val prevM = ms.getOrNull(i - 1)
                    val segRatio = if (prevM != null && (m.first - prevM.first) > 1e-4f) (m.second - prevM.second) / (m.first - prevM.first) else if (m.first > 1e-4f) m.second / m.first else 1f
                    val segBpm = srcBpm * segRatio
                    val stretchPct = if (segRatio > 1e-4f) (100f / segRatio).roundToInt() else 100
                    labelPaint.color = android.graphics.Color.YELLOW
                    drawContext.canvas.nativeCanvas.drawText("${fmtBeat(m.first)} · ${String.format(java.util.Locale.US, "%.1f", segBpm)} BPM ($stretchPct%)", xx + 4f, top + th + 14f, labelPaint)
                }
            }
            // Затемнение неактивных областей: до min(start, lsB) и после leB (как в Ableton Live 11)
            val activeLeft = if (loopOn) min(start, lsB) else start
            if (activeLeft > 0.001f) {
                val ax = min(W, xOf(activeLeft)); val x0 = max(0f, xOf(0f))
                if (ax > x0) drawRect(Color.Black.copy(alpha = 0.32f), Offset(x0, top), androidx.compose.ui.geometry.Size(ax - x0, body + 6f))
            }
            if (loopSt >= 0f) {
                val lx = xOf(loopSt)
                if (lx > -hitPx && lx < W + hitPx) drawLine(Pal.blue, Offset(lx, top * 0.5f), Offset(lx, H - 6f), 2f)
            }
            if (clip.type == 1 && loopOn && leB < len - 1e-4f) { val rx = max(0f, xOf(leB)); val ex2 = min(W, xOf(len)); if (ex2 > rx) drawRect(Color.Black.copy(alpha = 0.32f), Offset(rx, top), androidx.compose.ui.geometry.Size(ex2 - rx, body + 6f)) }
            // Loop Brace (верхний ярус): сплошная полоса Loop Start..Loop End, ручки не уже 26 dp; серая, если Loop выключен
            if (clip.type == 1) {
                val bx0 = xOf(lsB); val bx1 = xOf(leB); val by0 = 3f; val bh = top / 2f - 6f; val hw = max(hitPx * 0.5f, 26f)
                val bc = if (loopOn) Pal.trackColor(t.color) else GREY
                drawRect(bc.copy(alpha = if (loopOn) 0.55f else 0.35f), Offset(bx0, by0), androidx.compose.ui.geometry.Size((bx1 - bx0).coerceAtLeast(2f), bh))
                drawRect(bc, Offset(bx0, by0), androidx.compose.ui.geometry.Size(min(hw, (bx1 - bx0) / 2f).coerceAtLeast(2f), bh))
                drawRect(bc, Offset(bx1 - min(hw, (bx1 - bx0) / 2f).coerceAtLeast(2f), by0), androidx.compose.ui.geometry.Size(min(hw, (bx1 - bx0) / 2f).coerceAtLeast(2f), bh))
                drawLine(Color.Black.copy(alpha = 0.7f), Offset(bx0 + 4f, by0 + 3f), Offset(bx0 + 4f, by0 + bh - 3f), 2f)
                drawLine(Color.Black.copy(alpha = 0.7f), Offset(bx1 - 4f, by0 + 3f), Offset(bx1 - 4f, by0 + bh - 3f), 2f)
            }
            // тонкая линия курсора в стиле Ableton Live (без красного флажка)
            if (cursor >= 0f) { val cx = xOf(cursor); if (cx in 0f..W) drawLine(Pal.text.copy(alpha = 0.45f), Offset(cx, top), Offset(cx, H - 6f), 1.2f) }
            // флажок Start на реальной позиции xOf(start) (оранжевый, как в Ableton Live 11) и End (справа)
            val sx = xOf(start); if (sx > -hitPx && sx < W + hitPx) {
                val fy = top / 2f + 2f; val fh = top / 2f - 4f
                drawLine(Pal.orange, Offset(sx, top / 2f), Offset(sx, H - 6f), 3f)
                drawPath(androidx.compose.ui.graphics.Path().apply { moveTo(sx, fy); lineTo(sx + hitPx * 0.6f, fy + fh / 2f); lineTo(sx, fy + fh); close() }, Pal.orange)
            }
            val ex = xOf(len); if (ex < W + hitPx) {   // End: треугольный флажок ◀ без наложения на цифры тактов
                val fw = hitPx * 0.6f; val fh = top / 2f - 4f; val fy = top / 2f + 2f
                drawPath(androidx.compose.ui.graphics.Path().apply { moveTo(ex, fy); lineTo(ex - fw, fy + fh / 2f); lineTo(ex, fy + fh); close() }, Pal.yellow)
                drawLine(Pal.yellow, Offset(ex - 1.5f, top / 2f), Offset(ex - 1.5f, H - 6f), 3f)
            }
            val pr = if (t.playing == s) ui.prog(t.id) else -1f
            if (pr >= 0f) { val x = xOf(pr * len); if (x in 0f..W) drawLine(Pal.red, Offset(x, top), Offset(x, H - 6f), 2f) }
            // мини-карта: какая часть клипа сейчас в окне
            drawRect(Pal.dim.copy(alpha = 0.25f), Offset(0f, H - 5f), androidx.compose.ui.geometry.Size(W, 5f))
            drawRect(Pal.orange.copy(alpha = 0.8f), Offset(vs / len * W, H - 5f), androidx.compose.ui.geometry.Size(W / zoom, 5f))
        }
        androidx.compose.material3.DropdownMenu(expanded = ctxMenuOpen, onDismissRequest = { ctxMenuOpen = false }) {
            androidx.compose.material3.DropdownMenuItem(text = { Text(L("Set 1.1.1 Here (${fmtBeat(ctxBeat)})", "Set 1.1.1 Here (${fmtBeat(ctxBeat)})"), fontSize = 12.sp) }, onClick = {
                ctxMenuOpen = false
                if (ctxBeat > 0.01f) { ui.trimStartAt(t, s, ctxBeat); ui.setClip(t, s, Native.C_START, 0f); ui.setClip(t, s, Native.C_LSTART, 0f) }
            })
            androidx.compose.material3.DropdownMenuItem(text = { Text(L("Старт клипа здесь (${fmtBeat(ctxBeat)})", "Start Clip Here (${fmtBeat(ctxBeat)})"), fontSize = 12.sp) }, onClick = {
                ctxMenuOpen = false; ui.setClip(t, s, Native.C_START, ctxBeat.coerceIn(0f, max(0f, leB - 0.25f)))
            })
            androidx.compose.material3.DropdownMenuItem(text = { Text(L("Запустить отсюда", "Play From Here"), fontSize = 12.sp) }, onClick = {
                ctxMenuOpen = false; ui.setClip(t, s, Native.C_START, ctxBeat.coerceIn(0f, max(0f, leB - 0.25f))); Native.c(Native.OP_LAUNCH, t.id, s, 0)
            })
            androidx.compose.material3.DropdownMenuItem(text = { Text(L("Начало петли здесь (Loop Start)", "Set Loop Start Here"), fontSize = 12.sp) }, onClick = {
                ctxMenuOpen = false; ui.setClip(t, s, Native.C_LSTART, ctxBeat.coerceIn(0f, max(0f, leB - 0.25f)))
            })
            androidx.compose.material3.DropdownMenuItem(text = { Text(L("Конец петли здесь (Loop End)", "Set Loop End Here"), fontSize = 12.sp) }, onClick = {
                ctxMenuOpen = false; val v = ctxBeat.coerceIn(lsB + 0.25f, len); ui.setClip(t, s, Native.C_LEND, if (v >= len - 1e-4f) 0f else v)
            })
            if (clip.type == 1) {
                androidx.compose.material3.DropdownMenuItem(text = { Text(L("Добавить Warp-маркер", "Insert Warp Marker"), fontSize = 12.sp) }, onClick = {
                    ctxMenuOpen = false; ClipGrid.warpEdit = true; addMarkerAt(ctxBeat)
                })
                if (sel in clip.markers.indices) {
                    androidx.compose.material3.DropdownMenuItem(text = { Text(L("Удалить выбранный маркер", "Delete Selected Marker"), fontSize = 12.sp, color = Pal.red) }, onClick = {
                        ctxMenuOpen = false; val i = sel; if (i in clip.markers.indices) { clip.markers.removeAt(i); sel = -1; ui.pushMarkers(t, s) }
                    })
                }
            }
            androidx.compose.material3.DropdownMenuItem(text = { Text(L("Обрезать клип (Crop)", "Crop Clip"), fontSize = 12.sp) }, onClick = {
                ctxMenuOpen = false; ui.cropClip(t, s)
            })
        }
    }
    // На компактном экране полоса маркеров открывается только в режиме WARP
    if (clip.type == 1 && ClipGrid.warpEdit) {
    val hasSel = sel in clip.markers.indices
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(3.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(
            if (hasSel) L("M${sel + 1}", "M${sel + 1}")
            else if (selB != 0) arrayOf("", "Start", "End", "Loop S", "Loop E")[selB]
            else if (cursor >= 0f) fmtBeat(cursor)
            else L("Маркеры:", "Markers:"),
            color = if (hasSel) Pal.yellow else if (selB != 0) Pal.green else Pal.dim,
            fontSize = 10.sp,
            modifier = Modifier.width(54.dp)
        )
        Btn(if (cursor >= 0f) "+ Marker" else "+ Anchor", false, Modifier.width(66.dp).height(24.dp), Pal.green) { addMarkerAt(if (cursor >= 0f) cursor else 0f) }
        val nSteps = floatArrayOf(0.0625f, 0.125f, 0.25f, 0.5f, 1f); val nNames = arrayOf("1/64", "1/32", "1/16", "1/8", "1/4")
        var nIdx by remember { mutableIntStateOf(2) }
        Btn("◀", false, Modifier.width(26.dp).height(24.dp)) { nudge(-nSteps[nIdx]) }
        Btn(nNames[nIdx], false, Modifier.width(38.dp).height(24.dp), Pal.blue) { nIdx = (nIdx + 1) % nSteps.size }
        Btn("▶", false, Modifier.width(26.dp).height(24.dp)) { nudge(nSteps[nIdx]) }
        Btn("Snap Tr", false, Modifier.width(50.dp).height(24.dp), Pal.yellow) {
            val i = sel; if (i in clip.markers.indices && trBeats.isNotEmpty()) { val m = clip.markers[i]; val tb = trBeats.minByOrNull { abs(it - m.second) }!!; clip.markers[i] = m.first to tb; ui.pushMarkers(t, s) }
        }
        Btn("+Tr", false, Modifier.width(34.dp).height(24.dp), Pal.green) {
            if (trBeats.isNotEmpty()) {
                ensureAnchor(0.05f)
                for (tb in trBeats) {
                    val cb = warpInv(clip.markers.sortedBy { it.first }, start, tb)
                    if (cb > 0.02f && cb < len - 0.02f && clip.markers.size < 64 && clip.markers.none { abs(it.first - cb) < 0.03f }) clip.markers.add(cb to tb)
                }
                clip.markers.sortBy { it.first }; ui.pushMarkers(t, s); ui.message = L("Маркеры расставлены по транзиентам", "Warp markers added from transients")
            }
        }
        Btn("Del", false, Modifier.width(32.dp).height(24.dp), Pal.red) { val i = sel; if (i in clip.markers.indices) { clip.markers.removeAt(i); sel = -1; ui.pushMarkers(t, s) } }
        Btn("Reset", false, Modifier.width(42.dp).height(24.dp), Pal.red) { clip.markers.clear(); sel = -1; ui.pushMarkers(t, s) }
        Box(Modifier.width(1.dp).height(18.dp).background(Pal.line))
        Btn("Set 1.1.1", false, Modifier.width(60.dp).height(24.dp), Pal.orange) { if (cursor > 0.01f) { ui.trimStartAt(t, s, cursor); ui.setClip(t, s, Native.C_START, 0f); cursor = -1f } else ui.message = L("Поставьте курсор на волну", "Click waveform to place cursor") }
        Btn("÷2", false, Modifier.width(28.dp).height(24.dp), Pal.orange) { ui.scaleClipLen(t, s, 0.5f) }
        Btn("×2", false, Modifier.width(28.dp).height(24.dp), Pal.orange) { ui.scaleClipLen(t, s, 2f) }
        Btn("Re-detect", false, Modifier.width(64.dp).height(24.dp)) { Native.detectTransients(t.id, s, 0.5f); ui.message = L("Транзиенты пересчитаны", "Transients re-detected") }
    }
    }
}

    }

@Composable
private fun SceneParams(ui: UiState, s: Int) {
    val act = ui.sceneFollowAct.getOrElse(s) { 0 }
    val actB = ui.sceneFollowActB.getOrElse(s) { 0 }
    val ch = ui.sceneFollowChance.getOrElse(s) { 100 }
    val bars = ui.sceneFollowBars.getOrElse(s) { 4 }
    Column(Modifier.fillMaxWidth().background(Pal.panel, RoundedCornerShape(3.dp)).border(0.6.dp, Pal.line, RoundedCornerShape(3.dp)).padding(5.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("SCENE ${s + 1} FOLLOW", color = Pal.blue, fontSize = 9.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
        Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
            Chooser(Names.actions, act, { ui.setSceneFollow(s, it, bars, actB, ch) }, Modifier.weight(1f))
            Chooser(Names.actions, actB, { ui.setSceneFollow(s, act, bars, it, ch) }, Modifier.weight(1f))
        }
        if (act > 0 || actB > 0) {
            Row(horizontalArrangement = Arrangement.spacedBy(3.dp), verticalAlignment = Alignment.CenterVertically) {
                LiveScrubBox("Chance", "$ch%", { d -> ui.setSceneFollow(s, act, bars, actB, (ch + d * 0.5f).roundToInt()) }, { ui.setSceneFollow(s, act, bars, actB, 100) }, Modifier.weight(1f))
                Text("Bars: $bars", fontSize = 9.sp, color = Pal.text)
                Btn("−", false, Modifier.width(24.dp).height(20.dp)) { ui.setSceneFollow(s, act, bars - 1, actB, ch) }
                Btn("+", false, Modifier.width(24.dp).height(20.dp)) { ui.setSceneFollow(s, act, bars + 1, actB, ch) }
            }
        }
    }
}

@Composable
private fun ClipParams(ui: UiState, t: TrackUi, s: Int, clip: ClipUi) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        ClipParamsRow(ui, t, s, clip)
        if (clip.type == 1) SamplerSection(ui, t, s, clip)
        if (clip.type == 1) AudioToMidiSection(ui, t, s)
    }
}

/** Режим сэмплера аудиоклипа (по механике Simpler): Classic / One-Shot / Slice и нарезка по транзиентам, сетке или регионам. */
@Composable
private fun SamplerSection(ui: UiState, t: TrackUi, s: Int, clip: ClipUi) {
    var playMode by remember { mutableIntStateOf(2) }
    var sliceBy by remember { mutableIntStateOf(0) }
    var sens by remember { mutableFloatStateOf(0.5f) }
    var regions by remember { mutableIntStateOf(8) }
    val sliceNames = listOf("Slice by: Transients", "Slice by: 1/4 beat", "Slice by: 1/8 beat", "Slice by: 1/16 beat", "Slice by: Regions")
    Column(Modifier.fillMaxWidth().background(Pal.panel).padding(6.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text("SAMPLER MODE", color = Pal.blue, fontSize = 10.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Chooser(listOf("Classic (keys, loop)", "One-Shot", "Slice (keys from C1)"), playMode, { playMode = it }, Modifier.weight(1f))
            if (playMode == 2) Chooser(sliceNames, sliceBy, { sliceBy = it }, Modifier.weight(1f))
        }
        if (playMode == 2 && sliceBy == 0) ParamRow("Sensitivity", sens, "${(sens * 100).toInt()}%", { sens = it }, Pal.blue)
        if (playMode == 2 && sliceBy == 4) ParamRow("Regions", (regions - 2) / 62f, "$regions", { regions = 2 + (it * 62f).roundToInt() }, Pal.blue)
        Btn("\u2192 Sampler track", false, Modifier.fillMaxWidth().height(26.dp), Pal.blue) { ui.clipToSampler(t, s, playMode, sliceBy, regions, sens) }
        Text("Creates a MIDI track with a Sampler that holds this clip. Slice mode also writes a MIDI clip with one note per slice (C1 and up), so the loop plays like the original and the slices can be rearranged.", fontSize = 9.sp, color = Pal.dim)
    }
}

private fun parseBeatInput(raw: String): Float? {
    val t = raw.trim().replace(',', '.')
    val parts = t.split('.')
    if (parts.size == 3) {
        val bar = parts[0].toIntOrNull() ?: return null
        val beat = parts[1].toIntOrNull() ?: return null
        val sub = parts[2].toIntOrNull() ?: return null
        return ((bar - 1) * 4f + (beat - 1) + (sub - 1) * 0.25f).coerceAtLeast(0f)
    }
    return t.toFloatOrNull()
}

@Composable
private fun LiveScrubBox(label: String, valueText: String, onDragStep: (Float) -> Unit, onReset: () -> Unit, modifier: Modifier = Modifier, accent: Color = Pal.orange, initEdit: String = "", onCommitText: ((String) -> Unit)? = null) {
    val hov = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    val hovered by hov.collectIsHoveredAsState()
    val step by rememberUpdatedState(onDragStep)
    var editing by remember { mutableStateOf(false) }
    var draft by remember { mutableStateOf("") }
    if (editing && onCommitText != null) {
        LiveDialog(label, { editing = false }, width = 240.dp, actions = {
            Btn(L("Отмена", "Cancel"), false, Modifier.width(64.dp).height(26.dp)) { editing = false }
            Btn("OK", true, Modifier.width(54.dp).height(26.dp), accent) { onCommitText(draft); editing = false }
        }) {
            androidx.compose.material3.OutlinedTextField(value = draft, onValueChange = { draft = it }, singleLine = true, textStyle = androidx.compose.ui.text.TextStyle(fontSize = 13.sp, color = Pal.text), modifier = Modifier.fillMaxWidth())
        }
    }
    Column(modifier.heightIn(min = 36.dp).clip(RoundedCornerShape(3.dp))
        .background(if (hovered) Color(0xFF3A3F47) else Pal.panel2, RoundedCornerShape(3.dp)).border(0.8.dp, if (hovered) accent else Pal.line, RoundedCornerShape(3.dp))
        .hoverable(hov).pointerHoverIcon(Cursors.hand)
        .mouseButtons(onMiddleClick = { onReset() }, onWheel = { dy, _ -> step(-dy * 6f * (if (MouseMods.shift) 0.2f else 1f)); true })
        .pointerInput(label, onCommitText) { detectTapGestures(onTap = { if (onCommitText != null) { draft = initEdit.ifEmpty { valueText }; editing = true } }, onDoubleTap = { onReset() }) }
        .pointerInput(label) { detectDragGestures { ch: androidx.compose.ui.input.pointer.PointerInputChange, drag: androidx.compose.ui.geometry.Offset -> ch.consume(); step((-drag.y + drag.x * 0.5f) * (if (MouseMods.shift) 0.2f else 1f)) } }
        .padding(horizontal = 4.dp, vertical = 3.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        Text(label, fontSize = 9.sp, color = Pal.dim, maxLines = 1, softWrap = false, overflow = androidx.compose.ui.text.style.TextOverflow.Visible)
        Text(valueText, fontSize = 12.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold, color = Pal.text, maxLines = 1, softWrap = false, overflow = androidx.compose.ui.text.style.TextOverflow.Visible)
    }
}

@Composable
private fun ClipParamsRow(ui: UiState, t: TrackUi, s: Int, clip: ClipUi) {
    val i = clip.info
    fun g(p: Int) = i[CLIP_IDX[p] ?: 0]
    val stV = g(Native.C_START); val lenV = g(Native.C_LEN); val lsV = g(Native.C_LSTART); val loopOn = g(Native.C_LOOP) > 0.5f
    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Column(Modifier.fillMaxWidth().background(Pal.panel, RoundedCornerShape(3.dp)).border(0.6.dp, Pal.line, RoundedCornerShape(3.dp)).padding(5.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                Text("CLIP", color = Pal.orange, fontSize = 9.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold, modifier = Modifier.weight(1f))
                Btn("Loop", loopOn, Modifier.width(42.dp).height(20.dp), Pal.orange) { ui.setClip(t, s, Native.C_LOOP, if (loopOn) 0f else 1f) }
                Btn("÷2", false, Modifier.width(26.dp).height(20.dp)) { ui.scaleClipLen(t, s, 0.5f) }
                Btn("×2", false, Modifier.width(26.dp).height(20.dp)) { ui.scaleClipLen(t, s, 2f) }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                for (b in intArrayOf(1, 2, 4, 8, 16)) Btn("${b}B", abs(lenV - b * 4f) < 0.01f, Modifier.weight(1f).height(20.dp), Pal.orange) { ui.setClipLen(t, s, b * 4f) }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                LiveScrubBox("Start", fmtBeat(stV), { d ->
                    val nv = (stV + d * 0.04f).coerceAtLeast(0f)
                    if (clip.type == 1) ui.setClip(t, s, Native.C_START, nv) else ui.setMidiRegion(t, s, nv, nv + lenV, nv + lsV)
                }, { if (clip.type == 1) ui.setClip(t, s, Native.C_START, 0f) else ui.setMidiRegion(t, s, 0f, lenV, lsV) }, Modifier.weight(1f), initEdit = fmtBeat(stV)) { tx ->
                    parseBeatInput(tx)?.let { nv -> if (clip.type == 1) ui.setClip(t, s, Native.C_START, nv) else ui.setMidiRegion(t, s, nv, nv + lenV, nv + lsV) }
                }
                LiveScrubBox("Position", fmtBeat(lsV), { d ->
                    val nv = (lsV + d * 0.04f).coerceIn(0f, max(0f, lenV - 0.25f))
                    ui.setClip(t, s, Native.C_LSTART, nv)
                }, { ui.setClip(t, s, Native.C_LSTART, 0f) }, Modifier.weight(1f), initEdit = fmtBeat(lsV)) { tx ->
                    parseBeatInput(tx)?.let { nv -> ui.setClip(t, s, Native.C_LSTART, nv.coerceIn(0f, max(0f, lenV - 0.25f))) }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                LiveScrubBox("End", fmtBeat(stV + lenV), { d -> ui.setClipLen(t, s, (lenV + d * 0.05f).coerceIn(0.25f, 128f)) }, { ui.setClipLen(t, s, 4f) }, Modifier.weight(1f), initEdit = fmtBeat(stV + lenV)) { tx ->
                    parseBeatInput(tx)?.let { ev -> ui.setClipLen(t, s, (ev - stV).coerceIn(0.25f, 128f)) }
                }
                LiveScrubBox("Length", fmtBeat(lenV), { d -> ui.setClipLen(t, s, (lenV + d * 0.05f).coerceIn(0.25f, 128f)) }, { ui.setClipLen(t, s, 4f) }, Modifier.weight(1f), initEdit = fmtBeat(lenV)) { tx ->
                    parseBeatInput(tx)?.let { lv -> ui.setClipLen(t, s, lv.coerceIn(0.25f, 128f)) }
                }
            }
        }
        if (clip.type == 1) {
            val wmode = g(Native.C_WARP).toInt(); val bpmV = g(Native.C_BPM); val rev = g(Native.C_REVERSE) > 0.5f
            Column(Modifier.fillMaxWidth().background(Pal.panel, RoundedCornerShape(3.dp)).border(0.6.dp, Pal.line, RoundedCornerShape(3.dp)).padding(5.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text("SAMPLE", color = Pal.orange, fontSize = 9.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold, modifier = Modifier.weight(1f))
                    Btn("Warp", wmode > 0, Modifier.width(44.dp).height(20.dp), Pal.orange) { ui.setClip(t, s, Native.C_WARP, if (wmode > 0) 0f else 2f) }
                    Btn("Rev", rev, Modifier.width(34.dp).height(20.dp), Pal.blue) { ui.setClip(t, s, Native.C_REVERSE, if (rev) 0f else 1f) }
                }
                Chooser(Names.warp, wmode, { ui.setClip(t, s, Native.C_WARP, it.toFloat()); if (it == 2 || it == 5 || it == 6) Native.detectTransients(t.id, s, 0.5f) }, Modifier.fillMaxWidth())
                WarpModeControls(ui, t, s, wmode, { g(it) }, false)
                Row(horizontalArrangement = Arrangement.spacedBy(3.dp), verticalAlignment = Alignment.CenterVertically) {
                    LiveScrubBox("Seg. BPM", String.format(java.util.Locale.US, "%.2f", bpmV), { d -> ui.setClip(t, s, Native.C_BPM, (bpmV + d * 0.25f).coerceIn(20f, 420f)) }, { ui.setClip(t, s, Native.C_BPM, ui.bpm) }, Modifier.weight(1f), initEdit = String.format(java.util.Locale.US, "%.2f", bpmV)) { tx -> tx.trim().replace(',', '.').toFloatOrNull()?.let { ui.setClip(t, s, Native.C_BPM, it.coerceIn(20f, 420f)) } }
                    Btn("÷2", false, Modifier.width(28.dp).height(28.dp)) { ui.setClip(t, s, Native.C_BPM, (bpmV / 2f).coerceIn(20f, 420f)) }
                    Btn("×2", false, Modifier.width(28.dp).height(28.dp)) { ui.setClip(t, s, Native.C_BPM, (bpmV * 2f).coerceIn(20f, 420f)) }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                    val tr = g(Native.C_TRANSPOSE); val dt = g(Native.C_DETUNE); val gn = g(Native.C_GAIN)
                    LiveScrubBox("Pitch", String.format("%+.0f st", tr), { d -> ui.setClip(t, s, Native.C_TRANSPOSE, (tr + d * 0.15f).roundToInt().coerceIn(-24, 24).toFloat()) }, { ui.setClip(t, s, Native.C_TRANSPOSE, 0f) }, Modifier.weight(1f), initEdit = tr.roundToInt().toString()) { tx -> tx.trim().replace(',', '.').toFloatOrNull()?.let { ui.setClip(t, s, Native.C_TRANSPOSE, it.roundToInt().coerceIn(-24, 24).toFloat()) } }
                    LiveScrubBox("Detune", String.format("%+.0f ct", dt), { d -> ui.setClip(t, s, Native.C_DETUNE, (dt + d * 0.5f).roundToInt().coerceIn(-50, 50).toFloat()) }, { ui.setClip(t, s, Native.C_DETUNE, 0f) }, Modifier.weight(1f), initEdit = dt.roundToInt().toString()) { tx -> tx.trim().replace(',', '.').toFloatOrNull()?.let { ui.setClip(t, s, Native.C_DETUNE, it.roundToInt().coerceIn(-50, 50).toFloat()) } }
                    LiveScrubBox("Gain", String.format("%+.1f dB", gn), { d -> ui.setClip(t, s, Native.C_GAIN, (gn + d * 0.15f).coerceIn(-24f, 12f)) }, { ui.setClip(t, s, Native.C_GAIN, 0f) }, Modifier.weight(1f), initEdit = String.format(java.util.Locale.US, "%.1f", gn)) { tx -> tx.trim().replace(',', '.').toFloatOrNull()?.let { ui.setClip(t, s, Native.C_GAIN, it.coerceIn(-24f, 12f)) } }
                }
            }
        } else {
            Column(Modifier.fillMaxWidth().background(Pal.panel, RoundedCornerShape(3.dp)).border(0.6.dp, Pal.line, RoundedCornerShape(3.dp)).padding(5.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("NOTES", color = Pal.orange, fontSize = 9.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
                Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                    val tr = g(Native.C_TRANSPOSE); val gn = g(Native.C_GAIN)
                    LiveScrubBox("Transpose", String.format("%+.0f st", tr), { d -> ui.setClip(t, s, Native.C_TRANSPOSE, (tr + d * 0.15f).roundToInt().coerceIn(-24, 24).toFloat()) }, { ui.setClip(t, s, Native.C_TRANSPOSE, 0f) }, Modifier.weight(1f), initEdit = tr.roundToInt().toString()) { tx -> tx.trim().replace(',', '.').toFloatOrNull()?.let { ui.setClip(t, s, Native.C_TRANSPOSE, it.roundToInt().coerceIn(-24, 24).toFloat()) } }
                    LiveScrubBox("Velocity", String.format("%+.1f dB", gn), { d -> ui.setClip(t, s, Native.C_GAIN, (gn + d * 0.15f).coerceIn(-24f, 12f)) }, { ui.setClip(t, s, Native.C_GAIN, 0f) }, Modifier.weight(1f), initEdit = String.format(java.util.Locale.US, "%.1f", gn)) { tx -> tx.trim().replace(',', '.').toFloatOrNull()?.let { ui.setClip(t, s, Native.C_GAIN, it.coerceIn(-24f, 12f)) } }
                }
            }
        }
    }
}

@Composable
private fun WarpModeControls(ui: UiState, t: TrackUi, s: Int, wmode: Int, g: (Int) -> Float, compact: Boolean) {
    val h = if (compact) 22.dp else 26.dp
    when (wmode) {
        2 -> {
            val bm = g(Native.C_BMODE).toInt().coerceIn(0, 2); val be = g(Native.C_BENV)
            Row(horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.CenterVertically) {
                Chooser(listOf("Off", "Fwd", "P-Png"), bm, { ui.setClip(t, s, Native.C_BMODE, it.toFloat()) }, Modifier.weight(1f).height(h))
                LiveScrubBox(if (compact) "" else "Env", "${be.roundToInt()}%", { d -> ui.setClip(t, s, Native.C_BENV, (be + d * 0.5f).coerceIn(0f, 100f)) }, { ui.setClip(t, s, Native.C_BENV, 100f) }, Modifier.weight(1f))
                Btn("⚡", false, Modifier.width(22.dp).height(h), Pal.orange) { Native.detectTransients(t.id, s, 0.5f) }
            }
        }
        3 -> {
            val fm = g(Native.C_FORM); val ms = 12f + (fm / 100f) * 88f
            LiveScrubBox(if (compact) "Grn" else "Grain Size", String.format(java.util.Locale.US, "%.0f ms", ms), { d -> ui.setClip(t, s, Native.C_FORM, (fm + d * 0.5f).coerceIn(0f, 100f)) }, { ui.setClip(t, s, Native.C_FORM, 30f) }, Modifier.fillMaxWidth())
        }
        4 -> {
            val fm = g(Native.C_FORM); val pe = g(Native.C_PENV); val ms = 10f + (fm / 100f) * 240f
            Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                LiveScrubBox(if (compact) "Grn" else "Grain", String.format(java.util.Locale.US, "%.0fms", ms), { d -> ui.setClip(t, s, Native.C_FORM, (fm + d * 0.5f).coerceIn(0f, 100f)) }, { ui.setClip(t, s, Native.C_FORM, 30f) }, Modifier.weight(1f))
                LiveScrubBox("Flux", "${pe.roundToInt()}%", { d -> ui.setClip(t, s, Native.C_PENV, (pe + d * 0.5f).coerceIn(0f, 100f)) }, { ui.setClip(t, s, Native.C_PENV, 50f) }, Modifier.weight(1f))
            }
        }
        6 -> {
            val fm = g(Native.C_FORM); val pe = g(Native.C_PENV)
            Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                LiveScrubBox(if (compact) "Form" else "Formants", "${fm.roundToInt()}%", { d -> ui.setClip(t, s, Native.C_FORM, (fm + d * 0.5f).coerceIn(0f, 100f)) }, { ui.setClip(t, s, Native.C_FORM, 100f) }, Modifier.weight(1f))
                LiveScrubBox("Env", "${pe.roundToInt()}%", { d -> ui.setClip(t, s, Native.C_PENV, (pe + d * 0.5f).coerceIn(0f, 100f)) }, { ui.setClip(t, s, Native.C_PENV, 50f) }, Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun AudioToMidiSection(ui: UiState, t: TrackUi, s: Int) {
    var mode by remember { mutableIntStateOf(0) }
    var sens by remember { mutableFloatStateOf(0.5f) }
    var gridIdx by remember { mutableIntStateOf(3) }
    var snap by remember { mutableStateOf(true) }
    Column(Modifier.fillMaxWidth().background(Pal.panel).padding(6.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text("AUDIO \u2192 MIDI", color = Pal.green, fontSize = 10.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Chooser(listOf("Melody (pitch)", "Drums (Kick/Snare/Hat)"), mode, { mode = it }, Modifier.weight(1f))
            Chooser(listOf("Off", "1/64", "1/32", "1/16", "1/8", "1/4"), gridIdx, { gridIdx = it }, Modifier.weight(1f))
        }
        ParamRow("Sensitivity", sens, "${(sens * 100).toInt()}%", { sens = it }, Pal.green)
        if (mode == 0) Btn("Snap to project key", snap, Modifier.fillMaxWidth().height(24.dp), Pal.green) { snap = !snap }
        Btn("\u2192 MIDI track", false, Modifier.fillMaxWidth().height(26.dp), Pal.green) { ui.audioToMidi(t, s, mode == 1, sens, gridIdx, snap) }
        Text(L("Мелодия: определяет высоту тона и длительность нот (одна нота за раз), притягивает к тональности проекта. Ударные: Kick 36, Snare 38, Hi-Hat 42 по атакам и спектру.", "Melody: detects pitch and note length (one note at a time) and can snap to the project key. Drums: Kick 36, Snare 38, Hi-Hat 42 from attacks and spectrum."), fontSize = 9.sp, color = Pal.dim)
    }
}


/** Компактная полоса свойств клипа в раскладке Live 11: блоки Clip / Sample / Gain-Pitch в одну строку над волной. */
@Composable
private fun LiveClipStrip(ui: UiState, t: TrackUi, s: Int, clip: ClipUi) {
    val i = clip.info
    fun g(p: Int) = i[CLIP_IDX[p] ?: 0]
    fun f2(v: Float) = String.format(java.util.Locale.US, "%.2f", v)
    val wmode = g(Native.C_WARP).toInt()
    val loopOn = g(Native.C_LOOP) > 0.5f
    val lenV = g(Native.C_LEN); val lsV = g(Native.C_LSTART); val stV = g(Native.C_START); val bpmV = g(Native.C_BPM)
    @Composable fun Box3(title: String, content: @Composable RowScope.() -> Unit) {
        Column(Modifier.background(Pal.panel, RoundedCornerShape(3.dp)).padding(horizontal = 6.dp, vertical = 3.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, color = Pal.dim, fontSize = 9.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically, content = content)
        }
    }
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.Top) {
        Box3("Clip") {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("Start", color = Pal.dim, fontSize = 9.sp)
                BbsField(lsV, false, Modifier.width(78.dp).height(22.dp)) { ui.setClip(t, s, Native.C_LSTART, min(it, max(0f, lenV - 0.25f))) }
            }
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("Length", color = Pal.dim, fontSize = 9.sp)
                BbsField(lenV, true, Modifier.width(78.dp).height(22.dp)) { ui.setClipLen(t, s, min(it, ui.clipMaxLen(t, s))) }
            }
            if (clip.type == 1) Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("Offset", color = Pal.dim, fontSize = 9.sp)
                BbsField(stV, true, Modifier.width(78.dp).height(22.dp)) { ui.setClip(t, s, Native.C_START, it) }
            }
            Btn("Loop", loopOn, Modifier.width(44.dp).height(24.dp), Pal.orange) { ui.setClip(t, s, Native.C_LOOP, if (loopOn) 0f else 1f) }
            if (clip.type == 1) Btn("Rev", g(Native.C_REVERSE) > 0.5f, Modifier.width(36.dp).height(24.dp)) { ui.setClip(t, s, Native.C_REVERSE, if (g(Native.C_REVERSE) > 0.5f) 0f else 1f) }
        }
        if (clip.type == 1) Box3("Sample") {
            Btn("Warp", wmode != 0, Modifier.width(48.dp).height(24.dp), Pal.orange) { ui.setClip(t, s, Native.C_WARP, if (wmode != 0) 0f else 2f) }
            Chooser(Names.warp, wmode, { ui.setClip(t, s, Native.C_WARP, it.toFloat()) }, Modifier.width(104.dp).height(24.dp))
            LiveScrubBox("BPM", f2(bpmV), { d -> ui.setClip(t, s, Native.C_BPM, (bpmV + d * 0.25f).coerceIn(20f, 420f)) }, { ui.setClip(t, s, Native.C_BPM, ui.bpm) }, Modifier.width(64.dp), initEdit = f2(bpmV)) { tx -> tx.trim().replace(',', '.').toFloatOrNull()?.let { ui.setClip(t, s, Native.C_BPM, it.coerceIn(20f, 420f)) } }
            Btn(":2", false, Modifier.width(28.dp).height(24.dp)) { ui.setClip(t, s, Native.C_BPM, (bpmV / 2f).coerceIn(20f, 420f)) }
            Btn("\u00d72", false, Modifier.width(28.dp).height(24.dp)) { ui.setClip(t, s, Native.C_BPM, (bpmV * 2f).coerceIn(20f, 420f)) }
        }
        Box3(if (clip.type == 2) "Velocity / Transpose" else "Gain / Pitch") {
            val gv = g(Native.C_GAIN); val pv = g(Native.C_TRANSPOSE)
            LiveScrubBox(if (clip.type == 2) "Vel" else "Gain", String.format(java.util.Locale.US, "%+.1f dB", gv), { d -> ui.setClip(t, s, Native.C_GAIN, (gv + d * 0.15f).coerceIn(-24f, 12f)) }, { ui.setClip(t, s, Native.C_GAIN, 0f) }, Modifier.width(68.dp), initEdit = String.format(java.util.Locale.US, "%.1f", gv)) { tx -> tx.trim().replace(',', '.').toFloatOrNull()?.let { ui.setClip(t, s, Native.C_GAIN, it.coerceIn(-24f, 12f)) } }
            LiveScrubBox("Pitch", String.format(java.util.Locale.US, "%+.0f st", pv), { d -> ui.setClip(t, s, Native.C_TRANSPOSE, (pv + d * 0.15f).roundToInt().coerceIn(-48, 48).toFloat()) }, { ui.setClip(t, s, Native.C_TRANSPOSE, 0f) }, Modifier.width(56.dp), initEdit = pv.roundToInt().toString()) { tx -> tx.trim().replace(',', '.').toFloatOrNull()?.let { ui.setClip(t, s, Native.C_TRANSPOSE, it.roundToInt().coerceIn(-48, 48).toFloat()) } }
        }
    }
}


/** Live-раскладка для низкой панели: блоки Clip / Sample / Pitch в одну строку над волной, без прокрутки. */
@Composable
private fun ClipParamsStrip(ui: UiState, t: TrackUi, s: Int, clip: ClipUi) {
    val i = clip.info
    fun g(p: Int) = i[CLIP_IDX[p] ?: 0]
    val stV = g(Native.C_START); val lenV = g(Native.C_LEN); val lsV = g(Native.C_LSTART); val loopOn = g(Native.C_LOOP) > 0.5f
    val tr = g(Native.C_TRANSPOSE); val dt = g(Native.C_DETUNE); val gn = g(Native.C_GAIN)
    val audio = clip.type == 1
    @Composable fun Panel(title: String, w: Dp, content: @Composable ColumnScope.() -> Unit) {
        Column(Modifier.width(w).background(Pal.panel, RoundedCornerShape(3.dp)).border(0.6.dp, Pal.line, RoundedCornerShape(3.dp)).padding(horizontal = 5.dp, vertical = 3.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(title, color = Pal.orange, fontSize = 9.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
            content()
        }
    }
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        Panel("CLIP", 340.dp) {
            Row(horizontalArrangement = Arrangement.spacedBy(3.dp), verticalAlignment = Alignment.CenterVertically) {
                LiveScrubBox("Start", fmtBeat(stV), { d ->
                    val nv = (stV + d * 0.04f).coerceAtLeast(0f)
                    if (audio) ui.setClip(t, s, Native.C_START, nv) else ui.setMidiRegion(t, s, nv, nv + lenV, nv + lsV)
                }, { if (audio) ui.setClip(t, s, Native.C_START, 0f) else ui.setMidiRegion(t, s, 0f, lenV, lsV) }, Modifier.width(62.dp))
                LiveScrubBox("Position", fmtBeat(lsV), { d -> ui.setClip(t, s, Native.C_LSTART, (lsV + d * 0.04f).coerceIn(0f, max(0f, lenV - 0.25f))) }, { ui.setClip(t, s, Native.C_LSTART, 0f) }, Modifier.width(62.dp))
                LiveScrubBox("End", fmtBeat(stV + lenV), { d -> ui.setClipLen(t, s, (lenV + d * 0.05f).coerceIn(0.25f, 128f)) }, { ui.setClipLen(t, s, 4f) }, Modifier.width(62.dp))
                LiveScrubBox("Length", fmtBeat(lenV), { d -> ui.setClipLen(t, s, (lenV + d * 0.05f).coerceIn(0.25f, 128f)) }, { ui.setClipLen(t, s, 4f) }, Modifier.width(62.dp))
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Btn("Loop", loopOn, Modifier.width(44.dp).height(17.dp), Pal.orange) { ui.setClip(t, s, Native.C_LOOP, if (loopOn) 0f else 1f) }
                    Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                        Btn("÷2", false, Modifier.width(21.dp).height(17.dp)) { ui.scaleClipLen(t, s, 0.5f) }
                        Btn("×2", false, Modifier.width(21.dp).height(17.dp)) { ui.scaleClipLen(t, s, 2f) }
                    }
                }
            }
        }
        if (audio) {
            val wmode = g(Native.C_WARP).toInt(); val bpmV = g(Native.C_BPM); val rev = g(Native.C_REVERSE) > 0.5f
            Panel("SAMPLE", 250.dp) {
                Row(horizontalArrangement = Arrangement.spacedBy(3.dp), verticalAlignment = Alignment.CenterVertically) {
                    Btn("Warp", wmode > 0, Modifier.width(44.dp).height(24.dp), Pal.orange) { ui.setClip(t, s, Native.C_WARP, if (wmode > 0) 0f else 2f) }
                    Btn("Rev", rev, Modifier.width(34.dp).height(24.dp), Pal.blue) { ui.setClip(t, s, Native.C_REVERSE, if (rev) 0f else 1f) }
                    Chooser(Names.warp, wmode, { ui.setClip(t, s, Native.C_WARP, it.toFloat()); if (it == 2 || it == 5 || it == 6) Native.detectTransients(t.id, s, 0.5f) }, Modifier.weight(1f).height(24.dp))
                }
                Row(horizontalArrangement = Arrangement.spacedBy(3.dp), verticalAlignment = Alignment.CenterVertically) {
                    LiveScrubBox("Seg. BPM", String.format(java.util.Locale.US, "%.2f", bpmV), { d -> ui.setClip(t, s, Native.C_BPM, (bpmV + d * 0.25f).coerceIn(20f, 420f)) }, { ui.setClip(t, s, Native.C_BPM, ui.bpm) }, Modifier.weight(1f))
                    Btn("÷2", false, Modifier.width(30.dp).height(30.dp)) { ui.setClip(t, s, Native.C_BPM, (bpmV / 2f).coerceIn(20f, 420f)) }
                    Btn("×2", false, Modifier.width(30.dp).height(30.dp)) { ui.setClip(t, s, Native.C_BPM, (bpmV * 2f).coerceIn(20f, 420f)) }
                }
            }
        }
        Panel(if (audio) "PITCH / GAIN" else "NOTES", if (audio) 214.dp else 150.dp) {
            Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                LiveScrubBox(if (audio) "Pitch" else "Transpose", String.format("%+.0f st", tr), { d -> ui.setClip(t, s, Native.C_TRANSPOSE, (tr + d * 0.15f).roundToInt().coerceIn(-24, 24).toFloat()) }, { ui.setClip(t, s, Native.C_TRANSPOSE, 0f) }, Modifier.weight(1f))
                if (audio) LiveScrubBox("Detune", String.format("%+.0f ct", dt), { d -> ui.setClip(t, s, Native.C_DETUNE, (dt + d * 0.5f).roundToInt().coerceIn(-50, 50).toFloat()) }, { ui.setClip(t, s, Native.C_DETUNE, 0f) }, Modifier.weight(1f))
                LiveScrubBox(if (audio) "Gain" else "Velocity", String.format("%+.1f dB", gn), { d -> ui.setClip(t, s, Native.C_GAIN, (gn + d * 0.15f).coerceIn(-24f, 12f)) }, { ui.setClip(t, s, Native.C_GAIN, 0f) }, Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun Live11Inspector(ui: UiState, t: TrackUi, s: Int, clip: ClipUi, modifier: Modifier = Modifier) {
    val i = clip.info; fun g(p: Int) = i[CLIP_IDX[p] ?: 0]
    val stV = g(Native.C_START); val lenV = g(Native.C_LEN); val lsV = g(Native.C_LSTART); val loopOn = g(Native.C_LOOP) > 0.5f
    val tr = g(Native.C_TRANSPOSE); val dt = g(Native.C_DETUNE); val gn = g(Native.C_GAIN); val audio = clip.type == 1
    fun currentHere(): Float {
        val pr = if (t.playing == s) ui.prog(t.id) else -1f
        return if (ClipGrid.cursor >= 0f) ClipGrid.cursor else if (pr >= 0f) pr * max(0.25f, clip.lenBeats) else -1f
    }
    @Composable fun MiniSet(en: Boolean, onSet: (Float) -> Unit) {
        Box(Modifier.width(24.dp).height(16.dp).clip(RoundedCornerShape(2.dp)).background(Pal.btn).border(0.5.dp, Pal.line, RoundedCornerShape(2.dp))
            .clickable(enabled = en) { val h = currentHere(); if (h >= 0f) onSet(h) else ui.message = L("Поставьте курсор на волну", "Tap waveform") }, contentAlignment = Alignment.Center) {
            Text("Set", fontSize = 8.sp, color = if (en) Pal.text else Pal.dim, maxLines = 1, softWrap = false)
        }
    }
    Row(modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
        Column(Modifier.width(134.dp).fillMaxHeight().background(Pal.panel, RoundedCornerShape(3.dp)).border(0.8.dp, Pal.line, RoundedCornerShape(3.dp)).padding(4.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                Column(Modifier.weight(1f)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) { Text("Start", fontSize = 8.sp, color = Pal.dim); MiniSet(audio) { h -> ui.setClip(t, s, Native.C_START, (Math.round(h * 4f) / 4f)) } }
                    LiveScrubBox("", fmtBeat(stV), { d -> val nv = (stV + d * 0.04f).coerceAtLeast(0f); if (audio) ui.setClip(t, s, Native.C_START, nv) else ui.setMidiRegion(t, s, nv, nv + lenV, nv + lsV) }, { if (audio) ui.setClip(t, s, Native.C_START, 0f) else ui.setMidiRegion(t, s, 0f, lenV, lsV) }, Modifier.fillMaxWidth())
                }
                Column(Modifier.weight(1f)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) { Text("End", fontSize = 8.sp, color = Pal.dim); MiniSet(true) { h -> ui.setClipLen(t, s, ((Math.round(h * 4f) / 4f) - stV).coerceAtLeast(0.25f)) } }
                    LiveScrubBox("", fmtBeat(stV + lenV), { d -> ui.setClipLen(t, s, (lenV + d * 0.05f).coerceIn(0.25f, 128f)) }, { ui.setClipLen(t, s, 4f) }, Modifier.fillMaxWidth())
                }
            }
            Btn("Loop", loopOn, Modifier.fillMaxWidth().height(20.dp), Pal.orange) { ui.setClip(t, s, Native.C_LOOP, if (loopOn) 0f else 1f) }
            run {
                val gi = ui.project[54].toInt().coerceIn(0, MT.grooves.size - 1); val ga = ui.project[55]
                Row(horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.CenterVertically) {
                    Chooser(MT.grooves, gi, { ui.setMaster(10, it.toFloat()); if (it > 0 && ui.project[55] < 0.01f) ui.setMaster(11, 0.65f) }, Modifier.weight(1.3f).height(20.dp))
                    LiveScrubBox("", "${(ga * 100f).roundToInt()}%", { d -> ui.setMaster(11, (ga + d * 0.01f).coerceIn(0f, 1f)) }, { ui.setMaster(11, 0f) }, Modifier.weight(1f))
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                Column(Modifier.weight(1f)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) { Text("Position", fontSize = 8.sp, color = Pal.dim); MiniSet(true) { h -> ui.setClip(t, s, Native.C_LSTART, (Math.round(h * 4f) / 4f).coerceIn(0f, max(0f, lenV - 0.25f))) } }
                    LiveScrubBox("", fmtBeat(lsV), { d -> ui.setClip(t, s, Native.C_LSTART, (lsV + d * 0.04f).coerceIn(0f, max(0f, lenV - 0.25f))) }, { ui.setClip(t, s, Native.C_LSTART, 0f) }, Modifier.fillMaxWidth())
                }
                Column(Modifier.weight(1f)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) { Text("Length", fontSize = 8.sp, color = Pal.dim); MiniSet(true) { h -> ui.setClipLen(t, s, (Math.round(h * 4f) / 4f).coerceAtLeast(0.25f)) } }
                    LiveScrubBox("", fmtBeat(lenV), { d -> ui.setClipLen(t, s, (lenV + d * 0.05f).coerceIn(0.25f, 128f)) }, { ui.setClipLen(t, s, 4f) }, Modifier.fillMaxWidth())
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                Btn("÷2", false, Modifier.weight(1f).height(22.dp)) { ui.scaleClipLen(t, s, 0.5f) }
                Btn("×2", false, Modifier.weight(1f).height(22.dp)) { ui.scaleClipLen(t, s, 2f) }
                Btn("∿ Env", EnvUi.open, Modifier.weight(1.2f).height(22.dp), Pal.orange) { EnvUi.open = !EnvUi.open }
            }
        }
        if (audio) {
            val wmode = g(Native.C_WARP).toInt(); val bpmV = g(Native.C_BPM); val rev = g(Native.C_REVERSE) > 0.5f
            Column(Modifier.width(104.dp).fillMaxHeight().background(Pal.panel, RoundedCornerShape(3.dp)).border(0.8.dp, Pal.line, RoundedCornerShape(3.dp)).padding(4.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Btn("Warp", wmode > 0, Modifier.fillMaxWidth().height(20.dp), Pal.yellow) { ui.setClip(t, s, Native.C_WARP, if (wmode > 0) 0f else 2f) }
                Chooser(Names.warp, wmode, { ui.setClip(t, s, Native.C_WARP, it.toFloat()); if (it == 2 || it == 5 || it == 6) Native.detectTransients(t.id, s, 0.5f) }, Modifier.fillMaxWidth().height(20.dp))
                WarpModeControls(ui, t, s, wmode, { g(it) }, true)
                Text("BPM", fontSize = 8.sp, color = Pal.dim)
                Row(horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.CenterVertically) {
                    LiveScrubBox("", String.format(java.util.Locale.US, "%.2f", bpmV), { d -> ui.setClip(t, s, Native.C_BPM, (bpmV + d * 0.25f).coerceIn(20f, 420f)) }, { ui.setClip(t, s, Native.C_BPM, ui.bpm) }, Modifier.weight(1f))
                    Btn("÷2", false, Modifier.width(22.dp).height(24.dp)) { ui.setClip(t, s, Native.C_BPM, (bpmV / 2f).coerceIn(20f, 420f)) }
                    Btn("×2", false, Modifier.width(22.dp).height(24.dp)) { ui.setClip(t, s, Native.C_BPM, (bpmV * 2f).coerceIn(20f, 420f)) }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                    Btn("Rev", rev, Modifier.weight(1f).height(18.dp), Pal.blue) { ui.setClip(t, s, Native.C_REVERSE, if (rev) 0f else 1f) }
                    Btn("×2 Loop", false, Modifier.weight(1.3f).height(18.dp), Pal.orange) { ui.duplicateLoop(t, s) }
                }
            }
        }
        Column(Modifier.width(64.dp).fillMaxHeight().background(Pal.panel, RoundedCornerShape(3.dp)).border(0.8.dp, Pal.line, RoundedCornerShape(3.dp)).padding(4.dp).verticalScroll(rememberScrollState()), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(3.dp)) {
            LiveScrubBox(if (audio) "Gain" else "Vel", String.format("%+.1f dB", gn), { d -> ui.setClip(t, s, Native.C_GAIN, (gn + d * 0.15f).coerceIn(-24f, 12f)) }, { ui.setClip(t, s, Native.C_GAIN, 0f) }, Modifier.fillMaxWidth())
            LiveScrubBox(if (audio) "Pitch" else "Transp", String.format("%+.0f st", tr), { d -> ui.setClip(t, s, Native.C_TRANSPOSE, (tr + d * 0.15f).roundToInt().coerceIn(-24, 24).toFloat()) }, { ui.setClip(t, s, Native.C_TRANSPOSE, 0f) }, Modifier.fillMaxWidth())
            if (audio) LiveScrubBox("Detune", String.format("%+.0f ct", dt), { d -> ui.setClip(t, s, Native.C_DETUNE, (dt + d * 0.5f).roundToInt().coerceIn(-50, 50).toFloat()) }, { ui.setClip(t, s, Native.C_DETUNE, 0f) }, Modifier.fillMaxWidth())
        }
        run {
            val aA = g(Native.C_ACTA).toInt().coerceIn(0, 8); val aB = g(Native.C_ACTB).toInt().coerceIn(0, 8)
            val ch = g(Native.C_CHANCE).toInt().coerceIn(0, 100); val rp = g(Native.C_REPEATS).toInt().coerceIn(1, 64)
            Column(Modifier.width(106.dp).fillMaxHeight().background(Pal.panel, RoundedCornerShape(3.dp)).border(0.8.dp, Pal.line, RoundedCornerShape(3.dp)).padding(4.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text("FOLLOW", fontSize = 8.sp, color = Pal.blue, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
                Chooser(Names.actions, aA, { ui.setClip(t, s, Native.C_ACTA, it.toFloat()) }, Modifier.fillMaxWidth().height(20.dp))
                Chooser(Names.actions, aB, { ui.setClip(t, s, Native.C_ACTB, it.toFloat()) }, Modifier.fillMaxWidth().height(20.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                    LiveScrubBox("Ch%", "$ch%", { d -> ui.setClip(t, s, Native.C_CHANCE, (ch + d * 0.5f).roundToInt().coerceIn(0, 100).toFloat()) }, { ui.setClip(t, s, Native.C_CHANCE, 100f) }, Modifier.weight(1f))
                    LiveScrubBox("Cnt", "${rp}x", { d -> ui.setClip(t, s, Native.C_REPEATS, (rp + d * 0.1f).roundToInt().coerceIn(1, 64).toFloat()) }, { ui.setClip(t, s, Native.C_REPEATS, 1f) }, Modifier.weight(1f))
                }
            }
        }
    }
}

private object ClipWaveCache {
    private var key = ""
    private var buf = FloatArray(0)
    fun get(tid: Int, slot: Int, fa: Int, fb: Int, nb: Int, frames: Int): FloatArray {
        val k = "$tid:$slot:$fa:$fb:$nb:$frames"
        if (k != key || buf.size != nb * 2) {
            key = k
            buf = FloatArray(nb * 2).also { Native.waveformRange(tid, slot, fa, fb, nb, it) }
        }
        return buf
    }
}
