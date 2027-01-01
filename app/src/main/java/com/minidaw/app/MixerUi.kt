package com.minidaw.app

import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

/** Вкладка MIXER: полноразмерные каналы (с группами), Send A/B, кроссфейдер A|B, возвраты и мастер. */
@Composable
fun MixerView(ui: UiState) {
    val mixHs = rememberScrollState()
    val mixScope = rememberCoroutineScope()
    val dens = androidx.compose.ui.platform.LocalDensity.current.density
    Row(Modifier.fillMaxSize().background(Pal.bg)) {
        Row(Modifier.weight(1f).fillMaxHeight().mouseButtons(
            onWheel = { dy, _ -> mixScope.launch { mixHs.scrollTo((mixHs.value + dy * 60f * dens).roundToInt().coerceAtLeast(0)) }; true },
            onWheelX = { dx, _ -> mixScope.launch { mixHs.scrollTo((mixHs.value + dx * 60f * dens).roundToInt().coerceAtLeast(0)) }; true }
        ).horizontalScroll(mixHs)) {
            val vis = ui.visible()
            vis.forEachIndexed { i, t -> key(t.id) { Strip(ui, t, i + 1) } }
            ReturnStrip(ui, 0); ReturnStrip(ui, 1)
        }
        MasterStrip(ui)
    }
}

@Composable
private fun StripFrame(title: String, color: Color, onTitle: (() -> Unit)? = null, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.width(82.dp).fillMaxHeight().padding(end = 1.dp).background(Pal.panel)) {
        Box(Modifier.fillMaxWidth().height(20.dp).background(color).then(if (onTitle != null) Modifier.pointerInput(Unit) { detectTapGestures(onTap = { onTitle() }, onDoubleTap = { onTitle() }) } else Modifier), contentAlignment = Alignment.Center) { Text(title, fontSize = 10.sp, color = Color.Black, maxLines = 1) }
        Column(Modifier.weight(1f).fillMaxWidth().padding(2.dp), verticalArrangement = Arrangement.spacedBy(2.dp), content = content)
    }
}

@Composable
private fun Strip(ui: UiState, t: TrackUi, number: Int) {
    val c = t.cfg
    StripFrame((if (t.isGroup) (if (t.folded) "▸ " else "▾ ") else if (t.parent >= 0) "↳ " else "") + t.name, t.colorC, onTitle = { ui.selTrack = t.id; if (t.isGroup) t.folded = !t.folded }) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
            PanKnob(c[4], { ui.setTrack(t, Native.T_PAN, it) })
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
            SendKnobU("Send A", c[5]) { ui.setTrack(t, Native.T_SENDA, it) }
            SendKnobU("Send B", c[6]) { ui.setTrack(t, Native.T_SENDB, it) }
        }
        Row(Modifier.fillMaxWidth().height(16.dp), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            PrePostBtn(ui, t, 0, Modifier.weight(1f).fillMaxHeight()); PrePostBtn(ui, t, 1, Modifier.weight(1f).fillMaxHeight())
        }
        Row(Modifier.fillMaxWidth().height(22.dp), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            Btn("$number", c[7] > 0.5f, Modifier.weight(1f).fillMaxHeight(), Pal.yellow) { ui.setTrack(t, Native.T_ACTIVE, if (c[7] > 0.5f) 0f else 1f) }
            Btn("S", c[8] > 0.5f, Modifier.weight(1f).fillMaxHeight(), Pal.blue) { ui.setTrack(t, Native.T_SOLO, if (c[8] > 0.5f) 0f else 1f) }
            if (!t.isGroup) Btn("●", t.armed, Modifier.weight(1f).fillMaxHeight(), Pal.red) { ui.setTrack(t, Native.T_ARM, if (t.armed) 0f else 1f) }
        }
        Row(Modifier.fillMaxWidth().height(18.dp), horizontalArrangement = Arrangement.spacedBy(1.dp)) {
            val x = c[9].toInt()
            Btn("A", x == 0, Modifier.weight(1f).fillMaxHeight(), Pal.orange) { ui.setTrack(t, Native.T_XF, 0f) }
            Btn("–", x == 1, Modifier.weight(1f).fillMaxHeight(), Pal.dim) { ui.setTrack(t, Native.T_XF, 1f) }
            Btn("B", x == 2, Modifier.weight(1f).fillMaxHeight(), Pal.orange) { ui.setTrack(t, Native.T_XF, 2f) }
        }
        VFader(c[3], { ui.setTrack(t, Native.T_VOL, it) }, ui, t.id * 2, Modifier.weight(1f).fillMaxWidth())
        VolPlate(c[3], "Volume", { ui.setTrack(t, Native.T_VOL, it) }, Modifier.fillMaxWidth().height(20.dp))
        if (!t.isGroup) {
            var outMenu by remember { mutableStateOf(false) }
            val outDst = c[818].toInt()
            val sOnly = c[819] > 0.5f || outDst == -2
            val parent = ui.tracks.firstOrNull { it.id == t.parent }
            val outTxt = when {
                sOnly -> "Sends Only"
                outDst >= 0 -> ui.tracks.firstOrNull { it.id == outDst }?.let { "→ ${it.id + 1} ${it.name}" } ?: "→ Track ${outDst + 1}"
                parent != null -> "→ ${parent.name}"
                else -> "→ Master"
            }
            Box(Modifier.fillMaxWidth()) {
                Btn(outTxt, sOnly || outDst >= 0, Modifier.fillMaxWidth().height(16.dp), if (outDst >= 0) Pal.orange else Pal.blue) { outMenu = true }
                androidx.compose.material3.DropdownMenu(expanded = outMenu, onDismissRequest = { outMenu = false }) {
                    androidx.compose.material3.DropdownMenuItem(text = { Text(parent?.name ?: "→ Master", fontSize = 11.sp) }, onClick = { ui.setTrack(t, Native.T_OUT_DST, -1f); outMenu = false })
                    androidx.compose.material3.DropdownMenuItem(text = { Text("Sends Only", fontSize = 11.sp) }, onClick = { ui.setTrack(t, Native.T_OUT_DST, -2f); outMenu = false })
                    for (dst in ui.tracks) if (dst.id != t.id) {
                        androidx.compose.material3.DropdownMenuItem(text = { Text("→ ${dst.id + 1} · ${dst.name}", fontSize = 11.sp) }, onClick = { ui.setTrack(t, Native.T_OUT_DST, dst.id.toFloat()); outMenu = false })
                    }
                }
            }
            DlyBox(ui, t, Modifier.fillMaxWidth().height(18.dp))
        }
    }
}

