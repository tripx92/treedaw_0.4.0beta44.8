package com.minidaw.app

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch

@Composable
private fun LiveField(label: String, value: String, onChange: (String) -> Unit, modifier: Modifier = Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(label, fontSize = 9.sp, color = Pal.dim)
        Box(Modifier.fillMaxWidth().height(28.dp).background(Pal.bg, RoundedCornerShape(3.dp)).border(1.dp, Pal.line, RoundedCornerShape(3.dp)).padding(horizontal = 7.dp), contentAlignment = Alignment.CenterStart) {
            androidx.compose.foundation.text.BasicTextField(value, onChange, singleLine = true, textStyle = TextStyle(color = Pal.text, fontSize = 12.sp),
                cursorBrush = androidx.compose.ui.graphics.SolidColor(Pal.orange), modifier = Modifier.fillMaxWidth())
        }
    }
}

@Composable
private fun LiveChip(label: String, on: Boolean, modifier: Modifier = Modifier, enabled: Boolean = true, accent: Color = Pal.orange, onClick: () -> Unit) {
    Btn(label, on, modifier.height(24.dp), onColor = accent, offColor = if (enabled) Pal.btn else Pal.bg) { if (enabled) onClick() }
}

@Composable
fun Dialogs(ui: UiState) {
    ui.message?.let { m ->
        LiveDialog("TreeDAW", { ui.message = null }, width = 320.dp, actions = {
            Btn("OK", true, Modifier.width(64.dp).height(26.dp), Pal.orange) { ui.message = null }
        }) { Text(m, fontSize = 11.sp, color = Pal.text) }
    }
    when (ui.dialog) {
        "bpm" -> {
            var v by remember { mutableStateOf(String.format("%.2f", ui.bpm)) }
            fun apply(x: Float) { ui.setBpm(x); v = String.format("%.2f", ui.bpm) }
            LiveDialog("Tempo (60–200 BPM)", { ui.dialog = null }, width = 320.dp, actions = {
                Btn("Close", false, Modifier.width(64.dp).height(26.dp)) { ui.dialog = null }
                Btn("Set", true, Modifier.width(64.dp).height(26.dp), Pal.orange) { v.replace(',', '.').toFloatOrNull()?.let { ui.setBpm(it) }; ui.dialog = null }
            }) {
                LiveField("BPM", v, { v = it })
                Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) { for (p in intArrayOf(90, 110, 120, 128, 140, 175)) Btn("$p", false, Modifier.weight(1f).height(26.dp)) { apply(p.toFloat()) } }
                Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                    for ((label, d) in listOf("−1" to -1f, "−0.1" to -0.1f, "+0.1" to 0.1f, "+1" to 1f))
                        Btn(label, false, Modifier.weight(1f).height(26.dp)) { apply(ui.bpm + d) }
                }
            }
        }
        "renameClip" -> {
            val t = ui.selectedTrack
            val c = if (t != null && ui.selScene in 0 until Native.MAX_SCENES) t.clips[ui.selScene] else null
            if (c != null && !c.empty) {
                var v by remember { mutableStateOf(c.name) }
                LiveDialog(L("Переименовать клип", "Rename clip"), { ui.dialog = null }, width = 300.dp, actions = {
                    Btn("Cancel", false, Modifier.width(64.dp).height(26.dp)) { ui.dialog = null }
                    Btn("OK", true, Modifier.width(64.dp).height(26.dp), Pal.orange) { if (v.isNotBlank()) c.name = v.trim(); ui.dialog = null }
                }) { LiveField("Name", v, { v = it }) }
            } else ui.dialog = null
        }
        "rename" -> {
            val t = ui.selectedTrack
            if (t != null) {
                var v by remember { mutableStateOf(t.name) }
                LiveDialog("Rename track", { ui.dialog = null }, width = 300.dp, actions = {
                    Btn("Cancel", false, Modifier.width(64.dp).height(26.dp)) { ui.dialog = null }
                    Btn("OK", true, Modifier.width(64.dp).height(26.dp), Pal.orange) { if (v.isNotBlank()) t.name = v.trim(); ui.dialog = null }
                }) { LiveField("Name", v, { v = it }) }
            } else ui.dialog = null
        }
        "export" -> ExportDialog(ui, arrangement = false)
        "exportArr" -> ExportDialog(ui, arrangement = true)
        "stemsArr" -> StemsDialog(ui)
        "arrBounce" -> ArrBounceDialog(ui)
        "midiExport" -> MidiExportDialog(ui)
        "midi" -> MidiDialog(ui)
        "perf" -> PerfDialog(ui)
        "clipMove" -> ClipMoveDialog(ui)
        "stemsBundle" -> StemsBundleDialog(ui)
        "harmony" -> HarmonyDialog(ui)
        "course" -> CourseDialog(ui)
    }
}

