@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
package com.minidaw.app

import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt

/**
 * Дорожка видеоклипов Arrangement. Клипы стоят по своим тактам (offset), а не подряд в Row.
 * Жесты: тело - перетаскивание (px -> доли через density и zoom), тап/двойной тап - через combinedClickable
 * (не конфликтует с drag), края 7 dp - подрезка (offsetSec / lenBeats), как Trim в Ableton Live.
 */
@Composable
fun VideoClipLane(ui: UiState, vt: VideoTrackController, zoom: Float, scroll: ScrollState, modifier: Modifier = Modifier) {
    val dens = LocalDensity.current.density
    val endBeat = (vt.clips.maxOfOrNull { it.startBeat + it.lenBeats } ?: 0f) + 32f
    Box(modifier.horizontalScroll(scroll)) {
        Box(Modifier.width((endBeat * zoom).dp).fillMaxHeight()) {
            for (vc in vt.clips) key(vc.id) { VideoClipBlock(ui, vt, vc.id, zoom, dens) }
        }
    }
}

@Composable
private fun VideoClipBlock(ui: UiState, vt: VideoTrackController, id: Long, zoom: Float, dens: Float) {
    val vc = vt.clips.firstOrNull { it.id == id } ?: return
    val sel = vt.selectedClipId == id
    val handle = 7.dp
    Box(
        Modifier.offset { IntOffset((vc.startBeat * zoom * dens).roundToInt(), 0) }
            .width((vc.lenBeats * zoom).coerceAtLeast(14f).dp).fillMaxHeight().padding(vertical = 3.dp)
            .clip(RoundedCornerShape(4.dp))
            .background(if (sel) Pal.orange.copy(alpha = 0.85f) else Color(0xFF2D3748))
    ) {
        // тело: перетаскивание + тап/двойной тап
        Row(
            Modifier.fillMaxSize().padding(horizontal = handle)
                .combinedClickable(onClick = { vt.selectedClipId = id; vt.windowOpen = true }, onDoubleClick = { vt.selectedClipId = id; vt.fullscreen = true })
                .pointerInput(id, zoom) {
                    var base = 0f; var acc = 0f
                    detectDragGestures(
                        onDragStart = { base = vt.clips.firstOrNull { it.id == id }?.startBeat ?: 0f; acc = 0f; vt.selectedClipId = id; vt.interacting = true },
                        onDragEnd = { vt.interacting = false }, onDragCancel = { vt.interacting = false }
                    ) { ch, d ->
                        ch.consume(); acc += d.x
                        val i = vt.clips.indexOfFirst { it.id == id }
                        if (i >= 0) { val nb = (base + acc / dens / zoom).coerceAtLeast(0f); val q = (nb * 4f).roundToInt() / 4f; if (q != vt.clips[i].startBeat) vt.clips[i] = vt.clips[i].copy(startBeat = q) }
                    }
                },
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("${vc.name} (${"%.1f".format(vc.startBeat)}b)", color = Color.White, fontSize = 9.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            Text("✕", color = Color.White, fontSize = 9.sp, modifier = Modifier.clickable { vt.removeClip(id) }.padding(start = 3.dp))
        }
        // левая ручка: Trim Start (двигает старт, укорачивает клип, сдвигает offsetSec)
        Box(Modifier.align(Alignment.CenterStart).width(handle).fillMaxHeight().background(Color.White.copy(alpha = if (sel) 0.30f else 0.14f))
            .pointerInput(id, zoom, ui.bpm) {
                detectDragGestures(onDragStart = { vt.interacting = true; vt.selectedClipId = id }, onDragEnd = { vt.interacting = false }, onDragCancel = { vt.interacting = false }) { ch, d ->
                    ch.consume()
                    val i = vt.clips.indexOfFirst { it.id == id }; if (i < 0) return@detectDragGestures
                    val c = vt.clips[i]; val bpm = ui.bpm.coerceAtLeast(1f)
                    var db = d.x / dens / zoom
                    db = db.coerceAtLeast(-(c.offsetSec * bpm / 60f)).coerceAtLeast(-c.startBeat).coerceAtMost(c.lenBeats - 0.25f)   // не раньше начала источника и 0-го такта
                    if (db != 0f) vt.clips[i] = c.copy(startBeat = c.startBeat + db, lenBeats = c.lenBeats - db, offsetSec = (c.offsetSec + db * 60f / bpm).coerceAtLeast(0f))
                }
            })
        // правая ручка: Trim End (lenBeats, не дальше конца источника)
        Box(Modifier.align(Alignment.CenterEnd).width(handle).fillMaxHeight().background(Color.White.copy(alpha = if (sel) 0.30f else 0.14f))
            .pointerInput(id, zoom, ui.bpm) {
                detectDragGestures(onDragStart = { vt.interacting = true; vt.selectedClipId = id }, onDragEnd = { vt.interacting = false }, onDragCancel = { vt.interacting = false }) { ch, d ->
                    ch.consume()
                    val i = vt.clips.indexOfFirst { it.id == id }; if (i < 0) return@detectDragGestures
                    val c = vt.clips[i]; val bpm = ui.bpm.coerceAtLeast(1f)
                    var nl = (c.lenBeats + d.x / dens / zoom).coerceAtLeast(0.25f)
                    if (c.srcSec > 0.05f) nl = nl.coerceAtMost((c.srcSec - c.offsetSec).coerceAtLeast(0.05f) * bpm / 60f)
                    if (nl != c.lenBeats) vt.clips[i] = c.copy(lenBeats = nl)
                }
            })
    }
}
