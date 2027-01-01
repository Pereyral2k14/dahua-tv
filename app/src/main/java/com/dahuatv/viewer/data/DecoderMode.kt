package com.dahuatv.viewer.data

import com.dahuatv.viewer.ui.GridMode

/**
 * Controls how LibVLC allocates Android TV hardware MediaCodec decoders vs CPU software (avcodec)
 * decoders to avoid the 4-instance hardware decoder ceiling that causes grey tiles on 8/16 views.
 */
enum class DecoderMode(
    val shortLabel: String,
    val description: String
) {
    HYBRID("Híbrido", "Híbrido (3 HW + SW en 8/16)"),
    SOFTWARE_MULTI("SW 8/16", "Hardware en 1/4 • Software en 8/16"),
    SOFTWARE_ALL("Solo SW", "Software (CPU) siempre");

    fun useHardwareDecoder(gridMode: GridMode, activeStreamIndex: Int): Boolean {
        return when (this) {
            HYBRID -> {
                if (gridMode == GridMode.SINGLE || gridMode == GridMode.QUAD) {
                    true
                } else {
                    // Keep max 3 HW slots in 8/16 grids (leaves 1 slot spare on 4-slot TV Box VPUs)
                    activeStreamIndex < 3
                }
            }
            SOFTWARE_MULTI -> gridMode == GridMode.SINGLE || gridMode == GridMode.QUAD
            SOFTWARE_ALL -> false
        }
    }

    companion object {
        fun fromName(name: String?): DecoderMode {
            return entries.firstOrNull { it.name.equals(name, ignoreCase = true) } ?: HYBRID
        }
    }
}
