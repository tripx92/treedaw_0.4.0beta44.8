package com.minidaw.app

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.cos
import kotlin.math.sin

/** Флаги компоновки в стиле Live (панели сворачиваются, чтобы на экране 21:9 оставалось место под сетку клипов). */
object LiveUi {
    var ioOpen by mutableStateOf(false)      // секция I/O под сеткой (Monitor, Audio To)
    var devOpen by mutableStateOf(false)     // нижняя панель Info / Device
    var detailMode by mutableIntStateOf(0)   // Detail View: 0 Clip View, 1 Device View, 2 Mixer
    var detailFrac by mutableFloatStateOf(0.46f) // высота нижней панели в долях экрана
    var backTab by mutableIntStateOf(-1)     // вкладка, из которой Detail View развёрнут на весь экран (-1 - не развёрнут)
    fun openDetail(mode: Int) { detailMode = mode; devOpen = true }
    var focus by mutableStateOf(false)       // режим FOCUS: скрыты все нижние панели, максимум строк сцен
    private var saved = BooleanArray(7)
    /** Включает / выключает FOCUS: запоминает состояние панелей и возвращает его при выходе. */
    fun toggleFocus(ui: UiState) {
        if (!focus) {
            saved = booleanArrayOf(ui.showMixer, ui.showSends, ui.showXf, ui.hudOpen, ui.showPads, ioOpen, devOpen)
            ui.showMixer = false; ui.showSends = false; ui.showXf = false; ui.hudOpen = false; ui.showPads = false; ioOpen = false; devOpen = false
        } else {
            ui.showMixer = saved[0]; ui.showSends = saved[1]; ui.showXf = saved[2]; ui.hudOpen = saved[3]; ui.showPads = saved[4]; ioOpen = saved[5]; devOpen = saved[6]
        }
        focus = !focus
    }
}

val IO_H = 62.dp

/** Шкала дБ рядом с фейдером (адаптивно к высоте: цифры никогда не наезжают друг на друга и не обрезаются). */
@Composable
fun DbScale(modifier: Modifier = Modifier) {
    val paint = remember { android.graphics.Paint().apply { isAntiAlias = true; textAlign = android.graphics.Paint.Align.RIGHT } }
    Canvas(modifier) {
        val h = size.height
        if (h < 18f) return@Canvas
        paint.color = if (Pal.live) 0xFF222222.toInt() else 0xFF6C8794.toInt()
        paint.textSize = 9.sp.toPx()
        val minGap = paint.textSize * 1.15f
        var lastY = -1000f
        for (db in intArrayOf(0, 12, 24, 36, 48, 60)) {
            val y = h * (1f - (60f - db) / 66f).coerceIn(0f, 1f)
            drawLine(Pal.dim, Offset(size.width - 3f, y), Offset(size.width, y), 1f)
            val ty = (y + paint.textSize * 0.35f).coerceIn(paint.textSize, h - 1f)
            if (ty - lastY >= minGap) {
                drawContext.canvas.nativeCanvas.drawText("$db", size.width - 5f, ty, paint)
                lastY = ty
            }
        }
    }
}

