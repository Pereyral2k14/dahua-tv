package com.dahuatv.viewer.player

import android.content.Context
import org.videolan.libvlc.LibVLC

/**
 * Shared LibVLC engine tuned for smooth multi-stream local LAN RTSP playback on Android TV / Google TV.
 */
object VlcEngine {

    @Volatile
    private var instance: LibVLC? = null

    fun get(context: Context): LibVLC {
        return instance ?: synchronized(this) {
            instance ?: LibVLC(
                context.applicationContext,
                arrayListOf(
                    "--drop-late-frames",
                    "--skip-frames",
                    "--rtsp-tcp",
                    "--network-caching=450",
                    "--live-caching=350",
                    "--file-caching=350",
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
