package com.minidaw.app

import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import kotlin.math.*
import kotlin.random.Random

private val SS_BG = Color(0xFF0C0B16)
private val SS_PANEL = Color(0xFF141324)
private val SS_BTN = Color(0xFF1E1C33)
private val SS_BORDER = Color(0xFF343158)
private val SLOT_COLS = listOf(Color(0xFF569DFF), Color(0xFFA855F7), Color(0xFFEC4899), Color(0xFF22D3EE))
private val SLICE_MODES = listOf("Trans", "RMS", "1/8", "1/16", "÷16")
private val SCALE_NAMES = listOf("Chrom", "Minor", "Major", "Penta", "Oct+5")
private val SCALE_MASKS = listOf(0, 0b101011010101, 0b101010110101, 0b010010101001, 0b000010000001)

private val RHYTHM_PRESETS = listOf(
    "Tresillo 54" to intArrayOf(0, 0, 1, 2, 2, 1, 3, 4, 0, 0, 1, 2, 5, 5, 6, 7),
    "1/16 Straight" to intArrayOf(0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15),
    "Syncopated" to intArrayOf(0, -1, 1, 2, -1, 3, 1, 4, 0, -1, 2, 3, 5, 6, -1, 7),
    "ABAC Pattern" to intArrayOf(0, 1, 0, 2, 3, 4, 3, 5, 0, 1, 0, 2, 6, 6, 7, 7),
    "Stutter Roll" to intArrayOf(0, 0, 0, 1, 2, 2, 3, 4, 0, 0, 1, 2, 3, 4, 5, 6),
    "Halftime" to intArrayOf(0, 2, 1, 3, 0, 2, 4, 5, 0, 2, 1, 3, 6, 4, 7, 5)
)

private fun slicerSyncClip(ui: UiState, t: TrackUi, ext: FloatArray, autoLaunch: Boolean) {
    val sc = ui.selScene.coerceIn(0, ui.sceneCount - 1)
    val notes = ArrayList<Float>(64)
    for (s in 0 until 16) {
        val b = 16 + s * 8
        val sl = ext[b + 0].roundToInt(); val slc = ext[b + 1].roundToInt()
        if (sl >= 0) { notes.add(s * 0.25f); notes.add(0.22f); notes.add((36 + slc.coerceIn(0, 48)).toFloat()); notes.add(0.92f) }
    }
    if (notes.isNotEmpty()) {
        val wasEmpty = t.clips.getOrNull(sc)?.empty == true
        ui.hist.purge("c:${t.id}:$sc:")
        Native.setClipNotes(t.id, sc, notes.toFloatArray(), notes.size / 4, 4f)
        t.clips.getOrNull(sc)?.name = "Slicer ${sc + 1}"
        ui.noteRev++
        if (autoLaunch && wasEmpty) { ui.press(t, sc); ui.release(t, sc) }
    }
}

private fun slicerRandomize(ui: UiState, t: TrackUi, ext: FloatArray, mode: Int, presetIdx: Int = -1) {
    val loaded = (0 until 4).mapNotNull { slot ->
        val frames = ext[152 + slot].toInt(); val sc = ext[156 + slot].toInt().coerceAtLeast(1)
        if (frames > 64) slot to sc else null
    }
    if (loaded.isEmpty()) { ui.message = L("Загрузите сэмпл через Browser -> Load", "Load a sample via Browser -> Load"); return }
    val pIdx = if (presetIdx >= 0) presetIdx % RHYTHM_PRESETS.size else Random.nextInt(RHYTHM_PRESETS.size)
    ui.setExt(t, 149, pIdx.toFloat())
    val formula = RHYTHM_PRESETS[pIdx].second
    val motifMap = HashMap<Int, Pair<Int, Int>>()
    for (k in 0..15) { val pick = loaded[Random.nextInt(loaded.size)]; motifMap[k] = pick.first to Random.nextInt(pick.second) }
    for (s in 0 until 16) {
        val b = 16 + s * 8
        if ((ext[b + 7].roundToInt() and 2) != 0) continue
        val fVal = formula[s]
        if (mode == 0 || mode == 2) {
            if (fVal < 0) ui.setExt(t, b + 0, -1f)
            else {
                val pair = motifMap[fVal] ?: loaded[0]
                ui.setExt(t, b + 0, pair.first.toFloat())
                if (mode == 0) ui.setExt(t, b + 1, pair.second.toFloat())
            }
        }
        if (mode == 1 && ext[b + 0] >= 0f) {
            val pick = loaded[Random.nextInt(loaded.size)]
            ui.setExt(t, b + 0, pick.first.toFloat()); ui.setExt(t, b + 1, Random.nextInt(pick.second).toFloat())
        }
        if (mode == 0) {
            ui.setExt(t, b + 2, if (Random.nextFloat() < 0.35f) (0.25f + Random.nextFloat() * 0.55f) else 1f)
            ui.setExt(t, b + 3, if (Random.nextFloat() < 0.25f) ((Random.nextFloat() - 0.5f) * 1.4f) else 0f)
            ui.setExt(t, b + 4, if (Random.nextFloat() < 0.22f) (2 + Random.nextInt(3)).toFloat() else 1f)
            val prevFlags = ext[b + 7].roundToInt() and 14
            ui.setExt(t, b + 7, (prevFlags or (if (Random.nextFloat() < 0.14f) 1 else 0)).toFloat())
        }
    }
    ui.refreshExt(t); slicerSyncClip(ui, t, t.wtX, true)
}

