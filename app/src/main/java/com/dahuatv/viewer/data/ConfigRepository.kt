package com.dahuatv.viewer.data

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.dahuatv.viewer.ui.GridMode
import org.json.JSONArray
import org.json.JSONObject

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
            context.getSharedPreferences(PREFS_FALLBACK_NAME, Context.MODE_PRIVATE)
        }
    }

    fun loadAppState(): AppState {
        migrateLegacyV1IfNeeded()

        val dvrs = deserializeDvrs(prefs.getString(KEY_DVRS_JSON, null))
        val views = deserializeCustomViews(prefs.getString(KEY_CUSTOM_VIEWS_JSON, null))
        val sourceType = ActiveSourceType.fromName(prefs.getString(KEY_ACTIVE_SOURCE_TYPE, ActiveSourceType.DVR.name))
        val sourceId = prefs.getString(KEY_ACTIVE_SOURCE_ID, "")?.trim().orEmpty()
        val lastGrid = GridMode.fromName(prefs.getString(KEY_LAST_GRID, GridMode.QUAD.name) ?: GridMode.QUAD.name)
        val lastChannel = prefs.getInt(KEY_LAST_CHANNEL, 1).coerceIn(1, 16)

        val qualityMode = if (prefs.contains(KEY_QUALITY_MODE)) {
            StreamQualityMode.fromName(prefs.getString(KEY_QUALITY_MODE, StreamQualityMode.AUTO.name))
        } else {
            val legacyMainFs = prefs.getBoolean(KEY_MAIN_FULLSCREEN, true)
            if (legacyMainFs) StreamQualityMode.AUTO else StreamQualityMode.SD
        }

        return AppState(
            dvrs = dvrs,
            customViews = views,
            activeSourceType = sourceType,
            activeSourceId = sourceId,
            lastGridMode = lastGrid,
            lastChannel = lastChannel,
            audioInFullscreen = prefs.getBoolean(KEY_AUDIO_FULLSCREEN, true),
            qualityMode = qualityMode,
            decoderMode = DecoderMode.fromName(prefs.getString(KEY_DECODER_MODE, DecoderMode.HYBRID.name)),
            fillScreen = prefs.getBoolean(KEY_FILL_SCREEN, true),
            autoCheckUpdates = prefs.getBoolean(KEY_AUTO_CHECK_UPDATES, true)
        )
    }

    /**
     * Automatically migrates v1.0.0 / v1.1.0 single-DVR settings into "DVR 1" so upgrading
     * to v1.2.0 never loses existing IP, username, password, or display preferences.
     */
    private fun migrateLegacyV1IfNeeded() {
        if (prefs.contains(KEY_DVRS_JSON)) return
        val legacyHost = prefs.getString(KEY_LEGACY_HOST, "")?.trim().orEmpty()
        if (legacyHost.isBlank()) return

        val migratedDvr = DvrDevice(
            id = "dvr_1",
            name = "DVR 1",
            host = legacyHost,
            rtspPort = prefs.getInt(KEY_LEGACY_RTSP_PORT, 554).coerceIn(1, 65535),
            httpPort = prefs.getInt(KEY_LEGACY_HTTP_PORT, 80).coerceIn(1, 65535),
            username = prefs.getString(KEY_LEGACY_USERNAME, "admin")?.trim().orEmpty().ifBlank { "admin" },
            password = prefs.getString(KEY_LEGACY_PASSWORD, "").orEmpty(),
            totalChannels = prefs.getInt(KEY_LEGACY_TOTAL_CHANNELS, 8).coerceIn(1, 16),
            useTcp = prefs.getBoolean(KEY_LEGACY_USE_TCP, true)
        )

        prefs.edit()
            .putString(KEY_DVRS_JSON, serializeDvrs(listOf(migratedDvr)))
            .putString(KEY_ACTIVE_SOURCE_TYPE, ActiveSourceType.DVR.name)
            .putString(KEY_ACTIVE_SOURCE_ID, migratedDvr.id)
            .apply()
    }

    fun upsertDvr(dvr: DvrDevice) {
        val state = loadAppState()
        val list = state.dvrs.toMutableList()
        val existingIndex = list.indexOfFirst { it.id == dvr.id }
        if (existingIndex >= 0) {
            list[existingIndex] = dvr
        } else {
            list.add(dvr)
        }
        val editor = prefs.edit().putString(KEY_DVRS_JSON, serializeDvrs(list))
        if (state.dvrs.isEmpty()) {
            editor.putString(KEY_ACTIVE_SOURCE_TYPE, ActiveSourceType.DVR.name)
            editor.putString(KEY_ACTIVE_SOURCE_ID, dvr.id)
        }
        editor.apply()
    }

    fun deleteDvr(dvrId: String) {
        val state = loadAppState()
        val remainingDvrs = state.dvrs.filterNot { it.id == dvrId }
        val cleanedViews = state.customViews.map { view ->
            view.copy(
                slots = view.normalizedSlots().map { slot ->
                    if (slot?.dvrId == dvrId) null else slot
                }
            )
        }
        val editor = prefs.edit()
            .putString(KEY_DVRS_JSON, serializeDvrs(remainingDvrs))
            .putString(KEY_CUSTOM_VIEWS_JSON, serializeCustomViews(cleanedViews))

        if (state.activeSourceType == ActiveSourceType.DVR && state.activeSourceId == dvrId) {
            val fallback = remainingDvrs.firstOrNull()
            editor.putString(KEY_ACTIVE_SOURCE_TYPE, ActiveSourceType.DVR.name)
            editor.putString(KEY_ACTIVE_SOURCE_ID, fallback?.id.orEmpty())
        }
        editor.apply()
    }

    fun upsertCustomView(view: CustomView) {
        val state = loadAppState()
        val list = state.customViews.toMutableList()
        val existingIndex = list.indexOfFirst { it.id == view.id }
        val normalized = view.copy(slots = view.normalizedSlots())
        if (existingIndex >= 0) {
            list[existingIndex] = normalized
        } else {
            list.add(normalized)
        }
        prefs.edit().putString(KEY_CUSTOM_VIEWS_JSON, serializeCustomViews(list)).apply()
    }

    fun deleteCustomView(viewId: String) {
        val state = loadAppState()
        val remaining = state.customViews.filterNot { it.id == viewId }
        val editor = prefs.edit().putString(KEY_CUSTOM_VIEWS_JSON, serializeCustomViews(remaining))
        if (state.activeSourceType == ActiveSourceType.CUSTOM && state.activeSourceId == viewId) {
            val fallbackDvr = state.dvrs.firstOrNull()
            editor.putString(KEY_ACTIVE_SOURCE_TYPE, ActiveSourceType.DVR.name)
            editor.putString(KEY_ACTIVE_SOURCE_ID, fallbackDvr?.id.orEmpty())
        }
        editor.apply()
    }

    fun saveActiveSource(type: ActiveSourceType, id: String) {
        prefs.edit()
            .putString(KEY_ACTIVE_SOURCE_TYPE, type.name)
            .putString(KEY_ACTIVE_SOURCE_ID, id)
            .apply()
    }

    fun saveGlobalPreferences(
        fillScreen: Boolean,
        qualityMode: StreamQualityMode,
        decoderMode: DecoderMode,
        audioInFullscreen: Boolean,
        autoCheckUpdates: Boolean
    ) {
        prefs.edit()
            .putBoolean(KEY_FILL_SCREEN, fillScreen)
            .putString(KEY_QUALITY_MODE, qualityMode.name)
            .putString(KEY_DECODER_MODE, decoderMode.name)
            .putBoolean(KEY_AUDIO_FULLSCREEN, audioInFullscreen)
            .putBoolean(KEY_AUTO_CHECK_UPDATES, autoCheckUpdates)
            .apply()
    }

    fun saveLastGridMode(gridMode: GridMode) {
        prefs.edit().putString(KEY_LAST_GRID, gridMode.name).apply()
    }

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

    private fun serializeDvrs(dvrs: List<DvrDevice>): String {
        val arr = JSONArray()
        dvrs.forEach { dvr ->
            arr.put(
                JSONObject().apply {
                    put("id", dvr.id)
                    put("name", dvr.name)
                    put("host", dvr.host)
                    put("rtspPort", dvr.rtspPort)
                    put("httpPort", dvr.httpPort)
                    put("username", dvr.username)
                    put("password", dvr.password)
                    put("totalChannels", dvr.totalChannels)
                    put("useTcp", dvr.useTcp)
                }
            )
        }
        return arr.toString()
    }

    private fun deserializeDvrs(raw: String?): List<DvrDevice> {
        if (raw.isNullOrBlank()) return emptyList()
        return try {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.getJSONObject(i)
                    add(
                        DvrDevice(
                            id = obj.optString("id").ifBlank { "dvr_${i + 1}" },
                            name = obj.optString("name").ifBlank { "DVR ${i + 1}" },
                            host = obj.optString("host").trim(),
                            rtspPort = obj.optInt("rtspPort", 554).coerceIn(1, 65535),
                            httpPort = obj.optInt("httpPort", 80).coerceIn(1, 65535),
                            username = obj.optString("username", "admin").trim().ifBlank { "admin" },
                            password = obj.optString("password", ""),
                            totalChannels = obj.optInt("totalChannels", 8).coerceIn(1, 16),
                            useTcp = obj.optBoolean("useTcp", true)
                        )
                    )
                }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun serializeCustomViews(views: List<CustomView>): String {
        val arr = JSONArray()
        views.forEach { view ->
            val slotsArr = JSONArray()
            view.normalizedSlots().forEach { slot ->
                if (slot == null) {
                    slotsArr.put(JSONObject.NULL)
                } else {
                    slotsArr.put(
                        JSONObject().apply {
                            put("dvrId", slot.dvrId)
                            put("channel", slot.channel)
                        }
                    )
                }
            }
            arr.put(
                JSONObject().apply {
                    put("id", view.id)
                    put("name", view.name)
                    put("gridMode", view.gridMode.name)
                    put("slots", slotsArr)
                }
            )
        }
        return arr.toString()
    }

    private fun deserializeCustomViews(raw: String?): List<CustomView> {
        if (raw.isNullOrBlank()) return emptyList()
        return try {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.getJSONObject(i)
                    val mode = GridMode.fromName(obj.optString("gridMode", GridMode.QUAD.name))
                    val validMode = if (mode == GridMode.SINGLE) GridMode.QUAD else mode
                    val slotsArr = obj.optJSONArray("slots")
                    val slots = List(validMode.cameraCount) { idx ->
                        if (slotsArr == null || idx >= slotsArr.length() || slotsArr.isNull(idx)) {
                            null
                        } else {
                            val sObj = slotsArr.optJSONObject(idx)
                            val dvrId = sObj?.optString("dvrId").orEmpty()
                            val ch = sObj?.optInt("channel", 0) ?: 0
                            if (dvrId.isNotBlank() && ch in 1..16) {
                                CameraSlotRef(dvrId = dvrId, channel = ch)
                            } else {
                                null
                            }
                        }
                    }
                    add(
                        CustomView(
                            id = obj.optString("id").ifBlank { "view_${i + 1}" },
                            name = obj.optString("name").ifBlank { "Vista ${i + 1}" },
                            gridMode = validMode,
                            slots = slots
                        )
                    )
                }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    companion object {
        private const val PREFS_SECURE_NAME = "dahua_tv_secure_prefs"
        private const val PREFS_FALLBACK_NAME = "dahua_tv_local_prefs"

        private const val KEY_DVRS_JSON = "dvrs_json"
        private const val KEY_CUSTOM_VIEWS_JSON = "custom_views_json"
        private const val KEY_ACTIVE_SOURCE_TYPE = "active_source_type"
        private const val KEY_ACTIVE_SOURCE_ID = "active_source_id"

        private const val KEY_LAST_GRID = "last_grid"
        private const val KEY_LAST_CHANNEL = "last_channel"
        private const val KEY_AUDIO_FULLSCREEN = "audio_fullscreen"
        private const val KEY_MAIN_FULLSCREEN = "main_fullscreen"
        private const val KEY_QUALITY_MODE = "quality_mode"
        private const val KEY_DECODER_MODE = "decoder_mode"
        private const val KEY_FILL_SCREEN = "fill_screen"
        private const val KEY_USE_TCP = "use_tcp"
        private const val KEY_AUTO_CHECK_UPDATES = "auto_check_updates"

        // Legacy v1.0/v1.1 keys for zero-data-loss migration
        private const val KEY_LEGACY_HOST = "host"
        private const val KEY_LEGACY_RTSP_PORT = "rtsp_port"
        private const val KEY_LEGACY_HTTP_PORT = "http_port"
        private const val KEY_LEGACY_USERNAME = "username"
        private const val KEY_LEGACY_PASSWORD = "password"
        private const val KEY_LEGACY_TOTAL_CHANNELS = "total_channels"
        private const val KEY_LEGACY_USE_TCP = "use_tcp"
    }
}
