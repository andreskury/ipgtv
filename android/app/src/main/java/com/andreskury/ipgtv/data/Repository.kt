package com.andreskury.ipgtv.data

import com.andreskury.ipgtv.data.db.AppDatabase
import com.andreskury.ipgtv.data.db.ChannelEntity
import com.andreskury.ipgtv.data.db.FavoriteEntity
import com.andreskury.ipgtv.data.db.HiddenEntity
import com.andreskury.ipgtv.data.db.StreamEntity
import com.andreskury.ipgtv.data.db.StreamStat
import com.andreskury.ipgtv.data.db.WatchEvent
import com.andreskury.ipgtv.data.sync.CatalogMeta
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.map
import java.util.Calendar
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.pow

data class RawCatalog(
    val channels: List<ChannelEntity>,
    val streams: Map<String, List<StreamEntity>>,
)

data class Catalog(
    /** Every channel, by id, with health/favorite state applied. */
    val all: Map<String, Channel>,
    /** Filtered + ordered list the user zaps through. Favorites first. */
    val lineup: List<Channel>,
    val favorites: List<Channel>,
    val autoFavorites: List<Channel>,
    val recent: List<Channel>,
) {
    companion object { val EMPTY = Catalog(emptyMap(), emptyList(), emptyList(), emptyList(), emptyList()) }
}

