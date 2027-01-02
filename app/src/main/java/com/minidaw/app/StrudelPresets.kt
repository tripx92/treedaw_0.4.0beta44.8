package com.minidaw.app

object StrudelPresets {
    val names: List<String> by lazy { Native.metaList(3, 0).let { if (it.isEmpty()) emptyList() else it.split('\n') } }
    val codes: List<String> by lazy { Native.metaList(3, 1).let { if (it.isEmpty()) emptyList() else it.split('\n') } }
}
