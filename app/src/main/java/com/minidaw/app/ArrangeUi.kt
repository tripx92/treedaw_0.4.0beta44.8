package com.minidaw.app

import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

private val ROW = 46.dp
private val LANE_H = 54.dp
private val TAKE_H = 30.dp
private val RULER = 44.dp
private val HEAD_W = 166.dp
private val laneNames = listOf("Volume", "Pan", "Send A", "Send B", "Cutoff", "Master Vol", "Tempo", "Delay", "Send A Pre", "Send B Pre")
private val toolNames = listOf("Pointer", "Time Sel", "Knife", "Pencil", "Eraser")
private val autoShapeNames = listOf("Shape", "Sine", "Tri", "Saw ↗", "Saw ↘", "Square", "Ramp ↗", "Ramp ↘")
private var autoClipboard: Pair<Float, List<Pair<Int, List<AutoPt>>>>? = null

private fun UiState.insertAutoShape(t: TrackUi, shapeIdx: Int) {
    if (shapeIdx <= 0) return
    val a = arr; val param = a.laneParam; val ln = a.lane(if (param in 5..6) -1 else t.id, param)
    val lo = if (param == 1) -1f else 0f
    val s0 = if (a.selEnd > a.selStart + 0.1f) a.selStart else snapBeat()
    val e0 = if (a.selEnd > a.selStart + 0.1f) a.selEnd else s0 + 4f
    val span = (e0 - s0).coerceAtLeast(0.25f)
    ln.pts.removeAll { it.beat >= s0 - 1e-4f && it.beat <= e0 + 1e-4f }
    fun mapV(u: Float) = lo + u.coerceIn(0f, 1f) * (1f - lo)
    val pts = when (shapeIdx) {
        1 -> (0..16).map { k -> val f = k / 16f; AutoPt(s0 + f * span, mapV(0.5f - 0.5f * kotlin.math.cos(f * 2.0 * Math.PI).toFloat())) }
        2 -> listOf(AutoPt(s0, mapV(0f)), AutoPt(s0 + span * 0.5f, mapV(1f)), AutoPt(e0, mapV(0f)))
        3 -> listOf(AutoPt(s0, mapV(0f)), AutoPt(e0 - 0.01f, mapV(1f)), AutoPt(e0, mapV(0f), true))
        4 -> listOf(AutoPt(s0, mapV(1f)), AutoPt(e0 - 0.01f, mapV(0f)), AutoPt(e0, mapV(1f), true))
        5 -> listOf(AutoPt(s0, mapV(1f), true), AutoPt(s0 + span * 0.5f, mapV(0f), true), AutoPt(e0, mapV(1f)))
        6 -> listOf(AutoPt(s0, mapV(0f), false, 0.45f), AutoPt(e0, mapV(1f)))
        else -> listOf(AutoPt(s0, mapV(1f), false, -0.45f), AutoPt(e0, mapV(0f)))
    }
    for (pt in pts) if (ln.pts.size < 256) ln.pts.add(pt)
    arrPush()
}
private fun buildAutoChoices(a: ArrState, t: TrackUi?): List<Pair<Int, String>> {
    val out = ArrayList<Pair<Int, String>>()
    fun hasPts(code: Int): Boolean {
        val tid = if (code in 5..6) -1 else (t?.id ?: -1)
        return a.lanes.any { it.track == tid && it.param == code && it.pts.isNotEmpty() }
    }
    fun add(code: Int, raw: String) { out.add(code to (if (hasPts(code)) "• $raw" else raw)) }
    laneNames.forEachIndexed { idx, nm -> add(idx, nm) }
    if (t != null) {
        if (t.isInst) {
            val pNames = Names.instParams.getOrNull(t.instType) ?: emptyList()
            pNames.forEachIndexed { i, nm -> add(autoInstParam(i), "Inst: $nm") }
        }
        for (slot in 0 until 32) {
            val ft = t.cfg[fxTypeIdx(slot)].toInt()
            if (ft < 0) continue
            val fxNm = Names.fx.getOrNull(ft) ?: "FX"
            val fNames = Names.fxParams.getOrNull(ft) ?: emptyList()
            fNames.forEachIndexed { i, nm -> add(autoFxParam(slot, i), "FX${slot + 1} $fxNm: $nm") }
            for (i in 0 until 8) {
                val ec = autoFxExtParam(slot, i)
                if (a.laneParam == ec || hasPts(ec)) add(ec, "FX${slot + 1} $fxNm: Ext ${i + 1}")
            }
        }
    }
    if (out.none { it.first == a.laneParam }) add(a.laneParam, "Param #${a.laneParam}")
    return out
}
private val cuePresets = listOf("Intro", "Build", "Drop", "Break", "Outro", "Verse", "Chorus")


@Composable
private fun ArrangeOverviewBar(ui: UiState, vis: List<TrackUi>, hs: ScrollState, vw: Int, dens: androidx.compose.ui.unit.Density, onScrollTo: (Int) -> Unit) {
    val a = ui.arr
    val totalBeats = max(64f, max(a.loopE + 8f, a.places.maxOfOrNull { it.start + it.len }?.plus(16f) ?: 64f))
    Row(Modifier.fillMaxWidth().height(24.dp).background(Pal.frame).border(0.5.dp, Pal.line)) {
        Box(Modifier.width(HEAD_W).fillMaxHeight().background(Pal.panel2).padding(horizontal = 6.dp), contentAlignment = Alignment.CenterStart) {
            Text("OVERVIEW", color = Pal.dim, fontSize = 9.sp)
        }
        BoxWithConstraints(
            Modifier.weight(1f).fillMaxHeight().background(Pal.bg)
                .pointerInput(totalBeats, vw, a.zoom) {
                    detectDragGestures { ch, _ ->
                        ch.consume()
                        val w = size.width.toFloat().coerceAtLeast(1f)
                        val beat = (ch.position.x / w).coerceIn(0f, 1f) * totalBeats
                        val targetPx = ((beat * a.zoom * dens.density) - vw * 0.5f).roundToInt().coerceAtLeast(0)
                        onScrollTo(targetPx)
                    }
                }
                .pointerInput(totalBeats, vw, a.zoom) {
                    detectTapGestures(
                        onTap = { o ->
                            val w = size.width.toFloat().coerceAtLeast(1f)
                            val beat = (o.x / w).coerceIn(0f, 1f) * totalBeats
                            val targetPx = ((beat * a.zoom * dens.density) - vw * 0.5f).roundToInt().coerceAtLeast(0)
                            onScrollTo(targetPx)
                        },
                        onDoubleTap = {
                            if (vw > 0) a.zoom = (vw / dens.density / totalBeats).coerceIn(4f, 120f)
                        }
                    )
                }
        ) {
            Canvas(Modifier.fillMaxSize()) {
                val w = size.width; val h = size.height
                val trkCnt = max(1, vis.size)
                val rowH = (h - 4f) / trkCnt
                // Петля
                if (a.loopOn && a.loopE > a.loopS) {
                    val lx0 = (a.loopS / totalBeats) * w
                    val lx1 = (a.loopE / totalBeats) * w
                    drawRect(Pal.orange.copy(alpha = 0.22f), Offset(lx0, 0f), Size((lx1 - lx0).coerceAtLeast(2f), h))
                }
                // Все клипы проекта
                for (p in a.places) {
                    if (p.muted) continue
                    val ti = vis.indexOfFirst { it.id == p.track }
                    if (ti < 0) continue
                    val col = vis[ti].colorC
                    val x0 = (p.start / totalBeats) * w
                    val cw = ((p.len / totalBeats) * w).coerceAtLeast(2f)
                    drawRect(col.copy(alpha = 0.85f), Offset(x0, 2f + ti * rowH), Size(cw, (rowH - 1f).coerceAtLeast(1.5f)))
                }
                // Playhead
                ui.frame; val phX = (ui.phBeat / totalBeats) * w
                drawLine(Pal.green, Offset(phX, 0f), Offset(phX, h), 1.5f)
                // Рамка текущего окна просмотра
                if (vw > 0 && a.zoom > 0f) {
                    val visStartB = hs.value / (a.zoom * dens.density)
                    val visLenB = vw / (a.zoom * dens.density)
                    val vx0 = (visStartB / totalBeats).coerceIn(0f, 1f) * w
                    val vwPx = ((visLenB / totalBeats) * w).coerceIn(10f, w - vx0)
                    drawRect(Color.White.copy(alpha = 0.14f), Offset(vx0, 0f), Size(vwPx, h))
                    drawRect(Color.White.copy(alpha = 0.75f), Offset(vx0, 0.5f), Size(vwPx, h - 1f), style = Stroke(1.2f))
                }
            }
        }
    }
}