private fun slicerModAction(ui: UiState, t: TrackUi, ext: FloatArray, action: String) {
    for (s in 0 until 16) {
        val b = 16 + s * 8
        if ((ext[b + 7].roundToInt() and 2) != 0) continue
        when (action) {
            "rndFadeIn" -> ui.setExt(t, b + 3, if (Random.nextFloat() < 0.45f) (-0.25f - Random.nextFloat() * 0.65f) else 0f)
            "rndFadeOut" -> ui.setExt(t, b + 3, if (Random.nextFloat() < 0.45f) (0.25f + Random.nextFloat() * 0.65f) else 0f)
            "clrFades" -> ui.setExt(t, b + 3, 0f)
            "rndGates" -> ui.setExt(t, b + 2, if (Random.nextFloat() < 0.5f) (0.2f + Random.nextFloat() * 0.6f) else 1f)
            "clrGates" -> ui.setExt(t, b + 2, 1f)
            "rndReps" -> ui.setExt(t, b + 4, if (Random.nextFloat() < 0.35f) (2 + Random.nextInt(3)).toFloat() else 1f)
            "clrReps" -> ui.setExt(t, b + 4, 1f)
            "rndPitch" -> ui.setExt(t, b + 5, if (Random.nextFloat() < 0.4f) listOf(-12f, -5f, 0f, 5f, 7f, 12f).random() else 0f)
            "clrPitch" -> ui.setExt(t, b + 5, 0f)
            "rndBus" -> { val fl = ext[b + 7].roundToInt() and 3; ui.setExt(t, b + 7, (fl or (Random.nextInt(3) shl 2)).toFloat()) }
            "clrAll" -> {
                ui.setExt(t, b + 0, 0f); ui.setExt(t, b + 1, s.toFloat()); ui.setExt(t, b + 2, 1f); ui.setExt(t, b + 3, 0f)
                ui.setExt(t, b + 4, 1f); ui.setExt(t, b + 5, 0f); ui.setExt(t, b + 6, 1f); ui.setExt(t, b + 7, 0f); ui.setExt(t, 170 + s, 1f)
            }
        }
    }
    ui.refreshExt(t)
}

private fun slicerBakeToClip(ui: UiState, t: TrackUi, ext: FloatArray) {
    val sc = ui.selScene.coerceIn(0, ui.sceneCount - 1)
    val notes = ArrayList<Float>(64)
    val steps = (4 + t.cfg[31] * 12f).roundToInt().coerceIn(4, 16)
    val stepLen = if (t.cfg[30] >= 0.5f) 0.25f else 0.5f
    for (s in 0 until steps) {
        val b = 16 + s * 8
        val sl = ext[b + 0].roundToInt(); val slc = ext[b + 1].roundToInt()
        val rep = ext[b + 4].roundToInt().coerceIn(1, 4); val gate = ext[b + 2].coerceIn(0.1f, 1f)
        if (sl >= 0) for (r in 0 until rep) {
            val sub = stepLen / rep; notes.add(s * stepLen + r * sub); notes.add(sub * gate * 0.9f)
            notes.add((36 + slc.coerceIn(0, 48)).toFloat()); notes.add((0.9f * ext[170 + s]).coerceIn(0.1f, 1f))
        }
    }
    ui.hist.purge("c:${t.id}:$sc:")
    Native.setClipNotes(t.id, sc, notes.toFloatArray(), notes.size / 4, steps * stepLen)
    t.clips.getOrNull(sc)?.name = "Slicer Bake"
    ui.noteRev++; ui.message = L("Паттерн запечён в MIDI-клип", "Pattern baked to MIDI clip")
}

