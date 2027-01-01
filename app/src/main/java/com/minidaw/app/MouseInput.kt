package com.minidaw.app

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitTouchSlopOrCancellation
import androidx.compose.foundation.gestures.drag
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.isAltPressed
import androidx.compose.ui.input.pointer.isBackPressed
import androidx.compose.ui.input.pointer.isCtrlPressed
import androidx.compose.ui.input.pointer.isForwardPressed
import androidx.compose.ui.input.pointer.isPrimaryPressed
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.isShiftPressed
import androidx.compose.ui.input.pointer.isTertiaryPressed
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.IntSize

/** Состояние Shift/Ctrl/Alt с клавиатуры (синхронизируется и на Android, и на Desktop). */
object MouseMods {
    @Volatile var shift = false
    @Volatile var ctrl = false
    @Volatile var alt = false
}

/** Курсоры мыши. Desktop подменяет курсоры на системные AWT, на Android используется Hand/Crosshair. */
object Cursors {
    var hand: PointerIcon = PointerIcon.Hand
    var resizeH: PointerIcon = PointerIcon.Hand
    var resizeV: PointerIcon = PointerIcon.Hand
    var grab: PointerIcon = PointerIcon.Hand
    var crosshair: PointerIcon = PointerIcon.Crosshair
}

/**
 * Расширенное управление мышью (Initial-проход):
 *  - onSecondary: ПКМ (при ctrlClick — ещё и Ctrl+ЛКМ);
 *  - onMiddleClick: клик средней кнопкой (колесом);
 *  - onMiddleDrag(dx, dy): перетаскивание с зажатой средней кнопкой (2D-панорамирование);
 *  - onWheel(dy, позиция) и onWheelX(dx, позиция): вертикальное и горизонтальное колесо/тачпад;
 *  - onBack / onForward: боковые кнопки мыши (Undo / Redo);
 *  - hover(позиция, размер): динамический курсор.
 */
fun Modifier.mouseButtons(
    ctrlClick: Boolean = false,
    onSecondary: ((Offset) -> Unit)? = null,
    onMiddleClick: ((Offset) -> Unit)? = null,
    onMiddleDrag: ((Offset) -> Unit)? = null,
    onWheel: ((Float, Offset) -> Boolean)? = null,
    onWheelX: ((Float, Offset) -> Boolean)? = null,
    onBack: (() -> Unit)? = null,
    onForward: (() -> Unit)? = null,
    hover: ((Offset, IntSize) -> PointerIcon?)? = null,
): Modifier = composed {
    val sec = rememberUpdatedState(onSecondary)
    val midClick = rememberUpdatedState(onMiddleClick)
    val midDrag = rememberUpdatedState(onMiddleDrag)
    val whl = rememberUpdatedState(onWheel)
    val whlX = rememberUpdatedState(onWheelX)
    val back = rememberUpdatedState(onBack)
    val fwd = rememberUpdatedState(onForward)
    val hov = rememberUpdatedState(hover)
    var icon by remember { mutableStateOf(PointerIcon.Default) }
    var midStart by remember { mutableStateOf<Offset?>(null) }
    var midLast by remember { mutableStateOf<Offset?>(null) }
    var midMoved by remember { mutableStateOf(false) }
    val base = if (hover != null) Modifier.pointerHoverIcon(icon) else Modifier
    base.pointerInput(Unit) {
        awaitPointerEventScope {
            while (true) {
                val ev = awaitPointerEvent(PointerEventPass.Initial)
                val km = ev.keyboardModifiers
                if (km.isShiftPressed) MouseMods.shift = true else if (ev.type != PointerEventType.Exit) MouseMods.shift = false
                if (km.isCtrlPressed) MouseMods.ctrl = true else if (ev.type != PointerEventType.Exit) MouseMods.ctrl = false
                MouseMods.alt = km.isAltPressed
                val ch = ev.changes.firstOrNull() ?: continue
                when (ev.type) {
                    PointerEventType.Press -> {
                        if (ev.buttons.isBackPressed && back.value != null) { ch.consume(); back.value?.invoke(); continue }
                        if (ev.buttons.isForwardPressed && fwd.value != null) { ch.consume(); fwd.value?.invoke(); continue }
                        if (ev.buttons.isTertiaryPressed && (midClick.value != null || midDrag.value != null)) {
                            midStart = ch.position; midLast = ch.position; midMoved = false
                            ch.consume(); continue
                        }
                        val s = sec.value
                        if (s != null && (ev.buttons.isSecondaryPressed || (ctrlClick && MouseMods.ctrl && ev.buttons.isPrimaryPressed))) {
                            ch.consume(); s(ch.position)
                        }
                    }
                    PointerEventType.Move -> {
                        if (midStart != null && ev.buttons.isTertiaryPressed) {
                            val prev = midLast ?: ch.position
                            val delta = ch.position - prev
                            midLast = ch.position
                            if ((ch.position - midStart!!).getDistance() > 4f) midMoved = true
                            if (midMoved && midDrag.value != null) {
                                ch.consume()
                                midDrag.value?.invoke(delta)
                                if (icon != Cursors.grab) icon = Cursors.grab
                                continue
                            }
                        }
                        val h = hov.value
                        if (h != null) { val n = h(ch.position, size) ?: PointerIcon.Default; if (n != icon) icon = n }
                    }
                    PointerEventType.Release -> {
                        if (midStart != null && !ev.buttons.isTertiaryPressed) {
                            if (!midMoved) midClick.value?.invoke(ch.position)
                            midStart = null; midLast = null; midMoved = false
                            ch.consume()
                        }
                    }
                    PointerEventType.Scroll -> {
                        val dx = ch.scrollDelta.x; val dy = ch.scrollDelta.y
                        var handled = false
                        if (dx != 0f && whlX.value != null) handled = whlX.value!!.invoke(dx, ch.position) || handled
                        if (dy != 0f && whl.value != null) handled = whl.value!!.invoke(dy, ch.position) || handled
                        if (handled) ev.changes.forEach { it.consume() }
                    }
                    PointerEventType.Enter -> {
                        val h = hov.value
                        if (h != null) { val n = h(ch.position, size) ?: PointerIcon.Default; if (n != icon) icon = n }
                    }
                    else -> {}
                }
            }
        }
    }
}

/** Перетаскивание только мышью / пером: касание пальцем не перехватывается и остаётся за прокруткой родителя (Arrangement, Session). */
suspend fun PointerInputScope.detectMouseDrag(onStart: (Offset) -> Unit, onEnd: () -> Unit = {}, onDrag: (PointerInputChange) -> Unit) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        if (down.type == PointerType.Touch) return@awaitEachGesture
        val slop = awaitTouchSlopOrCancellation(down.id) { ch, _ -> ch.consume() }
        if (slop != null) {
            onStart(down.position)
            drag(slop.id) { ch -> onDrag(ch); ch.consume() }
            onEnd()
        }
    }
}
