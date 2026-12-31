package com.dahuatv.viewer.player

import android.content.Context
import org.videolan.libvlc.LibVLC

/**
 * Shared LibVLC engine tuned for low-latency local LAN RTSP CCTV streams on Android TV / Google TV.
 */
object VlcEngine {

    @Volatile
    private var instance: LibVLC? = null

    fun get(context: Context): LibVLC {
        return instance ?: synchronized(this) {
            instance ?: LibVLC(
                context.applicationContext,
                arrayListOf(
                    "--no-drop-late-frames",
                    "--no-skip-frames",
                    "--rtsp-tcp",
                    "--network-caching=400",
                    "--live-caching=300",
                    "--file-caching=300",
                    "--avcodec-skiploopfilter=2",
                    "--avcodec-fast",
                    "--no-stats",
                    "--no-osd",
                    "--verbose=0"
                )
            ).also { instance = it }
        }
    }

    fun release() {
        synchronized(this) {
            runCatching { instance?.release() }
            instance = null
        }
    }
}