@Composable
private fun LunacyKnob(label: String, glyph: String, v: Float, sizeDp: Int = 44, onChange: (Float) -> Unit) {
    var dragging by remember { mutableStateOf(false) }
    var editOpen by remember { mutableStateOf(false) }
    val curV by rememberUpdatedState(v)
    val chg by rememberUpdatedState(onChange)
    if (editOpen) NumEditDialog(label, NumEdit(curV * 100f, 0f, 100f, "%", 0, 5f, 1f) { chg((it / 100f).coerceIn(0f, 1f)) }) { editOpen = false }
    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.width((sizeDp + 14).dp)) {
        Box(Modifier.size(sizeDp.dp)
            .mouseButtons(onMiddleClick = { chg(0.5f) }, onWheel = { dy, _ -> chg((curV - dy * (if (MouseMods.shift) 0.01f else 0.04f)).coerceIn(0f, 1f)); true })
            .pointerInput(label) { detectTapGestures(onDoubleTap = { chg(0.5f) }, onLongPress = { editOpen = true }) }
            .pointerInput(label) {
                var acc = 0f
                detectVerticalDragGestures(onDragStart = { dragging = true; acc = curV }, onDragEnd = { dragging = false }, onDragCancel = { dragging = false }) { ch, dy ->
                    ch.consume()
                    acc = (acc - dy / (if (MouseMods.shift) 550f else 130f)).coerceIn(0f, 1f)
                    chg(acc)
                }
            }, contentAlignment = Alignment.Center) {
            Canvas(Modifier.fillMaxSize()) {
                val sw = 2.8.dp.toPx(); val pad = sw; val sz = Size(size.width - pad * 2, size.height - pad * 2)
                drawCircle(Brush.radialGradient(listOf(Color(0xFF282647), Color(0xFF16152B))), radius = size.minDimension * 0.43f)
                drawArc(SS_BORDER, 135f, 270f, false, Offset(pad, pad), sz, style = Stroke(sw, cap = StrokeCap.Round))
                drawArc(Color.White, 135f, 270f * v.coerceIn(0f, 1f), false, Offset(pad, pad), sz, style = Stroke(sw, cap = StrokeCap.Round))
            }
            Text(if (dragging) "${(v * 100).roundToInt()}%" else glyph, fontSize = if (dragging) 9.sp else 12.sp, fontWeight = FontWeight.Bold, color = Color.White)
        }
        Spacer(Modifier.height(2.dp))
        Text(label, fontSize = 9.sp, color = Color(0xFFC4C2E8), maxLines = 1)
    }
}

