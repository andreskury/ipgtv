package com.andreskury.ipgtv.data

import com.andreskury.ipgtv.data.db.AppDatabase
import com.andreskury.ipgtv.data.db.ChannelEntity
import com.andreskury.ipgtv.data.db.FavoriteEntity
import com.andreskury.ipgtv.data.db.ProgramEntity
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
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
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
    }.shareIn(scope, SharingStarted.Eagerly, replay = 1)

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
        // Build the search index ahead of the first search.
        scope.launch(Dispatchers.Default) { catalog.collect { if (it.all.isNotEmpty()) index(it) } }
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

        val lineup = buildLineup(all, favorites, s)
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

    /**
     * Reorders favorites. Only reorders: ids that aren't favorites are ignored, and favorites
     * missing from [ids] (hidden ones aren't listed on the phone) keep their place after the rest.
     */
    suspend fun setFavoriteOrder(ids: List<String>) {
        val current = db.user().favorites().map { it.channelId }
        val set = current.toHashSet()
        val ordered = ids.distinct().filter { it in set }
        db.user().setFavoriteOrder(ordered + current.filter { it !in ordered })
    }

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

    // ------------------------------------------------------------------ backup

    suspend fun backup(): Backup = Backup(
        createdAt = System.currentTimeMillis(),
        settings = settings.value.copy(companionPin = ""),
        favorites = db.user().favorites(),
        hidden = db.user().hidden(),
        sources = db.user().sources(),
        watch = db.stats().watchSince(0),
        streamStats = db.stats().all(),
    )

    /**
     * Merges [b] into what is here (see [BackupMerge]). Returns true when the channel list has to be
     * synced again: the backup points at another pipeline or brought sources this TV didn't have.
     */
    suspend fun restore(b: Backup): Boolean {
        val user = db.user()
        user.setFavoriteOrder(BackupMerge.favorites(user.favorites().map { it.channelId }, b.favorites))
        b.hidden.forEach { user.hide(it) }
        val newSources = BackupMerge.sources(user.sources(), b.sources)
        newSources.forEach { user.addSource(it) }
        db.stats().insertWatches(BackupMerge.watch(db.stats().watchSince(0), b.watch))
        db.stats().upsertAll(BackupMerge.stats(db.stats().all(), b.streamStats))
        val before = settings.value
        settings.update { BackupMerge.settings(it, b.settings) }
        return newSources.isNotEmpty() || settings.value.pipelineUrl != before.pipelineUrl
    }

    private val discoverLock = Mutex()
    @Volatile private var discoverCache: Triple<Catalog, List<WatchEvent>?, List<DiscoverRow>>? = null

    /**
     * Recommended channels for the Discover screens (TV and phone), from the same watch history as auto
     * favorites. Computed on demand, not on every catalog change: it scores the whole lineup (~0.5 s on a TV),
     * and the catalog changes after every play. Reused until the catalog or the history changes.
     */
    suspend fun discover(): List<DiscoverRow> = withContext(Dispatchers.Default) {
        discoverLock.withLock {
            val c = catalog.value
            val watch = watchFlow.replayCache.firstOrNull()
            discoverCache?.let { (cc, cw, rows) -> if (cc === c && cw === watch) return@withLock rows }
            val m = meta.value
            val rows = if (c.lineup.isEmpty()) emptyList()
                else Discover.build(c.all, c.lineup, watch.orEmpty(), System.currentTimeMillis(), m.categories, m.countries.mapValues { it.value.name })
            discoverCache = Triple(c, watch, rows)
            rows
        }
    }

    /** Pre-normalized names, rebuilt only when the catalog changes (normalizing 12k names per keystroke was slow). */
    private class SearchEntry(val norm: String, val lower: String, val idLower: String, val ch: Channel)
    @Volatile private var searchIndex: Triple<Catalog, List<SearchEntry>, List<SearchEntry>>? = null

    private fun index(c: Catalog): Pair<List<SearchEntry>, List<SearchEntry>> {
        searchIndex?.let { if (it.first === c) return it.second to it.third }
        fun build(list: Collection<Channel>) = list.map { SearchEntry(normalizeName(it.name), it.name.lowercase(), it.id.lowercase(), it) }
        val lineup = build(c.lineup)
        val all = build(c.all.values)
        searchIndex = Triple(c, lineup, all)
        return lineup to all
    }

    fun search(query: String, limit: Int = 60, includeFiltered: Boolean = false): List<Channel> {
        val c = catalog.value
        if (query.isBlank()) return (if (includeFiltered) c.all.values else c.lineup).take(limit)
        val (lineup, all) = index(c)
        val source = if (includeFiltered) all else lineup
        val q = normalizeName(query)
        val words = query.lowercase().split(' ').filter { it.isNotBlank() }
        val hits = ArrayList<Pair<Int, Channel>>()
        for (e in source) {
            val score = when {
                q.isNotEmpty() && e.norm == q -> 0
                q.isNotEmpty() && e.norm.startsWith(q) -> 1
                q.isNotEmpty() && e.norm.contains(q) -> 2
                words.all { e.lower.contains(it) || e.idLower.contains(it) } -> 3
                else -> continue
            }
            hits += score to e.ch
        }
        return hits
            .sortedWith(compareBy<Pair<Int, Channel>> { it.first }.thenBy { it.second.health.ordinal }.thenBy { it.second.number.takeIf { n -> n > 0 } ?: Int.MAX_VALUE })
            .take(limit).map { it.second }
    }

    /** Programmes not over yet whose title matches [query], on the lineup (or every channel). */
    suspend fun searchPrograms(query: String, includeFiltered: Boolean, limit: Int = 40): List<Pair<Channel, ProgramEntity>> {
        val q = query.trim()
        if (q.length < 2) return emptyList()
        val c = catalog.value
        val allowed = if (includeFiltered) null else c.lineup.mapTo(HashSet()) { it.id }
        return db.programs().searchTitles(q, System.currentTimeMillis(), limit * 4)
            .mapNotNull { p -> c.all[p.channelId]?.takeIf { allowed == null || it.id in allowed }?.let { it to p } }
            .take(limit)
    }

    /** Adds reminders for upcoming programmes matching the watchlist keywords (see [Watchlist]). */
    suspend fun applyWatchlist() {
        val s = settings.value
        val c = catalog.value
        if (s.watchKeywords.isEmpty() || c.lineup.isEmpty()) return
        val now = System.currentTimeMillis()
        val channels = c.lineup.mapTo(HashSet()) { it.id }
        val handled = s.watchHandled.toHashSet()
        val found = s.watchKeywords.flatMap { kw ->
            Watchlist.pick(kw, db.programs().searchTitles(kw.trim(), now, 300), channels, handled, now)
        }.distinctBy { Watchlist.key(it.channelId, it.start) }
        settings.update { cur ->
            val kept = cur.reminders.filter { it.stop > now }
            val add = found.filter { p -> kept.none { it.channelId == p.channelId && it.start == p.start } }
                .map { Reminder(it.channelId, it.start, it.stop, it.title) }
            // Keys carry the start time: forget the ones that are over.
            val stillHandled = (cur.watchHandled + found.map { Watchlist.key(it.channelId, it.start) })
                .filter { (it.substringAfterLast('|').toLongOrNull() ?: 0) > now - DAY }.distinct()
            cur.copy(reminders = kept + add, watchHandled = stillHandled)
        }
    }

    /** Channels similar to [ch]: same category (same country first), then same country. */
    fun related(ch: Channel, limit: Int = 12): List<Channel> {
        val c = catalog.value
        val cats = ch.categories.toSet()
        return c.lineup.asSequence()
            .filter { it.id != ch.id && it.health != Health.DEAD }
            .map { o ->
                val shared = o.categories.count { it in cats }
                val quality = when (o.bestQuality) { "4K", "1080p" -> 3; "720p" -> 2; null -> 0; else -> 1 }
                val health = when (o.health) { Health.WORKING -> 6; Health.LIKELY -> 4; Health.UNKNOWN -> 0; Health.DEAD -> -10 }
                val score = shared * 10 + (if (o.country == ch.country) 5 else 0) + (if (o.favorite) 4 else 0) +
                    health + quality + (if (o.hasEpg) 3 else 0)
                (if (shared > 0 || cats.isEmpty()) score else 0) to o
            }
            .filter { it.first >= 12 }
            .sortedByDescending { it.first }
            .take(limit).map { it.second }.toList()
    }

    companion object { const val DAY = 86_400_000L }
}
