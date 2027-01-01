package com.minidaw.app

import androidx.compose.ui.input.key.*

/** Полная раскладка горячих клавиш Ableton Live 11/12 (работает независимо от раскладки клавиатуры). */
fun UiState.handleShortcut(e: KeyEvent): Boolean {
    if (e.type != KeyEventType.KeyDown) return false
    val ctrl = e.isCtrlPressed || e.isMetaPressed
    val shift = e.isShiftPressed
    val alt = e.isAltPressed
    val inArr = tab == 1
    val t = selectedTrack
    val s = selScene

    if (ctrl && alt) return when (e.key) {
        Key.B -> { showBrowser = !showBrowser; true }
        Key.M -> { MidiLearnMode.toggle(this); true }
        Key.I -> { LiveUi.ioOpen = !LiveUi.ioOpen; true }
        Key.M -> { showMixer = !showMixer; true }
        Key.R -> { showSends = !showSends; true }
        Key.L -> { showDetail = !showDetail; true }
        else -> false
    }

    if (ctrl) return when (e.key) {
        Key.Delete, Key.Backspace -> if (inArr && arr.selEnd > arr.selStart + 0.05f) { arrDeleteTime(ripple = shift, allTracks = shift); true } else false   // Ctrl+Shift+Del: ripple по всем дорожкам
        Key.A -> if (inArr) { arr.multi.clear(); arr.multi.addAll(arr.places.toList()); message = L("Выделено клипов: ${arr.multi.size}", "Selected clips: ${arr.multi.size}"); true } else false   // Ctrl+A: выделить все клипы Arrangement
        Key.Z -> { if (shift) redo() else undo(); true }
        Key.Y -> { redo(); true }
        Key.D -> {
            if (inArr) {
                if (arr.multi.size > 1) {   // Ctrl+D: копия группы сразу после неё
                    val g0 = arr.multi.minOf { it.start }; val g1 = arr.multi.maxOf { it.start + it.len }; val span = g1 - g0
                    val cp = arr.multi.map { q -> Place(q.track, q.scene, q.start + span, q.len).also { c -> c.off = q.off; c.fade = q.fade; c.fadeIn = q.fadeIn; c.fadeOut = q.fadeOut; c.muted = q.muted; c.color = q.color } }
                    arr.places.addAll(cp); arr.multi.clear(); arr.multi.addAll(cp); arrPush(); true
                }
                else if (arr.selEnd > arr.selStart + 0.05f) { arrDuplicateTime(allTracks = shift); true }
                else if (arr.selPlace != null) { arrRepeatSel(2); true } else false
            }
            else if (t != null && !t.isGroup && s in 0 until sceneCount && !t.clips[s].empty) { duplicateClip(t, s); true } else false
        }
        Key.E -> {
            if (inArr && arr.selEnd > arr.selStart + 0.05f) { arrSplitSelection(allTracks = shift); true }
            else {
                val p = arr.selPlace
                if (inArr && p != null) { arrSplit(p, snap[0]); true } else false
            }
        }
        Key.J -> {
            val p = arr.selPlace
            if (inArr && t != null && (p != null || arr.selEnd - arr.selStart > 0.25f)) { arrConsolidate(t, p); true }
            else if (!inArr && t != null && s in 0 until sceneCount && !t.clips[s].empty) { sessionConsolidate(t, s); true }
            else false
        }
        Key.L -> {
            if (inArr) { arrLoopFromSel(); true }
            else if (t != null && s in 0 until sceneCount && !t.clips[s].empty) {
                val cur = t.clips[s].info.getOrElse(Native.C_LOOP) { 0f } > 0.5f
                setClip(t, s, Native.C_LOOP, if (cur) 0f else 1f); true
            } else false
        }
        Key.F -> if (shift) { arr.follow = !arr.follow; true } else { showBrowser = !showBrowser; true }
        Key.C -> {
            if (inArr) { arrCopySel(); true }
            else if (t != null && s in 0 until sceneCount && !t.clips[s].empty) { clipClipboard = t.id to s; clipClipLen = t.clips[s].lenBeats; message = L("Клип скопирован", "Clip copied"); true }
            else false
        }
        Key.X -> {
            if (inArr) {
                val p = arr.selPlace
                if (p != null) { arrCopySel(); arr.places.remove(p); arr.selPlace = null; arrPush(); true } else false
            } else if (t != null && s in 0 until sceneCount && !t.clips[s].empty) {
                clipClipboard = t.id to s; clipClipLen = t.clips[s].lenBeats; deleteClip(t, s); true
            } else false
        }
        Key.V -> {
            if (inArr) { arrPaste(); true }
            else if (t != null && s in 0 until sceneCount && clipClipboard != null) {
                val cb = clipClipboard!!; val src = track(cb.first)
                if (src != null && !src.clips[cb.second].empty) { transferClip(src, cb.second, t, s, copy = true); true } else false
            } else false
        }
        Key.One -> { arr.snap = ((if (arr.snap > 0f) arr.snap else 1f) * 0.5f).coerceAtLeast(0.0625f); message = "Grid: ${arr.snap} beat"; true }
        Key.Two -> { arr.snap = ((if (arr.snap > 0f) arr.snap else 1f) * 2f).coerceAtMost(16f); message = "Grid: ${arr.snap} beat"; true }
        Key.Three -> { arr.snap = (1f / 3f); message = "Grid: Triplet (1/3)"; true }
        Key.Four -> { arr.snap = if (arr.snap > 0f) 0f else 0.25f; message = if (arr.snap > 0f) "Snap: ON" else "Snap: OFF"; true }
        Key.T -> { addTrack(if (shift) 1 else 0)?.let { selTrack = it.id }; true }
        Key.G -> if (t != null) { groupNew(t); true } else false
        Key.S -> { runCatching { autosave() }; message = L("Сохранено", "Saved"); true }
        Key.B -> { showBrowser = !showBrowser; true }
        Key.Equals, Key.Plus, Key.NumPadAdd -> { if (inArr) { arr.zoom = (arr.zoom * 1.3f).coerceAtMost(160f); true } else false }
        Key.Minus, Key.NumPadSubtract -> { if (inArr) { arr.zoom = (arr.zoom / 1.3f).coerceAtLeast(4f); true } else false }
        else -> false
    }

    return when (e.key) {
        Key.Escape -> if (MidiLearnMode.active) { MidiLearnMode.toggle(this); true } else false
        Key.Tab -> {
            if (shift) { showDetail = true; detailTab = if (detailTab == 0) 1 else 0; LiveUi.devOpen = true }
            else tab = if (tab == 0) 1 else 0
            true
        }
        Key.Spacebar -> { togglePlay(); true }
        Key.F9 -> { if (inArr) { arrSetRecord(!arr.recording); true } else if (t != null) { setTrack(t, 10, if (t.armed) 0f else 1f); true } else false }
        Key.F1 -> { Help.on = !Help.on; true }
        Key.Escape -> if (hud.full) { hud.full = false; true } else if (inArr && (arr.multi.isNotEmpty() || arr.selPlace != null)) { arr.multi.clear(); arr.selPlace = null; true } else false   // Esc: снять выделение клипов
        Key.Delete, Key.Backspace -> {
            val p = arr.selPlace
            if (inArr && arr.multi.isNotEmpty()) { arr.places.removeAll(arr.multi.toSet()); arr.multi.clear(); arr.selPlace = null; arrPush(); true }
            else if (inArr && p != null) { arr.selPlace = null; arr.places.remove(p); arrPush(); true }
            else if (inArr && arr.selEnd > arr.selStart + 0.05f) { arrDeleteTime(ripple = shift, allTracks = false); true }   // Delete: вырезать выделение времени; Shift = ripple
            else if (!inArr && t != null && !t.isGroup && s in 0 until sceneCount && !t.clips[s].empty) { deleteClip(t, s); true } else false
        }
        Key.Enter, Key.NumPadEnter -> if (!inArr && t != null && s in 0 until sceneCount) { press(t, s); true } else false
        Key.DirectionDown -> if (!inArr) { selScene = (s + 1).coerceIn(0, sceneCount - 1); true } else false
        Key.DirectionUp -> if (!inArr) { selScene = (s - 1).coerceIn(0, sceneCount - 1); true } else false
        Key.DirectionRight, Key.DirectionLeft -> if (!inArr) {
            val v = visible(); if (v.isEmpty()) false else {
                val i = v.indexOfFirst { it.id == selTrack }
                val n = (if (i < 0) 0 else i + (if (e.key == Key.DirectionRight) 1 else -1)).coerceIn(0, v.size - 1)
                selTrack = v[n].id; if (selScene < 0) selScene = 0; true
            }
        } else false
        Key.Home -> { arrSeek(0f); true }
        Key.Zero, Key.NumPad0 -> {
            val p = arr.selPlace
            if (inArr && p != null) { p.muted = !p.muted; arrPush(); true }
            else if (t != null) { setTrack(t, 2, if (t.cfg[2] > 0.5f) 0f else 1f); true }
            else false
        }
        Key.B -> if (inArr) { arr.tool = if (arr.tool == 3) 0 else 3; true } else false
        Key.A -> if (inArr) { arr.laneParam = (arr.laneParam + 1) % 7; true } else false
        Key.S -> if (t != null) { setTrack(t, 3, if (t.cfg[3] > 0.5f) 0f else 1f); true } else false
        Key.M -> if (t != null) { setTrack(t, 2, if (t.cfg[2] > 0.5f) 0f else 1f); true } else false
        Key.Equals, Key.Plus, Key.NumPadAdd -> if (inArr) { arr.zoom = (arr.zoom * 1.25f).coerceAtMost(160f); true } else false
        Key.Minus, Key.NumPadSubtract -> if (inArr) { arr.zoom = (arr.zoom / 1.25f).coerceAtLeast(4f); true } else false
        else -> false
    }
}

/** Drag & drop из проводника ОС (Desktop): папка открывается в Browser, аудио/MIDI грузится как Smart Load, видео - в видео-дорожку. */
fun UiState.dropFiles(files: List<java.io.File>) {
    var n = 0
    for (f in files) {
        if (f.isDirectory) { showBrowser = true; browser.src = 2; browser.flat = false; browserOpen(android.net.Uri.fromFile(f)); n++; continue }
        if (!f.isFile || (f.extension.lowercase() !in AUDIO_EXT && !isVideoFileName(f.name))) continue
        val e = Entry(f.name, f.absolutePath, false, android.net.Uri.fromFile(f))
        if (isVideoFileName(f.name)) loadVideoFile(f.name, e.uri, selectedTrack, snap[0].coerceAtLeast(0f)) else smartLoad(e)
        n++
    }
    message = if (n > 0) L("Загружено из проводника: $n", "Dropped from the file manager: $n") else L("Поддерживаются аудио, MIDI, видео и папки", "Audio, MIDI, video files and folders are supported")
}
