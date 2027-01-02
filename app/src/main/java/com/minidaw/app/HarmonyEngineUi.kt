@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
package com.minidaw.app

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.graphics.Color
import kotlin.math.roundToInt
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** Состояние Harmony Engine одной MIDI-дорожки (зеркало параметров движка + прогрессия на 8 слотов). */
class HarmState {
    var on by mutableStateOf(false)
    var ext by mutableIntStateOf(1); var voicing by mutableIntStateOf(0); var mode by mutableIntStateOf(0)
    var arpDir by mutableIntStateOf(0); var rate by mutableIntStateOf(1)
    var strum by mutableFloatStateOf(40f); var gate by mutableFloatStateOf(0.8f)
    var vl by mutableStateOf(true); var borrow by mutableStateOf(false)
    var ascProfile by mutableIntStateOf(1); var ascSpan by mutableIntStateOf(3); var ascCenter by mutableIntStateOf(66); var ascSpread by mutableFloatStateOf(0.55f); var ascPoly by mutableIntStateOf(2)
    val prog = mutableStateListOf(-1, -1, -1, -1, -1, -1, -1, -1)
    var slot by mutableIntStateOf(0); var edit by mutableStateOf(true); var beats by mutableIntStateOf(4)
    var chord by mutableStateOf(""); var playing by mutableIntStateOf(-1)
    var job: Job? = null
    var used = false
}

fun UiState.hs(t: TrackUi): HarmState = harmony.getOrPut(t.id) { HarmState() }
private fun hx(t: TrackUi, id: Int, v: Float) = Native.c(Native.OP_HARM_SET, t.id, id, 0, v)
/** Отправляет в движок все параметры; тональность берётся из глобального Root + Scale проекта (Scale Awareness). */
fun UiState.hxPushAll(t: TrackUi) {
    val h = hs(t)
    hx(t, 1, keyRoot.toFloat()); hx(t, 2, keyScale.toFloat()); hx(t, 3, h.ext.toFloat()); hx(t, 4, h.voicing.toFloat()); hx(t, 5, h.mode.toFloat())
    hx(t, 6, h.arpDir.toFloat()); hx(t, 7, h.rate.toFloat()); hx(t, 8, h.strum); hx(t, 9, if (h.vl) 1f else 0f); hx(t, 10, if (h.borrow) 1f else 0f); hx(t, 11, h.gate)
    hx(t, 19, h.ascProfile.toFloat()); hx(t, 20, h.ascSpan.toFloat()); hx(t, 21, h.ascCenter.toFloat()); hx(t, 22, h.ascSpread); hx(t, 23, h.ascPoly.toFloat())
    hx(t, 0, if (h.on) 1f else 0f)
}
private val flatRoots = setOf(1, 3, 5, 8, 10)
private val ROMAN = listOf("I", "II", "III", "IV", "V", "VI", "VII", "VIII")
private fun padPitches(ui: UiState, h: HarmState, pad: Int): IntArray { val o = IntArray(8); val n = Native.harmPad(ui.keyRoot, ui.keyScale, h.ext, h.borrow, pad, 0, o); return o.copyOf(n) }
private fun padName(ui: UiState, h: HarmState, pad: Int): String { val p = padPitches(ui, h, pad); return Native.harmDetect(p, p.size, ui.keyRoot in flatRoots).ifEmpty { "?" } }

private fun exportSpec(ui: UiState, h: HarmState) = floatArrayOf(ui.keyRoot.toFloat(), ui.keyScale.toFloat(), h.ext.toFloat(), h.voicing.toFloat(), h.mode.toFloat(), h.arpDir.toFloat(),
    h.rate.toFloat(), h.strum, if (h.vl) 1f else 0f, if (h.borrow) 1f else 0f, h.gate, ui.bpm, h.beats.toFloat())

