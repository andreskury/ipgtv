package com.andreskury.ipgtv.ui

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.andreskury.ipgtv.IpgtvApp
import com.andreskury.ipgtv.data.Channel
import com.andreskury.ipgtv.data.FilterMode
import com.andreskury.ipgtv.data.Reminder
import com.andreskury.ipgtv.data.db.ProgramEntity
import com.andreskury.ipgtv.graph
import com.andreskury.ipgtv.player.PlayerController
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** How far ahead the grid guide loads and lets you scroll. */
const val GUIDE_AHEAD_H = 36

enum class Tab(val title: String) { HOME("Home"), DISCOVER("Discover"), BROWSE("Browse"), GUIDE("Guide"), SEARCH("Search"), SETTINGS("Settings") }

@OptIn(ExperimentalCoroutinesApi::class)
class MainViewModel(app: Application) : AndroidViewModel(app) {
    val g = app.graph
    val repo = g.repo
    val catalog = repo.catalog
    val settings = g.settings.state
    val syncStatus = g.sync.status
    val meta = repo.meta
    val player = PlayerController(app, g).also { g.player = it }

    var tab by mutableStateOf(Tab.HOME)
    /** Search tab text; also set by voice search and system search intents. */
    var searchQuery by mutableStateOf("")

    /** Opens the Search tab with [query]. */
    fun openSearch(query: String) {
        if (playerOpen) closePlayer()
        searchQuery = query
        browseKey = null
        tabFocusGuardUntil = System.currentTimeMillis() + 800
        tab = Tab.SEARCH
    }

    /**
     * "Play <query>" from the Assistant or another app: the best matching channel, or the
     * Search tab when nothing matches. An empty query resumes the last channel.
     */
    fun playFromSearch(query: String) {
        val q = query.trim()
        if (q.isEmpty()) {
            (g.settings.value.lastChannelId?.let { catalog.value.all[it] } ?: catalog.value.lineup.firstOrNull())?.let { play(it) }
            return
        }
        val hit = repo.search(q, 1).firstOrNull() ?: repo.search(q, 1, includeFiltered = true).firstOrNull()
        if (hit != null) play(hit) else openSearch(q)
    }
    var playerOpen by mutableStateOf(false)
        private set
    /** Open category/country page ("cat:music", "country:US"), or null. */
    var browseKey by mutableStateOf<String?>(null)
        private set

    fun openBrowse(key: String) { browseKey = key }
    fun closeBrowse() { browseKey = null }
    /** Card to focus when we come back from the player. */
    var restoreFocusId by mutableStateOf<String?>(null)
    var probeProgress by mutableStateOf<Pair<Int, Int>?>(null)
        private set

    private val minuteTicker = flow { while (true) { emit(System.currentTimeMillis()); delay(60_000) } }

