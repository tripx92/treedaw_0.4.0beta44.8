package com.minidaw.app

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.*

/** Переключатель List / Graph в верхней панели TRE. */
object TreeGraphUi { var on by mutableStateOf(true) }

private const val CW = 168f; private const val CH = 74f; private const val FH = 46f; private const val GX = 56f; private const val GY = 14f
private const val BTN_H = 22f

private class GNode(val n: SecUi, var x: Float, var y: Float) { val h get() = if (n.flags and SF_FILL != 0) FH else CH }

/** Автоматическая раскладка: колонки по глубине, листья идут сверху вниз, родитель по центру детей. */
private fun layout(tr: TreeState): Map<Int, GNode> {
    val out = LinkedHashMap<Int, GNode>(); var row = 0f
    fun place(n: SecUi, d: Int, seen: HashSet<Int>): Float {
        if (!seen.add(n.id)) return row
        val kids = tr.nodes.filter { it.parent == n.id }.sortedWith(compareBy({ it.flags and SF_FILL != 0 }, { it.id }))
        val g = GNode(n, d * (CW + GX), 0f)
        if (kids.isEmpty()) { g.y = row; row += (if (n.flags and SF_FILL != 0) FH else CH) + GY }
        else { val ys = kids.map { place(it, d + 1, seen) }; g.y = (ys.first() + ys.last()) / 2f }
        out[n.id] = g; return g.y
    }
    val seen = HashSet<Int>()
    tr.nodes.filter { tr.byId(it.parent) == null }.sortedBy { it.id }.forEach { place(it, 0, seen) }
    tr.nodes.forEach { if (it.id !in seen) place(it, 0, seen) }
    return out
}