// ------------------------------------------------------------------ Правая рейка навигации (вместо ряда вкладок)
@Composable
fun ViewRail(ui: UiState) {
    val views = listOf("SES", "ARR", "CLP", "MIX", "COD", "TRE")
    Column(Modifier.width(32.dp).fillMaxHeight().background(Pal.panel)
        .mouseButtons(
            onBack = { if (ui.hist.canUndo) ui.hist.undo() },
            onForward = { if (ui.hist.canRedo) ui.hist.redo() },
            onWheel = { dy, _ -> ui.tab = (ui.tab + (if (dy > 0f) 1 else -1) + 6) % 6; true }
        )
        .verticalScroll(rememberScrollState()).padding(horizontal = 2.dp, vertical = 2.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
        views.forEachIndexed { i, n -> Btn(n, ui.tab == i, Modifier.fillMaxWidth().height(26.dp), Pal.orange) { ui.tab = i } }
        Box(Modifier.fillMaxWidth().height(1.dp).background(Pal.line))
        Btn("BRW", ui.showBrowser, Modifier.fillMaxWidth().height(24.dp), Pal.blue) { ui.showBrowser = !ui.showBrowser }
        Btn("DEV", LiveUi.devOpen, Modifier.fillMaxWidth().height(24.dp), Pal.blue) { LiveUi.devOpen = !LiveUi.devOpen }
        Btn("I/O", LiveUi.ioOpen, Modifier.fillMaxWidth().height(24.dp), Pal.blue) { LiveUi.ioOpen = !LiveUi.ioOpen }
        Btn("SND", ui.showSends, Modifier.fillMaxWidth().height(24.dp), Pal.blue) { ui.showSends = !ui.showSends }
        Btn("XF", ui.showXf, Modifier.fillMaxWidth().height(24.dp), Pal.blue) { ui.showXf = !ui.showXf }
        Btn("VOL", ui.showMixer, Modifier.fillMaxWidth().height(24.dp), Pal.blue) { ui.showMixer = !ui.showMixer }
        Btn("PAD", ui.showPads, Modifier.fillMaxWidth().height(24.dp), Pal.green) { ui.showPads = !ui.showPads }
        Btn("FOC", LiveUi.focus, Modifier.fillMaxWidth().height(24.dp), Pal.orange) { LiveUi.toggleFocus(ui) }
        Btn("TEL", ui.hudOpen, Modifier.fillMaxWidth().height(24.dp), Pal.green) { ui.hudOpen = !ui.hudOpen }
    }
}

// ------------------------------------------------------------------ Секция I/O под сеткой: Audio/MIDI From, Monitor In / Auto / Off и Audio/MIDI To
@Composable
fun IoRow(ui: UiState, t: TrackUi) {
    var inMenu by remember { mutableStateOf(false) }
    var outMenu by remember { mutableStateOf(false) }
    val inSrc = t.cfg[817].toInt()
    val outDst = t.cfg[818].toInt()
    val sOnly = t.cfg[819] > 0.5f || outDst == -2
    val inLabel = when {
        inSrc >= 0 -> ui.tracks.firstOrNull { it.id == inSrc }?.let { "${it.id + 1} ${it.name}" } ?: "Track ${inSrc + 1}"
        t.isInst -> "All Ins"
        else -> "Ext. In"
    }
    val parent = ui.tracks.firstOrNull { it.id == t.parent }
    val outLabel = when {
        sOnly -> "Sends Only"
        outDst >= 0 -> ui.tracks.firstOrNull { it.id == outDst }?.let { "${it.id + 1} ${it.name}" } ?: "Track ${outDst + 1}"
        parent != null -> parent.name
        else -> "Master"
    }
    Column(Modifier.fillMaxWidth().height(IO_H).background(Pal.panel).padding(2.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        if (t.isGroup) {
            Text("Group Bus", fontSize = 8.sp, color = Pal.dim, maxLines = 1)
        } else {
            Box {
                Box(Modifier.fillMaxWidth().height(14.dp).background(if (inSrc >= 0) Pal.blue.copy(alpha = 0.25f) else Pal.bg, RoundedCornerShape(2.dp)).clickable { inMenu = true }.padding(horizontal = 3.dp), contentAlignment = Alignment.CenterStart) {
                    Text("${if (t.isInst) "MIDI" else "In"}: $inLabel", fontSize = 8.sp, color = if (inSrc >= 0) Pal.text else Pal.dim, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                androidx.compose.material3.DropdownMenu(expanded = inMenu, onDismissRequest = { inMenu = false }) {
                    androidx.compose.material3.DropdownMenuItem(text = { Text(if (t.isInst) "All Ins (Default)" else "Ext. In (Mic/Line)", fontSize = 11.sp) }, onClick = { ui.setTrack(t, Native.T_IN_SRC, -1f); inMenu = false })
                    for (src in ui.tracks) if (src.id != t.id) {
                        androidx.compose.material3.DropdownMenuItem(text = { Text("${src.id + 1} · ${src.name}", fontSize = 11.sp) }, onClick = { ui.setTrack(t, Native.T_IN_SRC, src.id.toFloat()); inMenu = false })
                    }
                }
            }
            val mon = t.cfg[11].toInt()
            Row(Modifier.fillMaxWidth().height(15.dp), horizontalArrangement = Arrangement.spacedBy(1.dp)) {
                Btn("In", mon == 0, Modifier.weight(1f).fillMaxHeight(), Pal.yellow) { ui.setTrack(t, Native.T_MON, 0f) }
                Btn("Auto", mon == 1, Modifier.weight(1.3f).fillMaxHeight(), Pal.yellow) { ui.setTrack(t, Native.T_MON, 1f) }
                Btn("Off", mon == 2, Modifier.weight(1f).fillMaxHeight(), Pal.yellow) { ui.setTrack(t, Native.T_MON, 2f) }
            }
        }
        Box {
            Box(Modifier.fillMaxWidth().height(14.dp).background(if (outDst >= 0 || sOnly) Pal.orange.copy(alpha = 0.25f) else Pal.bg, RoundedCornerShape(2.dp)).clickable { outMenu = true }.padding(horizontal = 3.dp), contentAlignment = Alignment.CenterStart) {
                Text("To: $outLabel", fontSize = 8.5.sp, color = Pal.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            androidx.compose.material3.DropdownMenu(expanded = outMenu, onDismissRequest = { outMenu = false }) {
                androidx.compose.material3.DropdownMenuItem(text = { Text(parent?.name ?: "Master (Default)", fontSize = 11.sp) }, onClick = { ui.setTrack(t, Native.T_OUT_DST, -1f); outMenu = false })
                androidx.compose.material3.DropdownMenuItem(text = { Text("Sends Only", fontSize = 11.sp) }, onClick = { ui.setTrack(t, Native.T_OUT_DST, -2f); outMenu = false })
                for (dst in ui.tracks) if (dst.id != t.id) {
                    androidx.compose.material3.DropdownMenuItem(text = { Text("${dst.id + 1} · ${dst.name}", fontSize = 11.sp) }, onClick = { ui.setTrack(t, Native.T_OUT_DST, dst.id.toFloat()); outMenu = false })
                }
            }
        }
    }
}

// ------------------------------------------------------------------ Нижняя панель Detail View: Clip View / Device View (как в Ableton Live)
private fun fmtBbs(b: Float): String {
    val bar = (b / 4f).toInt() + 1; val rem = b - (bar - 1) * 4f
    val beat = rem.toInt() + 1; val six = ((rem - (beat - 1)) * 4f).toInt() + 1
    return "$bar.$beat.$six"
}
private fun timeSelSummary(ui: UiState): String {
    val a = ui.arr; val len = (a.selEnd - a.selStart).coerceAtLeast(0f)
    val bars = (len / 4f).toInt(); val r = len - bars * 4f; val beats = r.toInt(); val six = ((r - beats) * 4f).toInt()
    val sec = len * 60.0 / ui.bpm.coerceAtLeast(20f)
    val dur = String.format(java.util.Locale.US, "%d:%06.3f", (sec / 60).toInt(), sec % 60.0)
    return "Time Selection:  Start: ${fmtBbs(a.selStart)}   End: ${fmtBbs(a.selEnd)}   Length: $bars.$beats.$six   (Duration: $dur)"
}

@Composable
fun DetailStrip(ui: UiState) {
    val t = ui.selectedTrack
    val screenH = androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp
    val h = (screenH * LiveUi.detailFrac).dp
    Column(Modifier.fillMaxWidth().height(h).background(Pal.panel).border(0.5.dp, Pal.line)) {
        // ручка высоты панели
        Box(Modifier.fillMaxWidth().height(10.dp).background(Pal.panel2).mouseButtons(onMiddleClick = { LiveUi.detailFrac = 0.46f }).pointerInput(Unit) {
            detectVerticalDragGestures { ch, dy -> ch.consume(); LiveUi.detailFrac = (LiveUi.detailFrac - dy / (screenH * density)).coerceIn(0.22f, 0.8f) }
        }, contentAlignment = Alignment.Center) { Box(Modifier.width(44.dp).height(3.dp).background(Pal.dim, RoundedCornerShape(2.dp))) }
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            val innerH = maxHeight
            if (LiveUi.detailMode == 0) ClipWarpView(ui)
            else if (LiveUi.detailMode == 2) MixerView(ui)
            else Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(6.dp)) { DeviceOrBus(ui, t, innerH - 12.dp) }
        }
        // нижняя строка: инфо слева, переключатель Clip / Device / Mix и разворот справа
        Row(Modifier.fillMaxWidth().height(34.dp).background(Pal.panel2).padding(horizontal = 6.dp, vertical = 3.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            val c = if (t != null && ui.selScene in 0 until Native.MAX_SCENES) t.clips[ui.selScene] else null
            val hTitle = Help.hoverTitle; val hDesc = Help.hoverDesc
            val txt = when {
                hTitle != null -> "ℹ $hTitle" + (if (!hDesc.isNullOrBlank()) " — $hDesc" else "")
                ui.tab == 1 && ui.arr.selEnd > ui.arr.selStart -> timeSelSummary(ui) + (if (t != null) "   |   ${t.name}" else "")
                t == null -> L("Выберите дорожку или клип", "Select a track or clip")
                c != null && !c.empty -> "${t.name} · ${c.name} · " + (if (c.type == 2) L("MIDI ${c.lenBeats / 4f} т., ${c.notes} нот", "MIDI ${c.lenBeats / 4f} bars, ${c.notes} notes") else String.format(java.util.Locale.US, "%.1f bpm, %.1f " + L("т.", "bars"), c.srcBpm, c.lenBeats / 4f))
                else -> "${t.name} · " + L("сцена", "scene") + " ${ui.selScene + 1}: " + L("пустой слот", "empty slot")
            }
            Text(txt, color = Pal.text, fontSize = 10.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            Btn("CLIP", LiveUi.detailMode == 0, Modifier.width(60.dp).fillMaxHeight(), Pal.orange) { LiveUi.detailMode = 0 }
            Btn("DEVICE", LiveUi.detailMode == 1, Modifier.width(70.dp).fillMaxHeight(), Pal.orange) { LiveUi.detailMode = 1 }
            Btn("MIX", LiveUi.detailMode == 2, Modifier.width(52.dp).fillMaxHeight(), Pal.orange) { LiveUi.detailMode = 2 }
            Btn("⤢", false, Modifier.width(40.dp).fillMaxHeight(), Pal.blue) { LiveUi.backTab = ui.tab; ui.tab = when (LiveUi.detailMode) { 0 -> 2; 2 -> 3; else -> 4 } }
            Btn("✕", false, Modifier.width(34.dp).fillMaxHeight()) { LiveUi.devOpen = false }
        }
    }
}

@Composable
private fun DeviceChip(name: String, on: Boolean, color: Color, onClick: () -> Unit) {
    Box(Modifier.width(96.dp).fillMaxHeight().clip(RoundedCornerShape(3.dp)).background(Pal.panel2).border(1.dp, if (on) color else Pal.line, RoundedCornerShape(3.dp)).clickable(onClick = onClick), contentAlignment = Alignment.Center) {
        Text(name, color = if (on) color else Pal.dim, fontSize = 11.sp, maxLines = 2, textAlign = TextAlign.Center)
    }
}


/** Узкая полоса внизу окна (как в Live): три кнопки раскрывают нижнюю панель на Clip / Device / Mixer, не меняя вид Session или Arrangement. */
@Composable
fun DetailBar(ui: UiState) {
    Row(Modifier.fillMaxWidth().height(24.dp).background(Pal.panel2).padding(horizontal = 6.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        val hTitle = Help.hoverTitle; val hDesc = Help.hoverDesc
        val info = if (hTitle != null) "ℹ $hTitle" + (if (!hDesc.isNullOrBlank()) " — $hDesc" else "") else if (ui.tab == 1 && ui.arr.selEnd > ui.arr.selStart) timeSelSummary(ui) else (ui.selectedTrack?.name ?: "")
        Text(info, color = Pal.text, fontSize = 10.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        val names = listOf("Clip", "Device", "Mix")
        names.forEachIndexed { m, n -> Btn(n, false, Modifier.width(64.dp).fillMaxHeight(), Pal.orange) { LiveUi.openDetail(m) } }
    }
}