@Composable
private fun ConstellationOrbit(ui: UiState, t: TrackUi, ext: FloatArray, activeSlot: Int, curStep: Int, modifier: Modifier) {
    val nodeAngles = listOf(212.0, 148.0, 32.0, -32.0)
    Box(modifier.pointerInput(Unit) {
        detectTapGestures { o ->
            val cx = size.width * 0.5f; val cy = size.height * 0.5f; val rad = min(cx, cy) * 0.80f
            for (i in 0 until 4) {
                val a = Math.toRadians(nodeAngles[i])
                val nx = cx + cos(a).toFloat() * rad; val ny = cy + sin(a).toFloat() * rad
                if (hypot(o.x - nx, o.y - ny) < 26.dp.toPx()) { ui.setExt(t, 0, i.toFloat()); ui.refreshExt(t); return@detectTapGestures }
            }
            val slcCnt = ext[156 + activeSlot].roundToInt().coerceAtLeast(1)
            Native.c(Native.OP_NOTE_ON, t.id, 36 + Random.nextInt(slcCnt), 0, 0.92f)
        }
    }) {
        Canvas(Modifier.fillMaxSize()) {
            val cx = size.width * 0.5f; val cy = size.height * 0.5f; val r = min(cx, cy) * 0.80f
            drawCircle(Brush.radialGradient(listOf(Color(0xFF332D68), Color(0xFF191732), Color(0xFF0C0B16)), Offset(cx, cy), r * 1.18f), r * 1.18f, Offset(cx, cy))
            drawCircle(SS_BORDER.copy(alpha = 0.85f), r, Offset(cx, cy), style = Stroke(1.4.dp.toPx()))
            drawCircle(SS_BORDER.copy(alpha = 0.45f), r * 0.68f, Offset(cx, cy), style = Stroke(1.dp.toPx()))
            drawCircle(SS_BORDER.copy(alpha = 0.30f), r * 0.38f, Offset(cx, cy), style = Stroke(0.8.dp.toPx()))
            val pts = ArrayList<Triple<Offset, Color, Int>>()
            for (s in 0 until 16) {
                val b = 16 + s * 8; val sl = ext[b + 0].roundToInt(); val slc = ext[b + 1].roundToInt()
                if (sl in 0..3 && ext[152 + sl] > 64f) {
                    val baseA = Math.toRadians(nodeAngles[sl])
                    val spread = ((slc % 12) - 5.5) * 0.14
                    val dist = r * (0.22f + ((slc * 7) % 10) * 0.052f)
                    pts.add(Triple(Offset(cx + cos(baseA + spread).toFloat() * dist, cy + sin(baseA + spread).toFloat() * dist), SLOT_COLS[sl], s))
                }
            }
            for (i in 0 until pts.size - 1) drawLine(Color.White.copy(alpha = 0.36f), pts[i].first, pts[i + 1].first, 1.2.dp.toPx())
            for ((pt, c, s) in pts) {
                if (s == curStep) drawCircle(c.copy(alpha = 0.55f), 11.dp.toPx(), pt)
                drawCircle(if (s == curStep) Color.White else c, if (s == curStep) 4.dp.toPx() else 2.6.dp.toPx(), pt)
            }
            val nodeR = (r * 0.17f).coerceIn(10.dp.toPx(), 18.dp.toPx())
            for (i in 0 until 4) {
                val a = Math.toRadians(nodeAngles[i])
                val nx = cx + cos(a).toFloat() * r; val ny = cy + sin(a).toFloat() * r
                val loaded = ext[152 + i] > 64f; val c = SLOT_COLS[i]
                drawCircle(if (loaded) Color(0xFF1A1830) else SS_BTN, nodeR, Offset(nx, ny))
                drawCircle(if (activeSlot == i) Color.White else if (loaded) c else SS_BORDER, nodeR, Offset(nx, ny), style = Stroke(if (activeSlot == i) 2.dp.toPx() else 1.3.dp.toPx()))
                if (loaded) {
                    val base = 392 + i * 48
                    for (k in 0 until 8) {
                        val amp = ext[base + k * 6].coerceIn(0.1f, 1f) * (nodeR * 0.55f)
                        val bx = nx - nodeR * 0.52f + k * (nodeR * 0.15f)
                        drawLine(c, Offset(bx, ny - amp), Offset(bx, ny + amp), 1.3.dp.toPx())
                    }
                } else drawCircle(Color(0xFF64628A), 2.5.dp.toPx(), Offset(nx, ny))
            }
        }
    }
}