@Composable
fun ArrangeView(ui: UiState) {
    val a = ui.arr; val hs = rememberScrollState(); val dens = LocalDensity.current; val wheelScope = rememberCoroutineScope()
    val vis = ui.visible()
    var vw by remember { mutableIntStateOf(0) }
    var showLauncher by remember { mutableStateOf(false) }
    var showRetMaster by remember { mutableStateOf(true) }
    LaunchedEffect(a.follow) {   // Follow, как в Live: при выходе playhead за правый край страница перелистывается
        if (a.follow) snapshotFlow { ui.tick }.collect {
            if (ui.playing && a.on && vw > 0) { val x = (ui.snap[0] * a.zoom * dens.density).roundToInt(); if (x > hs.value + vw - 8 || x < hs.value) hs.scrollTo(max(0, x - 24)) }
        }
    }
    Column(Modifier.fillMaxSize().background(Pal.bg)) {
        // ---- панель инструментов
        Row(Modifier.fillMaxWidth().height(28.dp).background(Pal.panel).padding(horizontal = 3.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            Btn("●REC", a.recording, Modifier.width(40.dp).height(22.dp), Pal.red) { ui.arrSetRecord(!a.recording) }
            Btn("Auto", CaptureAuto.armed, Modifier.width(34.dp).height(22.dp), Pal.red) { CaptureAuto.armed = !CaptureAuto.armed }
            Btn("⊡Cap", false, Modifier.width(36.dp).height(22.dp), Pal.green) { ui.captureMidi() }
            Btn("ARR", a.on, Modifier.width(32.dp).height(22.dp), Pal.green) { ui.arrSetOn(!a.on) }
            Btn("|◀", false, Modifier.width(22.dp).height(22.dp)) { ui.arrSeek(0f) }
            Chooser(toolNames, a.tool, { a.tool = it }, Modifier.width(60.dp).height(22.dp))
            Btn("Fade", a.autoFade, Modifier.width(34.dp).height(22.dp), Pal.green) { a.autoFade = !a.autoFade }
            Btn("[▶", false, Modifier.width(22.dp).height(22.dp), Pal.red) { a.punchIn = ui.snapBeat(); if (a.punchOut <= a.punchIn) a.punchOut = a.punchIn + 16f; ui.arrPunchPush() }
            Btn("◀]", false, Modifier.width(22.dp).height(22.dp), Pal.red) { a.punchOut = max(ui.snapBeat(), a.punchIn + 0.25f); ui.arrPunchPush() }
            Btn("Punch", a.punchOn, Modifier.width(40.dp).height(22.dp), Pal.red) { a.punchOn = !a.punchOn; ui.arrPunchPush() }
            Btn("Loop", a.loopOn, Modifier.width(34.dp).height(22.dp), Pal.orange) { a.loopOn = !a.loopOn; ui.arrLoopPush() }
            Btn("Sel→Lp", false, Modifier.width(44.dp).height(22.dp), Pal.orange) { ui.arrLoopFromSel() }
            Btn("◀M", false, Modifier.width(22.dp).height(22.dp), Pal.yellow) { ui.arrPrevCue() }
            Btn("+M", false, Modifier.width(22.dp).height(22.dp), Pal.yellow) { ui.arrAddCue() }
            Btn("M▶", false, Modifier.width(22.dp).height(22.dp), Pal.yellow) { ui.arrNextCue() }
            Btn("Launch", showLauncher, Modifier.width(44.dp).height(22.dp), Pal.blue) { showLauncher = !showLauncher }
            Btn("◀Arr", ui.arrTakenMask != 0L, Modifier.width(36.dp).height(22.dp), Pal.orange) { ui.arrBackToArrangement() }
            Btn("↩Auto", ui.autoOverridden, Modifier.width(42.dp).height(22.dp), Pal.orange) { ui.reenableAutomation() }
            Btn("−", false, Modifier.width(20.dp).height(22.dp)) { a.zoom = (a.zoom / 1.3f).coerceAtLeast(4f) }
            Btn("+", false, Modifier.width(20.dp).height(22.dp)) { a.zoom = (a.zoom * 1.3f).coerceAtMost(120f) }
            Chooser(listOf("Off", "1/4", "1/2", "1b", "1B"), when (a.snap) { 0f -> 0; 0.25f -> 1; 0.5f -> 2; 1f -> 3; else -> 4 }, { a.snap = floatArrayOf(0f, 0.25f, 0.5f, 1f, 4f)[it] }, Modifier.width(46.dp).height(22.dp))
            run {
                val topOpts = buildAutoChoices(a, ui.selectedTrack)
                val topIdx = topOpts.indexOfFirst { it.first == a.laneParam }.coerceAtLeast(0)
                Chooser(topOpts.map { it.second }, topIdx, { i -> topOpts.getOrNull(i)?.let { a.laneParam = it.first } }, Modifier.width(84.dp).height(22.dp))
            }
            Btn("+Clip", false, Modifier.width(36.dp).height(22.dp)) {
                val t = ui.selectedTrack; if (t != null && ui.selScene >= 0 && !t.clips[ui.selScene].empty) ui.arrAddClip(t, ui.selScene, ui.snapBeat()) else ui.message = "Select a clip in SESSION first"
            }
            Btn("Copy", false, Modifier.width(34.dp).height(22.dp)) { ui.arrCopySel() }
            Btn("Paste", ui.clipClipboard != null, Modifier.width(36.dp).height(22.dp), Pal.green) { ui.arrPaste() }
            Btn("×4", false, Modifier.width(24.dp).height(22.dp), Pal.orange) { ui.arrRepeatSel(4) }
            Btn("×16", false, Modifier.width(28.dp).height(22.dp), Pal.orange) { ui.arrRepeatSel(16) }
            Btn("◀", false, Modifier.width(20.dp).height(22.dp)) { ui.arrNudgeSel(-1) }
            Btn("▶", false, Modifier.width(20.dp).height(22.dp)) { ui.arrNudgeSel(1) }
            Btn(if (a.lockEnvelopes) "🔒 Env" else "🔓 Env", !a.lockEnvelopes, Modifier.width(46.dp).height(22.dp), Pal.blue) { a.lockEnvelopes = !a.lockEnvelopes }
            Btn("Stretch", a.stretchEdge, Modifier.width(46.dp).height(22.dp), Pal.green) { a.stretchEdge = !a.stretchEdge }
            Btn("Consolidate", false, Modifier.width(64.dp).height(22.dp), Pal.orange) { val t = ui.selectedTrack; if (t != null && !t.isGroup) ui.arrConsolidate(t, a.selPlace) }
            Btn("Bounce", false, Modifier.width(44.dp).height(22.dp), Pal.orange) { ui.dialog = "arrBounce" }
            Btn("Export", false, Modifier.width(42.dp).height(22.dp), Pal.orange) { ui.dialog = "exportArr" }
            Btn("Stems", false, Modifier.width(38.dp).height(22.dp)) { ui.dialog = "stemsArr" }
        }
        // ---- beta43: Видео-дорожка Arrangement
        val vt = ui.videoTrack
        if (vt.clips.isNotEmpty() || vt.windowOpen) {
            Row(Modifier.fillMaxWidth().height(34.dp).background(Color(0xFF181C24)).border(1.dp, Pal.orange.copy(alpha = 0.45f)).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(Modifier.width(HEAD_W - 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text("🎬 VID", color = Pal.orange, fontSize = 10.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
                    Btn("M", vt.muted, Modifier.width(20.dp).height(20.dp), Pal.red) { vt.muted = !vt.muted }
                    Btn("✂", false, Modifier.width(20.dp).height(20.dp), Pal.blue) { vt.splitAtBeat(ui.snap[0], ui.bpm) }
                    Btn("⛶", vt.windowOpen, Modifier.width(20.dp).height(20.dp), Pal.green) { vt.windowOpen = !vt.windowOpen }
                }
                VideoClipLane(ui, vt, a.zoom, hs, Modifier.weight(1f).fillMaxHeight())
            }
        }
        val headersBlock: @Composable () -> Unit = {
            Column(Modifier.width(HEAD_W).fillMaxHeight().background(Pal.panel)) {
                Row(
                    Modifier.fillMaxWidth().height(RULER).background(Pal.panel2).border(0.5.dp, Pal.line).padding(horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Btn("Set", false, Modifier.width(28.dp).height(20.dp)) { ui.captureScene() }
                    Btn("IO", LiveUi.ioOpen, Modifier.width(24.dp).height(20.dp), Pal.orange) { LiveUi.ioOpen = !LiveUi.ioOpen }
                    Btn("M", ui.showMixer, Modifier.width(22.dp).height(20.dp), Pal.orange) { ui.showMixer = !ui.showMixer }
                    Btn("R", a.recording, Modifier.width(22.dp).height(20.dp), Pal.red) { ui.arrSetRecord(!a.recording) }
                    Btn("R/M", showRetMaster, Modifier.width(30.dp).height(20.dp), Color(0xFF00E5FF)) { showRetMaster = !showRetMaster }
                }
                Column(Modifier.weight(1f).verticalScroll(ui.arrVs)) {
                    vis.forEachIndexed { idx, t ->
                        val isSel = ui.selTrack == t.id
                        val active = t.cfg[7] > 0.5f
                        val solo = t.cfg[8] > 0.5f
                        var trkMenu by remember(t.id) { mutableStateOf(false) }
                        Row(
                            Modifier.fillMaxWidth().height(ROW).padding(bottom = 1.dp)
                                .background(if (isSel) Pal.panel2 else Pal.panel)
                                .border(if (isSel) 1.dp else 0.5.dp, if (isSel) Pal.orange else Pal.line)
                                .mouseButtons(onSecondary = { ui.selTrack = t.id; trkMenu = true })
                                .clickable { ui.selTrack = t.id }
                                .padding(end = 3.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                Modifier.width(64.dp).fillMaxHeight().background(t.colorC).padding(horizontal = 4.dp, vertical = 2.dp),
                                contentAlignment = Alignment.CenterStart
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                                    if (t.isGroup) Text(if (t.folded) "▸" else "▾", color = Color.Black, fontSize = 10.sp, modifier = Modifier.clickable { t.folded = !t.folded })
                                    Text("${if (t.parent >= 0) "↳" else ""}${idx + 1} ${t.name}", color = Color.Black, fontSize = 9.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                }
                                androidx.compose.material3.DropdownMenu(expanded = trkMenu, onDismissRequest = { trkMenu = false }) {
                                    if (!t.isGroup) androidx.compose.material3.DropdownMenuItem(text = { Text("Group into new group", fontSize = 12.sp) }, onClick = { trkMenu = false; ui.groupNew(t) })
                                    ui.tracks.filter { it.isGroup && it.id != t.id && it.id != t.parent }.forEach { g -> androidx.compose.material3.DropdownMenuItem(text = { Text("Move to ${g.name}", fontSize = 12.sp) }, onClick = { trkMenu = false; ui.groupInto(t, g) }) }
                                    if (t.parent >= 0) androidx.compose.material3.DropdownMenuItem(text = { Text("Ungroup", fontSize = 12.sp) }, onClick = { trkMenu = false; ui.groupInto(t, null) })
                                    androidx.compose.material3.DropdownMenuItem(text = { Text("Delete track", fontSize = 12.sp, color = Pal.red) }, onClick = { trkMenu = false; ui.deleteTrack(t) })
                                }
                            }
                            Column(Modifier.weight(1f).fillMaxHeight().padding(horizontal = 4.dp, vertical = 2.dp), verticalArrangement = Arrangement.Center) {
                                Text(if (t.isGroup) "Group" else if (t.isInst) "All Ins" else "Ext. In", color = Pal.dim, fontSize = 8.sp, maxLines = 1)
                                Row(Modifier.fillMaxWidth().height(11.dp).padding(top = 1.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Canvas(Modifier.weight(1f).fillMaxHeight().clip(RoundedCornerShape(2.dp)).background(Color(0xFF22252A))
                                        .pointerInput(t.id) { detectDragGestures { ch, _ -> ch.consume(); ui.setTrack(t, Native.T_VOL, (ch.position.x / size.width.toFloat()).coerceIn(0f, 1f)) } }
                                        .pointerInput(t.id) { detectTapGestures(onDoubleTap = { ui.setTrack(t, Native.T_VOL, 0.85f) }) { o -> ui.setTrack(t, Native.T_VOL, (o.x / size.width.toFloat()).coerceIn(0f, 1f)) } }
                                    ) {
                                        ui.tick
                                        val pk = max(ui.snap[Native.SNAP_HDR + t.id * Native.SNAP_TRK], ui.snap[Native.SNAP_HDR + t.id * Native.SNAP_TRK + 1]).coerceIn(0f, 1f)
                                        drawRect(Pal.green.copy(alpha = 0.7f), Offset.Zero, Size(size.width * pk, size.height))
                                        val vx = t.cfg[3].coerceIn(0f, 1f) * size.width
                                        drawLine(Pal.orange, Offset(vx, 0f), Offset(vx, size.height), 2f)
                                    }
                                }
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.CenterVertically) {
                                Btn("${idx + 1}", active, Modifier.width(18.dp).height(20.dp), Pal.yellow) { ui.setTrack(t, Native.T_ACTIVE, if (active) 0f else 1f) }
                                Btn("S", solo, Modifier.width(18.dp).height(20.dp), Pal.blue) { ui.setTrack(t, Native.T_SOLO, if (solo) 0f else 1f) }
                                if (!t.isGroup) Btn("●", t.armed, Modifier.width(18.dp).height(20.dp), Pal.red) { ui.setTrack(t, Native.T_ARM, if (t.armed) 0f else 1f) }
                                val trTakes = a.takeLanes.filter { it.track == t.id }
                                if (trTakes.isNotEmpty()) {
                                    val openT = ui.selTrack == t.id && a.takesOpen
                                    Btn("T${trTakes.size}", openT, Modifier.width(22.dp).height(20.dp), Pal.blue) {
                                        if (ui.selTrack == t.id) a.takesOpen = !a.takesOpen else { ui.selTrack = t.id; a.takesOpen = true }
                                    }
                                }
                                val hasAuto = ui.selTrack == t.id && a.autoOpen
                                Btn("∿", hasAuto, Modifier.width(18.dp).height(20.dp), Pal.orange) {
                                    if (ui.selTrack == t.id) a.autoOpen = !a.autoOpen else { ui.selTrack = t.id; a.autoOpen = true }
                                }
                            }
                        }
                        if (ui.selTrack == t.id && a.takesOpen) {
                            for (tl in a.takeLanes.filter { it.track == t.id }.toList()) {
                                Row(Modifier.fillMaxWidth().height(TAKE_H).background(Pal.panel2.copy(alpha = 0.75f)).border(0.5.dp, Pal.line).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                                    Text("↳ ${tl.name}", color = Pal.blue, fontSize = 9.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                                    Btn("↑", false, Modifier.width(20.dp).height(20.dp), Pal.green) {
                                        val s0 = tl.places.minOfOrNull { it.start } ?: 0f
                                        val e0 = tl.places.maxOfOrNull { it.start + it.len } ?: 0f
                                        if (e0 > s0) ui.arrCompTake(t, tl, s0, e0)
                                    }
                                    Btn("×", false, Modifier.width(20.dp).height(20.dp), Pal.red) { a.takeLanes.remove(tl) }
                                }
                            }
                        }
                        if (ui.selTrack == t.id && a.autoOpen) {
                            val ln = a.lane(if (a.laneParam in 5..6) -1 else t.id, a.laneParam)
                            Column(
                                Modifier.fillMaxWidth().height(LANE_H).background(Pal.panel2).border(0.5.dp, Pal.line).padding(horizontal = 4.dp, vertical = 2.dp),
                                verticalArrangement = Arrangement.SpaceBetween
                            ) {
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(3.dp), verticalAlignment = Alignment.CenterVertically) {
                                    run {
                                        val trOpts = buildAutoChoices(a, t)
                                        val trIdx = trOpts.indexOfFirst { it.first == a.laneParam }.coerceAtLeast(0)
                                        Chooser(trOpts.map { it.second }, trIdx, { i -> trOpts.getOrNull(i)?.let { a.laneParam = it.first } }, Modifier.weight(1f).height(22.dp))
                                    }
                                    Btn("×", false, Modifier.width(22.dp).height(22.dp), Pal.red) { ln.pts.clear(); ui.arrPush() }
                                }
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.CenterVertically) {
                                    listOf("Edit", "Pen", "Step").forEachIndexed { mIdx, mName ->
                                        Btn(mName, a.autoMode == mIdx, Modifier.weight(1f).height(20.dp), Pal.orange) { a.autoMode = mIdx }
                                    }
                                    Chooser(autoShapeNames, 0, { idx -> ui.insertAutoShape(t, idx) }, Modifier.width(46.dp).height(20.dp))
                                }
                            }
                        }
                    }
                }
            }
        }
        val timelineBlock: @Composable RowScope.() -> Unit = {
            Box(Modifier.weight(1f).fillMaxHeight().onSizeChanged { vw = it.width }.mouseButtons(
                onMiddleDrag = { d -> wheelScope.launch { hs.scrollTo((hs.value - d.x).roundToInt().coerceAtLeast(0)); ui.arrVs.scrollTo((ui.arrVs.value - d.y).roundToInt().coerceAtLeast(0)) } },
                onWheelX = { dx, _ -> wheelScope.launch { hs.scrollTo((hs.value + dx * 60f * dens.density).roundToInt().coerceAtLeast(0)) }; true },
                onWheel = { dy, pos ->
                if (MouseMods.ctrl || MouseMods.alt) {
                    val old = a.zoom; val nz = (old * (if (dy < 0f) 1.15f else 1f / 1.15f)).coerceIn(4f, 120f)
                    if (nz != old) { val beat = (pos.x + hs.value) / dens.density / old; a.zoom = nz; val tgt = (beat * nz * dens.density - pos.x).roundToInt().coerceAtLeast(0); wheelScope.launch { withFrameNanos { }; hs.scrollTo(tgt) } }
                    true
                } else if (MouseMods.shift) { wheelScope.launch { hs.scrollTo((hs.value + dy * 60f * dens.density).roundToInt().coerceAtLeast(0)) }; true }
                else false
            }).onGloballyPositioned { a.timelineBounds = it.boundsInRoot() }.horizontalScroll(hs)) {
                val totalW = (a.end() * a.zoom).dp
                Column(Modifier.width(totalW).fillMaxHeight()) {
                    Ruler(ui, totalW, hs, wheelScope)
                    Column(Modifier.weight(1f).verticalScroll(ui.arrVs)) {
                        for (t in vis) {
                            TrackRow(ui, t, dens)
                            if (ui.selTrack == t.id && a.takesOpen) {
                                for (tl in a.takeLanes.filter { it.track == t.id }.toList()) TakeLaneRow(ui, t, tl, dens)
                            }
                            if (ui.selTrack == t.id && a.autoOpen) LaneEditor(ui, t, dens)
                        }
                        Box(Modifier.fillMaxWidth().heightIn(min = 120.dp).padding(vertical = 28.dp), contentAlignment = Alignment.Center) {
                            Text("Drop Files and Devices Here", color = Pal.dim.copy(alpha = 0.7f), fontSize = 12.sp)
                        }
                    }
                }
                Canvas(Modifier.width(totalW).fillMaxHeight()) {
                    ui.tick; val ppb = a.zoom * dens.density
                    if (a.loopOn && a.loopE > a.loopS) drawRect(Pal.orange.copy(alpha = 0.07f), Offset(a.loopS * ppb, 0f), Size((a.loopE - a.loopS) * ppb, size.height))
                    val rulerH = RULER.toPx(); val rowH = ROW.toPx(); val laneH = LANE_H.toPx()
                    if (a.selEnd > a.selStart + 1e-4f) {
                        val sx = a.selStart * ppb; val sw = (a.selEnd - a.selStart) * ppb
                        val vA = if (a.selVisA >= 0) min(a.selVisA, a.selVisB) else vis.indexOfFirst { it.id == ui.selTrack }
                        val vB = if (a.selVisB >= 0) max(a.selVisA, a.selVisB) else vA
                        var y0 = rulerH - ui.arrVs.value.toFloat(); var topRaw = -1f; var botRaw = -1f
                        vis.forEachIndexed { idx, tr ->
                            val tCnt = if (ui.selTrack == tr.id && a.takesOpen) a.takeLanes.count { it.track == tr.id } else 0
                                val hTr = rowH + tCnt * TAKE_H.toPx() + (if (ui.selTrack == tr.id && a.autoOpen) laneH else 0f)
                            if (idx in vA..vB) { if (topRaw < 0f) topRaw = y0; botRaw = y0 + hTr }
                            y0 += hTr
                        }
                        if (topRaw < 0f) { topRaw = rulerH; botRaw = y0.coerceAtLeast(rulerH) }
                        val topY = topRaw.coerceIn(rulerH, size.height); val botY = botRaw.coerceIn(topY, size.height)
                        if (botY > topY + 1f) {
                            drawRect(Pal.blue.copy(alpha = 0.20f), Offset(sx, topY), Size(sw, botY - topY))
                            drawLine(Pal.blue.copy(alpha = 0.95f), Offset(sx, topY), Offset(sx, botY), 1.5f)
                            drawLine(Pal.blue.copy(alpha = 0.95f), Offset(sx + sw, topY), Offset(sx + sw, botY), 1.5f)
                            drawLine(Pal.blue.copy(alpha = 0.95f), Offset(sx, topY), Offset(sx + sw, topY), 1.5f)
                            drawLine(Pal.blue.copy(alpha = 0.95f), Offset(sx, botY), Offset(sx + sw, botY), 1.5f)
                        }
                    }
                    if (BrowserDrag.entry != null && BrowserDrag.hoverTrack >= 0 && BrowserDrag.hoverBeat >= 0f) {
                        var y0 = rulerH - ui.arrVs.value.toFloat()
                        for (tr in vis) {
                            val hTr = rowH + (if (ui.selTrack == tr.id && a.autoOpen) laneH else 0f)
                            if (tr.id == BrowserDrag.hoverTrack) {
                                val topY = y0.coerceIn(rulerH, size.height); val botY = (y0 + rowH).coerceIn(topY, size.height)
                                if (botY > topY + 1f) {
                                    val gx = BrowserDrag.hoverBeat * ppb; val gw = (4f * ppb).coerceAtLeast(16f)
                                    drawRect(Pal.green.copy(alpha = 0.28f), Offset(gx, topY), Size(gw, botY - topY))
                                    drawLine(Pal.green, Offset(gx, topY), Offset(gx + gw, topY), 2f)
                                    drawLine(Pal.green, Offset(gx, botY), Offset(gx + gw, botY), 2f)
                                    drawLine(Pal.green, Offset(gx, topY), Offset(gx, botY), 2f)
                                    drawLine(Pal.green, Offset(gx + gw, topY), Offset(gx + gw, botY), 2f)
                                }
                                break
                            }
                            y0 += hTr
                        }
                    }
                }
                Canvas(Modifier.width(totalW).fillMaxHeight()) {   // только плейхед: перерисовывается каждый кадр (60+ FPS), тяжёлый слой выше - 30 Гц
                    ui.frame; val x = ui.phBeat * a.zoom * dens.density
                    drawLine(Pal.red, Offset(x, 0f), Offset(x, size.height), 2f)
                }
            }
        }
        val launcherBlock: @Composable () -> Unit = {
            if (showLauncher) {
                Column(Modifier.width(126.dp).fillMaxHeight().background(Pal.panel2).border(0.5.dp, Pal.line)) {
                    Row(
                        Modifier.fillMaxWidth().height(RULER).background(Pal.frame).border(0.5.dp, Pal.line).padding(horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        Text("LAUNCHER", color = Pal.orange, fontSize = 8.sp, modifier = Modifier.weight(1f))
                        Btn("◀|", ui.arrTakenMask != 0L, Modifier.width(26.dp).height(20.dp), Pal.orange) { ui.arrBackToArrangement() }
                    }
                    Column(Modifier.weight(1f).verticalScroll(ui.arrVs)) {
                        for (t in vis) {
                            Row(
                                Modifier.fillMaxWidth().height(ROW).padding(bottom = 1.dp, start = 2.dp, end = 2.dp)
                                    .background(Pal.bg).border(0.5.dp, Pal.line),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                val maxSlots = min(4, ui.sceneCount)
                                for (sc in 0 until maxSlots) {
                                    val c = t.clips[sc]
                                    val isPlay = t.playing == sc
                                    Box(
                                        Modifier.weight(1f).fillMaxHeight().padding(vertical = 2.dp)
                                            .clip(RoundedCornerShape(2.dp))
                                            .background(
                                                if (c.empty) Pal.panel2.copy(alpha = 0.5f)
                                                else if (isPlay) Pal.green
                                                else t.colorC.copy(alpha = 0.8f)
                                            )
                                            .mouseButtons(onSecondary = {
                                                if (!c.empty) ui.arrAddClip(t, sc, ui.snapBeat())
                                            })
                                            .clickable {
                                                ui.selTrack = t.id; ui.selScene = sc
                                                if (!c.empty) {
                                                    if (isPlay) ui.stopTrack(t) else { ui.press(t, sc); ui.release(t, sc) }
                                                }
                                            },
                                        contentAlignment = Alignment.Center
                                    ) {
                                        if (!c.empty) {
                                            Text(
                                                if (isPlay) "▶" else "${sc + 1}",
                                                color = Color.Black,
                                                fontSize = 9.sp,
                                                maxLines = 1
                                            )
                                        }
                                    }
                                }
                            }
                            if (ui.selTrack == t.id && a.takesOpen) {
                                repeat(a.takeLanes.count { it.track == t.id }) {
                                    Box(Modifier.fillMaxWidth().height(TAKE_H).background(Pal.panel2.copy(alpha = 0.3f)))
                                }
                            }
                            if (ui.selTrack == t.id && a.autoOpen) {
                                Box(Modifier.fillMaxWidth().height(LANE_H).background(Pal.panel2.copy(alpha = 0.4f)))
                            }
                        }
                        Spacer(Modifier.height(120.dp))
                    }
                }
            }
        }
        Row(Modifier.weight(1f)) {
            if (Pal.live) { timelineBlock(); launcherBlock(); headersBlock() }
            else { headersBlock(); launcherBlock(); timelineBlock() }
        }
        if (showRetMaster) PinnedRetMasterDock(ui, hs, showLauncher, dens)
        ArrMiniMap(ui, vis, hs, dens)
    }
}

/** Миникарта: миниатюры блоков по дорожкам, флажки Cue, видимое окно. Тап - центрировать таймлайн в этой точке. */
@Composable
private fun ArrMiniMap(ui: UiState, vis: List<TrackUi>, hs: ScrollState, dens: androidx.compose.ui.unit.Density) {
    val a = ui.arr
    Canvas(Modifier.fillMaxWidth().height(30.dp).background(Pal.panel).pointerInput(a.zoom) {
        detectTapGestures { o ->
            val end = a.end(); val beat = o.x / size.width * end
            ui.scope.launch { hs.scrollTo(max(0f, beat * a.zoom * dens.density - size.width / 2f).roundToInt()) }
        }
    }) {
        val end = a.end(); val rows = max(1, vis.size); val rh = (size.height - 8f) / rows
        for (p in a.places) { val i = vis.indexOfFirst { it.id == p.track }; if (i < 0) continue
            val tc = vis[i].colorC; drawRect(tc.copy(alpha = 0.9f), Offset(p.start / end * size.width, 8f + i * rh), Size(max(1.5f, p.len / end * size.width), max(1.5f, rh - 1f))) }
        for (c in a.cues) { val x = c.beat / end * size.width; drawLine(Pal.yellow, Offset(x, 0f), Offset(x, size.height), 1.5f); drawCircle(Pal.yellow, 3f, Offset(x, 3f)) }
        if (a.punchOn) drawRect(Pal.red.copy(alpha = 0.2f), Offset(a.punchIn / end * size.width, 0f), Size((a.punchOut - a.punchIn) / end * size.width, size.height))
        val vx0 = hs.value / (a.zoom * dens.density) / end * size.width
        drawRect(Color.White.copy(alpha = 0.25f), Offset(vx0, 0f), Size(max(10f, (hs.viewportSize / (a.zoom * dens.density)) / end * size.width), size.height))
        ui.frame; val px = ui.phBeat / end * size.width; drawLine(Pal.red, Offset(px, 0f), Offset(px, size.height), 1.5f)
    }
}

/** Copy выбранного блока Arrangement в общий буфер клипов (Paste работает и в Session). */
fun UiState.arrCopySel() {
    val p = arr.selPlace ?: run { message = L("Выберите блок на таймлайне", "Select a block on the timeline"); return }
    clipClipboard = p.track to p.scene; clipClipLen = p.len; message = L("Блок скопирован", "Block copied")
}

/** Paste в Arrangement: сразу после выбранного блока (на той же дорожке), иначе в позицию курсора выбора на выбранной дорожке. */
fun UiState.arrPaste() {
    val cb = clipClipboard ?: run { message = L("Буфер пуст: сначала Copy", "Clipboard is empty: Copy first"); return }
    val src = track(cb.first); if (src == null || src.clips[cb.second].empty) { message = L("Исходный клип удалён", "The source clip no longer exists"); return }
    val sp = arr.selPlace
    val len = if (clipClipLen > 0f) clipClipLen else src.clips[cb.second].lenBeats
    val at = if (sp != null) sp.start + sp.len else snapBeat()
    val np = Place(src.id, cb.second, at, len); arr.places.add(np); arr.selPlace = np; arrPush()
}

/** Repeat ×N: выбранный блок тиражируется N-1 раз подряд сразу после себя. */
fun UiState.arrRepeatSel(n: Int) {
    val p = arr.selPlace ?: run { message = L("Выберите блок на таймлайне", "Select a block on the timeline"); return }
    for (i in 1 until n) arr.places.add(Place(p.track, p.scene, p.start + p.len * i, p.len))
    arrPush(); message = L("Блок повторён ×$n", "Block repeated ×$n")
}

/** Сдвиг выбранного блока на ближайшую линию сетки влево или вправо (без сетки - на 1/4 доли). */
fun UiState.arrNudgeSel(dir: Int) {
    val p = arr.selPlace ?: run { message = L("Выберите блок на таймлайне", "Select a block on the timeline"); return }
    val g = if (arr.snap > 0f) arr.snap else 0.25f
    val k = p.start / g; val r = k.roundToInt()
    val target = if (dir > 0) (if (k < r - 1e-4f) r else r + 1) else (if (k > r + 1e-4f) r else r - 1)
    p.start = max(0f, target * g); arrPush()
}

/** Дорожка-цель для вертикального перетаскивания блока: смещение dy (px) считается от строки исходной дорожки, учитывая раскрытый редактор огибающей. Возвращает (дорожка, сцена) или null. */
private fun UiState.dropTarget(vis: List<TrackUi>, from: TrackUi, p: Place, dyPx: Float, dens: androidx.compose.ui.unit.Density): Pair<TrackUi, Int>? {
    var idx = vis.indexOfFirst { it.id == from.id }; if (idx < 0) return null
    var rest = dyPx; val rowPx = ROW.value * dens.density; val lanePx = LANE_H.value * dens.density
    while (rest > rowPx * 0.5f && idx < vis.size - 1) { rest -= rowPx + (if (selTrack == vis[idx].id) lanePx else 0f); idx++ }
    while (rest < -rowPx * 0.5f && idx > 0) { idx--; rest += rowPx + (if (selTrack == vis[idx].id) lanePx else 0f) }
    val t = vis[idx]; if (t.id == from.id) return null
    val type = from.clips.getOrNull(p.scene)?.type ?: return null
    fun ok(c: ClipUi) = !c.empty && c.type == type
    val sc = if (t.clips.getOrNull(p.scene)?.let { ok(it) } == true) p.scene else t.clips.indexOfFirst { ok(it) }
    return if (sc >= 0) t to sc else null
}

@Composable
private fun TakeLaneRow(ui: UiState, t: TrackUi, tl: TakeLane, dens: androidx.compose.ui.unit.Density) {
    val a = ui.arr
    var dragA by remember { mutableFloatStateOf(-1f) }
    var dragB by remember { mutableFloatStateOf(-1f) }
    Box(
        Modifier.fillMaxWidth().height(TAKE_H).background(Pal.panel2.copy(alpha = 0.55f))
            .pointerInput(t.id, tl, a.zoom, a.snap) {
                detectDragGestures(
                    onDragStart = { o ->
                        var b = max(0f, o.x / dens.density / a.zoom)
                        if (a.snap > 0f && !MouseMods.shift) b = (b / a.snap).roundToInt() * a.snap
                        dragA = b; dragB = b
                    },
                    onDragEnd = {
                        if (dragA >= 0f && dragB >= 0f) ui.arrCompTake(t, tl, dragA, dragB)
                        dragA = -1f; dragB = -1f
                    },
                    onDragCancel = { dragA = -1f; dragB = -1f }
                ) { ch, _ ->
                    ch.consume()
                    var b = max(0f, ch.position.x / dens.density / a.zoom)
                    if (a.snap > 0f && !MouseMods.shift) b = (b / a.snap).roundToInt() * a.snap
                    dragB = b
                }
            }
            .pointerInput(t.id, tl, a.zoom) {
                detectTapGestures { o ->
                    val b = max(0f, o.x / dens.density / a.zoom)
                    val hit = tl.places.firstOrNull { b >= it.start && b <= it.start + it.len }
                    if (hit != null) ui.arrCompTake(t, tl, hit.start, hit.start + hit.len)
                }
            }
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val ppb = a.zoom * dens.density
            drawLine(Pal.line, Offset(0f, size.height - 0.5f), Offset(size.width, size.height - 0.5f), 0.7f)
            for (p in tl.places) {
                val x0 = p.start * ppb
                val w = max(4f, p.len * ppb)
                val col = t.colorC.copy(alpha = 0.45f)
                drawRect(col, Offset(x0, 2f), Size(w, size.height - 4f))
                drawRect(t.colorC.copy(alpha = 0.85f), Offset(x0, 2f), Size(w, size.height - 4f), style = Stroke(1f))
            }
            if (dragA >= 0f && dragB >= 0f && kotlin.math.abs(dragB - dragA) > 1e-3f) {
                val x0 = min(dragA, dragB) * ppb
                val w = kotlin.math.abs(dragB - dragA) * ppb
                drawRect(Pal.green.copy(alpha = 0.35f), Offset(x0, 1f), Size(w, size.height - 2f))
                drawRect(Pal.green, Offset(x0, 1f), Size(w, size.height - 2f), style = Stroke(1.5f))
            }
        }
    }
}

fun UiState.snapBeat(): Float = snap[0].let { b -> if (arr.snap > 0f) (b / arr.snap).roundToInt() * arr.snap else b }

private val rulerPaint = android.graphics.Paint().apply { isAntiAlias = true }
/** Позиция в долях -> «такт.доля.шестнадцатая» (4/4), отсчёт с 1.1.1 */
internal fun fmtBBS(b: Float): String {
    val bb = max(0f, b) + 1e-4f
    return "${kotlin.math.floor(bb / 4f).toInt() + 1}.${kotlin.math.floor(bb % 4f).toInt() + 1}.${kotlin.math.floor((bb % 1f) * 4f).toInt() + 1}"
}
/** Подпись линейки как в Live: такт (1, 2, 3), доли внутри такта (1.2, 1.3), при сильном зуме - шестнадцатые (1.2.3). */
internal fun fmtGridLabel(b: Float, unit: Float): String {
    val bb = max(0f, b) + 1e-4f
    val bar = kotlin.math.floor(bb / 4f).toInt() + 1; val beat = kotlin.math.floor(bb % 4f).toInt() + 1; val sx = kotlin.math.floor((bb % 1f) * 4f).toInt() + 1
    return when {
        beat == 1 && sx == 1 -> "$bar"
        sx == 1 -> "$bar.$beat"
        else -> "$bar.$beat.$sx"
    }
}
internal fun fmtSec(b: Float, bpm: Float): String = String.format(java.util.Locale.US, "%.2f sec", max(0f, b) * 60f / max(1f, bpm))

@Composable
private fun Ruler(ui: UiState, totalW: androidx.compose.ui.unit.Dp, hs: ScrollState, wheelScope: kotlinx.coroutines.CoroutineScope) {
    val a = ui.arr; val dens = LocalDensity.current
    var cueMenu by remember { mutableStateOf<Cue?>(null) }
    var loopMode by remember { mutableIntStateOf(0) } // 0=zoom/pan, 1=loopL, 2=loopR, 3=loopMove, 4=loopNew
    var loopAnchor by remember { mutableFloatStateOf(0f) }
    var loopLen0 by remember { mutableFloatStateOf(4f) }
    var zoomBeat0 by remember { mutableFloatStateOf(0f) }
    var dragCueIdx by remember { mutableIntStateOf(-1) }
    fun hitCue(x: Float): Cue? = a.cues.firstOrNull { kotlin.math.abs(it.beat * a.zoom * dens.density - x) < 14f * dens.density }
    fun inLoopRow(y: Float) = y > (RULER.value - 14f) * dens.density
    fun snapB(x: Float): Float { val g = if (a.snap > 0f) a.snap else 0.25f; return max(0f, ((x / dens.density / a.zoom) / g).roundToInt() * g) }
    Box(Modifier.width(totalW).height(RULER)) {
    Canvas(Modifier.fillMaxSize().background(Pal.panel)
        .mouseButtons(
            onSecondary = { o -> if (inLoopRow(o.y)) { a.loopOn = !a.loopOn; ui.arrLoopPush() } else { cueMenu = hitCue(o.x) } },
            onWheel = { dy, pos ->
                val old = a.zoom; val nz = (old * (if (dy < 0f) 1.18f else 1f / 1.18f)).coerceIn(4f, 160f)
                if (nz != old) {
                    val viewX = pos.x - hs.value
                    val beat = pos.x / dens.density / old
                    a.zoom = nz
                    val tgt = (beat * nz * dens.density - viewX).roundToInt().coerceAtLeast(0)
                    wheelScope.launch { withFrameNanos { }; hs.scrollTo(tgt) }
                }
                true
            }
        )
        .pointerInput(a.zoom) {
            detectTapGestures(onTap = { o ->
                    if (inLoopRow(o.y)) { if (a.loopE > a.loopS) { a.loopOn = !a.loopOn; ui.arrLoopPush() } }
                    else { val c = hitCue(o.x); if (c != null) ui.arrSeek(c.beat) else ui.arrSeek(o.x / dens.density / a.zoom) } },
                onLongPress = { o -> if (!inLoopRow(o.y)) cueMenu = hitCue(o.x) },
                onDoubleTap = { o -> if (!inLoopRow(o.y)) { val rawB = o.x / dens.density / a.zoom; val b = if (MouseMods.shift && a.snap > 0f) (rawB / a.snap).roundToInt() * a.snap else rawB
                    if (hitCue(o.x) == null) { a.cues.add(Cue(max(0f, b), "Cue ${a.cues.size + 1}")) } } })
        }
        .pointerInput(Unit) {
            detectDragGestures(onDragStart = { o ->
                    if (inLoopRow(o.y)) {
                        val ppb = a.zoom * dens.density
                        val lx = a.loopS * ppb; val rx = a.loopE * ppb
                        val edge = 12f * dens.density
                        if (a.loopE > a.loopS + 0.1f && kotlin.math.abs(o.x - lx) <= edge) {
                            loopMode = 1
                        } else if (a.loopE > a.loopS + 0.1f && kotlin.math.abs(o.x - rx) <= edge) {
                            loopMode = 2
                        } else if (a.loopE > a.loopS + 0.1f && o.x > lx && o.x < rx) {
                            loopMode = 3; loopAnchor = snapB(o.x) - a.loopS; loopLen0 = a.loopE - a.loopS
                        } else {
                            loopMode = 4; loopAnchor = snapB(o.x); a.loopS = loopAnchor; a.loopE = loopAnchor + 0.25f
                        }
                    } else {
                        val cHit = hitCue(o.x)
                        if (cHit != null) {
                            loopMode = 5
                            dragCueIdx = a.cues.indexOf(cHit)
                        } else {
                            loopMode = 0
                            zoomBeat0 = o.x / dens.density / a.zoom
                        }
                    }
                },
                onDragEnd = { if (loopMode in 1..4) { a.loopOn = true; ui.arrLoopPush() }; loopMode = 0; dragCueIdx = -1 },
                onDragCancel = { loopMode = 0; dragCueIdx = -1 }) { ch, drag ->
                ch.consume()
                when (loopMode) {
                    1 -> { val b = snapB(ch.position.x); a.loopS = min(b, a.loopE - 0.25f); a.loopOn = true }
                    2 -> { val b = snapB(ch.position.x); a.loopE = max(b, a.loopS + 0.25f); a.loopOn = true }
                    3 -> { val ns = max(0f, snapB(ch.position.x) - loopAnchor); a.loopS = ns; a.loopE = ns + loopLen0; a.loopOn = true }
                    4 -> { val b = snapB(ch.position.x); a.loopS = min(loopAnchor, b); a.loopE = max(max(loopAnchor, b), a.loopS + 0.25f); a.loopOn = true }
                    5 -> if (dragCueIdx in a.cues.indices) {
                        val rawB = max(0f, ch.position.x / dens.density / a.zoom)
                        val nb = if (MouseMods.shift && a.snap > 0f) (rawB / a.snap).roundToInt() * a.snap else rawB
                        val oldC = a.cues[dragCueIdx]
                        a.cues[dragCueIdx] = Cue(nb, oldC.name)
                    }
                    else -> {
                        if (kotlin.math.abs(drag.y) > 0.2f) {
                            val old = a.zoom
                            val viewX = ch.position.x - hs.value
                            val nz = (old * (1f + drag.y * 0.008f)).coerceIn(4f, 160f)
                            if (nz != old) {
                                a.zoom = nz
                                val tgt = (zoomBeat0 * nz * dens.density - viewX).roundToInt().coerceAtLeast(0)
                                wheelScope.launch { hs.scrollTo(tgt) }
                            }
                        }
                        if (kotlin.math.abs(drag.x) > 0.2f) {
                            wheelScope.launch { hs.scrollTo((hs.value - drag.x).roundToInt().coerceAtLeast(0)) }
                        }
                    }
                }
            }
        }) {
        val d = dens.density; val ppb = a.zoom * d; val beats = size.width / ppb; val h = size.height; val loopY = h - 13f * d
        drawRect(Pal.orange.copy(alpha = 0.18f), Offset(a.selStart * ppb, 0f), Size((a.selEnd - a.selStart) * ppb, loopY))
        if (a.punchOn) { drawRect(Pal.red.copy(alpha = 0.22f), Offset(a.punchIn * ppb, 0f), Size((a.punchOut - a.punchIn) * ppb, loopY))
            drawLine(Pal.red, Offset(a.punchIn * ppb, 0f), Offset(a.punchIn * ppb, h), 3f); drawLine(Pal.red, Offset(a.punchOut * ppb, 0f), Offset(a.punchOut * ppb, h), 3f) }
        // сетка: шестнадцатые (если хватает места), доли, такты
        var i = 0
        while (i * 0.25f <= beats) {
            val bar = i % 16 == 0; val bt = i % 4 == 0
            if (bar || bt || ppb / 4f >= 7f * d) {
                val x = i * 0.25f * ppb
                drawLine(if (bar) Pal.orange else Pal.line, Offset(x, if (bar) 14f * d else if (bt) 28f * d else 32f * d), Offset(x, loopY), 1f)
            }
            i++
        }

        // полоса Loop Selection
        drawRect(Color.Black.copy(alpha = 0.28f), Offset(0f, loopY), Size(size.width, 9f * d))
        if (a.loopE > a.loopS) {
            val lx = a.loopS * ppb; val lw = (a.loopE - a.loopS) * ppb; val lc = if (a.loopOn) Pal.orange else Pal.dim
            drawRect(lc.copy(alpha = if (a.loopOn) 0.9f else 0.5f), Offset(lx, loopY + 1f * d), Size(lw, 7f * d))
            drawRect(Color.Black.copy(alpha = 0.45f), Offset(lx, loopY + 1f * d), Size(3f * d, 7f * d)); drawRect(Color.Black.copy(alpha = 0.45f), Offset(lx + lw - 3f * d, loopY + 1f * d), Size(3f * d, 7f * d))
        }
        for (c in a.cues) { val x = c.beat * ppb; val fl = Path(); fl.moveTo(x, 0f); fl.lineTo(x + 9f * d, 4f * d); fl.lineTo(x, 8f * d); fl.close()
            drawLine(Pal.yellow, Offset(x, 0f), Offset(x, h), 2f); drawPath(fl, Pal.yellow) }
    }
    run {
        var unit = 64f
        for (u in floatArrayOf(0.25f, 0.5f, 1f, 2f, 4f, 8f, 16f, 32f, 64f)) { unit = u; if (u * a.zoom >= 56f) break }
        var k = 0
        while (k * unit <= a.end()) {
            val b = k * unit; val xDp = (b * a.zoom + 3f).dp
            Text(fmtGridLabel(b, unit), color = Pal.text, fontSize = 9.sp, maxLines = 1, modifier = Modifier.offset(x = xDp, y = 2.dp))
            Text(fmtSec(b, ui.bpm), color = Pal.dim, fontSize = 8.sp, maxLines = 1, modifier = Modifier.offset(x = xDp, y = 14.dp))
            k++
        }
    }
    for (c in a.cues) Text(c.name, color = Pal.yellow, fontSize = 8.sp, maxLines = 1, modifier = Modifier.offset(x = (c.beat * a.zoom + 11).dp, y = 0.dp))
    cueMenu?.let { c -> androidx.compose.material3.DropdownMenu(expanded = true, onDismissRequest = { cueMenu = null }, offset = androidx.compose.ui.unit.DpOffset((c.beat * a.zoom).dp, 0.dp)) {
        for (n in cuePresets) androidx.compose.material3.DropdownMenuItem(text = { Text(n, fontSize = 12.sp) }, onClick = { c.name = n; cueMenu = null })
        androidx.compose.material3.DropdownMenuItem(text = { Text("Delete", fontSize = 12.sp, color = Pal.red) }, onClick = { a.cues.remove(c); cueMenu = null })
    } }
    }
}

@Composable
private fun TrackRow(ui: UiState, t: TrackUi, dens: androidx.compose.ui.unit.Density) {
    val a = ui.arr
    Box(Modifier.fillMaxWidth().height(ROW).padding(bottom = 1.dp).background(if (a.dropTrack == t.id) Pal.green.copy(alpha = 0.28f) else Pal.panel)
        .pointerInput(t.id, a.zoom, a.tool) {   // двойной тап (или тап Карандашом) по пустому месту — вставить выбранный клип этой дорожки
            detectTapGestures(onTap = { o -> ui.selTrack = t.id
                a.selEnd = a.selStart; a.selVisA = -1; a.selVisB = -1; a.multi.clear(); a.selPlace = null
                if (a.tool == 3) { val sc = if (ui.selTrack == t.id && ui.selScene >= 0 && !t.clips[ui.selScene].empty) ui.selScene else t.clips.indexOfFirst { !it.empty }
                    if (sc >= 0) { var b = o.x / dens.density / a.zoom; if (a.snap > 0f) b = (b / a.snap).roundToInt() * a.snap; ui.arrAddClipAt(t, sc, b) } }
            }, onDoubleTap = { o ->
                ui.selTrack = t.id
                a.selEnd = a.selStart; a.selVisA = -1; a.selVisB = -1; a.multi.clear()
                if (t.isGroup) return@detectTapGestures
                var b = max(0f, o.x / dens.density / a.zoom)
                if (a.snap > 0f && !MouseMods.shift) b = (b / a.snap).roundToInt() * a.snap
                val hasSel = a.selEnd > a.selStart + 0.05f
                val posB = if (hasSel) a.selStart else b
                val lenB = if (hasSel) (a.selEnd - a.selStart).coerceAtLeast(0.25f) else 4f
                val sc = if (ui.selTrack == t.id && ui.selScene >= 0 && !t.clips[ui.selScene].empty) ui.selScene else t.clips.indexOfFirst { !it.empty }
                if (sc >= 0) {
                    ui.arrAddClipAt(t, sc, posB)
                    a.places.lastOrNull()?.let { if (hasSel) it.len = lenB; a.selPlace = it }
                    ui.selScene = sc; LiveUi.openDetail(0)
                } else {
                    val freeSc = (0 until ui.sceneCount).firstOrNull { t.clips[it].empty } ?: 0
                    ui.selScene = freeSc
                    if (t.isInst) {
                        ui.newMidiClip(t, freeSc)
                        if (lenB != 4f) ui.setClipLen(t, freeSc, lenB)
                        ui.arrAddClipAt(t, freeSc, posB)
                        a.places.lastOrNull()?.let { it.len = lenB; a.selPlace = it }
                        LiveUi.openDetail(0)
                    } else {
                        ui.requestLoad(t, freeSc)
                        LiveUi.openDetail(0)
                    }
                }
            })
        }) {
        if (a.tool == 0 || a.tool == 1) Box(Modifier.fillMaxSize().pointerInput(t.id, a.zoom, a.snap, a.tool) {   // 2D-выделение (по X и Y) на любое число клипов и дорожек
            var anchor = 0f; var startVis = 0
            fun updateLasso(pos: Offset) {
                var b = max(0f, pos.x / dens.density / a.zoom); if (a.snap > 0f && !MouseMods.shift) b = (b / a.snap).roundToInt() * a.snap
                a.selStart = min(anchor, b); a.selEnd = max(anchor, b)
                val vis = ui.visible()
                val rowPx = ROW.toPx(); val lanePx = LANE_H.toPx()
                var yRel = 0f
                for (k in 0 until startVis) if (k < vis.size) yRel += rowPx + (if (ui.selTrack == vis[k].id && a.autoOpen) lanePx else 0f)
                val targetY = yRel + pos.y
                var acc = 0f; var curVis = startVis
                vis.forEachIndexed { idx, tr ->
                    val hTr = rowPx + (if (ui.selTrack == tr.id && a.autoOpen) lanePx else 0f)
                    if (targetY >= acc && targetY < acc + hTr) curVis = idx
                    acc += hTr
                }
                if (targetY < 0f) curVis = 0 else if (targetY >= acc && vis.isNotEmpty()) curVis = vis.lastIndex
                a.selVisA = min(startVis, curVis); a.selVisB = max(startVis, curVis)
                a.multi.clear()
                if (a.selEnd - a.selStart > 0.05f && vis.isNotEmpty()) {
                    val trIds = (a.selVisA..a.selVisB).mapNotNull { vis.getOrNull(it)?.id }.toSet()
                    a.multi.addAll(a.places.filter { it.track in trIds && it.start < a.selEnd && it.start + it.len > a.selStart })
                    if (a.multi.size == 1) a.selPlace = a.multi[0]
                }
            }
            if (a.tool == 1) {
                detectDragGestures(
                    onDragStart = { o ->
                        val vis = ui.visible(); startVis = vis.indexOfFirst { it.id == t.id }.coerceAtLeast(0)
                        ui.selTrack = t.id; a.selPlace = null; a.multi.clear()
                        var b = max(0f, o.x / dens.density / a.zoom); if (a.snap > 0f && !MouseMods.shift) b = (b / a.snap).roundToInt() * a.snap
                        anchor = b; a.selStart = b; a.selEnd = b; a.selVisA = startVis; a.selVisB = startVis
                    },
                    onDrag = { ch, _ -> ch.consume(); updateLasso(ch.position) }
                )
            } else {
                detectMouseDrag(onStart = { o ->
                    val vis = ui.visible(); startVis = vis.indexOfFirst { it.id == t.id }.coerceAtLeast(0)
                    ui.selTrack = t.id; a.selPlace = null; a.multi.clear()
                    var b = max(0f, o.x / dens.density / a.zoom); if (a.snap > 0f && !MouseMods.shift) b = (b / a.snap).roundToInt() * a.snap
                    anchor = b; a.selStart = b; a.selEnd = b; a.selVisA = startVis; a.selVisB = startVis
                }) { ch -> updateLasso(ch.position) }
            }
        })
        if (a.tool == 3) Box(Modifier.fillMaxSize().pointerInput(t.id, a.zoom) {   // Draw Mode (✎): протяжка рисует клип нужной длины
            var created: Place? = null; var startB = 0f
            detectDragGestures(
                onDragStart = { o ->
                    ui.selTrack = t.id
                    val sc = if (ui.selScene >= 0 && !t.clips[ui.selScene].empty) ui.selScene else t.clips.indexOfFirst { !it.empty }
                    if (sc >= 0) {
                        var b = o.x / dens.density / a.zoom; if (a.snap > 0f && !MouseMods.shift) b = (b / a.snap).roundToInt() * a.snap
                        startB = max(0f, b)
                        val st = (if (a.snap > 0f) a.snap else 1f).coerceAtLeast(0.25f)
                        val pl = Place(t.id, sc, startB, st)
                        a.places.add(pl); a.selPlace = pl; created = pl
                    }
                },
                onDragEnd = { if (created != null) { created = null; ui.arrPush() } },
                onDragCancel = { created?.let { a.places.remove(it) }; created = null }
            ) { ch, _ ->
                val pl = created ?: return@detectDragGestures; ch.consume()
                var b = ch.position.x / dens.density / a.zoom; if (a.snap > 0f && !MouseMods.shift) b = (b / a.snap).roundToInt() * a.snap
                val st = (if (a.snap > 0f && !MouseMods.shift) a.snap else 0.25f).coerceAtLeast(0.25f)
                pl.start = min(startB, max(0f, b))
                pl.len = max(st, kotlin.math.abs(max(0f, b) - startB))
            }
        })
        Canvas(Modifier.fillMaxSize()) {   // сетка
            val d = dens.density; val ppb = a.zoom * d; val totalBeats = size.width / ppb
            val showBeat = ppb >= 12f * d; val show16 = ppb / 4f >= 9f * d; val shadeBeat = false
            if (!showBeat) {   // далеко: чередуем тёмные / светлые такты
                var bar = 1
                while (bar * 4f <= totalBeats) { drawRect(Color.Black.copy(alpha = 0.06f), Offset(bar * 4f * ppb, 0f), Size(4f * ppb, size.height)); bar += 2 }
            } else if (shadeBeat) {   // близко: чередуем доли
                var bt = 1
                while (bt <= totalBeats) { drawRect(Color.Black.copy(alpha = 0.05f), Offset(bt * ppb, 0f), Size(ppb, size.height)); bt += 2 }
            }
            var i = 0
            while (i * 0.25f <= totalBeats) {
                val bar = i % 16 == 0; val bt = i % 4 == 0
                if (bar || (bt && showBeat) || (!bt && show16)) {
                    val x = i * 0.25f * ppb
                    drawLine(Color.Black.copy(alpha = if (bar) 0.36f else if (bt) 0.16f else 0.08f), Offset(x, 0f), Offset(x, size.height), if (bar) 1.5f else 1f)
                }
                i++
            }
        }

        for (p in a.places.filter { it.track == t.id }) PlaceBlock(ui, t, p, dens)
    }
}

fun UiState.arrAddClipAt(t: TrackUi, scene: Int, at: Float) {
    val len = t.clips[scene].lenBeats; if (len <= 0f) return
    arr.places.add(Place(t.id, scene, max(0f, at), len)); arrPush()
}

@Composable
private fun PlaceBlock(ui: UiState, t: TrackUi, p: Place, dens: androidx.compose.ui.unit.Density) {
    val a = ui.arr; var menu by remember { mutableStateOf(false) }
    var dy by remember { mutableFloatStateOf(0f) }
    var hz by remember { mutableIntStateOf(0) }
    var clickBeat by remember { mutableFloatStateOf(p.start) }
    val clip = t.clips.getOrNull(p.scene); val sel = a.selPlace === p || p in a.multi
    val strudelRes = remember(clip?.code) {
        val code = clip?.code ?: ""
        if (code.isNotEmpty()) strudelCompile(code).takeIf { it.error.isEmpty() && it.count > 0 } else null
    }
    val baseLen = (strudelRes?.lenBeats ?: clip?.lenBeats ?: p.len).coerceAtLeast(0.25f)
    val loopOn = ((clip?.info?.getOrNull(17) ?: 0f) > 0.5f) || (strudelRes != null)
    val srcBeats = remember(clip?.frames, clip?.srcBpm, clip?.lenBeats, ui.bpm) {
        if (clip != null && clip.type == 1 && clip.frames > 0) {
            val sb = if (clip.srcBpm > 10f) clip.srcBpm else ui.bpm.toFloat()
            ((clip.frames / 48000f) * (sb / 60f)).coerceAtLeast(0.25f)
        } else baseLen
    }
    val peaks = remember(t.id, p.scene, clip?.frames, clip?.name) {
        if (clip != null && clip.type == 1 && !clip.empty) FloatArray(128).also { Native.waveform(t.id, p.scene, 64, it) } else null
    }
    val notePoll = if (clip != null && clip.type == 2 && !clip.empty && clip.notes == 0) ui.tick / 10 else 0
    val midiNotes = remember(t.id, p.scene, clip?.notes, clip?.code, ui.noteRev, notePoll) {
        if (clip != null && clip.type == 2 && !clip.empty) {
            val buf = FloatArray(256 * 4); val n = Native.getNotes(t.id, p.scene, buf).coerceIn(0, 256)
            if (n > 0) FloatArray(n * 4) { buf[it] } else null
        } else null
    }
    fun snap(v: Float) = if (a.snap > 0f && !MouseMods.shift) (v / a.snap).roundToInt() * a.snap else v
    fun minSt() = (if (a.snap > 0f && !MouseMods.shift) a.snap else 0.125f).coerceAtLeast(0.125f)

    Box(Modifier.offset { IntOffset((p.start * a.zoom * dens.density).roundToInt(), 2 + dy.roundToInt()) }
        .width((p.len * a.zoom).dp).height(ROW - 5.dp).clip(RoundedCornerShape(4.dp))
        .background((if (p.muted) Color(0xFF7D828A) else if (p.color >= 0) Pal.trackColor(p.color) else t.colorC).copy(alpha = if (p.muted) 0.45f else if (dy != 0f) 0.55f else 0.82f))
        .border(if (sel) 2.dp else 1.dp, if (sel) Color.White else Color.Black.copy(alpha = 0.55f), RoundedCornerShape(4.dp))
        .mouseButtons(
            onSecondary = { pos ->
                clickBeat = snap(p.start + pos.x / dens.density / a.zoom).coerceIn(p.start, p.start + p.len)
                menu = true
            },
            onMiddleClick = { p.muted = !p.muted; ui.arrPush() },
            hover = { pos, sz ->
            val e = (8f * dens.density).coerceAtMost(sz.width * 0.25f)
            hz = if (pos.x <= e) 1 else if (pos.x >= sz.width - e) 2 else 0
            if (hz != 0) Cursors.resizeH else Cursors.hand
        })
        .pointerInput(p, a.tool, a.zoom) {
            detectTapGestures(onLongPress = { menu = true },
                onDoubleTap = { a.selEnd = a.selStart; a.selVisA = -1; a.selVisB = -1; a.multi.clear(); a.selPlace = p; ui.selTrack = t.id; ui.selScene = p.scene; LiveUi.openDetail(0) },
                onTap = { o -> when (a.tool) {
                    2 -> ui.arrSplit(p, snap(p.start + o.x / dens.density / a.zoom))
                    4 -> { if (a.selPlace === p) a.selPlace = null; a.places.remove(p); ui.arrPush() }
                    else -> {
                        if (MouseMods.shift) { if (p in a.multi) a.multi.remove(p) else { a.selPlace?.let { q -> if (q !in a.multi) a.multi.add(q) }; a.multi.add(p) } }   // Shift+клик: добавить / убрать из группы
                        else { a.selEnd = a.selStart; a.selVisA = -1; a.selVisB = -1; a.multi.clear(); a.selPlace = p; ui.selTrack = t.id; ui.selScene = p.scene }
                    }
                } })
        }
        .pointerInput(p, a.zoom, a.tool) {
            if (a.tool != 0) return@pointerInput
            var s0 = 0f; var l0 = 0f; var o0 = 0f; var ax = 0f; var cloned = false
            var grp = listOf<Place>(); var gs = floatArrayOf()
            detectDragGestures(onDragStart = { grp = if (p in a.multi) a.multi.filter { it !== p } else emptyList(); gs = FloatArray(grp.size) { grp[it].start }; if (p !in a.multi) a.multi.clear(); a.selPlace = p; ui.selTrack = t.id; ui.selScene = p.scene; s0 = p.start; l0 = p.len; o0 = p.off; ax = 0f; dy = 0f; cloned = false },
                onDragEnd = {
                    val oldTr = p.track
                    if (dy != 0f) ui.dropTarget(ui.visible().filter { !it.isGroup }, t, p, dy, dens)?.let { p.track = it.first.id; p.scene = it.second; ui.selTrack = it.first.id; ui.selScene = it.second }
                    if (!cloned) {
                        a.moveAutoRange(oldTr, s0, s0 + l0, p.start - s0, p.track)
                        for (i in grp.indices) a.moveAutoRange(grp[i].track, gs[i], gs[i] + grp[i].len, grp[i].start - gs[i], grp[i].track)
                    } else {
                        a.dupAutoRange(oldTr, s0, s0 + l0, p.start - s0, false)
                    }
                    trimOverlappedPlaces(a.places, p, a.autoFade)
                    for (g in grp) trimOverlappedPlaces(a.places, g, a.autoFade)
                    dy = 0f; a.dropTrack = -1; cloned = false; ui.arrPush()
                }, onDragCancel = { dy = 0f; a.dropTrack = -1; cloned = false }) { ch, d ->
                ch.consume(); ax += d.x
                if (!cloned && (MouseMods.ctrl || MouseMods.alt) && (kotlin.math.abs(ax) > 4f || kotlin.math.abs(dy) > 4f)) {
                    cloned = true
                    a.places.add(Place(p.track, p.scene, s0, l0).also { it.off = o0; it.fade = p.fade; it.fadeIn = p.fadeIn; it.fadeOut = p.fadeOut; it.muted = p.muted; it.color = p.color })
                }
                val ns = max(0f, snap(s0 + ax / dens.density / a.zoom))
                p.start = ns; p.len = l0; p.off = o0
                if (grp.isNotEmpty()) { val dB = ns - s0; for (i in grp.indices) grp[i].start = max(0f, gs[i] + dB) }   // группа едет вместе
                dy += d.y; a.dropTrack = ui.dropTarget(ui.visible().filter { !it.isGroup }, t, p, dy, dens)?.first?.id ?: -1
            }
        }) {
        val alias = a.places.any { it !== p && it.track == p.track && it.scene == p.scene }
        // Кэшированная геометрия формы волны Peak + RMS в нормализованных координатах (x: 0..1, y: -1..1) — ноль аллокаций при 60 FPS
        val wavePaths = remember(peaks, srcBeats, p.off, p.len, baseLen, loopOn) {
            if (peaks == null || srcBeats <= 0.05f) null else {
                val cols = 192
                val pp = Path(); val rp = Path()
                val amps = FloatArray(cols + 1)
                for (c in 0..cols) {
                    val beatPos = p.off + (c.toFloat() / cols) * p.len
                    val localB = if (loopOn) (beatPos % baseLen) else beatPos
                    val fBin = ((localB.coerceIn(0f, srcBeats) / srcBeats) * 63f).coerceIn(0f, 63f)
                    val b0 = fBin.toInt().coerceIn(0, 63); val b1 = (b0 + 1).coerceIn(0, 63); val fr = fBin - b0
                    val pkHi = (peaks[b0 * 2 + 1] * (1f - fr) + peaks[b1 * 2 + 1] * fr).coerceIn(0.02f, 1f)
                    val pkLo = (-peaks[b0 * 2] * (1f - fr) - peaks[b1 * 2] * fr).coerceIn(0.02f, 1f)
                    amps[c] = maxOf(pkHi, pkLo)
                }
                pp.moveTo(0f, -amps[0]); rp.moveTo(0f, -amps[0] * 0.56f)
                for (c in 1..cols) { val nx = c.toFloat() / cols; pp.lineTo(nx, -amps[c]); rp.lineTo(nx, -amps[c] * 0.56f) }
                for (c in cols downTo 0) { val nx = c.toFloat() / cols; pp.lineTo(nx, amps[c]); rp.lineTo(nx, amps[c] * 0.56f) }
                pp.close(); rp.close()
                pp to rp
            }
        }
        val notchPath = remember { Path() }
        val fadePath = remember { Path() }
        Canvas(Modifier.fillMaxSize()) {
            val w = size.width; val h = size.height; val hh = (14f * dens.density).coerceAtMost(h * 0.45f)
            val bodyH = (h - hh).coerceAtLeast(4f); val midY = hh + bodyH * 0.5f
            drawRect(Color.Black.copy(alpha = 0.22f), Offset.Zero, Size(w, hh))
            if (wavePaths != null) {
                drawContext.canvas.save()
                drawContext.canvas.translate(0f, midY)
                drawContext.canvas.scale(w, bodyH * 0.46f)
                drawPath(wavePaths.first, Color.Black.copy(alpha = 0.34f))
                drawPath(wavePaths.second, Color.Black.copy(alpha = 0.42f))
                drawContext.canvas.restore()
                drawLine(Color.Black.copy(alpha = 0.35f), Offset(0f, midY), Offset(w, midY), 1f)
            }
            // Мини-ноты для MIDI-клипа (0=start, 1=len, 2=pitch, 3=vel) в стиле Ableton Live 11
            if (midiNotes != null && baseLen > 0.05f) {
                val nCnt = midiNotes.size / 4
                var loP = 127f; var hiP = 0f
                for (i in 0 until nCnt) { val pt = midiNotes[i * 4 + 2]; if (pt < loP) loP = pt; if (pt > hiP) hiP = pt }
                val loPad = loP - 1.5f; val hiPad = hiP + 1.5f
                val span = (hiPad - loPad).coerceAtLeast(6f)
                val noteH = ((bodyH - 4f) / span).coerceIn(2.5f * dens.density, 6f * dens.density)
                val reps = if (loopOn || p.len > baseLen + 0.05f) ((p.off + p.len) / baseLen).toInt() + 1 else 1
                for (rep in 0 until reps) {
                    val repOff = rep * baseLen - p.off
                    for (i in 0 until nCnt) {
                        val st = midiNotes[i * 4] + repOff; val du = midiNotes[i * 4 + 1]; val pt = midiNotes[i * 4 + 2]
                        if (st + du <= 0f || st >= p.len) continue
                        val x0 = (st.coerceAtLeast(0f) / p.len) * w
                        val x1 = ((st + du).coerceAtMost(p.len) / p.len) * w
                        val ny = hh + 2f + (1f - ((pt - loPad) / span).coerceIn(0f, 1f)) * (bodyH - 4f - noteH).coerceAtLeast(1f)
                        drawRect(Color.Black.copy(alpha = 0.78f), Offset(x0, ny), Size((x1 - x0).coerceAtLeast(2f), noteH))
                    }
                }
            }
            if (baseLen > 0.1f && p.len > baseLen + 0.05f) {
                var b = baseLen - (p.off % baseLen)
                val nw = 4.5f * dens.density; val nh = 4.5f * dens.density
                while (b < p.len - 0.05f) {
                    val x = (b / p.len) * w
                    drawLine(Color.Black.copy(alpha = 0.45f), Offset(x, hh), Offset(x, h), 1f)
                    // Фирменные треугольные выемки (Loop Notches) сверху и снизу на стыке повторов петли (Ableton Live 11)
                    notchPath.rewind(); notchPath.moveTo(x - nw, hh); notchPath.lineTo(x + nw, hh); notchPath.lineTo(x, hh + nh); notchPath.close()
                    drawPath(notchPath, Color.Black.copy(alpha = 0.85f))
                    notchPath.rewind(); notchPath.moveTo(x - nw, h); notchPath.lineTo(x + nw, h); notchPath.lineTo(x, h - nh); notchPath.close()
                    drawPath(notchPath, Color.Black.copy(alpha = 0.85f))
                    b += baseLen
                }
            }
            val prevAdj = a.places.firstOrNull { it !== p && it.track == p.track && kotlin.math.abs((it.start + it.len) - p.start) < 0.06f }
            val nextAdj = a.places.firstOrNull { it !== p && it.track == p.track && kotlin.math.abs(it.start - (p.start + p.len)) < 0.06f }
            val isXfadeIn = prevAdj != null && p.fadeIn > 0.01f && prevAdj.fadeOut > 0.01f
            val isXfadeOut = nextAdj != null && p.fadeOut > 0.01f && nextAdj.fadeIn > 0.01f
            val fiPx = if (p.fadeIn > 0.01f) ((p.fadeIn / max(0.1f, p.len)) * w).coerceIn(0f, w * 0.5f) else if (p.fade) (12f * dens.density).coerceAtMost(w * 0.25f) else 0f
            val foPx = if (p.fadeOut > 0.01f) ((p.fadeOut / max(0.1f, p.len)) * w).coerceIn(0f, w * 0.5f) else if (p.fade) (12f * dens.density).coerceAtMost(w * 0.25f) else 0f
            if (fiPx > 1f) {
                fadePath.rewind(); fadePath.moveTo(0f, hh); fadePath.lineTo(fiPx, hh); fadePath.lineTo(0f, h); fadePath.close()
                drawPath(fadePath, Color.Black.copy(alpha = 0.28f))
                drawLine(Color.White.copy(alpha = 0.9f), Offset(0f, h), Offset(fiPx, hh), 1.7f)
                if (isXfadeIn) drawLine(Pal.orange.copy(alpha = 0.9f), Offset(0f, hh), Offset(fiPx, h), 1.5f)
            }
            if (foPx > 1f) {
                fadePath.rewind(); fadePath.moveTo(w - foPx, hh); fadePath.lineTo(w, hh); fadePath.lineTo(w, h); fadePath.close()
                drawPath(fadePath, Color.Black.copy(alpha = 0.28f))
                drawLine(Color.White.copy(alpha = 0.9f), Offset(w - foPx, hh), Offset(w, h), 1.7f)
                if (isXfadeOut) drawLine(Pal.orange.copy(alpha = 0.9f), Offset(w - foPx, h), Offset(w, hh), 1.5f)
            }
        }
        Text((if (alias) "∞ " else "") + (clip?.name?.ifEmpty { "Clip" } ?: "Clip") + (if (clip != null && clip.code.isNotEmpty()) " ⌁" else ""), color = Color.Black, fontSize = 10.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(horizontal = 12.dp, vertical = 1.dp))
        // Верхний левый маркер Fade-In
        Box(
            Modifier.align(Alignment.TopStart).size(11.dp).background(if (p.fadeIn > 0.01f) Pal.orange else Color.White.copy(alpha = 0.45f), RoundedCornerShape(bottomEnd = 3.dp))
                .pointerInput(p, a.zoom) {
                    var f0 = 0f; var ax = 0f
                    detectDragGestures(onDragStart = { a.selPlace = p; f0 = p.fadeIn; ax = 0f }, onDragEnd = { ui.arrPush() }) { ch, d ->
                        ch.consume(); ax += d.x
                        val nf = (f0 + ax / dens.density / a.zoom).coerceIn(0f, p.len * 0.5f)
                        p.fadeIn = nf
                        a.places.firstOrNull { it !== p && it.track == p.track && kotlin.math.abs((it.start + it.len) - p.start) < 0.06f }?.let { prev -> prev.fadeOut = nf.coerceAtMost(prev.len * 0.5f) }
                    }
                }
        )
        // Верхний правый маркер Fade-Out
        Box(
            Modifier.align(Alignment.TopEnd).size(11.dp).background(if (p.fadeOut > 0.01f) Pal.orange else Color.White.copy(alpha = 0.45f), RoundedCornerShape(bottomStart = 3.dp))
                .pointerInput(p, a.zoom) {
                    var f0 = 0f; var ax = 0f
                    detectDragGestures(onDragStart = { a.selPlace = p; f0 = p.fadeOut; ax = 0f }, onDragEnd = { ui.arrPush() }) { ch, d ->
                        ch.consume(); ax += d.x
                        val nf = (f0 - ax / dens.density / a.zoom).coerceIn(0f, p.len * 0.5f)
                        p.fadeOut = nf
                        a.places.firstOrNull { it !== p && it.track == p.track && kotlin.math.abs(it.start - (p.start + p.len)) < 0.06f }?.let { nxt -> nxt.fadeIn = nf.coerceAtMost(nxt.len * 0.5f) }
                    }
                }
        )
        fun applyStretch(newLen: Float, origLen: Float, origSrcBpm: Float, origClipLen: Float, origNotes: FloatArray?) {
            val c = clip ?: return
            val ratio = (newLen / origLen.coerceAtLeast(0.125f)).coerceIn(0.125f, 8f)
            if (c.type == 1) {
                val curWarp = c.info.getOrNull(Native.C_WARP) ?: 0f
                if (curWarp < 0.5f) ui.setClip(t, p.scene, Native.C_WARP, 2f)
                ui.setClip(t, p.scene, Native.C_BPM, (origSrcBpm / ratio).coerceIn(20f, 999f))
                ui.setClipLen(t, p.scene, (origClipLen * ratio).coerceAtLeast(0.25f))
            } else if (c.type == 2 && origNotes != null) {
                val cnt = origNotes.size / 9
                val scaled = origNotes.copyOf()
                for (k in 0 until cnt) { scaled[k * 9] *= ratio; scaled[k * 9 + 1] *= ratio }
                Native.setClipNotes(t.id, p.scene, scaled, cnt, (origClipLen * ratio).coerceAtLeast(0.25f))
                ui.setClipLen(t, p.scene, (origClipLen * ratio).coerceAtLeast(0.25f))
            }
        }
        fun snapStretch(v: Float) = if (a.snap > 0f && !MouseMods.alt) (v / a.snap).roundToInt() * a.snap else v
        Box(Modifier.align(Alignment.CenterStart).width(12.dp).fillMaxHeight().background(if (hz == 1) (if (MouseMods.shift || a.stretchEdge) Pal.green.copy(alpha = 0.45f) else Color.White.copy(alpha = 0.35f)) else Color.Transparent).pointerInput(p, a.zoom, a.stretchEdge) {
            var s0 = 0f; var l0 = 0f; var o0 = 0f; var ax = 0f; var bpm0 = 120f; var cl0 = 4f; var notes0: FloatArray? = null
            detectDragGestures(onDragStart = {
                a.selPlace = p; s0 = p.start; l0 = p.len; o0 = p.off; ax = 0f
                bpm0 = clip?.srcBpm?.takeIf { it > 10f } ?: ui.bpm.toFloat(); cl0 = (clip?.lenBeats ?: l0).coerceAtLeast(0.25f)
                notes0 = if (clip?.type == 2) FloatArray(512 * 9).let { buf -> val n = Native.getNotes(t.id, p.scene, buf).coerceIn(0, 512); buf.copyOf(n * 9) } else null
            }, onDragEnd = { ui.arrPush() }) { ch, d ->
                ch.consume(); ax += d.x; val eb = s0 + l0
                val isStretch = MouseMods.shift || a.stretchEdge
                val ns = (if (isStretch) snapStretch(s0 + ax / dens.density / a.zoom) else snap(s0 + ax / dens.density / a.zoom)).coerceIn(0f, eb - 0.125f)
                val nl = eb - ns
                p.start = ns; p.len = nl
                if (isStretch) { applyStretch(nl, l0, bpm0, cl0, notes0) }
                else { p.off = max(0f, o0 + (ns - s0)) }
            }
        })
        Box(Modifier.align(Alignment.CenterEnd).width(12.dp).fillMaxHeight().background(if (hz == 2) (if (MouseMods.shift || a.stretchEdge) Pal.green.copy(alpha = 0.45f) else Color.White.copy(alpha = 0.35f)) else Color.Black.copy(alpha = 0.18f)).pointerInput(p, a.zoom, a.stretchEdge) {
            var l0 = 0f; var ax = 0f; var bpm0 = 120f; var cl0 = 4f; var notes0: FloatArray? = null
            detectDragGestures(onDragStart = {
                a.selPlace = p; l0 = p.len; ax = 0f
                bpm0 = clip?.srcBpm?.takeIf { it > 10f } ?: ui.bpm.toFloat(); cl0 = (clip?.lenBeats ?: l0).coerceAtLeast(0.25f)
                notes0 = if (clip?.type == 2) FloatArray(512 * 9).let { buf -> val n = Native.getNotes(t.id, p.scene, buf).coerceIn(0, 512); buf.copyOf(n * 9) } else null
            }, onDragEnd = { ui.arrPush() }) { ch, d ->
                ch.consume(); ax += d.x
                val isStretch = MouseMods.shift || a.stretchEdge
                if (isStretch) {
                    val nl = max(0.125f, snapStretch(l0 + ax / dens.density / a.zoom))
                    p.len = nl; applyStretch(nl, l0, bpm0, cl0, notes0)
                } else {
                    var nl = snap(l0 + ax / dens.density / a.zoom)
                    if (MouseMods.ctrl && baseLen > 0.1f) { nl = max(1, (nl / baseLen).roundToInt()) * baseLen }
                    else if (!loopOn && clip?.type == 1) { nl = nl.coerceAtMost(max(minSt(), srcBeats - p.off)) }
                    p.len = max(minSt(), nl)
                }
            }
        })
        androidx.compose.material3.DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            androidx.compose.material3.DropdownMenuItem(text = { Text("Edit Clip", fontSize = 12.sp) }, onClick = { menu = false; a.selPlace = p; ui.selTrack = t.id; ui.selScene = p.scene; LiveUi.openDetail(0) })
            if (clickBeat > p.start + 0.05f && clickBeat < p.start + p.len - 0.05f) androidx.compose.material3.DropdownMenuItem(text = { Text("Split (Ctrl+E)", fontSize = 12.sp) }, onClick = { menu = false; ui.arrSplit(p, clickBeat) })
            androidx.compose.material3.DropdownMenuItem(text = { Text("Toggle Fades", fontSize = 12.sp) }, onClick = { menu = false; p.fade = !p.fade; ui.arrPush() })
            run {
                val L0 = a.places.firstOrNull { it !== p && it.track == p.track && kotlin.math.abs((it.start + it.len) - p.start) < 0.06f }
                val R0 = a.places.firstOrNull { it !== p && it.track == p.track && kotlin.math.abs(it.start - (p.start + p.len)) < 0.06f }
                if (L0 != null || R0 != null) {
                    val hasXf = (L0 != null && p.fadeIn > 0.01f && L0.fadeOut > 0.01f) || (R0 != null && p.fadeOut > 0.01f && R0.fadeIn > 0.01f)
                    androidx.compose.material3.DropdownMenuItem(text = { Text(if (hasXf) "Remove Crossfade" else "Create Crossfade (Ctrl+Alt+F)", fontSize = 12.sp) }, onClick = {
                        menu = false
                        val xf = if (hasXf) 0f else 0.25f
                        L0?.let { it.fadeOut = xf.coerceAtMost(it.len * 0.5f); p.fadeIn = xf.coerceAtMost(p.len * 0.5f) }
                        R0?.let { it.fadeIn = xf.coerceAtMost(it.len * 0.5f); p.fadeOut = xf.coerceAtMost(p.len * 0.5f) }
                        ui.arrPush()
                    })
                }
            }
            androidx.compose.material3.DropdownMenuItem(text = { Text("Copy", fontSize = 12.sp) }, onClick = { menu = false; a.selPlace = p; ui.arrCopySel() })
            androidx.compose.material3.DropdownMenuItem(text = { Text("Paste (after)", fontSize = 12.sp) }, onClick = { menu = false; a.selPlace = p; ui.arrPaste() })
            androidx.compose.material3.DropdownMenuItem(text = { Text("Repeat ×4", fontSize = 12.sp) }, onClick = { menu = false; a.selPlace = p; ui.arrRepeatSel(4) })
            androidx.compose.material3.DropdownMenuItem(text = { Text("Duplicate (after)", fontSize = 12.sp) }, onClick = { menu = false; ui.arrDuplicatePlace(p) })
            androidx.compose.material3.DropdownMenuItem(text = { Text("Delete", fontSize = 12.sp, color = Pal.red) }, onClick = { menu = false; if (a.selPlace === p) a.selPlace = null; a.places.remove(p); ui.arrPush() })
            androidx.compose.material3.DropdownMenuItem(text = { Text("Create Alias", fontSize = 12.sp) }, onClick = { menu = false; a.places.add(Place(p.track, p.scene, p.start + p.len, p.len).also { it.off = p.off; it.fade = p.fade }); ui.arrPush() })
            if (alias) androidx.compose.material3.DropdownMenuItem(text = { Text("Make Unique", fontSize = 12.sp) }, onClick = { menu = false; ui.arrMakeUnique(t, p) })
            if (clip != null && clip.code.isNotEmpty()) {
                androidx.compose.material3.DropdownMenuItem(text = { Text("Edit Code ⌁", fontSize = 12.sp) }, onClick = { menu = false; ui.openStrudelCode(t, p.scene) })
                androidx.compose.material3.DropdownMenuItem(text = { Text("Make Unique / Bake MIDI", fontSize = 12.sp) }, onClick = { menu = false; ui.arrMakeUniqueBake(t, p) })
            }
            androidx.compose.material3.HorizontalDivider()
            Row(Modifier.padding(horizontal = 10.dp, vertical = 5.dp), horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {   // цвет клипа (как в Live: палитра в меню)
                val tg = if (p in a.multi) a.multi.toList() else listOf(p)
                Box(Modifier.size(16.dp).background(Pal.panel2, RoundedCornerShape(3.dp)).clickable { tg.forEach { q -> q.color = -1 }; ui.arrPush(); menu = false }) { Text("⟲", fontSize = 10.sp, color = Pal.dim, modifier = Modifier.align(Alignment.Center)) }
                for (ci in Pal.trackColors.indices) Box(Modifier.size(16.dp).background(Pal.trackColor(ci), RoundedCornerShape(3.dp)).clickable { tg.forEach { q -> q.color = ci }; ui.arrPush(); menu = false })
            }
            androidx.compose.material3.DropdownMenuItem(text = { Text("Rename", fontSize = 12.sp) }, onClick = { menu = false; ui.selTrack = t.id; ui.selScene = p.scene; ui.dialog = "renameClip" })
            androidx.compose.material3.DropdownMenuItem(text = { Text(if (p.muted) "Activate" else "Deactivate", fontSize = 12.sp) }, onClick = { menu = false; p.muted = !p.muted; ui.arrPush() })
            if (clip != null && !clip.empty) androidx.compose.material3.DropdownMenuItem(text = { Text("Consolidate", fontSize = 12.sp) }, onClick = { menu = false; ui.arrConsolidate(t, p) })
            androidx.compose.material3.DropdownMenuItem(text = { Text("Cut", fontSize = 12.sp) }, onClick = { menu = false; a.selPlace = p; ui.arrCopySel(); a.places.remove(p); a.selPlace = null; ui.arrPush() })
            androidx.compose.material3.DropdownMenuItem(text = { Text("Loop Selection", fontSize = 12.sp) }, onClick = { menu = false; a.loopS = p.start; a.loopE = p.start + p.len; a.loopOn = true; ui.arrLoopPush() })
            androidx.compose.material3.DropdownMenuItem(text = { Text("Zoom to Selection", fontSize = 12.sp) }, onClick = {
                menu = false; a.selStart = p.start; a.selEnd = p.start + p.len
                a.zoom = (900f / max(1f, p.len)).coerceIn(8f, 160f)
            })
            if (clip != null && !clip.empty) {
                androidx.compose.material3.DropdownMenuItem(text = { Text(if (loopOn) "Deactivate Loop" else "Activate Loop", fontSize = 12.sp) }, onClick = { menu = false; ui.setClip(t, p.scene, Native.C_LOOP, if (loopOn) 0f else 1f) })
                androidx.compose.material3.DropdownMenuItem(text = { Text("Crop Clip", fontSize = 12.sp) }, onClick = { menu = false; ui.cropClip(t, p.scene) })
                if (clip.type == 1) {
                    androidx.compose.material3.DropdownMenuItem(text = { Text("Reverse Clip", fontSize = 12.sp) }, onClick = { menu = false; ui.setClip(t, p.scene, Native.C_REVERSE, if ((clip.info.getOrNull(18) ?: 0f) > 0.5f) 0f else 1f) })
                    androidx.compose.material3.DropdownMenuItem(text = { Text("Slice to New MIDI Track", fontSize = 12.sp) }, onClick = { menu = false; ui.clipToSampler(t, p.scene, 2, 0, 16, 0.55f) })
                }
                androidx.compose.material3.DropdownMenuItem(text = { Text("Bounce Track", fontSize = 12.sp) }, onClick = { menu = false; ui.arrBounceTrack(t, p) })
            }
            androidx.compose.material3.HorizontalDivider()
            if (clickBeat > p.start + 0.05f && clickBeat < p.start + p.len - 0.05f) {
                androidx.compose.material3.DropdownMenuItem(text = { Text("Split Here (${bbsText(clickBeat)})", fontSize = 12.sp) }, onClick = { menu = false; ui.arrSplit(p, clickBeat) })
            }
            androidx.compose.material3.DropdownMenuItem(text = { Text("Split at Playhead", fontSize = 12.sp) }, onClick = { menu = false; ui.arrSplit(p, ui.snapBeat()) })
            androidx.compose.material3.DropdownMenuItem(text = { Text("Grid: 1 Bar / 1/4 / 1/16", fontSize = 11.sp, color = Pal.dim) }, onClick = {
                menu = false; a.snap = when { a.snap >= 4f -> 1f; a.snap >= 1f -> 0.25f; else -> 4f }
            })
        }
    }
}
fun UiState.arrSplit(p: Place, at: Float) {
    if (at <= p.start + 0.1f || at >= p.start + p.len - 0.1f) { message = "Split inside the block"; return }
    val q = Place(p.track, p.scene, at, p.start + p.len - at); q.off = p.off + (at - p.start); q.fade = arr.autoFade
    p.len = at - p.start
    if (arr.autoFade) { val xf = min(0.125f, min(p.len, q.len) * 0.4f); p.fadeOut = xf; q.fadeIn = xf }
    arr.places.add(q); arr.selPlace = q; arrPush()
}

private fun splitAtBeat(places: MutableList<Place>, trackId: Int?, at: Float, autoFade: Boolean) {
    val hits = places.filter { (trackId == null || it.track == trackId) && at > it.start + 0.05f && at < it.start + it.len - 0.05f }
    for (p in hits) {
        val q = Place(p.track, p.scene, at, p.start + p.len - at).also { it.off = p.off + (at - p.start); it.fade = autoFade; it.muted = p.muted; it.color = p.color }
        p.len = at - p.start
        places.add(q)
    }
}

fun UiState.arrSplitSelection(allTracks: Boolean = false) {
    val s0 = arr.selStart; val e0 = arr.selEnd
    if (e0 <= s0 + 0.05f) return
    val tid = if (allTracks) null else selectedTrack?.id
    splitAtBeat(arr.places, tid, s0, arr.autoFade)
    splitAtBeat(arr.places, tid, e0, arr.autoFade)
    arrPush()
}

fun UiState.arrDuplicateTime(allTracks: Boolean = false) {
    val s0 = arr.selStart; val e0 = arr.selEnd; val span = e0 - s0
    if (span <= 0.05f) return
    val tid = if (allTracks) null else selectedTrack?.id
    splitAtBeat(arr.places, tid, s0, arr.autoFade)
    splitAtBeat(arr.places, tid, e0, arr.autoFade)
    if (allTracks) {
        for (p in arr.places) if (p.start >= e0 - 1e-4f) p.start += span
    }
    val copies = arr.places.filter { (tid == null || it.track == tid) && it.start >= s0 - 1e-4f && it.start + it.len <= e0 + 1e-4f }
        .map { Place(it.track, it.scene, it.start + span, it.len).also { c -> c.off = it.off; c.fade = it.fade; c.fadeIn = it.fadeIn; c.fadeOut = it.fadeOut; c.muted = it.muted } }
    arr.places.addAll(copies)
    arr.dupAutoRange(tid, s0, e0, span, allTracks)
    arr.selStart = e0; arr.selEnd = e0 + span
    arrPush()
}

fun UiState.arrDeleteTime(ripple: Boolean = false, allTracks: Boolean = false) {
    val s0 = arr.selStart; val e0 = arr.selEnd; val span = e0 - s0
    if (span <= 0.05f) return
    val tid = if (allTracks) null else selectedTrack?.id
    splitAtBeat(arr.places, tid, s0, arr.autoFade)
    splitAtBeat(arr.places, tid, e0, arr.autoFade)
    arr.places.removeAll { (tid == null || it.track == tid) && it.start >= s0 - 1e-4f && it.start + it.len <= e0 + 1e-4f }
    arr.delAutoRange(tid, s0, e0, ripple)
    if (ripple) {
        for (p in arr.places) if ((tid == null || p.track == tid) && p.start >= e0 - 1e-4f) p.start = max(0f, p.start - span)
        arr.selEnd = s0
    }
    arrPush()
}

private fun trimOverlappedPlaces(places: MutableList<Place>, p: Place, autoFade: Boolean) {
    val s0 = p.start; val e0 = p.start + p.len
    val toRemove = ArrayList<Place>()
    val toAdd = ArrayList<Place>()
    for (o in places) {
        if (o === p || o.track != p.track) continue
        val os = o.start; val oe = o.start + o.len
        if (oe <= s0 + 1e-3f || os >= e0 - 1e-3f) continue
        if (os >= s0 - 1e-3f && oe <= e0 + 1e-3f) {
            toRemove.add(o)
        } else if (os < s0 - 1e-3f && oe > e0 + 1e-3f) {
            val right = Place(o.track, o.scene, e0, oe - e0).also {
                it.off = o.off + (e0 - os); it.fade = o.fade; it.fadeIn = o.fadeIn; it.fadeOut = o.fadeOut; it.muted = o.muted; it.color = o.color
            }
            o.len = s0 - os
            if (autoFade) { val xf = min(0.125f, min(o.len, p.len) * 0.4f); o.fade = true; o.fadeOut = xf; p.fade = true; p.fadeIn = xf }
            toAdd.add(right)
        } else if (os < s0 - 1e-3f) {
            o.len = (s0 - os).coerceAtLeast(0.0625f)
            if (autoFade) { val xf = min(0.125f, min(o.len, p.len) * 0.4f); o.fade = true; o.fadeOut = xf; p.fade = true; p.fadeIn = xf }
        } else {
            val cut = e0 - os
            o.start = e0; o.off += cut; o.len = (oe - e0).coerceAtLeast(0.0625f)
            if (autoFade) { val xf = min(0.125f, min(o.len, p.len) * 0.4f); p.fade = true; p.fadeOut = xf; o.fade = true; o.fadeIn = xf }
        }
    }
    places.removeAll(toRemove)
    places.addAll(toAdd)
}

/** Make Unique: копия клипа уходит в свободную сцену этой дорожки, блок перенаправляется на копию. */
fun UiState.arrMakeUnique(t: TrackUi, p: Place) {
    val free = t.clips.indexOfFirst { it.empty }
    if (free < 0) { message = "No free scene on this track"; return }
    transferClip(t, p.scene, t, free, copy = true); p.scene = free; arrPush()
}

/** Развязка Alias с запеканием: копия клипа в свободную сцену, у копии Strudel-код очищен (ноты остаются обычным MIDI). */
fun UiState.arrMakeUniqueBake(t: TrackUi, p: Place) {
    arrMakeUnique(t, p); val c = t.clips.getOrNull(p.scene) ?: return
    scope.launch { delay(200); bakeStrudel(t, p.scene) }
}

/** Редактор огибающей: тап — добавить точку, перетаскивание — двигать, долгое нажатие — удалить. */
@Composable
private fun LaneEditor(ui: UiState, t: TrackUi, dens: androidx.compose.ui.unit.Density) {
    val a = ui.arr; val param = a.laneParam; val ln = a.lane(if (param in 5..6) -1 else t.id, param)
    val lo = if (param == 1) -1f else 0f
    fun toY(v: Float, h: Float) = h * (1f - (v - lo) / (1f - lo))
    fun snapB(b: Float): Float = if (a.snap > 0f && !MouseMods.shift) (b / a.snap).roundToInt() * a.snap else b
    fun magnet(v: Float): Float { if (MouseMods.shift) return v; for (m in floatArrayOf(0f, 0.25f, 0.5f, 0.75f, 1f, -1f, -0.5f)) if (kotlin.math.abs(v - m) < 0.03f && m >= lo) return m; return v }
    fun evalCurve(f: Float, cv: Float): Float = if (kotlin.math.abs(cv) < 1e-4f) f else if (cv > 0f) 1f - Math.pow((1f - f).toDouble(), (1f + cv * 3f).toDouble()).toFloat() else Math.pow(f.toDouble(), (1f - cv * 3f).toDouble()).toFloat()
    fun segHit(b: Float): Int {
        val sp = ln.pts.sortedBy { it.beat }
        for (i in 0 until sp.size - 1) {
            if (!sp[i].hold && b > sp[i].beat + 0.1f && b < sp[i + 1].beat - 0.1f) return ln.pts.indexOf(sp[i])
        }
        return -1
    }
    var drag by remember { mutableIntStateOf(-1) }
    var segDrag by remember { mutableIntStateOf(-1) }
    var segRightIdx by remember { mutableIntStateOf(-1) }
    var segStartY by remember { mutableFloatStateOf(0f) }
    var segStartCv by remember { mutableFloatStateOf(0f) }
    var segStartV1 by remember { mutableFloatStateOf(0f) }
    var segStartV2 by remember { mutableFloatStateOf(0f) }
    var last by remember { mutableFloatStateOf(-1f) }
    val laneBg = if (Pal.live) Color(0xFF23262B) else Color(0xFF0E131B)
    Canvas(Modifier.fillMaxWidth().height(LANE_H).background(laneBg)
        .mouseButtons(onSecondary = { o -> val i = nearest(ln, o.x / dens.density / a.zoom); if (i >= 0) { ln.pts.removeAt(i); ui.arrPush() } })   // ПКМ: удалить ближайшую точку
        .pointerInput(t.id, param, a.zoom, a.autoMode) {
            detectTapGestures(onTap = { o ->
                if (a.autoMode != 0 || ln.pts.size >= 256) return@detectTapGestures
                val bHit = o.x / dens.density / a.zoom; val hit = nearest(ln, bHit)
                if (hit >= 0) { drag = hit; return@detectTapGestures }
                val b = max(0f, snapB(bHit)); val v = lo + (1f - o.y / size.height) * (1f - lo)
                ln.pts.add(AutoPt(b, magnet(v.coerceIn(lo, 1f)))); ui.arrPush()
            }, onDoubleTap = { o ->
                val bHit = o.x / dens.density / a.zoom
                val i = nearest(ln, bHit)
                if (i >= 0) { ln.pts.removeAt(i); drag = -1; ui.arrPush() }
                else { val si = segHit(bHit); if (si >= 0) { val q = ln.pts[si]; ln.pts[si] = AutoPt(q.beat, q.v, q.hold, 0f); ui.arrPush() } }
            }, onLongPress = { o ->
                val i = nearest(ln, o.x / dens.density / a.zoom); if (i >= 0) { val q = ln.pts[i]; ln.pts[i] = AutoPt(q.beat, q.v, !q.hold); ui.arrPush() }
            })
        }
        .pointerInput(t.id, param, a.zoom, a.autoMode) {
            detectDragGestures(onDragStart = { o ->
                val b0 = o.x / dens.density / a.zoom
                drag = if (a.autoMode == 0 && !MouseMods.alt) nearest(ln, b0) else -1
                segDrag = -1; segRightIdx = -1
                if (a.autoMode == 0 && drag < 0) {
                    if (!MouseMods.alt && a.selEnd > a.selStart + 0.05f && b0 in a.selStart..a.selEnd && ln.pts.size <= 250) {
                        val baseV = if (ln.pts.isEmpty()) 0.8f else {
                            val sp = ln.pts.sortedBy { it.beat }
                            val idx = sp.indexOfLast { it.beat <= b0 }
                            if (idx < 0) sp.first().v else sp[idx].v
                        }
                        ln.pts.removeAll { it.beat in (a.selStart - 1e-4f)..(a.selEnd + 1e-4f) }
                        val pL = AutoPt(a.selStart + 0.01f, baseV); val pR = AutoPt(a.selEnd - 0.01f, baseV)
                        ln.pts.add(AutoPt(a.selStart, baseV)); ln.pts.add(pL); ln.pts.add(pR); ln.pts.add(AutoPt(a.selEnd, baseV))
                        segDrag = ln.pts.indexOf(pL); segRightIdx = ln.pts.indexOf(pR)
                    } else {
                        segDrag = segHit(b0)
                        if (segDrag in ln.pts.indices) {
                            val q = ln.pts[segDrag]
                            val rPt = ln.pts.filter { it.beat > q.beat }.minByOrNull { it.beat }
                            segRightIdx = if (rPt != null) ln.pts.indexOf(rPt) else -1
                        }
                    }
                }
                segStartY = o.y
                segStartCv = if (segDrag in ln.pts.indices) ln.pts[segDrag].curve else 0f
                segStartV1 = if (segDrag in ln.pts.indices) ln.pts[segDrag].v else 0f
                segStartV2 = if (segRightIdx in ln.pts.indices) ln.pts[segRightIdx].v else segStartV1
                last = -1f
            }, onDragEnd = { drag = -1; segDrag = -1; segRightIdx = -1; ui.arrPush() }) { ch, _ ->
                ch.consume()
                val b = max(0f, snapB(ch.position.x / dens.density / a.zoom)); val v = magnet((lo + (1f - ch.position.y / size.height) * (1f - lo)).coerceIn(lo, 1f))
                if (a.autoMode == 0) {
                    if (drag in ln.pts.indices) { val q = ln.pts[drag]; ln.pts[drag] = AutoPt(b, v, q.hold, q.curve) }
                    else if (segDrag in ln.pts.indices) {
                        val q = ln.pts[segDrag]
                        if (MouseMods.alt) {
                            val dir = if (segRightIdx in ln.pts.indices && ln.pts[segRightIdx].v >= q.v) 1f else -1f
                            val ncv = (segStartCv + ((segStartY - ch.position.y) / (size.height.coerceAtLeast(24).toFloat() * 0.6f)) * dir).coerceIn(-1f, 1f)
                            ln.pts[segDrag] = AutoPt(q.beat, q.v, q.hold, ncv)
                        } else {
                            val dv = ((segStartY - ch.position.y) / size.height.coerceAtLeast(24).toFloat()) * (1f - lo)
                            ln.pts[segDrag] = AutoPt(q.beat, magnet((segStartV1 + dv).coerceIn(lo, 1f)), q.hold, q.curve)
                            if (segRightIdx in ln.pts.indices) {
                                val r = ln.pts[segRightIdx]
                                ln.pts[segRightIdx] = AutoPt(r.beat, magnet((segStartV2 + dv).coerceIn(lo, 1f)), r.hold, r.curve)
                            }
                        }
                    }
                }
                else {     // Pencil: точки на шаге сетки; Spray: ступенчатые Hold-точки
                    val st = if (a.snap > 0f) a.snap else 0.25f; val bq = (b / st).roundToInt() * st
                    if (bq != last && ln.pts.size < 256) { last = bq; val i = ln.pts.indexOfFirst { kotlin.math.abs(it.beat - bq) < 1e-3f }; val np = AutoPt(bq, v, a.autoMode == 2)
                        if (i >= 0) ln.pts[i] = np else ln.pts.add(np) }
                }
            }
        }) {
        val ppb = a.zoom * dens.density
        for (q in 1..3) { val y = size.height * (q / 4f); drawLine(Color.White.copy(alpha = if (q == 2) 0.14f else 0.06f), Offset(0f, y), Offset(size.width, y), 1f) }
        val stepB = if (ppb >= 24f) 1f else 4f; var gb = 0f
        while (gb * ppb <= size.width) { val bar = kotlin.math.abs(gb % 4f) < 1e-3f; drawLine(Color.White.copy(alpha = if (bar) 0.12f else 0.05f), Offset(gb * ppb, 0f), Offset(gb * ppb, size.height), 1f); gb += stepB }
        val pts = ln.pts.sortedBy { it.beat }
        if (pts.isNotEmpty()) {
            val path = Path(); path.moveTo(0f, toY(pts[0].v, size.height))
            for ((i, p) in pts.withIndex()) {
                val prev = pts.getOrNull(i - 1)
                if (prev != null) {
                    if (prev.hold) { path.lineTo(p.beat * ppb, toY(prev.v, size.height)); path.lineTo(p.beat * ppb, toY(p.v, size.height)) }
                    else if (kotlin.math.abs(prev.curve) > 1e-3f) {
                        for (st in 1..12) { val f = st / 12f; val bx = prev.beat + (p.beat - prev.beat) * f; val vy = prev.v + (p.v - prev.v) * evalCurve(f, prev.curve); path.lineTo(bx * ppb, toY(vy, size.height)) }
                    } else path.lineTo(p.beat * ppb, toY(p.v, size.height))
                } else path.lineTo(p.beat * ppb, toY(p.v, size.height))
            }
            path.lineTo(size.width, toY(pts.last().v, size.height))
            val fill = Path().apply {
                addPath(path)
                lineTo(size.width, size.height)
                lineTo(0f, size.height)
                close()
            }
            drawPath(fill, t.colorC.copy(alpha = 0.22f))
            drawPath(path, t.colorC, style = Stroke(2.2f))
            for (i in 0 until pts.size - 1) {
                val p0 = pts[i]; val p1 = pts[i + 1]
                if (!p0.hold && (p1.beat - p0.beat) * ppb >= 18f) {
                    val mx = (p0.beat + p1.beat) * 0.5f * ppb
                    val my = toY(p0.v + (p1.v - p0.v) * evalCurve(0.5f, p0.curve), size.height)
                    drawCircle(if (kotlin.math.abs(p0.curve) > 1e-3f) Pal.orange else Color.White.copy(alpha = 0.55f), 3f, Offset(mx, my))
                }
            }
            for (p in pts) {
                val c = Offset(p.beat * ppb, toY(p.v, size.height))
                if (p.hold) drawRect(Pal.orange, Offset(c.x - 4.5f, c.y - 4.5f), Size(9f, 9f))
                else {
                    drawCircle(t.colorC, 5.5f, c)
                    drawCircle(Color.White, 2.2f, c)
                }
            }
            if (drag in ln.pts.indices) {
                val dp = ln.pts[drag]; val lbl = if (param == 1) String.format(java.util.Locale.US, "%+.0f%%", dp.v * 100f) else if (param == 6) String.format(java.util.Locale.US, "%.1f BPM", 60f + dp.v * 140f) else String.format(java.util.Locale.US, "%.0f%%", dp.v * 100f)
                rulerPaint.color = android.graphics.Color.WHITE; rulerPaint.textSize = 10f * dens.density
                drawContext.canvas.nativeCanvas.drawText(lbl, (dp.beat * ppb + 8f).coerceAtMost(size.width - 48f), (toY(dp.v, size.height) - 6f).coerceAtLeast(12f), rulerPaint)
            }
        }
    }
}
private fun nearest(ln: Lane, beat: Float): Int { var bi = -1; var bd = 1e9f; ln.pts.forEachIndexed { i, p -> val d = kotlin.math.abs(p.beat - beat); if (d < bd) { bd = d; bi = i } }; return if (bd < 1.5f) bi else -1 }

@Composable
private fun PinnedRetMasterDock(ui: UiState, hs: ScrollState, showLauncher: Boolean, dens: androidx.compose.ui.unit.Density) {
    val a = ui.arr
    val totalW = (a.end() * a.zoom).dp
    val rows = listOf(
        Triple("A-Return", Color(0xFF00E5FF), 2),
        Triple("B-Return", Color(0xFFA855F7), 3),
        Triple("Master", Pal.orange, 6)
    )
    Column(Modifier.fillMaxWidth().background(Pal.panel2).border(1.dp, Pal.orange.copy(alpha = 0.45f))) {
        rows.forEachIndexed { idx, (title, col, laneP) ->
            val ln = a.lane(-1, laneP)
            val volVal = when (idx) {
                0 -> ui.project.getOrElse(2) { 0.85f }
                1 -> ui.project.getOrElse(3) { 0.85f }
                else -> ui.project.getOrElse(1) { 0.85f }
            }.coerceIn(0f, 1f)
            Row(Modifier.fillMaxWidth().height(28.dp).border(0.5.dp, Pal.line), verticalAlignment = Alignment.CenterVertically) {
                val tlBlock: @Composable () -> Unit = {
                    Box(Modifier.weight(1f).fillMaxHeight().horizontalScroll(hs)) {
                        Canvas(Modifier.width(totalW).fillMaxHeight().background(Color(0xFF1A1D24))
                            .pointerInput(laneP, a.zoom) {
                                detectTapGestures(onTap = { o ->
                                    if (ln.pts.size < 256) {
                                        val b = o.x / dens.density / a.zoom
                                        val v = (1f - o.y / size.height).coerceIn(0f, 1f)
                                        ln.pts.add(AutoPt(b, v)); ui.arrPush()
                                    }
                                }, onLongPress = { o ->
                                    val i = nearest(ln, o.x / dens.density / a.zoom)
                                    if (i >= 0) { ln.pts.removeAt(i); ui.arrPush() }
                                })
                            }) {
                            val ppb = a.zoom * dens.density
                            val pts = ln.pts.sortedBy { it.beat }
                            if (pts.isNotEmpty()) {
                                val pth = Path().apply { moveTo(0f, size.height * (1f - pts[0].v)) }
                                for (pt in pts) pth.lineTo(pt.beat * ppb, size.height * (1f - pt.v))
                                pth.lineTo(size.width, size.height * (1f - pts.last().v))
                                drawPath(pth, col, style = Stroke(1.8f))
                                for (pt in pts) drawCircle(col, 4f, Offset(pt.beat * ppb, size.height * (1f - pt.v)))
                            }
                            if (ui.playing && a.on) { ui.frame; drawLine(Pal.green, Offset(ui.phBeat * ppb, 0f), Offset(ui.phBeat * ppb, size.height), 1.5f) }
                        }
                    }
                }
                val hdBlock: @Composable () -> Unit = {
                    Row(Modifier.width(HEAD_W).fillMaxHeight().background(Pal.panel).padding(horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        Box(Modifier.width(56.dp).height(22.dp).background(col, RoundedCornerShape(2.dp)).padding(horizontal = 4.dp), contentAlignment = Alignment.CenterStart) {
                            Text(title, color = Color.Black, fontSize = 9.sp, maxLines = 1)
                        }
                        Canvas(Modifier.weight(1f).height(11.dp).clip(RoundedCornerShape(2.dp)).background(Color(0xFF22252A))
                            .pointerInput(idx) {
                                detectDragGestures { ch, _ ->
                                    ch.consume()
                                    val nv = (ch.position.x / size.width.toFloat()).coerceIn(0f, 1f)
                                    if (idx == 0) ui.setRet(0, 0, nv) else if (idx == 1) ui.setRet(1, 0, nv) else ui.setMaster(0, nv)
                                }
                            }) {
                            drawRect(col, Offset.Zero, Size(size.width * volVal, size.height))
                        }
                        Text("${(volVal * 100).roundToInt()}%", color = Pal.dim, fontSize = 8.sp, modifier = Modifier.width(26.dp))
                    }
                }
                if (Pal.live) {
                    tlBlock()
                    if (showLauncher) Spacer(Modifier.width(104.dp).fillMaxHeight().background(Pal.panel))
                    hdBlock()
                } else {
                    hdBlock()
                    if (showLauncher) Spacer(Modifier.width(104.dp).fillMaxHeight().background(Pal.panel))
                    tlBlock()
                }
            }
        }
    }
}

fun UiState.updateBrowserHover(rootPos: Offset, density: Float) {
    val a = arr; val bnd = a.timelineBounds
    if (tab != 1 || bnd.isEmpty || !bnd.contains(rootPos)) { BrowserDrag.hoverTrack = -1; BrowserDrag.hoverBeat = -1f; return }
    val rulerPx = RULER.value * density; val rowPx = ROW.value * density; val lanePx = LANE_H.value * density
    val relY = rootPos.y - bnd.top - rulerPx + arrVs.value.toFloat()
    val vis = visible()
    var acc = 0f; var foundId = -1
    for (tr in vis) {
        val hTr = rowPx + (if (selTrack == tr.id && a.autoOpen) lanePx else 0f)
        if (relY >= acc && relY < acc + hTr) { foundId = tr.id; break }
        acc += hTr
    }
    if (foundId < 0) { BrowserDrag.hoverTrack = -1; BrowserDrag.hoverBeat = -1f; return }
    val ppb = a.zoom * density
    var beat = max(0f, (rootPos.x - bnd.left) / ppb)
    if (a.snap > 0f && !MouseMods.shift) beat = (beat / a.snap).roundToInt() * a.snap
    BrowserDrag.hoverTrack = foundId
    BrowserDrag.hoverBeat = beat
}

fun UiState.dropBrowserEntryToArrange(e: Entry, trackId: Int, beat: Float) {
    if (isVideoFileName(e.name)) { loadVideoFile(e.name, e.uri, tracks.firstOrNull { it.id == trackId }, beat); return }
    val ext = e.name.substringAfterLast(".", "").lowercase()
    val isMid = ext == "mid" || ext == "midi"
    var t = tracks.firstOrNull { it.id == trackId } ?: return
    if (t.isGroup) return
    if (isMid && !t.isInst) { t = addTrack(1) ?: return }
    if (!isMid && t.isInst) {
        selTrack = t.id; smartLoad(e); return
    }
    selTrack = t.id
    val freeSc = (0 until sceneCount).firstOrNull { t.clips[it].empty } ?: 0
    selScene = freeSc
    if (isMid) {
        loadMidiClip(t, freeSc, e.uri)
    } else {
        loadAudio(t.id, freeSc, e.uri)
    }
    arrAddClipAt(t, freeSc, beat)
    message = L("${e.name} → ${t.name} (${bbsText(beat)})", "${e.name} → ${t.name} (${bbsText(beat)})")
}
