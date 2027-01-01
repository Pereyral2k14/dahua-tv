package com.dahuatv.viewer.data

import com.dahuatv.viewer.ui.GridMode

enum class ActiveSourceType {
    DVR,
    CUSTOM;

    companion object {
        fun fromName(name: String?): ActiveSourceType {
            return entries.firstOrNull { it.name.equals(name, ignoreCase = true) } ?: DVR
        }
    }
}

data class AppState(
    val dvrs: List<DvrDevice> = emptyList(),
    val customViews: List<CustomView> = emptyList(),
    val activeSourceType: ActiveSourceType = ActiveSourceType.DVR,
    val activeSourceId: String = "",
    val lastGridMode: GridMode = GridMode.QUAD,
    val lastChannel: Int = 1,
    val audioInFullscreen: Boolean = true,
    val qualityMode: StreamQualityMode = StreamQualityMode.AUTO,
    val decoderMode: DecoderMode = DecoderMode.HYBRID,
    val fillScreen: Boolean = true,
    val autoCheckUpdates: Boolean = true
) {
    val hasConfiguredDvr: Boolean
        get() = dvrs.any { it.isConfigured }

    fun findDvr(id: String): DvrDevice? = dvrs.firstOrNull { it.id == id }

    fun findCustomView(id: String): CustomView? = customViews.firstOrNull { it.id == id }

    fun dvrIndexOneBased(dvrId: String): Int {
        val idx = dvrs.indexOfFirst { it.id == dvrId }
        return if (idx >= 0) idx + 1 else 1
    }

    /**
     * Resolves a guaranteed valid active source (falls back to the first configured DVR
     * if the saved custom view or DVR was deleted).
     */
    fun resolveActiveSource(): Pair<ActiveSourceType, String>? {
        if (activeSourceType == ActiveSourceType.CUSTOM) {
            val view = findCustomView(activeSourceId)
            if (view != null) return ActiveSourceType.CUSTOM to view.id
        } else {
            val dvr = findDvr(activeSourceId)
            if (dvr != null && dvr.isConfigured) return ActiveSourceType.DVR to dvr.id
        }
        val firstDvr = dvrs.firstOrNull { it.isConfigured } ?: return null
        return ActiveSourceType.DVR to firstDvr.id
    }
}
