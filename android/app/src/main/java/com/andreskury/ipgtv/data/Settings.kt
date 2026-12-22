package com.andreskury.ipgtv.data

import android.content.Context
import com.andreskury.ipgtv.BuildConfig
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
enum class FilterMode { WORKING_ONLY, HIDE_DEAD, ALL }

/** A guide programme the user asked to be reminded about. Keyed by channel + start. */
@Serializable
data class Reminder(val channelId: String, val start: Long, val stop: Long, val title: String)

@Serializable
data class AppSettings(
    val pipelineUrl: String = BuildConfig.DEFAULT_PIPELINE_URL,
    val usePipelineGuide: Boolean = true,
    val filterMode: FilterMode = FilterMode.HIDE_DEAD,
    val showNsfw: Boolean = false,
    val homeCountry: String = "US",
    /** Empty = all countries. ISO 3166-1 alpha-2. */
    val countries: List<String> = emptyList(),
    /** Empty = all languages. ISO 639-3 (spa, eng, ...). */
    val languages: List<String> = emptyList(),
    /** Number of auto favorites shown. 0 disables. */
    val autoFavorites: Int = 12,
    val companionPin: String = "",
    val lastChannelSync: Long = 0,
    val lastGuideSync: Long = 0,
    /** When the guide was last parsed into the database (a sync can skip that when nothing changed). */
    val lastGuideParse: Long = 0,
    /** Guide source URL -> "etag\nlast-modified" of the copy on disk. */
    val guideValidators: Map<String, String> = emptyMap(),
    /** Channel list + sources the stored guide was parsed against. */
    val guideFingerprint: Int = 0,
    val lastProbe: Long = 0,
    val lastChannelId: String? = null,
    val catalogOrigin: String = "",
    /** Subtitles/captions shown when a stream has them. Off by default. */
    val subtitlesEnabled: Boolean = false,
    /** ISO language of the last chosen subtitle track. */
    val subtitleLanguage: String? = null,
    /** [com.andreskury.ipgtv.player.SubtitleStyle] name. */
    val subtitleStyle: String = "OUTLINE",
    /** [com.andreskury.ipgtv.player.SubtitleSize] name. */
    val subtitleSize: String = "MEDIUM",
    /** ISO language of the last chosen audio track; preferred on every channel. */
    val audioLanguage: String? = null,
    val reminders: List<Reminder> = emptyList(),
    /** Keywords: upcoming programmes whose title contains one get a reminder automatically. */
    val watchKeywords: List<String> = emptyList(),
    /** "channelId|start" of programmes the watchlist already reminded about, so a cancelled one stays cancelled. */
    val watchHandled: List<String> = emptyList(),
    /** Guide: hide channels that have no programme data. */
    val guideHideEmpty: Boolean = false,
    /** Per-channel max video height picked in the player's Quality menu (channel id -> height). */
    val qualityCaps: Map<String, Int> = emptyMap(),
    /** Bumped when defaults change in a way existing installs should pick up. */
    val version: Int = 1,
) {
    companion object { const val CURRENT_VERSION = 2 }
}

class SettingsStore(context: Context) {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    private val _state = MutableStateFlow(load())
    val state: StateFlow<AppSettings> = _state.asStateFlow()
    val value: AppSettings get() = _state.value

    private fun load(): AppSettings {
        val raw = prefs.getString("json", null)
        val s = raw?.let { runCatching { json.decodeFromString<AppSettings>(it) }.getOrNull() } ?: AppSettings(version = AppSettings.CURRENT_VERSION)
        var out = s
        if (raw != null && out.version < 2) {
            // v2: the app is US-focused by default.
            out = out.copy(homeCountry = if (out.homeCountry == "AR") "US" else out.homeCountry, version = 2)
        }
        if (out.companionPin.isBlank()) out = out.copy(companionPin = (100000..999999).random().toString())
        if (out != s) save(out)
        return out
    }

    private fun save(s: AppSettings) {
        prefs.edit().putString("json", json.encodeToString(AppSettings.serializer(), s)).apply()
    }

    @Synchronized
    fun update(block: (AppSettings) -> AppSettings) {
        val next = block(_state.value)
        save(next)
        _state.value = next
    }
}
