package com.dahuatv.viewer.data

import android.net.Uri
import com.dahuatv.viewer.ui.GridMode

data class DvrConfig(
    val host: String = "",
    val rtspPort: Int = 554,
    val httpPort: Int = 80,
    val username: String = "admin",
    val password: String = "",
    val totalChannels: Int = 8,
    val defaultGrid: GridMode = GridMode.QUAD,
    val audioInFullscreen: Boolean = true,
    val qualityMode: StreamQualityMode = StreamQualityMode.AUTO,
    val fillScreen: Boolean = true,
    val useTcp: Boolean = true,
    val autoCheckUpdates: Boolean = true
) {
    val isConfigured: Boolean
        get() = host.isNotBlank() && username.isNotBlank()

    /**
     * Builds the native Dahua XVR / NVR RTSP URL.
     * Compatible with DH-XVR5108H-I2 (Safe Baseline V2.1 / Firmware V4.x) and standard Dahua recorders.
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