@Composable
private fun ExportDialog(ui: UiState, arrangement: Boolean) {
    var name by remember { mutableStateOf(if (arrangement) "TreeDAW arrangement" else "TreeDAW mix") }
    var bits by remember { mutableIntStateOf(24) }
    var rate by remember { mutableIntStateOf(48000) }
    var exportVideo by remember { mutableStateOf(arrangement && ui.videoTrack.clips.isNotEmpty()) }
    var source by remember { mutableIntStateOf(0) }
    val sceneBeats = if (arrangement || ui.selScene < 0) 0f else ui.tracks.maxOfOrNull { tr -> tr.clips.getOrNull(ui.selScene)?.takeIf { !it.empty }?.lenBeats ?: 0f } ?: 0f
    var beatsTxt by remember { mutableStateOf(if (arrangement) String.format(java.util.Locale.US, "%.1f", (ui.arr.selEnd - ui.arr.selStart).coerceAtLeast(4f)) else if (sceneBeats > 0f) fmtBeats(sceneBeats) else "16") }
    var tail by remember { mutableStateOf("2") }
    var dither by remember { mutableStateOf(true) }; var normIdx by remember { mutableIntStateOf(0) }; var pre by remember { mutableStateOf(false) }
    var incMasterFx by remember { mutableStateOf(false) }; var incMasterStem by remember { mutableStateOf(true) }
    var incTracks by remember { mutableStateOf(true) }; var incGroups by remember { mutableStateOf(true) }; var incReturns by remember { mutableStateOf(true) }
    val normLabels = listOf("Norm: Off", "Peak -0.3", "-14 LUFS", "-16 LUFS", "-23 LUFS")
    val normModes = intArrayOf(0, 1, 2, 2, 2); val normLufs = floatArrayOf(-14f, -14f, -14f, -16f, -23f)
    val sel = ui.selectedTrack
    LiveDialog(if (arrangement) "Export Arrangement → WAV" else "Export Session → WAV (${if (rate == 44100) "44.1" else "48"} kHz)", { ui.dialog = null }, width = 410.dp, actions = {
        Btn("Cancel", false, Modifier.width(68.dp).height(26.dp)) { ui.dialog = null }
        Btn("Export", true, Modifier.width(74.dp).height(26.dp), Pal.orange) {
            val beats = beatsTxt.replace(',', '.').toDoubleOrNull() ?: 16.0; val tl = tail.replace(',', '.').toDoubleOrNull() ?: 0.0
            val nm = normModes[normIdx]; val lufs = normLufs[normIdx]; ui.dialog = null; ui.busy = true
            ui.scope.launch {
                val stScene = if (arrangement) -2 else ui.selScene.coerceAtLeast(-1)
                fun prepArr() { if (arrangement) { ui.arrPush(); Native.setArrExportStart(ui.arr.selStart.toDouble()) } }
                if (source == 2) {
                    val folder = "${name}_Stems"; var ok = 0
                    val trks = if (incTracks) ui.tracks.filter { !it.isGroup && (if (arrangement) ui.arr.places.any { p -> p.track == it.id } else it.clips.getOrNull(ui.selScene)?.empty == false) } else emptyList()
                    val grps = if (incGroups) ui.tracks.filter { it.isGroup && ui.tracks.any { ch -> ch.parent == it.id } } else emptyList()
                    if (incMasterStem) { prepArr(); if (ui.exportFile("00_${name}_Master", bits, 0, 0, stScene, beats, tl, false, false, dither, nm > 0, folder, rate, nm, lufs, false) >= 0) ok++ }
                    for (tr in trks) { prepArr(); if (ui.exportFile("${String.format("%02d", tr.id + 1)}_${tr.name}", bits, 1, tr.id, stScene, beats, tl, pre, !incMasterFx, dither, nm > 0, folder, rate, nm, lufs, incMasterFx) >= 0) ok++ }
                    for (gr in grps) { prepArr(); if (ui.exportFile("GRP_${String.format("%02d", gr.id + 1)}_${gr.name}", bits, 1, gr.id, stScene, beats, tl, pre, !incMasterFx, dither, nm > 0, folder, rate, nm, lufs, incMasterFx) >= 0) ok++ }
                    if (incReturns) {
                        prepArr(); if (ui.exportFile("RET_A_Reverb", bits, 3, 0, stScene, beats, tl, false, false, dither, nm > 0, folder, rate, nm, lufs, incMasterFx) >= 0) ok++
                        prepArr(); if (ui.exportFile("RET_B_Delay", bits, 4, 0, stScene, beats, tl, false, false, dither, nm > 0, folder, rate, nm, lufs, incMasterFx) >= 0) ok++
                    }
                    ui.busy = false; ui.message = "$ok stem(s) saved to Music/MiniDAW/$folder"
                } else {
                    prepArr()
                    val r = ui.exportFile(name, bits, source, sel?.id ?: 0, stScene, beats, tl, pre, source == 1 && !incMasterFx, dither, nm > 0, sampleRate = rate, normMode = nm, targetLufs = lufs, incMasterFx = source == 1 && incMasterFx)
                    val mp4Out = if (r >= 0 && arrangement && exportVideo) exportArrangementVideoMp4(ui, name, ui.arr.selStart, beats, tl) else null
                    ui.busy = false; ui.message = when { r < 0 -> "Export failed or cancelled"; mp4Out != null -> "Saved WAV + Video: $mp4Out"; arrangement && exportVideo -> "Saved WAV (video needs ffmpeg + active clip)"; else -> "Saved to Music/MiniDAW/${name}.wav" }
                }
            }
        }
    }) {
        LiveField("File name", name, { name = it }, Modifier.fillMaxWidth())
        Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
            for (b in intArrayOf(16, 24, 32)) LiveChip(if (b == 32) "32f" else "$b-bit", bits == b, Modifier.weight(1f)) { bits = b }
            Spacer(Modifier.width(4.dp))
            for (r in intArrayOf(44100, 48000)) LiveChip(if (r == 44100) "44.1 kHz" else "48 kHz", rate == r, Modifier.weight(1.2f), accent = Pal.blue) { rate = r }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
            LiveChip("Master", source == 0, Modifier.weight(0.9f)) { source = 0 }
            LiveChip("All Stems", source == 2, Modifier.weight(1.3f)) { source = 2 }
            LiveChip(if (sel != null) sel.name else "Track", source == 1, Modifier.weight(1f), enabled = sel != null) { source = 1 }
        }
        if (source == 2) Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
            LiveChip("Tracks", incTracks, Modifier.weight(1f), accent = Pal.blue) { incTracks = !incTracks }
            LiveChip("Groups", incGroups, Modifier.weight(1f), accent = Color(0xFFA855F7)) { incGroups = !incGroups }
            LiveChip("Returns", incReturns, Modifier.weight(1f), accent = Pal.retA) { incReturns = !incReturns }
            LiveChip("+ Master", incMasterStem, Modifier.weight(1f), accent = Pal.green) { incMasterStem = !incMasterStem }
        }
        if (source > 0) Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            LiveChip("Pre-fader", pre, Modifier.weight(1f), accent = Pal.yellow) { pre = !pre }
            LiveChip("Preserve Master FX", incMasterFx, Modifier.weight(1.5f), accent = Pal.orange) { incMasterFx = !incMasterFx }
        }
        Text(if (arrangement) "From beat ${"%.1f".format(ui.arr.selStart)}" else "Starts from scene ${ui.selScene + 1}", fontSize = 10.sp, color = Pal.dim)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) { LiveField("Length (beats)", beatsTxt, { beatsTxt = it }, Modifier.weight(1f)); LiveField("Tail (s)", tail, { tail = it }, Modifier.weight(1f)) }
        val secs = (beatsTxt.replace(',', '.').toDoubleOrNull() ?: 0.0) * 60.0 / ui.bpm.coerceAtLeast(1f)
        Text("≈ " + (if (secs >= 3600) String.format("%d:%02d:%02d", (secs / 3600).toInt(), ((secs % 3600) / 60).toInt(), (secs % 60).toInt()) else String.format("%02d:%02d", (secs / 60).toInt(), (secs % 60).toInt())) + "  @ ${ui.bpm.toInt()} BPM", fontSize = 10.sp, color = Pal.dim)
        Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
            if (!arrangement) LiveChip("Scene", false, Modifier.weight(1f), enabled = sceneBeats > 0f) { if (sceneBeats > 0f) beatsTxt = fmtBeats(sceneBeats) }
            for (bars in intArrayOf(4, 8, 16)) LiveChip("$bars bars", false, Modifier.weight(1f)) { beatsTxt = (bars * 4).toString() }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            LiveChip("Dither (16b)", dither && bits == 16, Modifier.weight(1f), enabled = bits == 16) { dither = !dither }
            LiveChip(normLabels[normIdx], normIdx > 0, Modifier.weight(1.3f), accent = Pal.green) { normIdx = (normIdx + 1) % normLabels.size }
        }
        if (arrangement) LiveChip("Export Video (.mp4)", exportVideo, Modifier.fillMaxWidth()) { exportVideo = !exportVideo }
    }
}

