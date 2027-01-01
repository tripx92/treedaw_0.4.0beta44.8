package com.minidaw.app

import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.math.roundToInt

private val videoFrameMutex = Mutex()

@Composable
fun VideoWindowOverlay(ui: UiState) {
    val vt = ui.videoTrack
    if (!vt.windowOpen && !vt.fullscreen) return

    val beat = ui.phBeat
    val activeClip = vt.activeClipAt(beat)
    val displayClip = activeClip ?: vt.clips.firstOrNull { !it.muted && it.id == vt.selectedClipId } ?: vt.clips.firstOrNull { !it.muted }
    val relSec = if (activeClip != null) ((beat - activeClip.startBeat).coerceAtLeast(0f) * 60f / ui.bpm.coerceAtLeast(1f)) + activeClip.offsetSec
                 else (displayClip?.offsetSec ?: 0f)

    var frame by remember { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(vt.windowOpen, vt.fullscreen) {
        var lastPath = ""
        var lastBucket = -1
        while (true) {
            val bNow = ui.phBeat
            val free = vt.syncFree
            val cur = if (free) (vt.clips.firstOrNull { !it.muted && it.id == vt.selectedClipId } ?: vt.clips.firstOrNull { !it.muted })
                      else (vt.activeClipAt(bNow) ?: vt.clips.firstOrNull { !it.muted && it.id == vt.selectedClipId } ?: vt.clips.firstOrNull { !it.muted })
            if (vt.interacting && frame != null) {
                // дебаунс: пока клип тянут / подрезают, кадры не декодируем (нет фриза UI)
            } else if (cur == null) {
                if (frame != null) frame = null
                lastPath = ""; lastBucket = -1
            } else {
                val sec = if (free) vt.freeSec
                else if (bNow >= cur.startBeat && bNow < cur.startBeat + cur.lenBeats) {
                    ((bNow - cur.startBeat) * 60f / ui.bpm.coerceAtLeast(1f)) + cur.offsetSec
                } else cur.offsetSec
                val bucket = (sec * 24f).roundToInt()
                if (cur.sourcePath != lastPath || bucket != lastBucket) {
                    val bmp = extractVideoFrameBitmap(cur.sourcePath, sec.toDouble())
                    if (bmp != null) { frame = bmp; lastPath = cur.sourcePath; lastBucket = bucket }
                }
            }
            kotlinx.coroutines.delay(32L)
        }
    }

    if (vt.fullscreen) {
        Box(Modifier.fillMaxSize().background(Color.Black).pointerInput(Unit) { detectTapGestures(onDoubleTap = { vt.fullscreen = false }) }) {
            VideoFrameContent(frame, displayClip, Modifier.fillMaxSize())
            Row(Modifier.align(Alignment.TopEnd).padding(12.dp).background(Pal.panel.copy(alpha = 0.85f), RoundedCornerShape(6.dp)).padding(horizontal = 8.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("🎬 ${displayClip?.name ?: "No video"}  ·  ${String.format(java.util.Locale.US, "%.2f", relSec)}s", color = Pal.text, fontSize = 11.sp)
                Btn("⤡", false, Modifier.width(28.dp).height(24.dp), Pal.orange) { vt.fullscreen = false }
                Btn("✕", false, Modifier.width(28.dp).height(24.dp), Pal.red) { vt.fullscreen = false; vt.windowOpen = false }
            }
        }
        return
    }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val maxX = (constraints.maxWidth - 360).coerceAtLeast(80).toFloat()
        val maxY = (constraints.maxHeight - 240).coerceAtLeast(80).toFloat()
        Column(
            Modifier.offset { IntOffset(vt.winX.coerceIn(0f, maxX).roundToInt(), vt.winY.coerceIn(0f, maxY).roundToInt()) }
                .width(360.dp).height(235.dp).clip(RoundedCornerShape(8.dp)).background(Pal.panel).border(1.dp, Pal.orange, RoundedCornerShape(8.dp))
        ) {
            Row(
                Modifier.fillMaxWidth().height(26.dp).background(Color(0xFF1E222A)).pointerInput(maxX, maxY) {
                    detectDragGestures { change, drag -> change.consume(); vt.winX = (vt.winX + drag.x).coerceIn(0f, maxX); vt.winY = (vt.winY + drag.y).coerceIn(0f, maxY) }
                }.padding(horizontal = 6.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text("🎬 VIDEO", color = Pal.orange, fontWeight = FontWeight.Bold, fontSize = 10.sp)
                Text(displayClip?.name ?: L("Нет активного клипа", "No active clip"), color = Pal.text, fontSize = 10.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                Text("${String.format(java.util.Locale.US, "%.1f", relSec)}s", color = Pal.dim, fontSize = 9.sp)
                Btn(if (vt.syncFree) "Free" else "Arr", vt.syncFree, Modifier.width(34.dp).height(20.dp), Pal.green) { vt.syncFree = !vt.syncFree; if (vt.syncFree) vt.freeSec = relSec }
                Btn("⛶", false, Modifier.width(24.dp).height(20.dp), Pal.blue) { vt.fullscreen = true }
                Btn("✕", false, Modifier.width(24.dp).height(20.dp), Pal.red) { vt.windowOpen = false }
            }
            Box(Modifier.weight(1f).fillMaxWidth().background(Color.Black).pointerInput(Unit) { detectTapGestures(onDoubleTap = { vt.fullscreen = true }) }, contentAlignment = Alignment.Center) {
                VideoFrameContent(frame, displayClip, Modifier.fillMaxSize())
            }
            VideoScrubBar(vt, displayClip, relSec)
        }
    }
}

/** Полоса перемотки: в Arr показывает позицию по транспорту, перетаскивание переводит окно в Free (свободный скраббинг). */
@Composable
private fun VideoScrubBar(vt: VideoTrackController, clip: VideoClipItem?, relSec: Float) {
    val total = (if (clip == null) 0f else if (clip.srcSec > 0.05f) clip.srcSec else clip.offsetSec + clip.lenBeats * 0.5f).coerceAtLeast(1f)
    val pos = (if (vt.syncFree) vt.freeSec else relSec).coerceIn(0f, total)
    var w by remember { mutableFloatStateOf(1f) }
    fun setFrom(x: Float) { vt.syncFree = true; vt.freeSec = (x / w).coerceIn(0f, 1f) * total }
    Box(
        Modifier.fillMaxWidth().height(14.dp).background(Color(0xFF1E222A))
            .onSizeChanged { w = it.width.toFloat().coerceAtLeast(1f) }
            .pointerInput(clip?.id, total) { detectTapGestures(onPress = { setFrom(it.x) }) }
            .pointerInput(clip?.id, total) { detectDragGestures(onDragStart = { setFrom(it.x); vt.interacting = false }) { ch, _ -> ch.consume(); setFrom(ch.position.x) } }
    ) {
        Box(Modifier.fillMaxHeight().fillMaxWidth(pos / total).background(Pal.orange.copy(alpha = 0.55f)))
        Box(Modifier.offset { IntOffset(((pos / total) * w).roundToInt() - 1, 0) }.width(2.dp).fillMaxHeight().background(Color.White))
    }
}

@Composable
private fun VideoFrameContent(frame: ImageBitmap?, clip: VideoClipItem?, modifier: Modifier) {
    if (frame != null) {
        Image(bitmap = frame, contentDescription = clip?.name, contentScale = ContentScale.Fit, modifier = modifier)
    } else {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.padding(12.dp)) {
            Text("🎬", fontSize = 24.sp)
            Text(clip?.name ?: L("Перетащите .mp4 / .mkv / .mov / .avi / .webm на дорожку", "Drop .mp4 / .mkv / .mov / .avi / .webm onto a track"), color = Pal.dim, fontSize = 11.sp)
            if (clip != null && videoFrameDecoder != null && !hasDesktopFfmpeg()) {
                Text(L("Установите ffmpeg для отображения кадров на Desktop", "Install ffmpeg for Desktop video frames"), color = Pal.orange, fontSize = 10.sp)
            } else if (clip != null) {
                Text(L("Двойной клик — на весь экран", "Double-click for fullscreen"), color = Pal.orange, fontSize = 10.sp)
            }
        }
    }
}