/** Export to Clip: прогрессия (с учётом голосоведения, расположения и режима исполнения) -> MIDI-клип в выбранном слоте дорожки. */
fun UiState.harmExport(t: TrackUi) {
    val h = hs(t); val last = h.prog.indexOfLast { it >= 0 }
    if (last < 0) { message = L("Прогрессия пуста: выберите слот и нажмите пэды", "Progression is empty: pick a slot and tap pads"); return }
    val out = FloatArray(2048 * 4); val n = Native.harmExport(exportSpec(this, h), h.prog.toIntArray(), out)
    if (n <= 0) return
    val s = if (selTrack == t.id && selScene in 0 until sceneCount) selScene else (0 until sceneCount).firstOrNull { t.clips[it].empty } ?: 0
    hist.purge("c:${t.id}:$s:"); Native.setClipNotes(t.id, s, out.copyOf(n * 4), n, (last + 1) * h.beats.toFloat())
    t.clips[s].name = "Chords ${s + 1}"; selTrack = t.id; selScene = s
    scope.launch { delay(120); refreshClips(); noteRev++ }
    message = L("Прогрессия записана в ${t.name}, сцена ${s + 1} ($n нот)", "Progression exported to ${t.name}, scene ${s + 1} ($n notes)")
}
private fun playProg(ui: UiState, t: TrackUi, h: HarmState) {
    h.job?.cancel()
    if (h.prog.all { it < 0 }) return
    h.job = ui.scope.launch {
        var held = -1
        try {
            var round = 0
            while (isActive && round < 1) {
                for (i in 0 until 8) {
                    h.playing = i; val pad = h.prog[i]
                    if (pad >= 0) { if (held >= 0) Native.c(Native.OP_HARM_PAD, t.id, held, 0); Native.c(Native.OP_HARM_PAD, t.id, pad, 1, 0.8f); held = pad }
                    else if (held >= 0) { Native.c(Native.OP_HARM_PAD, t.id, held, 0); held = -1 }
                    delay((h.beats * 60000.0 / ui.bpm.coerceAtLeast(20f)).toLong())
                    if (h.prog.drop(i + 1).all { it < 0 }) break
                }
                round++
            }
        } finally { if (held >= 0) Native.c(Native.OP_HARM_PAD, t.id, held, 0); h.playing = -1 }
    }
}