@Composable
private fun StemsDialog(ui: UiState) {
    var bits by remember { mutableIntStateOf(24) }
    var incGroups by remember { mutableStateOf(true) }; var incReturns by remember { mutableStateOf(true) }
    var incMasterFx by remember { mutableStateOf(false) }; var normIdx by remember { mutableIntStateOf(0) }
    val normLabels = listOf("Norm: Off", "Peak -0.3", "-14 LUFS", "-23 LUFS")
    val normModes = intArrayOf(0, 1, 2, 2); val normLufs = floatArrayOf(-14f, -14f, -14f, -23f)
    val tracks = ui.tracks.filter { !it.isGroup && ui.arr.places.any { p -> p.track == it.id } }
    val groups = if (incGroups) ui.tracks.filter { it.isGroup && ui.tracks.any { ch -> ch.parent == it.id } } else emptyList()
    LiveDialog("Export stems (${"%.1f".format(ui.arr.selStart)}–${"%.1f".format(ui.arr.selEnd)})", { ui.dialog = null }, width = 370.dp, actions = {
        Btn("Cancel", false, Modifier.width(68.dp).height(26.dp)) { ui.dialog = null }
        Btn("Export", tracks.isNotEmpty() || groups.isNotEmpty() || incReturns, Modifier.width(74.dp).height(26.dp), Pal.orange) {
            ui.dialog = null; ui.busy = true
            ui.scope.launch {
                ui.arrPush(); val beats = (ui.arr.selEnd - ui.arr.selStart).toDouble().coerceAtLeast(1.0); var ok = 0
                val nm = normModes[normIdx]; val lufs = normLufs[normIdx]
                for (t in tracks) { Native.setArrExportStart(ui.arr.selStart.toDouble()); if (ui.exportFile("stem_${t.id + 1}_${t.name}", bits, 1, t.id, -2, beats, 2.0, false, !incMasterFx, true, nm > 0, normMode = nm, targetLufs = lufs, incMasterFx = incMasterFx) >= 0) ok++ }
                for (g in groups) { Native.setArrExportStart(ui.arr.selStart.toDouble()); if (ui.exportFile("grp_${g.id + 1}_${g.name}", bits, 1, g.id, -2, beats, 2.0, false, !incMasterFx, true, nm > 0, normMode = nm, targetLufs = lufs, incMasterFx = incMasterFx) >= 0) ok++ }
                if (incReturns) {
                    Native.setArrExportStart(ui.arr.selStart.toDouble()); if (ui.exportFile("ret_A_Reverb", bits, 3, 0, -2, beats, 2.0, false, false, true, nm > 0, normMode = nm, targetLufs = lufs, incMasterFx = incMasterFx) >= 0) ok++
                    Native.setArrExportStart(ui.arr.selStart.toDouble()); if (ui.exportFile("ret_B_Delay", bits, 4, 0, -2, beats, 2.0, false, false, true, nm > 0, normMode = nm, targetLufs = lufs, incMasterFx = incMasterFx) >= 0) ok++
                }
                ui.busy = false; ui.message = "$ok stem(s) saved to Music/MiniDAW"
            }
        }
    }) {
        Text("${tracks.size} track(s), ${groups.size} group(s)" + if (incReturns) ", 2 return bus(es)" else "", fontSize = 11.sp, color = Pal.text)
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) { for (b in intArrayOf(16, 24, 32)) LiveChip(if (b == 32) "32f" else "$b-bit", bits == b, Modifier.weight(1f)) { bits = b } }
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            LiveChip("Groups", incGroups, Modifier.weight(1f), accent = Color(0xFFA855F7)) { incGroups = !incGroups }
            LiveChip("Returns", incReturns, Modifier.weight(1f), accent = Pal.retA) { incReturns = !incReturns }
            LiveChip("Master FX", incMasterFx, Modifier.weight(1.2f), accent = Pal.orange) { incMasterFx = !incMasterFx }
            LiveChip(normLabels[normIdx], normIdx > 0, Modifier.weight(1.2f), accent = Pal.green) { normIdx = (normIdx + 1) % normLabels.size }
        }
    }
}

private fun fmtBeats(b: Float): String = if (b == b.toInt().toFloat()) b.toInt().toString() else String.format(java.util.Locale.US, "%.2f", b)