@Composable
private fun ReturnStrip(ui: UiState, r: Int) {
    val pc = ui.project
    StripFrame(if (r == 0) "A · Reverb" else "B · Delay", Pal.panel2, { ui.openBus(r) }) {
        if (r == 0) {
            var sendAB by remember { mutableFloatStateOf(0f) }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) { PctKnob("Size", pc[4], Pal.blue, 0.5f) { ui.setRet(0, 1, it) }; PctKnob("Damp", pc[5], Pal.blue, 0.5f) { ui.setRet(0, 2, it) }; PctKnob("A→B", sendAB, Pal.orange, 0f) { sendAB = it; ui.setRet(0, 4, it) } }
        }
        else {
            Chooser(listOf("1/16", "1/8", "1/8D", "1/4", "1/4D", "1/2", "1 Bar"), (pc[7] * 6.99f).toInt(), { ui.setRet(1, 1, (it + 0.5f) / 7f) }, Modifier.fillMaxWidth())
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) { PctKnob("Fdbk", pc[8], Pal.blue, 0.4f) { ui.setRet(1, 2, it) }; PctKnob("Tone", pc[9], Pal.blue, 0.5f) { ui.setRet(1, 3, it) } }
        }
        VFader(pc[2 + r], { ui.setRet(r, 0, it) }, ui, Native.MAX_TRACKS * 2 + 2 + r * 2, Modifier.weight(1f).fillMaxWidth())
        VolPlate(pc[2 + r], if (r == 0) "Return A" else "Return B", { ui.setRet(r, 0, it) }, Modifier.fillMaxWidth().height(20.dp))
    }
}

@Composable
private fun MasterStrip(ui: UiState) {
    val pc = ui.project
    StripFrame("MASTER", Pal.orange, { ui.openBus(2) }) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
            Knob("X-fade", pc[11], when { pc[11] < 0.495f -> "A ${Math.round((0.5f - pc[11]) * 200f)}%"; pc[11] > 0.505f -> "B ${Math.round((pc[11] - 0.5f) * 200f)}%"; else -> "C" }, Pal.orange, { ui.setMaster(1, it) }, default = 0.5f, bipolar = true,
                edit = NumEdit((pc[11] - 0.5f) * 200f, -100f, 100f, "% (A−/B+)", 0, 10f, 1f, listOf("Center" to { 0f })) { v -> ui.setMaster(1, v / 200f + 0.5f) }, knob = 28.dp)
            PctKnob("Cue", pc[12], Pal.blue, 0.5f) { ui.setMaster(4, it) }
        }
        Chooser(listOf("Const Pwr", "Linear", "Additive", "DJ Cut"), pc[56].toInt().coerceIn(0, 3), { ui.setMaster(12, it.toFloat()) }, Modifier.fillMaxWidth().height(18.dp))
        LongBtn("LIMITER", pc[14] > 0.5f, Modifier.fillMaxWidth().height(22.dp), Pal.green, { ui.openBus(2, 2) }) { ui.setMaster(3, if (pc[14] > 0.5f) 0f else 1f) }
        LongBtn("CLIPPER", pc[19] > 0.5f, Modifier.fillMaxWidth().height(22.dp), Pal.orange, { ui.openBus(2, 1) }) { ui.setMaster(7, if (pc[19] > 0.5f) 0f else 1f) }
        if (pc[19] > 0.5f) Knob("Drive", pc[52] / 18f, String.format(java.util.Locale.US, "%.1f dB", pc[52]), Pal.orange, { ui.setMaster(8, Math.round(it * 180f) / 10f) }, default = 0f,
            edit = NumEdit(pc[52], 0f, 18f, "dB", 1, 1f, 0.1f, listOf("0 dB" to { 0f }, "6 dB" to { 6f }, "12 dB" to { 12f })) { v -> ui.setMaster(8, v.coerceIn(0f, 18f)) }, knob = 28.dp)
        VFader(pc[10], { ui.setMaster(0, it) }, ui, Native.MAX_TRACKS * 2, Modifier.weight(1f).fillMaxWidth())
        VolPlate(pc[10], "Master", { ui.setMaster(0, it) }, Modifier.fillMaxWidth().height(20.dp))
        Btn("Stop All", false, Modifier.fillMaxWidth().height(22.dp)) { ui.stopAll() }
    }
}