@Composable
fun TreeGraph(ui: UiState, modifier: Modifier) {
    val tr = ui.tree; ui.tick
    var zm by remember { mutableFloatStateOf(1f) }; var ox by remember { mutableFloatStateOf(12f) }; var oy by remember { mutableFloatStateOf(12f) }
    val nodes = layout(tr)
    val paint = remember { android.graphics.Paint().apply { isAntiAlias = true } }
    fun fit(s: String, w: Float, p: android.graphics.Paint): String { if (p.measureText(s) <= w) return s; var e = s.length; while (e > 1 && p.measureText(s.substring(0, e) + "…") > w) e--; return s.substring(0, e) + "…" }
    if (nodes.isEmpty()) { Box(modifier.background(Pal.bg)) { androidx.compose.material3.Text(L("Дерево пусто: + Root или Capture → Node", "Empty tree: + Root or Capture → Node"), color = Pal.dim, fontSize = 12.sp, modifier = Modifier.padding(10.dp)) }; return }
    Canvas(modifier.background(Pal.bg).pointerInput(Unit) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            val ns = layout(tr)
            fun hit(p: Offset): Pair<GNode, Int>? {   // карточка и кнопка (0 ▶, 1 Q, 2 ⇄, 3 FILL, -1 тело)
                val wx = (p.x - ox) / zm; val wy = (p.y - oy) / zm
                for (g in ns.values) if (wx >= g.x && wx <= g.x + CW && wy >= g.y && wy <= g.y + g.h) {
                    val ly = wy - g.y
                    return if (ly >= g.h - BTN_H) g to min(3, ((wx - g.x) / (CW / 4f)).toInt()) else g to -1
                }
                return null
            }
            val h0 = hit(down.position)
            var pressedFill = false
            if (h0 != null && h0.second == 3) { pressedFill = true; tr.sel = h0.first.n.id; Native.sectionCmd(4, h0.first.n.id, 1) }
            var moved = false
            while (true) {
                val ev = awaitPointerEvent()
                val pr = ev.changes.count { it.pressed }
                if (pr == 0) {
                    if (pressedFill) Native.sectionCmd(4, h0!!.first.n.id, 0)
                    else if (!moved && h0 != null) {
                        val id = h0.first.n.id; tr.sel = id
                        when (h0.second) { 0 -> Native.sectionCmd(1, id, 0); 1 -> Native.sectionCmd(2, id, 0); 2 -> Native.sectionCmd(3, id, 0) }
                    }
                    break
                }
                if (pr >= 2) {
                    moved = true
                    val z = ev.calculateZoom(); val c = ev.calculateCentroid(useCurrent = true); val pc = ev.calculateCentroid(useCurrent = false)
                    if (c.isSpecified && pc.isSpecified) {
                        val ns2 = (zm * z).coerceIn(0.3f, 3f); val k = ns2 / zm
                        ox = c.x - (pc.x - ox) * k + 0f; oy = c.y - (pc.y - oy) * k; zm = ns2
                    }
                    ev.changes.forEach { it.consume() }
                } else if (!pressedFill) {
                    val ch = ev.changes.first(); val d = ch.positionChange()
                    if (!moved && (ch.position - down.position).getDistance() > viewConfiguration.touchSlop) moved = true
                    if (moved) { ox += d.x; oy += d.y; ch.consume() }
                }
            }
        }
    }) {
        val gridStep = 28f * zm
        if (gridStep >= 8f) {
            val gCol = Color.White.copy(alpha = 0.04f)
            var gx = ox % gridStep; while (gx < size.width) { drawLine(gCol, Offset(gx, 0f), Offset(gx, size.height), 1f); gx += gridStep }
            var gy = oy % gridStep; while (gy < size.height) { drawLine(gCol, Offset(0f, gy), Offset(size.width, gy), 1f); gy += gridStep }
        }
        withTransform({ translate(ox, oy); scale(zm, zm, Offset.Zero) }) {
            val pulseT = (ui.tick % 40) / 40f
            for (g in nodes.values) {
                val p = tr.byId(g.n.parent)?.let { nodes[it.id] } ?: continue
                val a = Offset(p.x + CW, p.y + p.h / 2f); val b = Offset(g.x, g.y + g.h / 2f)
                val active = tr.cur == g.n.id || tr.ov == g.n.id; val next = tr.pend == g.n.id
                val col = if (active) Color(0xFFF97316) else if (next) Color(0xFF34D399) else if (g.n.flags and SF_FILL != 0) Pal.yellow.copy(alpha = 0.7f) else Color(0xFF475569)
                val path = Path().apply { moveTo(a.x, a.y); cubicTo(a.x + GX * 0.6f, a.y, b.x - GX * 0.6f, b.y, b.x, b.y) }
                drawPath(path, col, style = Stroke(if (active || next) 3.2f else 1.8f, pathEffect = if (g.n.variantOf >= 0) PathEffect.dashPathEffect(floatArrayOf(8f, 6f)) else null))
                drawCircle(col, 3.2f, a); drawCircle(col, 3.2f, b)
                if (active || next) {
                    val u = pulseT; val inv = 1f - u; val c1x = a.x + GX * 0.6f; val c2x = b.x - GX * 0.6f
                    val px = inv*inv*inv*a.x + 3*inv*inv*u*c1x + 3*inv*u*u*c2x + u*u*u*b.x
                    val py = inv*inv*inv*a.y + 3*inv*inv*u*a.y + 3*inv*u*u*b.y + u*u*u*b.y
                    drawCircle(Color.White, 4.2f, Offset(px, py))
                }
                if (p.n.nextChance > 0f && g.n.flags and SF_FILL == 0) {
                    paint.textSize = 10f; paint.color = android.graphics.Color.argb(235, 125, 211, 252)
                    drawContext.canvas.nativeCanvas.drawText("${Math.round(p.n.nextChance * 100f)}%", (a.x + b.x) / 2f - 10f, (a.y + b.y) / 2f - 4f, paint)
                }
            }
            for (g in nodes.values) {
                val n = g.n; val isCur = tr.cur == n.id; val isOv = tr.ov == n.id; val isPend = tr.pend == n.id; val fill = n.flags and SF_FILL != 0
                val border = if (isOv) Pal.yellow else if (isCur) Color(0xFFF97316) else if (isPend) Color(0xFF34D399) else if (tr.sel == n.id) Color(0xFF38BDF8) else Color(0xFF334155)
                val bgCol = if (isCur) Color(0xFF251812) else if (isPend) Color(0xFF10241E) else if (fill) Color(0xFF282212) else Color(0xFF111827)
                drawRoundRect(bgCol, Offset(g.x, g.y), Size(CW, g.h), CornerRadius(7f))
                drawRoundRect(border, Offset(g.x, g.y), Size(CW, g.h), CornerRadius(7f), style = Stroke(if (isCur || isOv || isPend || tr.sel == n.id) 2.6f else 1.2f))
                paint.color = android.graphics.Color.argb(255, 241, 245, 249); paint.textSize = 13f
                drawContext.canvas.nativeCanvas.drawText(fit((if (ui.sectionHasCode(n)) "⌁ " else "") + n.name, CW - 54f, paint), g.x + 8f, g.y + 16f, paint)
                val stBadge = if (isOv) "FILL" else if (isCur) "LIVE" else if (isPend) "NEXT" else if (fill) "FILL" else ""
                if (stBadge.isNotEmpty()) {
                    val bCol = if (isCur) Color(0xFFF97316) else if (isPend) Color(0xFF34D399) else Pal.yellow
                    drawRoundRect(bCol.copy(alpha = 0.25f), Offset(g.x + CW - 42f, g.y + 5f), Size(35f, 13f), CornerRadius(3f))
                    paint.color = android.graphics.Color.WHITE; paint.textSize = 9f
                    drawContext.canvas.nativeCanvas.drawText(stBadge, g.x + CW - 37f, g.y + 14f, paint)
                }
                paint.color = android.graphics.Color.argb(210, 148, 163, 184); paint.textSize = 10f
                val tag = (if (n.variantOf >= 0) "var · " else "") + String.format(java.util.Locale.US, "%.1f", n.len / 4f) + " bars" + (if (n.repeats > 0) " ×${n.repeats}" else "") + " · ${n.places.size} clp"
                drawContext.canvas.nativeCanvas.drawText(fit(tag, CW - 14f, paint), g.x + 8f, g.y + 29f, paint)
                if (!fill) {
                    val pr = if (isCur || isOv) (tr.phase / max(1f, n.len)).coerceIn(0f, 1f) else 0f
                    drawRoundRect(Color(0xFF070B14), Offset(g.x + 8f, g.y + 34f), Size(CW - 16f, 8f), CornerRadius(2f))
                    val span = max(1f, n.len)
                    for (pl in n.places) {
                        val px0 = g.x + 8f + (pl.start / span).coerceIn(0f, 1f) * (CW - 16f)
                        val pw = ((pl.len / span) * (CW - 16f)).coerceIn(2f, CW - 16f)
                        val tCol = ui.tracks.getOrNull(pl.track)?.let { Pal.trackColor(it.color) } ?: Color(0xFF38BDF8)
                        drawRect(tCol.copy(alpha = 0.75f), Offset(px0, g.y + 35f), Size(pw, 6f))
                    }
                    if (pr > 0f) drawRect(Color.White, Offset(g.x + 8f + (CW - 16f) * pr - 1f, g.y + 33f), Size(2f, 10f))
                }
                val labels = listOf("▶", "Q", "⇄", "FILL"); val cols = listOf(Color(0xFF34D399), Color(0xFF38BDF8), Color(0xFFA78BFA), if (isOv) Pal.yellow else Color(0xFF64748B))
                for (i in 0..3) {
                    val bx = g.x + i * CW / 4f + 2f; val by = g.y + g.h - BTN_H + 1f
                    drawRoundRect(cols[i].copy(alpha = 0.32f), Offset(bx, by), Size(CW / 4f - 4f, BTN_H - 4f), CornerRadius(3f))
                    paint.color = android.graphics.Color.WHITE; paint.textSize = 11f
                    val tw = paint.measureText(labels[i]); drawContext.canvas.nativeCanvas.drawText(labels[i], bx + (CW / 4f - 4f - tw) / 2f, by + 13f, paint)
                }
            }
        }
    }
}