@Composable
fun HarmonyEngineCard(ui: UiState, t: TrackUi) {
    val h = ui.hs(t)
    LaunchedEffect(t.id, ui.keyRoot, ui.keyScale) { ui.hxPushAll(t) }
    // живой детектор: последний аккорд, который сыграл процессор (пэды, клавиши, клип)
    LaunchedEffect(t.id, h.on) { val buf = IntArray(8); while (true) { val n = Native.harmLast(t.id, buf); val nm = if (n >= 2) Native.harmDetect(buf.copyOf(n), n, ui.keyRoot in flatRoots) else ""; if (nm != h.chord) h.chord = nm; delay(120) } }
    var fullPads by remember(t.id) { mutableStateOf(false) }
    var collapsed by remember(t.id) { mutableStateOf(false) }
    if (!fullPads && collapsed) {
        Column(
            Modifier.width(34.dp).fillMaxHeight().background(Pal.panel, RoundedCornerShape(3.dp))
                .border(1.dp, if (h.on) Pal.blue else Pal.line, RoundedCornerShape(3.dp))
                .padding(vertical = 5.dp, horizontal = 3.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            Box(
                Modifier.size(13.dp).clip(CircleShape)
                    .background(if (h.on) Pal.blue else Pal.btn)
                    .border(1.dp, Pal.line, CircleShape)
                    .clickable { h.on = !h.on; ui.hxPushAll(t) }
            )
            Box(
                Modifier.size(18.dp).clip(RoundedCornerShape(2.dp)).background(Pal.panel2)
                    .clickable { collapsed = false },
                contentAlignment = Alignment.Center
            ) { Text("▶", color = Pal.text, fontSize = 8.sp) }
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                Text(
                    "NOTE FX",
                    color = if (h.on) Pal.text else Pal.dim,
                    fontSize = 10.sp,
                    maxLines = 1,
                    softWrap = false,
                    modifier = Modifier.graphicsLayer { rotationZ = -90f }.width(110.dp)
                )
            }
        }
        return
    }
    if (!fullPads) {
        Column(
            Modifier.width(232.dp).fillMaxHeight().background(Pal.panel, RoundedCornerShape(3.dp))
                .border(1.dp, if (h.on) Pal.blue else Pal.line, RoundedCornerShape(3.dp)).padding(5.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Row(Modifier.fillMaxWidth().background(Pal.panel2, RoundedCornerShape(2.dp)).padding(horizontal = 4.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Box(
                    Modifier.size(13.dp).clip(CircleShape)
                        .background(if (h.on) Pal.blue else Pal.btn)
                        .border(1.dp, Pal.line, CircleShape)
                        .clickable { h.on = !h.on; ui.hxPushAll(t) }
                )
                Box(
                    Modifier.size(16.dp).clip(RoundedCornerShape(2.dp)).clickable { collapsed = true },
                    contentAlignment = Alignment.Center
                ) { Text("▼", color = Pal.dim, fontSize = 8.sp) }
                Text("MIDI · Note FX", color = if (h.on) Pal.text else Pal.dim, fontSize = 11.sp, modifier = Modifier.weight(1f))
                if (h.chord.isNotEmpty()) Text(h.chord, color = Pal.blue, fontSize = 10.sp)
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Btn(if (h.on) "ON" else "OFF", h.on, Modifier.width(38.dp).height(24.dp), Pal.blue) { h.on = !h.on; ui.hxPushAll(t) }
                Text("NOTE FX", color = Pal.blue, fontSize = 10.sp, modifier = Modifier.weight(1f))
                if (h.chord.isNotEmpty()) Text(h.chord, color = Pal.yellow, fontSize = 11.sp)
                Btn("⤢ Pads", false, Modifier.width(54.dp).height(24.dp), Pal.orange) { fullPads = true }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                Chooser(Notes.names, ui.keyRoot, { ui.keyRoot = it }, Modifier.width(48.dp))
                Chooser(ui.scaleNames, ui.keyScale, { ui.keyScale = it }, Modifier.weight(1f))
            }
            var arpOct by remember(t.id) { mutableIntStateOf(1) }
            var randCh by remember(t.id) { mutableFloatStateOf(0f) }
            var velHum by remember(t.id) { mutableFloatStateOf(0f) }
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                Chooser(listOf("Chord", "Strum", "Arp", "Pulse", "Scale", "Ascend"), h.mode, { h.mode = it; ui.hxPushAll(t) }, Modifier.weight(1f))
                if (h.mode < 4) Chooser(listOf("Triad", "7th", "9th", "11th"), h.ext, { h.ext = it; ui.hxPushAll(t) }, Modifier.width(60.dp))
                if (h.mode == 5) Chooser(listOf("Oct", "5th", "Triad", "7th+9", "Overtone"), h.ascProfile, { h.ascProfile = it; ui.hxPushAll(t) }, Modifier.width(74.dp))
                if (h.mode in listOf(2, 3, 5)) Chooser(listOf("1/8", "1/16", "1/8T", "1/4"), h.rate, { h.rate = it; ui.hxPushAll(t) }, Modifier.width(52.dp))
                if (h.mode == 2) Chooser(listOf("1O", "2O", "3O", "4O"), arpOct - 1, { arpOct = it + 1; Native.c(Native.OP_HARM_SET, t.id, 12, 0, arpOct.toFloat(), 0f) }, Modifier.width(42.dp))
                if (h.mode == 5) Chooser(listOf("1O", "2O", "3O", "4O"), h.ascSpan - 1, { h.ascSpan = it + 1; ui.hxPushAll(t) }, Modifier.width(42.dp))
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(if (h.mode == 1) "Strum" else "Len", color = Pal.dim, fontSize = 9.sp, modifier = Modifier.width(30.dp))
                if (h.mode == 1) {
                    HSlider(h.strum / 400f, { h.strum = (it * 400f).toInt().toFloat(); ui.hxPushAll(t) }, Modifier.weight(1f).height(14.dp), Pal.blue)
                    Text("${h.strum.toInt()}ms", color = Pal.text, fontSize = 9.sp)
                } else {
                    HSlider((h.gate - 0.05f) / 1.95f, { h.gate = 0.05f + it * 1.95f; ui.hxPushAll(t) }, Modifier.weight(1f).height(14.dp), Pal.blue)
                    Text("${(h.gate * 100).toInt()}%", color = Pal.text, fontSize = 9.sp)
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Rnd", color = Pal.dim, fontSize = 9.sp, modifier = Modifier.width(24.dp))
                HSlider(randCh, { randCh = it; Native.c(Native.OP_HARM_SET, t.id, 13, 0, it, 0f) }, Modifier.weight(1f).height(14.dp), Pal.orange)
                Text("Vel", color = Pal.dim, fontSize = 9.sp, modifier = Modifier.width(20.dp))
                HSlider(velHum, { velHum = it; Native.c(Native.OP_HARM_SET, t.id, 15, 0, it, 0f) }, Modifier.weight(1f).height(14.dp), Pal.green)
                if (h.mode in 2..3) Btn("Mtx", false, Modifier.width(34.dp).height(20.dp), Pal.blue) { fullPads = true }
            }
        }
        return
    }
    Column(Modifier.width(430.dp).background(Pal.panel, RoundedCornerShape(4.dp)).border(1.dp, Pal.blue, RoundedCornerShape(4.dp)).padding(6.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            Btn(if (h.on) "ON" else "OFF", h.on, Modifier.width(44.dp).height(26.dp), Pal.blue) { h.on = !h.on; ui.hxPushAll(t) }
            Text("NOTE FX / HARMONY", color = Pal.blue, fontSize = 11.sp)
            Text(if (h.chord.isEmpty()) "—" else h.chord, color = Pal.yellow, fontSize = 13.sp, modifier = Modifier.weight(1f))
            Btn("⤡ Mini", false, Modifier.width(56.dp).height(26.dp), Pal.orange) { fullPads = false }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
            Chooser(Notes.names, ui.keyRoot, { ui.keyRoot = it }, Modifier.width(52.dp))
            Chooser(ui.scaleNames, ui.keyScale, { ui.keyScale = it }, Modifier.width(120.dp))
            Btn("Borrowed", h.borrow, Modifier.width(74.dp).height(26.dp), Pal.blue) { h.borrow = !h.borrow; ui.hxPushAll(t) }
            Btn(L("Тональность из клипа", "Key from clip"), false, Modifier.width(126.dp).height(26.dp), Pal.orange) { detectFromClip(ui, t) }
        }
        // 8 диатонических пэдов: нажатие озвучивает аккорд через инструмент дорожки; в режиме EDIT пэд ещё и кладётся в выбранный слот прогрессии
        FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            for (pad in 0 until 8) {
                var down by remember { mutableStateOf(false) }
                Box(Modifier.width(48.dp).height(50.dp).background(if (down) Pal.orange else Pal.btn, RoundedCornerShape(3.dp))
                    .pointerInput(t.id, pad) { detectTapGestures(onPress = {
                        down = true; Native.c(Native.OP_HARM_PAD, t.id, pad, 1, 0.8f)
                        if (h.edit) { h.prog[h.slot] = pad; if (h.slot < 7) h.slot++ }
                        try { tryAwaitRelease() } finally { down = false; Native.c(Native.OP_HARM_PAD, t.id, pad, 0) }
                    }) }, contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(padName(ui, h, pad), color = Pal.text, fontSize = 11.sp, maxLines = 1)
                        Text(ROMAN[pad], color = Pal.dim, fontSize = 9.sp)
                    }
                }
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Chooser(listOf("Triad", "7th", "9th", "11th"), h.ext, { h.ext = it; ui.hxPushAll(t) }, Modifier.width(70.dp))
            Chooser(listOf("Close", "Drop 2", "Open", "Bass+Chord"), h.voicing, { h.voicing = it; ui.hxPushAll(t) }, Modifier.width(100.dp))
            Btn("Voice Leading", h.vl, Modifier.width(96.dp).height(26.dp), Pal.green) { h.vl = !h.vl; ui.hxPushAll(t) }
            Chooser(listOf("Chord", "Strum", "Arp", "Pulse", "Scale", "Ascend"), h.mode, { h.mode = it; ui.hxPushAll(t) }, Modifier.width(82.dp))
            if (h.mode == 1) Chooser(listOf("Up", "Down"), if (h.arpDir == 1) 1 else 0, { h.arpDir = it; ui.hxPushAll(t) }, Modifier.width(60.dp))
            if (h.mode == 2) Chooser(listOf("Up", "Down", "Up-Down", "Random"), h.arpDir, { h.arpDir = it; ui.hxPushAll(t) }, Modifier.width(86.dp))
            if (h.mode >= 2) Chooser(listOf("1/8", "1/16", "1/8T", "1/4"), h.rate, { h.rate = it; ui.hxPushAll(t) }, Modifier.width(58.dp))
        }
        if (h.mode == 1) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Strum", color = Pal.dim, fontSize = 10.sp, modifier = Modifier.width(40.dp))
            HSlider(h.strum / 400f, { h.strum = (it * 400f).toInt().toFloat(); ui.hxPushAll(t) }, Modifier.width(220.dp).height(16.dp), Pal.orange)
            Text("${h.strum.toInt()} ms", color = Pal.text, fontSize = 10.sp)
        }
        if (h.mode >= 2) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Gate", color = Pal.dim, fontSize = 10.sp, modifier = Modifier.width(40.dp))
            HSlider((h.gate - 0.05f) / 0.95f, { h.gate = 0.05f + it * 0.95f; ui.hxPushAll(t) }, Modifier.width(220.dp).height(16.dp), Pal.orange)
            Text("${(h.gate * 100).toInt()}%", color = Pal.text, fontSize = 10.sp)
        }
        if (h.mode >= 2) ArpStepMatrix(ui, t)
        // Конструктор прогрессии: 8 слотов
        Text(L("ПРОГРЕССИЯ", "PROGRESSION"), color = Pal.blue, fontSize = 10.sp)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(3.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            for (i in 0 until 8) {
                val pad = h.prog[i]
                Btn(if (pad >= 0) padName(ui, h, pad) else "—", h.slot == i || h.playing == i, Modifier.width(48.dp).height(28.dp), if (h.playing == i) Pal.green else Pal.orange) { h.slot = i }
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Btn("EDIT", h.edit, Modifier.width(44.dp).height(26.dp), Pal.orange) { h.edit = !h.edit }
            Chooser(listOf("2 beats", "4 beats", "8 beats"), when (h.beats) { 2 -> 0; 8 -> 2; else -> 1 }, { h.beats = intArrayOf(2, 4, 8)[it] }, Modifier.width(76.dp))
            Btn("CLR", false, Modifier.width(40.dp).height(26.dp), Pal.red) { for (i in 0 until 8) h.prog[i] = -1; h.slot = 0 }
            Btn("DEL", false, Modifier.width(40.dp).height(26.dp)) { h.prog[h.slot] = -1 }
            Btn(if (h.playing >= 0) "■" else "▶", h.playing >= 0, Modifier.width(38.dp).height(26.dp), Pal.green) { if (h.playing >= 0) h.job?.cancel() else playProg(ui, t, h) }
            Btn("Export to Clip", false, Modifier.width(100.dp).height(26.dp), Pal.orange) { ui.harmExport(t) }
        }
    }
}