@Composable
private fun RibbonSequencer(ui: UiState, t: TrackUi, ext: FloatArray, curStep: Int, editRow: Int, selStep: Int, onSelect: (Int) -> Unit, modifier: Modifier) {
    Row(modifier.clip(RoundedCornerShape(6.dp)).background(Color(0xFF090812)).border(1.dp, SS_BORDER, RoundedCornerShape(6.dp))) {
        for (s in 0 until 16) {
            val b = 16 + s * 8
            val sl = ext[b + 0].roundToInt(); val slc = ext[b + 1].roundToInt()
            val gate = ext[b + 2].coerceIn(0.08f, 1f); val fade = ext[b + 3].coerceIn(-1f, 1f)
            val rep = ext[b + 4].roundToInt().coerceIn(1, 4); val pitch = ext[b + 5].roundToInt()
            val flags = ext[b + 7].roundToInt(); val rev = (flags and 1) != 0; val locked = (flags and 2) != 0; val bus = (flags shr 2) and 3
            val col = if (sl in 0..3) SLOT_COLS[sl] else Color(0xFF282644)
            val active = curStep == s; val isSel = selStep == s
            Box(Modifier.weight(1f).fillMaxHeight()
                .background(if (sl >= 0) col.copy(alpha = if (active) 0.42f else 0.18f) else Color.Transparent)
                .border(if (active || isSel) 1.dp else 0.5.dp, if (active) Color.White else if (isSel) col else SS_BORDER.copy(alpha = 0.5f))
                .pointerInput(s, editRow) {
                    detectTapGestures(onDoubleTap = { ui.setExt(t, b + 7, (flags xor 2).toFloat()); ui.refreshExt(t) }) { onSelect(s) }
                }
                .pointerInput(s, editRow) {
                    detectVerticalDragGestures { ch, dy ->
                        ch.consume(); val d = -dy / 85f
                        when (editRow) {
                            0 -> { val maxS = ext[156 + sl.coerceIn(0, 3)].roundToInt().coerceAtLeast(1); ui.setExt(t, b + 1, (((slc + (d * 8).roundToInt()) % maxS + maxS) % maxS).toFloat()) }
                            1 -> ui.setExt(t, b + 2, (gate + d).coerceIn(0.08f, 1f))
                            2 -> ui.setExt(t, b + 3, (fade + d * 1.4f).coerceIn(-1f, 1f))
                            3 -> ui.setExt(t, b + 4, (rep + (d * 3).roundToInt()).coerceIn(1, 4).toFloat())
                            else -> ui.setExt(t, b + 5, (pitch + (d * 16).roundToInt()).coerceIn(-24, 24).toFloat())
                        }
                        ui.refreshExt(t)
                    }
                }
            ) {
                Canvas(Modifier.fillMaxSize()) {
                    val w = size.width; val h = size.height; val mid = h * 0.52f
                    if (sl in 0..3) {
                        val base = 392 + sl * 48; val pts = 12
                        val top = Path().apply { moveTo(0f, mid) }; val bot = Path().apply { moveTo(0f, mid) }
                        for (k in 0..pts) {
                            val idx = (slc * 3 + k) % 48; val amp = ext[base + idx].coerceIn(0.06f, 1f) * (h * 0.44f)
                            val px = w * k / pts.toFloat(); top.lineTo(px, mid - amp); bot.lineTo(px, mid + amp)
                        }
                        top.lineTo(w, mid); bot.lineTo(w, mid)
                        drawPath(top, col.copy(alpha = 0.85f)); drawPath(bot, col.copy(alpha = 0.65f))
                        if (gate < 0.96f) drawRect(Color(0xC2090812), Offset(w * gate, 0f), Size(w * (1f - gate), h))
                        if (fade < -0.04f) drawLine(Color.White.copy(alpha = 0.85f), Offset(0f, h), Offset(w * abs(fade), h * 0.12f), 1.4.dp.toPx())
                        if (fade > 0.04f) drawLine(Color.White.copy(alpha = 0.85f), Offset(w * (1f - fade), h * 0.12f), Offset(w, h), 1.4.dp.toPx())
                    }
                    if (active) drawLine(Color.White, Offset(0f, 0f), Offset(0f, h), 2.2.dp.toPx())
                }
                Column(Modifier.fillMaxSize().padding(2.dp), verticalArrangement = Arrangement.SpaceBetween) {
                    Text(if (locked) "🔒" else if (rev) "◀" else if (rep > 1) "×$rep" else if (sl >= 0) "${slc + 1}" else "", fontSize = 7.sp, color = Color.White)
                    if (bus > 0 || pitch != 0) Text(if (pitch != 0) "${if (pitch > 0) "+" else ""}$pitch" else "B$bus", fontSize = 7.sp, color = Color(0xFFD0CEFF))
                }
            }
        }
    }
}

