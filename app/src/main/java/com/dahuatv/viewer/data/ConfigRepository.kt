package com.dahuatv.viewer.data

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.dahuatv.viewer.ui.GridMode

class ConfigRepository(context: Context) {

    private val prefs: SharedPreferences = createSecurePrefs(context.applicationContext)

    private fun createSecurePrefs(context: Context): SharedPreferences {
        return try {
            val masterKey = MasterKey.Builder(context)
                .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                .build()
            EncryptedSharedPreferences.create(
                context,
                PREFS_SECURE_NAME,
                masterKey,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
            )
        } catch (_: Exception) {
            // Fallback for older / low-cost TV boxes with broken AndroidKeyStore implementations
            context.getSharedPreferences(PREFS_FALLBACK_NAME, Context.MODE_PRIVATE)
        }
    }

    fun loadConfig(): DvrConfig {
        val gridName = prefs.getString(KEY_LAST_GRID, GridMode.QUAD.name) ?: GridMode.QUAD.name
        val gridMode = GridMode.fromName(gridName)

        val qualityMode = if (prefs.contains(KEY_QUALITY_MODE)) {
            StreamQualityMode.fromName(prefs.getString(KEY_QUALITY_MODE, StreamQualityMode.AUTO.name))
        } else {
            val legacyMainFs = prefs.getBoolean(KEY_MAIN_FULLSCREEN, true)
            if (legacyMainFs) StreamQualityMode.AUTO else StreamQualityMode.SD
        }

        return DvrConfig(
            host = prefs.getString(KEY_HOST, "")?.trim().orEmpty(),
            rtspPort = prefs.getInt(KEY_RTSP_PORT, 554).coerceIn(1, 65535),
            httpPort = prefs.getInt(KEY_HTTP_PORT, 80).coerceIn(1, 65535),
            username = prefs.getString(KEY_USERNAME, "admin")?.trim().orEmpty().ifBlank { "admin" },
            password = prefs.getString(KEY_PASSWORD, "").orEmpty(),
            totalChannels = prefs.getInt(KEY_TOTAL_CHANNELS, 8).coerceIn(1, 16),
            defaultGrid = gridMode,
            audioInFullscreen = prefs.getBoolean(KEY_AUDIO_FULLSCREEN, true),
            qualityMode = qualityMode,
            fillScreen = prefs.getBoolean(KEY_FILL_SCREEN, true),
            useTcp = prefs.getBoolean(KEY_USE_TCP, true),
            autoCheckUpdates = prefs.getBoolean(KEY_AUTO_CHECK_UPDATES, true)
        )
    }

    fun saveConfig(config: DvrConfig) {
        prefs.edit()
            .putString(KEY_HOST, config.host.trim())
            .putInt(KEY_RTSP_PORT, config.rtspPort)
            .putInt(KEY_HTTP_PORT, config.httpPort)
            .putString(KEY_USERNAME, config.username.trim())
            .putString(KEY_PASSWORD, config.password)
            .putInt(KEY_TOTAL_CHANNELS, config.totalChannels)
            .putString(KEY_LAST_GRID, config.defaultGrid.name)
            .putBoolean(KEY_AUDIO_FULLSCREEN, config.audioInFullscreen)
            .putString(KEY_QUALITY_MODE, config.qualityMode.name)
            .putBoolean(KEY_FILL_SCREEN, config.fillScreen)
            .putBoolean(KEY_USE_TCP, config.useTcp)
            .putBoolean(KEY_AUTO_CHECK_UPDATES, config.autoCheckUpdates)
            .apply()
    }

    fun saveLastGridMode(gridMode: GridMode) {
        prefs.edit().putString(KEY_LAST_GRID, gridMode.name).apply()
    }

    fun loadLastChannel(): Int = prefs.getInt(KEY_LAST_CHANNEL, 1).coerceIn(1, 16)

    fun saveLastChannel(channel: Int) {
        prefs.edit().putInt(KEY_LAST_CHANNEL, channel.coerceIn(1, 16)).apply()
    }

    fun saveAudioInFullscreen(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_AUDIO_FULLSCREEN, enabled).apply()
    }

    fun saveQualityMode(mode: StreamQualityMode) {
        prefs.edit().putString(KEY_QUALITY_MODE, mode.name).apply()
    }

    fun saveFillScreen(fill: Boolean) {
        prefs.edit().putBoolean(KEY_FILL_SCREEN, fill).apply()
    }

    companion object {
        private const val PREFS_SECURE_NAME = "dahua_tv_secure_prefs"
        private const val PREFS_FALLBACK_NAME = "dahua_tv_local_prefs"
        private const val KEY_HOST = "host"
        private const val KEY_RTSP_PORT = "rtsp_port"
        private const val KEY_HTTP_PORT = "http_port"
        private const val KEY_USERNAME = "username"
        private const val KEY_PASSWORD = "password"
        private const val KEY_TOTAL_CHANNELS = "total_channels"
        private const val KEY_LAST_GRID = "last_grid"
        private const val KEY_LAST_CHANNEL = "last_channel"
        private const val KEY_AUDIO_FULLSCREEN = "audio_fullscreen"
        private const val KEY_MAIN_FULLSCREEN = "main_fullscreen"
        private const val KEY_QUALITY_MODE = "quality_mode"
        private const val KEY_FILL_SCREEN = "fill_screen"
        private const val KEY_USE_TCP = "use_tcp"
        private const val KEY_AUTO_CHECK_UPDATES = "auto_check_updates"
    }
}
