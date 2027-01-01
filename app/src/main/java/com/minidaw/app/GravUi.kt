package com.minidaw.app

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private val GRAV_SYNTH_BANKS = listOf(
    "1. Binary Mergers", "2. Event Horizon Bass", "3. Cosmic Drones & Pads",
    "4. Spacetime Plucks & Bells", "5. Relativistic Risers & Drops", "6. Gravitational Percussion"
)
private val GRAV_BANK_OFFSETS = intArrayOf(0, 70, 140, 210, 270, 330, 370)
internal val gravSynthPresets = mutableStateMapOf<Int, Int>()
internal val gravSynthAnchors = mutableStateMapOf<Int, Boolean>()
internal val gravFxPresets = mutableStateMapOf<Long, Int>()
private fun cleanF(v: Float, fb: Float): Float = if (v.isFinite()) v else fb

private fun gravParamFmt(i: Int, v: Float): String = when (i) {
    0 -> String.format(java.util.Locale.US, "q=%.2f", 0.02f * (1f / 0.02f).pow(v))
    1 -> String.format(java.util.Locale.US, "%.2f", v * 0.998f)
    2 -> String.format(java.util.Locale.US, "%.2fs", 0.08f + v * 3.5f)
    5 -> String.format(java.util.Locale.US, "%.1fx", 1f + v * 9f)
    6 -> { val hz = 60f * (16000f / 60f).pow(v); if (hz >= 1000f) String.format(java.util.Locale.US, "%.1fk", hz / 1000f) else "${hz.roundToInt()}Hz" }
    else -> "${(v * 100f).roundToInt()}%"
}

