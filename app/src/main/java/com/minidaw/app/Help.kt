package com.minidaw.app

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay

/** Режим подсказок ("?"): нажатие на кнопку или ручку ничего не меняет, а показывает карточку с описанием. */
object Help {
    var on by mutableStateOf(false)
    var card by mutableStateOf<String?>(null)
    var infoOpen by mutableStateOf(true)
    var hoverTitle by mutableStateOf<String?>(null)
    var hoverDesc by mutableStateOf<String?>(null)
    private var stamp by mutableIntStateOf(0)
    val version get() = stamp

    fun hover(title: String, desc: String? = null) {
        hoverTitle = title
        hoverDesc = desc ?: describe(title)
    }
    fun clearHover(title: String) {
        if (hoverTitle == title) { hoverTitle = null; hoverDesc = null }
    }

    fun describe(key: String): String = Native.helpDescribe(key, Lang.ru)

    fun show(text: String) { card = text; stamp++ }
}

/** Плашка внизу: подсказка, живое значение ручки или сообщение об ошибке. */
@Composable
fun HelpOverlay(ui: UiState) {
    val ui_msg = ui.message
    LaunchedEffect(Help.version) { if (Help.card != null) { delay(if (Help.on) 7000 else 1500); Help.card = null } }
    LaunchedEffect(ui_msg) { if (ui_msg != null) { delay(4500); if (ui.message == ui_msg) ui.message = null } }
    val text = Help.card ?: ui_msg
    Box(Modifier.fillMaxSize()) {
        if (text != null) Box(Modifier.align(Alignment.BottomCenter).padding(bottom = 28.dp).widthIn(max = 520.dp).background(Pal.panel).border(1.dp, if (Help.card != null) Pal.orange else Pal.red).padding(horizontal = 12.dp, vertical = 8.dp)) {
            Text(text, color = Pal.text, fontSize = 12.sp)
        }
    }
}
