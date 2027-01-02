package com.minidaw.app

import android.content.Context
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.onExternalDrag
import androidx.compose.ui.DragData
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.Configuration
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState

/** Точка входа TreeDAW Desktop (Compose Multiplatform): окно 1440x900, нативная библиотека libminidaw (-Djava.library.path), состояние в ~/.treedaw. */
@OptIn(ExperimentalComposeUiApi::class)
fun main() {
    val isWin = System.getProperty("os.name").lowercase().contains("win")
    val isWsl = !isWin && System.getenv("WSL_DISTRO_NAME") != null
    if (isWin) {
        System.setProperty("sun.java2d.d3d", "false")
        System.setProperty("sun.java2d.opengl", "false")
    }
    System.setProperty("skiko.renderApi", when { isWin -> "DIRECT3D"; isWsl -> "SOFTWARE"; else -> "OPENGL" })
    // VSync включён и на Windows: без него Skiko ограничивает кадры таймером (Thread.sleep ~15.6 мс на Windows) - плейхед рывками. Выключить: -Dtreedaw.vsync=false
    System.setProperty("skiko.vsync.enabled", if (System.getProperty("treedaw.vsync") == "false") "false" else "true")
    Cursors.resizeH = androidx.compose.ui.input.pointer.PointerIcon(java.awt.Cursor.getPredefinedCursor(java.awt.Cursor.E_RESIZE_CURSOR))

    installVideoFrameDecoder()
    application {
        val ui = remember { UiState(Context()) }
        LaunchedEffect(Unit) { ui.start(true); ui.startAutosave(); ui.resumeInput() }
        val shutdown = {
            runCatching { ui.autosave() }; runCatching { ui.browserStopPreview() }; runCatching { ui.midi.stop() }; runCatching { Native.nativeStop() }
        }
        Window(onCloseRequest = { shutdown(); exitApplication() }, title = "TreeDAW", state = rememberWindowState(size = DpSize(1440.dp, 900.dp)),
            onKeyEvent = { e ->
                // onKeyEvent: срабатывает, только если текстовое поле не забрало клавишу (в редакторах Space и Ctrl+Z остаются их)
                if (e.type != KeyEventType.KeyDown) false
                else if (e.isCtrlPressed || e.isMetaPressed) when (e.key) {
                    Key.Z -> { if (e.isShiftPressed) ui.redo() else ui.undo(); true }
                    Key.Y -> { ui.redo(); true }
                    Key.F -> { ui.showBrowser = true; true }
                    else -> ui.handleShortcut(e)
                } else when (e.key) {
                    Key.Spacebar -> { ui.togglePlay(); true }
                    Key.F1 -> { Help.on = !Help.on; true }
                    Key.Escape -> if (ui.hud.full) { ui.hud.full = false; true } else false
                    else -> ui.handleShortcut(e)
                }
            },
            onPreviewKeyEvent = { e ->
                MouseMods.shift = e.isShiftPressed; MouseMods.ctrl = e.isCtrlPressed || e.isMetaPressed
                val ctrl = e.isCtrlPressed || e.isMetaPressed
                e.type == KeyEventType.KeyDown && (e.key == Key.Tab || (ctrl && (e.key == Key.Z || e.key == Key.Y))) && ui.handleShortcut(e)
            }
        ) {
            // Широкий монитор: интерфейс масштабируется (1.0 при ширине <= 1500 dp, до 1.5x), иначе дорожки жмутся к левому краю
            BoxWithConstraints(Modifier.fillMaxSize().onExternalDrag(onDrop = { st ->
                val d = st.dragData
                if (d is DragData.FilesList) ui.dropFiles(d.readFiles().mapNotNull { u -> runCatching { java.io.File(java.net.URI(u)) }.getOrNull() })
            })) {
                val base = LocalDensity.current
                val s = (maxWidth.value / 1500f).coerceIn(1f, 1.5f)
                CompositionLocalProvider(LocalDensity provides Density(base.density * s, base.fontScale)) {
                    BoxWithConstraints(Modifier.fillMaxSize()) {
                        CompositionLocalProvider(LocalConfiguration provides Configuration(maxWidth.value.toInt(), maxHeight.value.toInt())) { TreeTheme { Root(ui) } }
                    }
                }
            }
        }
    }
}

/** Видео-дорожка: кадр из PNG-байтов (ffmpeg) -> ImageBitmap через Skia (JVM Compose Desktop). */
private fun installVideoFrameDecoder() {
    videoFrameDecoder = { bytes -> runCatching { org.jetbrains.skia.Image.makeFromEncoded(bytes).toComposeImageBitmap() }.getOrNull() }
}