@Composable
private fun GravDualDisplay(ui: UiState, trackId: Int, fxSlot: Int, chirpMass: Float, modifier: Modifier = Modifier) {
    val tele = remember { FloatArray(8) }
    ui.tick
    val ok = remember(ui.tick, trackId, fxSlot) { Native.gravScope(trackId, fxSlot, tele) }
    val stage = if (ok) cleanF(tele[1], 0f).roundToInt() else 0
    val hP = if (ok) cleanF(tele[2], 0f).coerceIn(-1.2f, 1.2f) else 0.16f * sin(ui.tick * 0.08f)
    val hX = if (ok) cleanF(tele[3], 0f).coerceIn(-1.2f, 1.2f) else 0.16f * cos(ui.tick * 0.08f)
    val rad = if (ok) cleanF(tele[4], 0.55f).coerceIn(0.05f, 1f) else 0.55f
    val ang = if (ok) cleanF(tele[5], 0f) else ui.tick * 0.09f
    val flash = if (ok) cleanF(tele[6], 0f).coerceIn(0f, 1f) else 0f
    val borderCol = if (flash > 0.25f) Color(0xFFF97316) else Color(0xFF263859)

    Row(modifier, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        Box(Modifier.weight(1.15f).fillMaxHeight().clip(RoundedCornerShape(6.dp)).background(Color(0xFF050811)).border(1.dp, borderCol, RoundedCornerShape(6.dp))) {
            Canvas(Modifier.fillMaxSize()) {
                val w = size.width; val h = size.height; val cx = w * 0.5f; val cy = h * 0.52f
                val cols = 14; val rows = 8
                fun warp(gx: Float, gy: Float): Offset {
                    val dx = (gx - 0.5f) * 2f; val dy = (gy - 0.5f) * 2f
                    val r2 = dx * dx + dy * dy + 0.06f
                    val falloff = exp(-r2 * 1.3f)
                    val wx = dx + (hP * dx + hX * dy) * 0.26f * falloff
                    val wy = dy * 0.86f + (-hP * dy + hX * dx) * 0.26f * falloff + 0.2f * exp(-r2 * 2.2f) * (1f + flash * 0.8f)
                    return Offset(cx + wx * w * 0.49f, cy + wy * h * 0.49f)
                }
                for (r in 0..rows) { val p = Path(); for (c in 0..cols) { val pt = warp(c.toFloat() / cols, r.toFloat() / rows); if (c == 0) p.moveTo(pt.x, pt.y) else p.lineTo(pt.x, pt.y) }; drawPath(p, Color(0xFF38BDF8).copy(alpha = if (r == rows / 2) 0.55f else 0.24f), style = Stroke(1.dp.toPx())) }
                for (c in 0..cols) { val p = Path(); for (r in 0..rows) { val pt = warp(c.toFloat() / cols, r.toFloat() / rows); if (r == 0) p.moveTo(pt.x, pt.y) else p.lineTo(pt.x, pt.y) }; drawPath(p, Color(0xFF6366F1).copy(alpha = 0.24f), style = Stroke(1.dp.toPx())) }
                val orbitR = min(w, h) * 0.35f * rad
                val b1 = Offset(cx + cos(ang) * orbitR, cy + sin(ang) * orbitR * 0.78f)
                val b2 = Offset(cx - cos(ang) * orbitR, cy - sin(ang) * orbitR * 0.78f)
                drawCircle(Brush.radialGradient(listOf(Color(0xFFF97316).copy(alpha = (0.28f + flash * 0.55f).coerceIn(0f, 1f)), Color.Transparent), Offset(cx, cy), min(w, h) * 0.45f), min(w, h) * 0.45f, Offset(cx, cy))
                val bhR = (4.5f + flash * 4f).dp.toPx()
                drawCircle(Color(0xFFF97316).copy(alpha = 0.85f), bhR * 1.8f, b1); drawCircle(Color.Black, bhR, b1)
                drawCircle(Color(0xFF38BDF8).copy(alpha = 0.85f), bhR * 1.8f, b2); drawCircle(Color.Black, bhR, b2)
            }
            Text("h+ ${String.format(java.util.Locale.US, "%+.2f", hP)}  h× ${String.format(java.util.Locale.US, "%+.2f", hX)}", color = Color(0xFF94A3B8), fontSize = 8.sp, modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp))
        }
        Box(Modifier.weight(1f).fillMaxHeight().clip(RoundedCornerShape(6.dp)).background(Color(0xFF050811)).border(1.dp, borderCol, RoundedCornerShape(6.dp))) {
            Canvas(Modifier.fillMaxSize()) {
                val w = size.width; val h = size.height; val mid = h * 0.55f
                val path = Path(); val steps = 64
                for (i in 0..steps) {
                    val u = i.toFloat() / steps
                    val yv = if (u < 0.72f) {
                        val rem = (0.72f - u) / 0.72f
                        val env = (1f - rem).pow(0.67f)
                        val freq = 3f + (18f + chirpMass * 16f) * (1f - rem.pow(0.375f))
                        sin(u * freq * 3.14f + ang) * env * 0.78f
                    } else {
                        val dt = (u - 0.72f) / 0.28f
                        sin((u * (21f + chirpMass * 16f)) * 3.14f + ang) * exp(-dt * 4.5f) * 0.78f
                    }
                    val px = u * w; val py = mid - yv * h * 0.36f
                    if (i == 0) path.moveTo(px, py) else path.lineTo(px, py)
                }
                drawPath(path, Color(0xFFF97316), style = Stroke(1.6.dp.toPx()))
            }
            val stText = when { flash > 0.25f || stage == 2 -> "MERGER"; stage == 1 -> "INSPIRAL"; stage == 3 -> "RINGDOWN"; else -> "IDLE" }
            Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 3.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("f(t) ∝ (t_c - t)^(-3/8)", color = Color(0xFF7DD3FC), fontSize = 8.sp)
                Text(stText, color = if (stText == "MERGER") Color(0xFFF97316) else Color(0xFF94A3B8), fontSize = 8.sp, fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
internal fun GravSynthPanel(ui: UiState, t: TrackUi, bindCol: Color?, expanded: Boolean = false) {
    val presetIdx = gravSynthPresets[t.id] ?: 0
    val bank = remember(presetIdx) { Native.gravPresetBank(presetIdx).coerceIn(0, 5) }
    val presetName = remember(presetIdx) { Native.gravPresetName(presetIdx) }
    val anchorStart = gravSynthAnchors[t.id] ?: false
    fun selectPreset(idx: Int) {
        val clamped = idx.coerceIn(0, 369)
        gravSynthPresets[t.id] = clamped
        gravSynthAnchors[t.id] = clamped in 270..369
        Native.c(Native.OP_INST_SET, t.id, 18, 0, clamped.toFloat(), 0f)
        ui.scope.launch { delay(50); ui.refreshTrack(t) }
    }
    val names = Names.instParams.getOrNull(13) ?: emptyList()
    val kb = if (expanded) 44.dp else 34.dp
    Column(Modifier.fillMaxWidth().background(Color(0xFF070A12), RoundedCornerShape(6.dp)).padding(6.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("🟠 GRAVITATIONAL WAVE ENGINE", color = Color(0xFFF97316), fontSize = 9.sp, fontWeight = FontWeight.Bold)
            Box(Modifier.background(Color(0xFF1E293B), RoundedCornerShape(3.dp)).padding(horizontal = 5.dp, vertical = 1.dp)) {
                Text("STEREO + QNM + SUB", color = Color(0xFF7DD3FC), fontSize = 8.sp)
            }
            Spacer(Modifier.weight(1f))
            Btn(if (anchorStart) "Anchor: Start" else "Anchor: Ring", anchorStart, Modifier.width(82.dp).height(22.dp), Color(0xFF38BDF8)) {
                val next = !anchorStart
                gravSynthAnchors[t.id] = next
                Native.c(Native.OP_INST_SET, t.id, 16, 0, if (next) 1f else 0f, 0f)
            }
            Btn("⚡ MERGER", false, Modifier.width(74.dp).height(22.dp), Color(0xFFF97316)) {
                ui.scope.launch {
                    Native.c(Native.OP_NOTE_ON, t.id, 36, 0, 0.95f, 0f)
                    delay(900)
                    Native.c(Native.OP_NOTE_OFF, t.id, 36, 0, 0f, 0f)
                }
            }
        }
        for (bRow in 0..1) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                for (bCol in 0..2) {
                    val bIdx = bRow * 3 + bCol
                    Btn(GRAV_SYNTH_BANKS[bIdx], bank == bIdx, Modifier.weight(1f).height(20.dp), Color(0xFFF97316)) { selectPreset(GRAV_BANK_OFFSETS[bIdx]) }
                }
            }
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Btn("<", false, Modifier.size(22.dp), Color(0xFFF97316)) { selectPreset(if (presetIdx > 0) presetIdx - 1 else 369) }
            Box(Modifier.weight(1f).height(22.dp).background(Color(0xFF101726), RoundedCornerShape(3.dp)).border(1.dp, Color(0xFF263859), RoundedCornerShape(3.dp)).padding(horizontal = 6.dp), contentAlignment = Alignment.CenterStart) {
                Text("${String.format(java.util.Locale.US, "%03d", presetIdx + 1)} / 370  ·  $presetName", color = Color(0xFFE2E8F0), fontSize = 10.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Btn(">", false, Modifier.size(22.dp), Color(0xFFF97316)) { selectPreset((presetIdx + 1) % 370) }
            var uRev by remember(t.id) { mutableIntStateOf(0) }
            val uList = remember(t.id, uRev) { listGravSynthPresets(ui) }
            Btn("Save", false, Modifier.width(38.dp).height(22.dp), Color(0xFF34D399)) { saveGravSynthPreset(ui, t, "Grav_${presetName}_${uList.size + 1}"); uRev++ }
            if (uList.isNotEmpty()) Chooser(listOf("User (${uList.size})") + uList, 0, { if (it > 0) loadGravSynthPreset(ui, t, uList[it - 1]) }, Modifier.width(68.dp))
        }
        GravDualDisplay(ui, t.id, -1, t.cfg[25], Modifier.fillMaxWidth().height(if (expanded) 118.dp else 64.dp))
        for (row in 0..1) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                for (col in 0..3) {
                    val i = row * 4 + col; val v = t.cfg[25 + i]
                    val colAcc = if (i < 6) Color(0xFFF97316) else Color(0xFF38BDF8)
                    Box(Modifier.weight(1f).background(Color(0xFF0C1220), RoundedCornerShape(5.dp)).border(1.dp, colAcc.copy(alpha = 0.35f), RoundedCornerShape(5.dp)).padding(vertical = 3.dp), contentAlignment = Alignment.Center) {
                        Knob(names.getOrElse(i) { "P$i" }, v, gravParamFmt(i, v), colAcc, { ui.setInst(t, i, it) },
                            mods = ui.modsOn(t, 7, 0, i), bindColor = bindCol, bindDepth = if (ui.modBind >= 0) ui.routeDepth(t, ui.modBind, 7, 0, i) else 0f,
                            onBind = { d -> ui.bindRoute(t, ui.modBind, 7, 0, i, d) }, knob = kb, darkBg = true)
                    }
                }
            }
        }
        if (expanded) {
            Row(Modifier.fillMaxWidth().background(Color(0xFF0C1220), RoundedCornerShape(5.dp)).border(1.dp, Color(0xFFA78BFA).copy(alpha = 0.35f), RoundedCornerShape(5.dp)).padding(4.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
                for (i in listOf(8, 9, 10, 11, 15, 12)) {
                    val v = t.cfg[25 + i]
                    val lbl = names.getOrElse(i) { "P$i" }
                    val txt = if (i == 15) String.format(java.util.Locale.US, "%.2fs", 0.15f * (8f / 0.15f).pow(v)) else "${(v * 100f).roundToInt()}%"
                    Knob(lbl, v, txt, Color(0xFFA78BFA), { ui.setInst(t, i, it) }, knob = 38.dp, darkBg = true)
                }
            }
        }
    }
}

@Composable
internal fun GravSynthFull(ui: UiState, t: TrackUi, onClose: () -> Unit) {
    val bindCol = if (ui.modBind >= 0) MOD_COLORS[ui.modBind] else null
    androidx.compose.ui.window.Dialog(onDismissRequest = onClose) {
        Column(Modifier.width(780.dp).background(Color(0xFF070A12), RoundedCornerShape(10.dp)).border(1.5.dp, Color(0xFFF97316), RoundedCornerShape(10.dp)).padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("✦ GRAVITATIONAL WAVE ENGINE · ${t.name}", color = Color(0xFFF97316), fontWeight = FontWeight.Bold, fontSize = 13.sp, modifier = Modifier.weight(1f))
                Btn(L("Закрыть", "Close"), false, Modifier.width(72.dp).height(26.dp), Pal.orange) { onClose() }
            }
            GravSynthPanel(ui, t, bindCol, expanded = true)
        }
    }
}

@Composable
internal fun GravFxPanel(ui: UiState, t: TrackUi, slot: Int, p: FloatArray, bindCol: Color?) {
    val fxKey = t.id.toLong() * 16L + slot
    val fxPreset = gravFxPresets[fxKey] ?: 0
    val presetName = remember(fxPreset) { Native.gravPresetName(370 + fxPreset) }
    fun selectFxPreset(idx: Int) {
        val c = idx.coerceIn(0, 49)
        gravFxPresets[fxKey] = c
        Native.c(Native.OP_FX_EXT, t.id, slot, 0, c.toFloat(), 0f)
        ui.scope.launch { delay(50); ui.refreshTrack(t) }
    }
    val names = Names.fxParams.getOrNull(28) ?: emptyList()
    Column(Modifier.fillMaxWidth().background(Color(0xFF070A12), RoundedCornerShape(6.dp)).padding(6.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Btn("<", false, Modifier.size(22.dp), Color(0xFF38BDF8)) { selectFxPreset(if (fxPreset > 0) fxPreset - 1 else 49) }
            Box(Modifier.weight(1f).height(22.dp).background(Color(0xFF101726), RoundedCornerShape(3.dp)).border(1.dp, Color(0xFF263859), RoundedCornerShape(3.dp)).padding(horizontal = 6.dp), contentAlignment = Alignment.CenterStart) {
                Text("${String.format(java.util.Locale.US, "%02d", fxPreset + 1)}/50 · $presetName", color = Color(0xFFE2E8F0), fontSize = 10.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Btn(">", false, Modifier.size(22.dp), Color(0xFF38BDF8)) { selectFxPreset((fxPreset + 1) % 50) }
            var uFxRev by remember(t.id, slot) { mutableIntStateOf(0) }
            val uFxList = remember(t.id, slot, uFxRev) { listGravFxPresets(ui) }
            Btn("Save", false, Modifier.width(36.dp).height(22.dp), Color(0xFF34D399)) { saveGravFxPreset(ui, t, slot, "GravFX_${presetName}_${uFxList.size + 1}"); uFxRev++ }
            if (uFxList.isNotEmpty()) Chooser(listOf("User") + uFxList, 0, { if (it > 0) loadGravFxPreset(ui, t, slot, uFxList[it - 1]) }, Modifier.width(56.dp))
            val trig = p[4] >= 0.5f
            Btn(if (trig) "TRIG" else "LFO", trig, Modifier.width(42.dp).height(22.dp), Color(0xFFF97316)) { ui.setFx(t, slot, 4, if (trig) 0f else 1f) }
        }
        GravDualDisplay(ui, t.id, slot, p[0], Modifier.fillMaxWidth().height(56.dp))
        for (row in 0..1) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                for (col in 0..3) {
                    val i = row * 4 + col; val v = p[i]; val lbl = names.getOrElse(i) { "P$i" }
                    val txt = if (i == 2) (if (v < 0.33f) "+ Plus" else if (v > 0.66f) "× Cross" else "+/×") else "${(v * 100f).roundToInt()}%"
                    Box(Modifier.weight(1f).background(Color(0xFF0C1220), RoundedCornerShape(4.dp)).border(1.dp, Color(0xFF38BDF8).copy(alpha = 0.3f), RoundedCornerShape(4.dp)).padding(vertical = 2.dp), contentAlignment = Alignment.Center) {
                        Knob(lbl, v, txt, Color(0xFF38BDF8), { ui.setFx(t, slot, i, it) }, knob = 34.dp, darkBg = true)
                    }
                }
            }
        }
    }
}