    /** channelId → programme on air right now. */
    val nowPrograms: StateFlow<Map<String, ProgramEntity>> = minuteTicker
        .flatMapLatest { now -> g.db.programs().observeNow(now) }
        .map { list -> list.associateBy { it.channelId } }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyMap())

    /** channelId → programmes from 1 h ago to [GUIDE_AHEAD_H] ahead, for the grid guide. Refreshes every 15 min. */
    val guidePrograms: StateFlow<Map<String, List<ProgramEntity>>> = minuteTicker
        .map { it / (15 * 60_000L) }
        .flatMapLatest {
            val now = System.currentTimeMillis()
            g.db.programs().observeRange(now - 3_600_000L, now + GUIDE_AHEAD_H * 3_600_000L)
        }
        .map { list -> list.groupBy { it.channelId } }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyMap())

    val channelsWithGuide: StateFlow<Set<String>> = g.db.programs().observeChannelsWithPrograms()
        .map { it.toSet() }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptySet())

    fun toggleGuideHideEmpty() = g.settings.update { it.copy(guideHideEmpty = !it.guideHideEmpty) }

    /** Sets or clears a reminder for a programme that hasn't started; drops reminders that are over. */
    fun toggleReminder(p: ProgramEntity) = g.settings.update { s ->
        val now = System.currentTimeMillis()
        val kept = s.reminders.filter { it.stop > now }
        val exists = kept.any { it.channelId == p.channelId && it.start == p.start }
        s.copy(reminders = if (exists) kept.filterNot { it.channelId == p.channelId && it.start == p.start } else kept + Reminder(p.channelId, p.start, p.stop, p.title))
    }

    /** Adds or removes a watchlist keyword; a new one is applied to the current guide right away. */
    fun toggleWatchKeyword(keyword: String) {
        val kw = keyword.trim()
        if (kw.length < 2) return
        g.settings.update { s ->
            val exists = s.watchKeywords.any { it.equals(kw, true) }
            s.copy(watchKeywords = if (exists) s.watchKeywords.filterNot { it.equals(kw, true) } else s.watchKeywords + kw)
        }
        viewModelScope.launch { repo.applyWatchlist() }
    }

    fun isReminded(p: ProgramEntity, s: com.andreskury.ipgtv.data.AppSettings = settings.value) =
        s.reminders.any { it.channelId == p.channelId && it.start == p.start }

    fun clearReminder(r: Reminder) = g.settings.update { s -> s.copy(reminders = s.reminders - r) }

    fun programsFor(channelId: String): Flow<List<ProgramEntity>> {
        val now = System.currentTimeMillis()
        return g.db.programs().observeForChannel(channelId, now - 2 * 3_600_000L, now + 2 * 86_400_000L)
    }

    suspend fun nowNext(channelId: String): List<ProgramEntity> = g.db.programs().nowNext(channelId, System.currentTimeMillis())

    fun play(channel: Channel, list: List<Channel> = catalog.value.lineup) {
        player.play(channel, list)
        playerOpen = true
    }

    fun playById(id: String) {
        catalog.value.all[id]?.let { play(it) }
    }

    /** Channel number = position in the lineup (favorites first), same as the TV's number keys. */
    fun playNumber(n: Int) {
        val lineup = catalog.value.lineup
        lineup.getOrNull(n - 1)?.let { play(it, lineup) }
    }

    /** Phone remote CH+/CH-: zaps while playing; otherwise starts channel 1 (the first favorite if any). */
    fun remoteStep(delta: Int) {
        if (playerOpen && player.state.value.channel != null) player.channelStep(delta)
        else catalog.value.lineup.firstOrNull()?.let { play(it) }
    }

    fun remotePrevious() {
        if (playerOpen && player.state.value.channel != null) player.previousChannel()
        else player.state.value.previousChannelId?.let { playById(it) }
    }

    /** Bumped to ask the player to show its guide overlay. */
    var guideRequest by mutableIntStateOf(0)
        private set

    /** Opens the guide: over the video when something is playing, else the Guide tab. */
    fun openGuide() {
        if (playerOpen) { guideRequest++; return }
        browseKey = null
        tabFocusGuardUntil = System.currentTimeMillis() + 800
        tab = Tab.GUIDE
    }

    /**
     * When the player closes, Android hands focus to the first tab, and focusing a tab switches
     * to it. Tabs ignore focus until this time so we stay on the tab we came from.
     */
    var tabFocusGuardUntil = 0L

    fun closePlayer() {
        tabFocusGuardUntil = System.currentTimeMillis() + 800
        restoreFocusId = player.state.value.channel?.id
        player.stop()
        playerOpen = false
    }

    fun toggleFavorite(id: String) = viewModelScope.launch { repo.toggleFavorite(id) }
    fun hide(id: String) = viewModelScope.launch { repo.setHidden(id, true) }

    fun refreshAll() = viewModelScope.launch { g.sync.syncAll() }
    fun refreshGuide() = viewModelScope.launch { g.sync.syncGuide() }

    fun probeAll() = viewModelScope.launch {
        probeProgress = 0 to 1
        g.sync.probe(all = true) { d, t -> probeProgress = d to t }
        probeProgress = null
    }

    fun cycleFilter() = g.settings.update {
        it.copy(filterMode = FilterMode.entries[(it.filterMode.ordinal + 1) % FilterMode.entries.size])
    }

    fun setSubtitleStyle(style: com.andreskury.ipgtv.player.SubtitleStyle) = g.settings.update { it.copy(subtitleStyle = style.name) }
    fun setSubtitleSize(size: com.andreskury.ipgtv.player.SubtitleSize) = g.settings.update { it.copy(subtitleSize = size.name) }
    fun toggleNsfw() = g.settings.update { it.copy(showNsfw = !it.showNsfw) }

    fun scheduleProbe() = IpgtvApp.probeNow(getApplication())

    override fun onCleared() {
        if (g.player === player) g.player = null
        player.release()
    }
}