@Composable
fun SlicerPanel(ui: UiState, t: TrackUi, bindCol: Color? = null) {
    LaunchedEffect(t.id, ui.tick) { ui.refreshExt(t) }
    val ext = t.wtX; val activeSlot = ext[0].roundToInt().coerceIn(0, 3); val col = SLOT_COLS[activeSlot]
    val seqOn = ext[1] > 0.5f; val curStep = ext[150].roundToInt()
    var editRow by remember { mutableIntStateOf(0) }; var selStep by remember { mutableIntStateOf(0) }
    var modMenu by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().background(SS_BG).padding(4.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Row(Modifier.fillMaxWidth().height(98.dp), horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
            ConstellationOrbit(ui, t, ext, activeSlot, curStep, Modifier.size(96.dp))
            Column(Modifier.weight(1f).fillMaxHeight(), verticalArrangement = Arrangement.SpaceBetween) {
                Row(Modifier.fillMaxWidth().height(22.dp), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                    Btn("Randomize ✦", false, Modifier.weight(1f).fillMaxHeight(), Color.White, SS_BTN) { slicerRandomize(ui, t, ext, 0) }
                    Btn("Slices", false, Modifier.width(44.dp).fillMaxHeight(), col, SS_BTN) { slicerRandomize(ui, t, ext, 1) }
                    Box {
                        Btn("Mod ▾", false, Modifier.width(44.dp).fillMaxHeight(), Color(0xFFA855F7), SS_BTN) { modMenu = true }
                        DropdownMenu(expanded = modMenu, onDismissRequest = { modMenu = false }) {
                            listOf("Rnd Fade In" to "rndFadeIn", "Rnd Fade Out" to "rndFadeOut", "Clear Fades" to "clrFades", "Rnd Gates" to "rndGates", "Rnd Reps" to "rndReps", "Clear All" to "clrAll")
                                .forEach { (lbl, act) -> DropdownMenuItem(text = { Text(lbl, fontSize = 11.sp) }, onClick = { modMenu = false; slicerModAction(ui, t, ext, act) }) }
                        }
                    }
                    Btn(if (seqOn) "ON" else "OFF", seqOn, Modifier.width(32.dp).fillMaxHeight(), Color(0xFF22D3EE), SS_BTN) { ui.setExt(t, 1, if (seqOn) 0f else 1f); ui.refreshExt(t) }
                    Btn("⚡", false, Modifier.width(24.dp).fillMaxHeight(), Color(0xFF569DFF), SS_BTN) { slicerBakeToClip(ui, t, ext) }
                }
                Row(Modifier.fillMaxWidth().height(20.dp), horizontalArrangement = Arrangement.spacedBy(3.dp), verticalAlignment = Alignment.CenterVertically) {
                    val sMode = ext[5 + activeSlot].roundToInt().coerceIn(0, 4)
                    Btn("S${activeSlot + 1} · ${SLICE_MODES[sMode]}", true, Modifier.width(74.dp).fillMaxHeight(), col, SS_BTN) { ui.setExt(t, 5 + activeSlot, ((sMode + 1) % 5).toFloat()); ui.refreshExt(t) }
                    Spacer(Modifier.weight(1f))
                    listOf("Slc", "Gt", "Fd", "Rp", "Pt").forEachIndexed { i, nm -> Btn(nm, editRow == i, Modifier.width(24.dp).fillMaxHeight(), col, SS_BTN) { editRow = i } }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                    LunacyKnob("Gate", "Π", t.cfg[25], 28) { ui.setInst(t, 0, it) }
                    LunacyKnob("Nudge", "◈", ext[4], 28) { ui.setExt(t, 4, it); ui.refreshExt(t) }
                    LunacyKnob("Chance", "%", t.cfg[28], 28) { ui.setInst(t, 3, it) }
                    LunacyKnob("Tight", "▷◁", t.cfg[26], 28) { ui.setInst(t, 1, it) }
                    LunacyKnob("Rnd Pt", "✳", t.cfg[27], 28) { ui.setInst(t, 2, it) }
                }
            }
        }
        RibbonSequencer(ui, t, ext, curStep, editRow, selStep, { selStep = it }, Modifier.fillMaxWidth().weight(1f))
    }
}