@OptIn(ExperimentalCoroutinesApi::class)
class Repository(
    private val db: AppDatabase,
    val settings: SettingsStore,
    private val scope: CoroutineScope,
) {
    private val raw = MutableStateFlow<RawCatalog?>(null)
    val meta = MutableStateFlow(CatalogMeta())

    /** Ticks every 10 minutes so time-based rules (health age, time-of-day favorites) refresh. */
    private val clock = flow { while (true) { emit(System.currentTimeMillis()); delay(10 * 60_000L) } }

    private val watchFlow = clock.map { it / (6 * 3_600_000L) }.flatMapLatest {
        db.stats().observeWatch(System.currentTimeMillis() - 60 * DAY)
    }

    private val base = combine(raw, db.stats().observeAll(), db.user().observeFavorites(), db.user().observeHidden(), clock) { r, stats, favs, hidden, now ->
        if (r == null) return@combine emptyMap<String, Channel>() to favs
        val statMap = stats.associateBy { it.url }
        val favSet = favs.mapTo(HashSet()) { it.channelId }
        val hiddenSet = hidden.mapTo(HashSet()) { it.channelId }
        r.channels.associate { c ->
            c.id to HealthRules.build(c, r.streams[c.id].orEmpty(), statMap, now, c.id in favSet, c.id in hiddenSet)
        } to favs
    }

    val catalog: StateFlow<Catalog> = combine(base, settings.state, watchFlow) { (all, favs), s, watch ->
        buildCatalog(all, favs, s, watch)
    }.stateIn(scope, SharingStarted.Eagerly, Catalog.EMPTY)

    val loaded = MutableStateFlow(false)

    init {
        scope.launch(Dispatchers.IO) { reload() }
    }

    suspend fun reload() {
        val channels = db.catalog().channels()
        val streams = db.catalog().streams().groupBy { it.channelId }
        meta.value = CatalogMetaStore.read()
        raw.value = RawCatalog(channels, streams)
        loaded.value = true
    }

    private fun buildCatalog(all: Map<String, Channel>, favs: List<FavoriteEntity>, s: AppSettings, watch: List<WatchEvent>): Catalog {
        if (all.isEmpty()) return Catalog.EMPTY
        val favorites = favs.mapNotNull { all[it.channelId] }.filter { !it.hidden }
        val favIds = favorites.mapTo(HashSet()) { it.id }

        val rest = all.values.asSequence()
            .filter { it.id !in favIds && visible(it, s) }
            .sortedWith(
                compareBy<Channel> { if (it.country == s.homeCountry) 0 else 1 }
                    .thenBy { it.health.ordinal }
                    .thenBy { it.name.lowercase() }
            ).toList()

        val lineup = (favorites + rest).mapIndexed { i, c -> c.copy(number = i + 1) }
        val numbered = lineup.associateBy { it.id }
        val pick = { id: String -> numbered[id] ?: all[id] }

        val now = System.currentTimeMillis()
        val hourNow = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        val scores = HashMap<String, Double>()
        val totals = HashMap<String, Long>()
        val cal = Calendar.getInstance()
        for (e in watch) {
            cal.timeInMillis = e.startedAt
            val h = cal.get(Calendar.HOUR_OF_DAY)
            val hourDist = min(abs(h - hourNow), 24 - abs(h - hourNow))
            val decay = 0.5.pow((now - e.startedAt).toDouble() / (14 * DAY))
            val timeBoost = if (hourDist <= 2) 2.5 else 1.0
            scores.merge(e.channelId, e.seconds * decay * timeBoost, Double::plus)
            totals.merge(e.channelId, e.seconds, Long::plus)
        }
        val auto = scores.entries
            .filter { it.key !in favIds && (totals[it.key] ?: 0) >= 120 }
            .sortedByDescending { it.value }
            .mapNotNull { pick(it.key) }
            .filter { !it.hidden && it.health != Health.DEAD }
            .take(s.autoFavorites)

        val recent = watch.sortedByDescending { it.startedAt }
            .map { it.channelId }.distinct()
            .mapNotNull { pick(it) }.filter { !it.hidden }
            .take(15)

        return Catalog(all = all.mapValues { numbered[it.key] ?: it.value }, lineup = lineup, favorites = lineup.take(favorites.size), autoFavorites = auto, recent = recent)
    }

    private fun visible(c: Channel, s: AppSettings): Boolean {
        if (c.hidden) return false
        if (c.nsfw && !s.showNsfw) return false
        if (s.countries.isNotEmpty() && c.country !in s.countries) return false
        if (s.languages.isNotEmpty() && c.languages.isNotEmpty() && c.languages.none { it in s.languages }) return false
        return when (s.filterMode) {
            FilterMode.WORKING_ONLY -> c.health.ordinal <= Health.LIKELY.ordinal
            FilterMode.HIDE_DEAD -> c.health != Health.DEAD
            FilterMode.ALL -> true
        }
    }

    // ------------------------------------------------------------------ user actions

    suspend fun toggleFavorite(id: String) {
        val favs = db.user().favorites()
        if (favs.any { it.channelId == id }) db.user().removeFavorite(id)
        else db.user().setFavoriteOrder(favs.map { it.channelId } + id)
    }

    suspend fun setFavorite(id: String, on: Boolean) {
        val favs = db.user().favorites()
        val has = favs.any { it.channelId == id }
        if (on && !has) db.user().setFavoriteOrder(favs.map { it.channelId } + id)
        if (!on && has) db.user().removeFavorite(id)
    }

    suspend fun setFavoriteOrder(ids: List<String>) = db.user().setFavoriteOrder(ids)

    suspend fun setHidden(id: String, hidden: Boolean) {
        if (hidden) db.user().hide(HiddenEntity(id)) else db.user().unhide(id)
    }

    suspend fun recordPlaySuccess(url: String, startMs: Long) {
        val s = db.stats().get(url) ?: StreamStat(url)
        db.stats().upsert(s.copy(lastSuccess = System.currentTimeMillis(), consecutiveFailures = 0, lastStartMs = startMs, lastError = null))
    }

    suspend fun recordPlayFailure(url: String, error: String) {
        val s = db.stats().get(url) ?: StreamStat(url)
        db.stats().upsert(s.copy(lastFailure = System.currentTimeMillis(), consecutiveFailures = s.consecutiveFailures + 1, lastError = error.take(200)))
    }

    suspend fun recordPlayedHeight(url: String, height: Int) {
        val s = db.stats().get(url) ?: StreamStat(url)
        if (s.lastHeight != height) db.stats().upsert(s.copy(lastHeight = height))
    }

    suspend fun recordProbe(url: String, ok: Boolean) {
        val s = db.stats().get(url) ?: StreamStat(url)
        db.stats().upsert(s.copy(lastProbe = System.currentTimeMillis(), probeOk = ok))
    }

    suspend fun recordWatch(channelId: String, startedAt: Long, seconds: Long) {
        if (seconds < 10) return
        db.stats().insertWatch(WatchEvent(channelId = channelId, startedAt = startedAt, seconds = seconds))
        db.stats().pruneWatch(System.currentTimeMillis() - 90 * DAY)
        settings.update { it.copy(lastChannelId = channelId) }
    }

    fun search(query: String, limit: Int = 60, includeFiltered: Boolean = false): List<Channel> {
        val c = catalog.value
        val source = if (includeFiltered) c.all.values else c.lineup
        if (query.isBlank()) return source.take(limit)
        val q = normalizeName(query)
        val words = query.lowercase().split(' ').filter { it.isNotBlank() }
        return source.asSequence()
            .map { ch ->
                val n = normalizeName(ch.name)
                val score = when {
                    n == q -> 0
                    n.startsWith(q) -> 1
                    n.contains(q) -> 2
                    words.all { ch.name.lowercase().contains(it) || ch.id.lowercase().contains(it) } -> 3
                    else -> 99
                }
                score to ch
            }
            .filter { it.first < 99 }
            .sortedWith(compareBy<Pair<Int, Channel>> { it.first }.thenBy { it.second.health.ordinal }.thenBy { it.second.number.takeIf { n -> n > 0 } ?: Int.MAX_VALUE })
            .take(limit).map { it.second }.toList()
    }

    companion object { const val DAY = 86_400_000L }
}