object Notes { val names = listOf("C", "C#", "D", "D#", "E", "F", "F#", "G", "G#", "A", "A#", "B"); fun name(i: Int) = names[((i % 12) + 12) % 12] }

/** Детектор тональности по нотам выбранного клипа + название аккорда в начале клипа. */
private fun detectFromClip(ui: UiState, t: TrackUi) {
    val s = if (ui.selTrack == t.id && ui.selScene >= 0) ui.selScene else return run { ui.message = L("Выберите MIDI-клип этой дорожки", "Select a MIDI clip on this track") }
    val buf = FloatArray(4 * 512); val n = Native.getNotes(t.id, s, buf)
    if (n <= 0) { ui.message = L("В клипе нет нот", "The clip has no notes"); return }
    val hist = FloatArray(12); val first = ArrayList<Int>(); val st0 = buf[0]
    for (i in 0 until n) { hist[buf[i * 4 + 2].toInt() % 12] += buf[i * 4 + 1].coerceAtLeast(0.25f); if (kotlin.math.abs(buf[i * 4] - st0) < 0.05f) first.add(buf[i * 4 + 2].toInt()) }
    val k = Native.harmKey(hist); ui.keyRoot = k % 16; ui.keyScale = k / 16
    val ch = if (first.size >= 2) Native.harmDetect(first.toIntArray(), first.size, ui.keyRoot in flatRoots) else ""
    ui.message = L("Тональность: ${Notes.name(ui.keyRoot)} ${ui.scaleNames.getOrElse(ui.keyScale) { "" }}${if (ch.isNotEmpty()) " • аккорд в начале: $ch" else ""}", "Key: ${Notes.name(ui.keyRoot)} ${ui.scaleNames.getOrElse(ui.keyScale) { "" }}${if (ch.isNotEmpty()) " • first chord: $ch" else ""}")
}

