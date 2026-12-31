package com.dahuatv.viewer.data

import com.dahuatv.viewer.ui.GridMode

enum class StreamQualityMode(
    val shortLabel: String,
    val description: String
) {
    AUTO("Auto", "Auto (HD en 1 cám / SD en grilla)"),
    HD("HD", "HD siempre (Main-stream)"),
    SD("SD", "SD siempre (Red lenta)");

    fun useMainStream(gridMode: GridMode): Boolean {
        return when (this) {
            AUTO -> gridMode == GridMode.SINGLE
            HD -> true
            SD -> false
        }
    }

    fun next(): StreamQualityMode {
        return when (this) {
            AUTO -> HD
            HD -> SD
            SD -> AUTO
        }
    }

    companion object {
        fun fromName(name: String?): StreamQualityMode {
            return entries.firstOrNull { it.name.equals(name, ignoreCase = true) } ?: AUTO
        }
    }
}
