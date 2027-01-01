package com.dahuatv.viewer.data

import android.net.Uri
import java.util.UUID

data class DvrDevice(
    val id: String = UUID.randomUUID().toString(),
    val name: String = "DVR 1",
    val host: String = "",
    val rtspPort: Int = 554,
    val httpPort: Int = 80,
    val username: String = "admin",
    val password: String = "",
    val totalChannels: Int = 8,
    val useTcp: Boolean = true
) {
    val isConfigured: Boolean
        get() = host.isNotBlank() && username.isNotBlank()

    fun shortTag(indexOneBased: Int): String {
        val trimmed = name.trim()
        return if (trimmed.length <= 6 && trimmed.isNotBlank()) trimmed else "D$indexOneBased"
    }

    /**
     * Builds the native Dahua XVR / NVR RTSP URL.
     * subtype: 0 = Main Stream (HD), 1 = Sub Stream (SD / fluid multi-view)
     */
    fun buildRtspUrl(channel: Int, mainStream: Boolean): String {
        val cleanHost = host.trim()
        val subtype = if (mainStream) 0 else 1
        val auth = if (username.isNotBlank()) {
            val encodedUser = Uri.encode(username.trim())
            val encodedPass = Uri.encode(password)
            "$encodedUser:$encodedPass@"
        } else {
            ""
        }
        return "rtsp://$auth$cleanHost:$rtspPort/cam/realmonitor?channel=$channel&subtype=$subtype"
    }

    fun buildRtspPath(channel: Int, mainStream: Boolean): String {
        val subtype = if (mainStream) 0 else 1
        return "rtsp://${host.trim()}:$rtspPort/cam/realmonitor?channel=$channel&subtype=$subtype"
    }
}
