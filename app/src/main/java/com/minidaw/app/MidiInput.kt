package com.minidaw.app

import android.content.Context
import android.media.midi.MidiDevice
import android.media.midi.MidiDeviceInfo
import android.media.midi.MidiManager
import android.media.midi.MidiOutputPort
import android.media.midi.MidiReceiver
import android.os.Handler
import android.os.Looper
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.json.JSONArray

/** Приём MIDI с USB / Bluetooth клавиатур и контроллеров через android.media.midi. Ноты идут на выбранную MIDI-дорожку, CC - по таблице MIDI Learn (C++ MidiMap.h). */
class MidiInput(private val ui: UiState) {
    val devices = mutableStateListOf<String>()
    var bindings by mutableStateOf(IntArray(0))        // тройки (канал, cc, id параметра)
    var learnId by mutableIntStateOf(0)
    var lastCc by mutableIntStateOf(-1)
    private val mgr = ui.ctx.getSystemService(Context.MIDI_SERVICE) as? MidiManager
    private val main = Handler(Looper.getMainLooper())
    private class Conn(val dev: MidiDevice, val ports: List<MidiOutputPort>)
    private val conns = HashMap<Int, Conn>()
    private val cb = object : MidiManager.DeviceCallback() {
        override fun onDeviceAdded(info: MidiDeviceInfo) { open(info) }
        override fun onDeviceRemoved(info: MidiDeviceInfo) { close(info.id) }
    }

    /** Разбор потока байт: running status, 2- и 3-байтовые сообщения; SysEx и системные пропускаются. */
    private inner class Rx : MidiReceiver() {
        private val runState = IntArray(1)
        override fun onSend(data: ByteArray, offset: Int, count: Int, timestamp: Long) {
            if (Native.midiBytesIn(data, offset, count, runState)) main.post { refresh() }
        }
    }

    fun start() {
        val m = mgr ?: return
        runCatching { m.registerDeviceCallback(cb, main); m.devices.forEach { open(it) } }
        refresh()
    }
    fun stop() { runCatching { mgr?.unregisterDeviceCallback(cb) }; conns.keys.toList().forEach { close(it) } }

    private fun label(i: MidiDeviceInfo): String { val p = i.properties; return p.getString(MidiDeviceInfo.PROPERTY_NAME) ?: p.getString(MidiDeviceInfo.PROPERTY_PRODUCT) ?: "MIDI #${i.id}" }
    private fun open(info: MidiDeviceInfo) {
        val m = mgr ?: return
        if (info.outputPortCount == 0 || conns.containsKey(info.id)) return       // порты "output" устройства - то, что оно отправляет нам
        m.openDevice(info, { dev ->
            if (dev != null) {
                val ports = ArrayList<MidiOutputPort>()
                for (p in 0 until info.outputPortCount) dev.openOutputPort(p)?.let { it.connect(Rx()); ports.add(it) }
                conns[info.id] = Conn(dev, ports); devices.add(label(info))
            }
        }, main)
    }
    private fun close(id: Int) {
        val c = conns.remove(id) ?: return
        c.ports.forEach { runCatching { it.close() } }; runCatching { c.dev.close() }
        devices.clear(); conns.values.forEach { devices.add(label(it.dev.info)) }
    }

    /** Вызывается из poll(): адрес для нот - выбранная MIDI-дорожка (или первая MIDI-дорожка) и подсветка последнего CC. */
    fun sync() {
        val t = ui.selectedTrack?.takeIf { it.isInst } ?: ui.tracks.firstOrNull { it.isInst }
        Native.midiSetTrack(t?.id ?: -1)
        val c = Native.midiLastCc(); if (c >= 0) lastCc = c
        learnId = Native.midiLearning()
        MidiLearnMode.learnId = learnId
    }
    fun refresh() { val a = IntArray(17 * 128 * 3); val n = Native.midiMapList(a); bindings = a.copyOf(n * 3); MidiLearnMode.bindings = bindings }
    fun bindingFor(id: Int): Pair<Int, Int>? { val b = bindings; var i = 0; while (i + 2 < b.size) { if (b[i + 2] == id) return b[i] to b[i + 1]; i += 3 }; return null }
    fun learn(id: Int) { Native.midiLearn(if (learnId == id) 0 else id); learnId = Native.midiLearning() }
    fun unbind(id: Int) { Native.midiUnbindId(id); refresh() }
    fun clearAll() { Native.midiMapClear(); refresh() }
}

