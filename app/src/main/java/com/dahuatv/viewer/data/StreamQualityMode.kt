package com.dahuatv.viewer.data

import com.dahuatv.viewer.ui.GridMode

enum class StreamQualityMode(
    val shortLabel: String,
    val description: String
) {
    AUTO("Auto", "Auto (HD en 1 cám / SD en 4, 8 y 16)"),
    HD("HD 1-4", "HD en 1 y 4 cám / SD automático en 8 y 16"),
    SD("SD", "SD siempre (Red lenta)");

    fun useMainStream(gridMode: GridMode): Boolean {
        return when (this) {
            AUTO -> gridMode == GridMode.SINGLE
            // Always use Sub-stream (SD) on 8 & 16 grids so TV Box CPU & Wi-Fi never saturate
            HD -> gridMode == GridMode.SINGLE || gridMode == GridMode.QUAD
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
