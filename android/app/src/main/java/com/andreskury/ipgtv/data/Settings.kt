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

@Serializable
data class AppSettings(
    val pipelineUrl: String = BuildConfig.DEFAULT_PIPELINE_URL,
    val usePipelineGuide: Boolean = true,
    val filterMode: FilterMode = FilterMode.HIDE_DEAD,
    val showNsfw: Boolean = false,
    val homeCountry: String = "AR",
    /** Empty = all countries. ISO 3166-1 alpha-2. */
    val countries: List<String> = emptyList(),
    /** Empty = all languages. ISO 639-3 (spa, eng, ...). */
    val languages: List<String> = emptyList(),
    /** Number of auto favorites shown. 0 disables. */
    val autoFavorites: Int = 12,
    val companionPin: String = "",
    val lastChannelSync: Long = 0,
    val lastGuideSync: Long = 0,
    val lastProbe: Long = 0,
    val lastChannelId: String? = null,
    val catalogOrigin: String = "",
)

class SettingsStore(context: Context) {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    private val _state = MutableStateFlow(load())
    val state: StateFlow<AppSettings> = _state.asStateFlow()
    val value: AppSettings get() = _state.value

    private fun load(): AppSettings {
        val raw = prefs.getString("json", null)
        val s = raw?.let { runCatching { json.decodeFromString<AppSettings>(it) }.getOrNull() } ?: AppSettings()
        return if (s.companionPin.isBlank()) s.copy(companionPin = (100000..999999).random().toString()).also { save(it) } else s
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
