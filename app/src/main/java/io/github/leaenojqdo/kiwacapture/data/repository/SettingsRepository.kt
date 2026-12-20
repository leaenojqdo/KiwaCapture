package io.github.leaenojqdo.kiwacapture.data.repository

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.kiwaSettingsDataStore by preferencesDataStore(name = "kiwacapture_settings")

data class AppSettings(
    val intervalMinutes: Int = 1,
    val framerate: Int = 30,
    val resolution: Int = 720,
    val defaultMaxDurationMinutes: Int = 20,
    val defaultMaxFilesizeMb: Int = 0,
    val chaturbateDomain: String = "https://chaturbate.com/",
    val userAgent: String = "",
    val debugMode: Boolean = false,
    val notifyStreamOnline: Boolean = false,
    val autoExportCompleted: Boolean = true,
    val customSafTreeUri: String = "",
    val customSafTreeLabel: String = "",
    val darkGlassTheme: Boolean = true
)

class SettingsRepository(private val context: Context) {
    val settingsFlow: Flow<AppSettings> = context.kiwaSettingsDataStore.data.map { prefs ->
        AppSettings(
            intervalMinutes = (prefs[KEY_INTERVAL] ?: 1).coerceAtLeast(1),
            framerate = (prefs[KEY_FRAMERATE] ?: 30).coerceIn(1, 120),
            resolution = (prefs[KEY_RESOLUTION] ?: 720).coerceAtLeast(240),
            defaultMaxDurationMinutes = (prefs[KEY_MAX_DURATION] ?: 20).coerceAtLeast(0),
            defaultMaxFilesizeMb = (prefs[KEY_MAX_FILESIZE] ?: 0).coerceAtLeast(0),
            chaturbateDomain = prefs[KEY_DOMAIN] ?: "https://chaturbate.com/",
            userAgent = prefs[KEY_USER_AGENT] ?: "",
            debugMode = prefs[KEY_DEBUG] ?: false,
            notifyStreamOnline = prefs[KEY_NOTIFY_ONLINE] ?: false,
            autoExportCompleted = prefs[KEY_AUTO_EXPORT] ?: true,
            customSafTreeUri = prefs[KEY_SAF_URI] ?: "",
            customSafTreeLabel = prefs[KEY_SAF_LABEL] ?: "",
            darkGlassTheme = prefs[KEY_DARK_THEME] ?: true
        )
    }

    suspend fun current(): AppSettings = settingsFlow.first()

    suspend fun update(transform: (AppSettings) -> AppSettings) {
        context.kiwaSettingsDataStore.edit { prefs ->
            val current = AppSettings(
                intervalMinutes = (prefs[KEY_INTERVAL] ?: 1).coerceAtLeast(1),
                framerate = (prefs[KEY_FRAMERATE] ?: 30).coerceIn(1, 120),
                resolution = (prefs[KEY_RESOLUTION] ?: 720).coerceAtLeast(240),
                defaultMaxDurationMinutes = (prefs[KEY_MAX_DURATION] ?: 20).coerceAtLeast(0),
                defaultMaxFilesizeMb = (prefs[KEY_MAX_FILESIZE] ?: 0).coerceAtLeast(0),
                chaturbateDomain = prefs[KEY_DOMAIN] ?: "https://chaturbate.com/",
                userAgent = prefs[KEY_USER_AGENT] ?: "",
                debugMode = prefs[KEY_DEBUG] ?: false,
                notifyStreamOnline = prefs[KEY_NOTIFY_ONLINE] ?: false,
                autoExportCompleted = prefs[KEY_AUTO_EXPORT] ?: true,
                customSafTreeUri = prefs[KEY_SAF_URI] ?: "",
                customSafTreeLabel = prefs[KEY_SAF_LABEL] ?: "",
                darkGlassTheme = prefs[KEY_DARK_THEME] ?: true
            )
            val updated = transform(current)
            prefs[KEY_INTERVAL] = updated.intervalMinutes.coerceAtLeast(1)
            prefs[KEY_FRAMERATE] = updated.framerate.coerceIn(1, 120)
            prefs[KEY_RESOLUTION] = updated.resolution.coerceAtLeast(240)
            prefs[KEY_MAX_DURATION] = updated.defaultMaxDurationMinutes.coerceAtLeast(0)
            prefs[KEY_MAX_FILESIZE] = updated.defaultMaxFilesizeMb.coerceAtLeast(0)
            prefs[KEY_DOMAIN] = updated.chaturbateDomain.trim().ifBlank { "https://chaturbate.com/" }
            prefs[KEY_USER_AGENT] = updated.userAgent.trim()
            prefs[KEY_DEBUG] = updated.debugMode
            prefs[KEY_NOTIFY_ONLINE] = updated.notifyStreamOnline
            prefs[KEY_AUTO_EXPORT] = updated.autoExportCompleted
            prefs[KEY_SAF_URI] = updated.customSafTreeUri
            prefs[KEY_SAF_LABEL] = updated.customSafTreeLabel
            prefs[KEY_DARK_THEME] = updated.darkGlassTheme
        }
    }

    companion object {
        private val KEY_INTERVAL = intPreferencesKey("interval_minutes")
        private val KEY_FRAMERATE = intPreferencesKey("framerate")
        private val KEY_RESOLUTION = intPreferencesKey("resolution")
        private val KEY_MAX_DURATION = intPreferencesKey("default_max_duration_min")
        private val KEY_MAX_FILESIZE = intPreferencesKey("default_max_filesize_mb")
        private val KEY_DOMAIN = stringPreferencesKey("chaturbate_domain")
        private val KEY_USER_AGENT = stringPreferencesKey("user_agent")
        private val KEY_DEBUG = booleanPreferencesKey("debug_mode")
        private val KEY_NOTIFY_ONLINE = booleanPreferencesKey("notify_stream_online")
        private val KEY_AUTO_EXPORT = booleanPreferencesKey("auto_export_completed")
        private val KEY_SAF_URI = stringPreferencesKey("custom_saf_tree_uri")
        private val KEY_SAF_LABEL = stringPreferencesKey("custom_saf_tree_label")
        private val KEY_DARK_THEME = booleanPreferencesKey("dark_glass_theme")
    }
}
