package com.dahuatv.viewer.data

import java.util.concurrent.ConcurrentHashMap

/**
 * In-memory cache of Dahua DVR channel titles (fetched over local LAN HTTP CGI)
 * shared across MainActivity and CustomViewEditorActivity.
 */
object ChannelTitlesCache {
    private val titlesByDvr = ConcurrentHashMap<String, Map<Int, String>>()

    fun put(dvrId: String, titles: Map<Int, String>) {
        if (titles.isNotEmpty()) {
            titlesByDvr[dvrId] = titles
        }
    }

    fun get(dvrId: String, channel: Int): String? = titlesByDvr[dvrId]?.get(channel)

    fun getAllForDvr(dvrId: String): Map<Int, String> = titlesByDvr[dvrId].orEmpty()
}