// ---- сохранение в сессию: [канал, cc, область, объект, индекс]; объект-дорожка переназначается при загрузке
fun UiState.midiMapToJson(): JSONArray = JSONArray(Native.sessionMidiMapToJson(midi.bindings, midi.bindings.size))
fun UiState.midiMapFromJson(a: JSONArray?, idMap: Map<Int, Int>) {
    Native.midiMapClear()
    if (a != null) {
        val rows = IntArray(a.length() * 5)
        val n = Native.sessionMidiMapFromJson(a.toString(), rows)
        for (k in 0 until n) {
            val o = k * 5; val scope = rows[o + 2]
            val obj = if (scope == 0) (idMap[rows[o + 3]] ?: continue) else rows[o + 3]
            Native.midiBind(rows[o], rows[o + 1], Native.paramId(scope, obj, rows[o + 4]))
        }
    }
    midi.refresh()
}

@Composable
fun MidiDialog(ui: UiState) {
    val m = ui.midi; val sel = ui.selectedTrack
    var scope by remember { mutableIntStateOf(0) }
    val obj = if (scope == 0) (sel?.id ?: -1) else 0
    val names = listOf("Track", "Return A", "Return B", "Master")
    LiveDialog("MIDI Learn & Devices", { Native.midiLearn(0); ui.dialog = null }, accent = Pal.blue, width = 390.dp, actions = {
        Btn(L("Сбросить всё", "Clear all"), false, Modifier.width(86.dp).height(26.dp), Pal.red) { m.clearAll() }
        Btn("OK", true, Modifier.width(64.dp).height(26.dp), Pal.orange) { Native.midiLearn(0); ui.dialog = null }
    }) {
        Text(if (m.devices.isEmpty()) L("Устройств нет. Подключите USB-клавиатуру (через OTG) или спарьте Bluetooth MIDI.", "No devices. Plug in a USB keyboard (OTG) or pair a Bluetooth MIDI device.")
             else L("Устройства: ", "Devices: ") + m.devices.joinToString(", "), fontSize = 10.sp, color = Pal.dim)
        Text(L("Ноты → ", "Notes → ") + (sel?.takeIf { it.isInst }?.name ?: ui.tracks.firstOrNull { it.isInst }?.name ?: "-") + (if (m.lastCc >= 0) "   CC ${m.lastCc}" else ""), fontSize = 10.sp, color = Pal.text)
        Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) { names.forEachIndexed { i, n -> Btn(n, scope == i, Modifier.weight(1f).height(24.dp)) { scope = i } } }
        if (m.learnId != 0) Text(L("Покрутите ручку на контроллере…", "Move a knob on your controller…"), fontSize = 11.sp, color = Pal.orange)
        if (obj < 0) Text(L("Выберите дорожку в Session", "Select a track in Session"), fontSize = 10.sp, color = Pal.dim)
        else Column(Modifier.heightIn(max = 220.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            for (i in 0 until Native.paramCount(scope)) {
                val id = Native.paramId(scope, obj, Native.paramIdx(scope, i)); val b = m.bindingFor(id)
                Row(Modifier.fillMaxWidth().height(24.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(Native.paramName(scope, i), Modifier.weight(1f), fontSize = 11.sp, color = Pal.text, maxLines = 1)
                    Text(if (b != null) "CC${b.second}" + (if (b.first < 16) " ch${b.first + 1}" else "") else "-", fontSize = 10.sp, color = Pal.dim, modifier = Modifier.width(68.dp))
                    Btn(if (m.learnId == id) "…" else "Learn", m.learnId == id, Modifier.width(48.dp).height(22.dp), Pal.orange) { m.learn(id) }
                    Btn("×", false, Modifier.width(24.dp).height(22.dp), Pal.red) { if (b != null) m.unbind(id) }
                }
            }
        }
    }
}