@Composable
fun SlicerFull(ui: UiState, t: TrackUi, onClose: () -> Unit = {}) {
    Dialog(onDismissRequest = onClose, properties = wideDialogProperties(dismissOnClickOutside = true)) {
        LaunchedEffect(t.id, ui.tick) { ui.refreshExt(t) }
        val ext = t.wtX; val activeSlot = ext[0].roundToInt().coerceIn(0, 3); val col = SLOT_COLS[activeSlot]
        val curStep = ext[150].roundToInt(); var subTab by remember { mutableIntStateOf(0) }
        var editRow by remember { mutableIntStateOf(0) }; var selStep by remember { mutableIntStateOf(0) }
        var modMenu by remember { mutableStateOf(false) }; var scIdx by remember { mutableIntStateOf(0) }
        var preMenu by remember { mutableStateOf(false) }; var savePreDlg by remember { mutableStateOf(false) }; var preTxt by remember { mutableStateOf("My Slicer") }
        if (savePreDlg) androidx.compose.material3.AlertDialog(onDismissRequest = { savePreDlg = false }, title = { Text(L("Сохранить пресет Slicer", "Save Slicer Preset"), fontSize = 14.sp) }, text = { androidx.compose.material3.OutlinedTextField(value = preTxt, onValueChange = { if (it.length <= 24) preTxt = it }, singleLine = true) }, confirmButton = { Btn("OK", true, Modifier.width(64.dp).height(28.dp), Color(0xFF22D3EE)) { saveSlicerPreset(ui, t, preTxt); savePreDlg = false } }, dismissButton = { Btn(L("Отмена", "Cancel"), false, Modifier.width(72.dp).height(28.dp)) { savePreDlg = false } })
        Column(Modifier.width(740.dp).background(SS_BG, RoundedCornerShape(12.dp)).border(1.dp, SS_BORDER, RoundedCornerShape(12.dp)).padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Btn("⚡ Bake", true, Modifier.width(68.dp).height(28.dp), Color(0xFF569DFF)) { slicerBakeToClip(ui, t, ext) }
                Box { Btn("Presets ▾", true, Modifier.width(74.dp).height(28.dp), Color(0xFF0097A7)) { preMenu = true }; DropdownMenu(expanded = preMenu, onDismissRequest = { preMenu = false }) { DropdownMenuItem(text = { Text(L("+ Сохранить пресет…", "+ Save Preset…"), fontSize = 11.sp) }, onClick = { preMenu = false; savePreDlg = true }); for (nm in listSlicerPresets(ui)) { DropdownMenuItem(text = { Text(text = nm, fontSize = 11.sp) }, onClick = { preMenu = false; loadSlicerPreset(ui, t, nm) }) } } }
                Spacer(Modifier.weight(1f))
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Btn("Randomize ✦", true, Modifier.width(156.dp).height(28.dp), Color(0xFF6C5CE7)) { slicerRandomize(ui, t, ext, 0) }
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        Btn("Samples", true, Modifier.width(76.dp).height(22.dp), Color(0xFF8E44AD)) { slicerRandomize(ui, t, ext, 1) }
                        Btn("Slices", true, Modifier.width(76.dp).height(22.dp), Color(0xFF0097A7)) { slicerRandomize(ui, t, ext, 1) }
                    }
                }
                Spacer(Modifier.weight(1f))
                val sMode = ext[5 + activeSlot].roundToInt().coerceIn(0, 4); val upOnly = ext[3] > 0.5f
                Btn("S${activeSlot + 1} · ${SLICE_MODES[sMode]}", true, Modifier.width(78.dp).height(28.dp), col, SS_BTN) { ui.setExt(t, 5 + activeSlot, ((sMode + 1) % 5).toFloat()); ui.refreshExt(t) }
                Btn(SCALE_NAMES[scIdx], false, Modifier.width(52.dp).height(28.dp), Color(0xFF22D3EE), SS_BTN) { scIdx = (scIdx + 1) % SCALE_NAMES.size; ui.setExt(t, 2, SCALE_MASKS[scIdx].toFloat()); ui.refreshExt(t) }
                Btn(if (upOnly) "↑" else "↕", upOnly, Modifier.width(28.dp).height(28.dp), Color(0xFFA855F7), SS_BTN) { ui.setExt(t, 3, if (upOnly) 0f else 1f); ui.refreshExt(t) }
                Btn("✕", true, Modifier.width(30.dp).height(28.dp), Color(0xFFD81B60)) { onClose() }
            }
            if (subTab == 0) {
                Row(Modifier.fillMaxWidth().height(206.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Spacer(Modifier.weight(0.35f))
                    ConstellationOrbit(ui, t, ext, activeSlot, curStep, Modifier.size(204.dp))
                    Row(Modifier.weight(1f), horizontalArrangement = Arrangement.SpaceEvenly) {
                        LunacyKnob("Gate", "Π", t.cfg[25], 38) { ui.setInst(t, 0, it) }
                        LunacyKnob("Nudge", "◈", ext[4], 38) { ui.setExt(t, 4, it); ui.refreshExt(t) }
                        LunacyKnob("Chance", "%", t.cfg[28], 38) { ui.setInst(t, 3, it) }
                        LunacyKnob("Tight", "▷◁", t.cfg[26], 38) { ui.setInst(t, 1, it) }
                        LunacyKnob("Rnd Pitch", "✳", t.cfg[27], 38) { ui.setInst(t, 2, it) }
                    }
                }
                Row(Modifier.fillMaxWidth().height(24.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    val pIdx = ext[149].roundToInt().coerceIn(0, RHYTHM_PRESETS.size - 1)
                    Btn("<", false, Modifier.width(24.dp).fillMaxHeight(), Color.White, SS_BTN) { slicerRandomize(ui, t, ext, 2, (pIdx - 1 + RHYTHM_PRESETS.size) % RHYTHM_PRESETS.size) }
                    Text(RHYTHM_PRESETS[pIdx].first, color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.width(105.dp))
                    Btn(">", false, Modifier.width(24.dp).fillMaxHeight(), Color.White, SS_BTN) { slicerRandomize(ui, t, ext, 2, (pIdx + 1) % RHYTHM_PRESETS.size) }
                    Spacer(Modifier.weight(1f))
                    listOf("Slc", "Gt", "Fd", "Rp", "Pt").forEachIndexed { i, nm -> Btn(nm, editRow == i, Modifier.width(30.dp).fillMaxHeight(), col, SS_BTN) { editRow = i } }
                    Box {
                        Btn("Rnd / Clear ▾", false, Modifier.width(88.dp).fillMaxHeight(), Color(0xFFA855F7), SS_BTN) { modMenu = true }
                        DropdownMenu(expanded = modMenu, onDismissRequest = { modMenu = false }) {
                            listOf("Rnd Fade In" to "rndFadeIn", "Rnd Fade Out" to "rndFadeOut", "Clear Fades" to "clrFades", "Rnd Gates" to "rndGates", "Clear Gates" to "clrGates", "Rnd Reps" to "rndReps", "Rnd Pitch" to "rndPitch", "Rnd FX Bus" to "rndBus")
                                .forEach { (lbl, act) -> DropdownMenuItem(text = { Text(lbl, fontSize = 11.sp) }, onClick = { modMenu = false; slicerModAction(ui, t, ext, act) }) }
                        }
                    }
                }
                RibbonSequencer(ui, t, ext, curStep, editRow, selStep, { selStep = it }, Modifier.fillMaxWidth().height(88.dp))
            } else if (subTab == 1) {
                Column(Modifier.fillMaxWidth().height(334.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (r in 0 until 2) Row(Modifier.fillMaxWidth().weight(1f), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        for (c in 0 until 8) {
                            val slc = r * 8 + c
                            Btn("SLICE ${slc + 1}\nC${r + 1}+${c}", false, Modifier.weight(1f).fillMaxHeight(), col, SS_BTN) { Native.c(Native.OP_NOTE_ON, t.id, 36 + slc, 0, 0.95f) }
                        }
                    }
                }
            } else {
                Column(Modifier.fillMaxWidth().height(334.dp).background(SS_PANEL, RoundedCornerShape(8.dp)).padding(12.dp), verticalArrangement = Arrangement.SpaceEvenly) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                        LunacyKnob("B1 Filter", "FLT", ext[190], 46) { ui.setExt(t, 190, it) }
                        LunacyKnob("B1 Delay", "DLY", ext[191], 46) { ui.setExt(t, 191, it) }
                        LunacyKnob("B1 Reverb", "RVB", ext[192], 46) { ui.setExt(t, 192, it) }
                        LunacyKnob("B2 Stutter", "GLT", ext[193], 46) { ui.setExt(t, 193, it) }
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                        LunacyKnob("B2 OTT", "OTT", ext[194], 46) { ui.setExt(t, 194, it) }
                        LunacyKnob("M Drive", "DRV", ext[196], 46) { ui.setExt(t, 196, it) }
                        LunacyKnob("M Glue", "GLU", ext[197], 46) { ui.setExt(t, 197, it) }
                        LunacyKnob("M Pump", "PMP", ext[195], 46) { ui.setExt(t, 195, it) }
                    }
                }
            }
            Row(Modifier.fillMaxWidth().height(26.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Btn("Sequence", subTab == 0, Modifier.width(74.dp).fillMaxHeight(), Color.White, SS_BTN) { subTab = 0 }
                Btn("Keyboard", subTab == 1, Modifier.width(74.dp).fillMaxHeight(), Color.White, SS_BTN) { subTab = 1 }
                Btn("Effects", subTab == 2, Modifier.width(68.dp).fillMaxHeight(), Color.White, SS_BTN) { subTab = 2 }
                Spacer(Modifier.weight(1f))
                Text("S L I C E R", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = 3.sp)
                Spacer(Modifier.weight(1f))
                Btn("Clear All", true, Modifier.width(72.dp).fillMaxHeight(), Color(0xFFD81B60)) { slicerModAction(ui, t, ext, "clrAll") }
            }
        }
    }
}