/** Capture MIDI (⊡): последние сыгранные ноты выбранной MIDI-дорожки -> новый клип (квантизация 1/16, длина округляется до 2 долей / 1 / 2 / 4 / 8 тактов). */
fun UiState.captureMidi() {
    val t = selectedTrack?.takeIf { it.isInst } ?: tracks.firstOrNull { it.isInst && !it.isGroup } ?: run { message = L("Нужна MIDI-дорожка", "A MIDI track is required"); return }
    val sel = if (selTrack == t.id) selScene else -1
    val overdub = sel in 0 until sceneCount && t.clips[sel].type == 2 && !t.clips[sel].empty && t.clips[sel].code.isEmpty()
    val s = if (overdub) sel else when { sel in 0 until sceneCount && t.clips[sel].empty -> sel; else -> (0 until sceneCount).firstOrNull { t.clips[it].empty } ?: sel.coerceAtLeast(0) }
    val n = Native.captureCommit(t.id, s, overdub)
    if (n <= 0) { message = L("Захватывать нечего: сыграйте ноты на дорожке ${t.name}", "Nothing to capture: play some notes on ${t.name}"); return }
    hist.purge("c:${t.id}:$s:")
    if (!overdub) t.clips[s].name = "Capture ${s + 1}" 
    selTrack = t.id; selScene = s; showDetail = true; detailTab = 1
    scope.launch {
        delay(120); refreshClips(); noteRev++
        if (arr.on) { if (!overdub) arrAddClip(t, s, snapBeat()) }
        else Native.c(Native.OP_LAUNCH, t.id, s, 0)
    }
    message = L(if (overdub) "Дополнено +$n нот → ${t.name}, сцена ${s + 1}" else "Захвачено $n нот → ${t.name}, сцена ${s + 1}", if (overdub) "Overdubbed +$n notes → ${t.name}, scene ${s + 1}" else "Captured $n notes → ${t.name}, scene ${s + 1}")
}

@Composable
private fun ArpStepMatrix(ui: UiState, t: TrackUi) {
    val st = remember(t.id) { FloatArray(64) }
    var rev by remember(t.id) { mutableIntStateOf(0) }
    LaunchedEffect(t.id) { while (true) { Native.harmStepGet(t.id, st); rev++; delay(50) } }
    rev
    val on = st[48] > 0.5f; val len = st[49].toInt().coerceIn(1, 16); val cur = st[50].toInt()
    val setH = { id: Int, v: Float -> Native.c(Native.OP_HARM_SET, t.id, id, 0, v); Native.harmStepGet(t.id, st); rev++ }
    Column(Modifier.fillMaxWidth().background(Pal.bg, RoundedCornerShape(3.dp)).border(1.dp, Pal.line, RoundedCornerShape(3.dp)).padding(4.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Btn(if (on) "Matrix ON" else "Matrix OFF", on, Modifier.width(74.dp).height(22.dp), Pal.blue) { setH(16, if (on) 0f else 1f) }
            Chooser(listOf("4 st", "8 st", "12 st", "16 st"), when (len) { 4 -> 0; 8 -> 1; 12 -> 2; else -> 3 }, { setH(17, intArrayOf(4, 8, 12, 16)[it].toFloat()) }, Modifier.width(62.dp))
            Chooser(listOf("Preset...", "Flat", "Bounce", "Euclid 5/16", "Acid 303", "Trance", "Octave"), 0, { if (it > 0) setH(18, (it - 1).toFloat()) }, Modifier.width(96.dp))
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            val gLbl = arrayOf("—", "·", "■", "═")
            val pVals = intArrayOf(-12, -7, -5, 0, 5, 7, 12)
            for (i in 0 until 16) {
                val active = i < len; val isCur = on && cur == i
                val g = st[i].toInt().coerceIn(0, 3); val vel = st[16 + i].coerceIn(0.1f, 1f); val pit = st[32 + i].roundToInt()
                Column(Modifier.weight(1f).background(if (isCur) Pal.orange.copy(alpha = 0.25f) else if (active) Pal.panel2 else Pal.bg, RoundedCornerShape(2.dp)).border(1.dp, if (isCur) Pal.orange else Pal.line, RoundedCornerShape(2.dp)).padding(1.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(1.dp)) {
                    Box(Modifier.fillMaxWidth().height(15.dp).background(if (!active || g == 0) Pal.bg else if (g == 3) Pal.green else Pal.blue, RoundedCornerShape(1.dp)).clickable { setH(32 + i, ((g + 1) % 4).toFloat()) }, contentAlignment = Alignment.Center) {
                        Text(gLbl[g], color = Color.White, fontSize = 9.sp, maxLines = 1)
                    }
                    Box(Modifier.fillMaxWidth().height(34.dp).background(Pal.bg).pointerInput(t.id, i) {
                        fun upd(y: Float) { setH(48 + i, (1f - y / size.height).coerceIn(0.1f, 1f)) }
                        detectTapGestures { upd(it.y) }
                    }.pointerInput(t.id, i) {
                        detectDragGestures { ch, _ -> ch.consume(); setH(48 + i, (1f - ch.position.y / size.height).coerceIn(0.1f, 1f)) }
                    }, contentAlignment = Alignment.BottomCenter) {
                        Box(Modifier.fillMaxWidth().fillMaxHeight(vel).background(if (!active || g == 0) Pal.dim.copy(alpha = 0.3f) else Pal.orange))
                    }
                    Box(Modifier.fillMaxWidth().height(15.dp).background(if (pit != 0) Color(0xFFA855F7).copy(alpha = 0.55f) else Pal.panel, RoundedCornerShape(1.dp)).clickable {
                        val idx = pVals.indexOfFirst { it >= pit }.let { if (it < 0) 3 else (it + 1) % pVals.size }
                        setH(64 + i, pVals[idx].toFloat())
                    }, contentAlignment = Alignment.Center) {
                        Text(if (pit > 0) "+$pit" else "$pit", color = if (pit == 0) Pal.dim else Color.White, fontSize = 7.sp, maxLines = 1)
                    }
                }
            }
        }
    }
}
