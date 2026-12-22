package com.andreskury.ipgtv.data.sync

import android.util.Log
import com.andreskury.ipgtv.data.CatalogMetaStore
import com.andreskury.ipgtv.data.Repository
import com.andreskury.ipgtv.data.SettingsStore
import com.andreskury.ipgtv.data.db.AppDatabase
import com.andreskury.ipgtv.data.db.ChannelEntity
import com.andreskury.ipgtv.data.db.ProgramEntity
import com.andreskury.ipgtv.data.db.StreamEntity
import com.andreskury.ipgtv.data.normalizeName
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.first
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromStream
import okhttp3.Cache
import okhttp3.CacheControl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

data class SyncStatus(
    val running: Boolean = false,
    val message: String = "",
    val error: String? = null,
)

class SyncManager(
    private val db: AppDatabase,
    private val repo: Repository,
    private val settings: SettingsStore,
    http: OkHttpClient,
    cacheDir: File,
) {
    // A small HTTP cache: channels.json and M3U sources are revalidated (304) instead of downloaded again.
    private val http = http.newBuilder().readTimeout(120, TimeUnit.SECONDS).callTimeout(10, TimeUnit.MINUTES)
        .cache(Cache(File(cacheDir, "http"), 40L * 1024 * 1024)).build()
    /** Last downloaded copy of each guide source. */
    private val guideDir = File(cacheDir, "guide")
    private val json = Json { ignoreUnknownKeys = true; coerceInputValues = true }
    private val mutex = Mutex()

    private val _status = MutableStateFlow(SyncStatus())
    val status: StateFlow<SyncStatus> = _status.asStateFlow()

    private fun status(msg: String) {
        Log.i(TAG, msg)
        _status.value = _status.value.copy(running = true, message = msg)
    }

    suspend fun syncAll(): Boolean = mutex.withLock {
        withContext(Dispatchers.IO) {
            _status.value = SyncStatus(running = true, message = "Starting")
            val result = runCatching {
                syncChannelsLocked()
                syncGuideLocked()
            }
            _status.value = SyncStatus(running = false, message = if (result.isSuccess) "Up to date" else "Failed", error = result.exceptionOrNull()?.message)
            result.isSuccess
        }
    }

    suspend fun syncGuide(): Boolean = mutex.withLock {
        withContext(Dispatchers.IO) {
            _status.value = SyncStatus(running = true, message = "Updating guide")
            val r = runCatching { syncGuideLocked() }
            _status.value = SyncStatus(running = false, message = if (r.isSuccess) "Guide updated" else "Guide failed", error = r.exceptionOrNull()?.message)
            r.isSuccess
        }
    }

    // ------------------------------------------------------------------ channels

    @OptIn(ExperimentalSerializationApi::class)
    private suspend fun syncChannelsLocked() {
        val s = settings.value
        val channels = LinkedHashMap<String, ChannelEntity>()
        val streams = LinkedHashMap<String, MutableList<StreamEntity>>()
        var origin: String

        status("Downloading channel list")
        val m3uSources = db.user().sources().filter { it.enabled && it.type == "M3U" }
        var unchanged = false
        val bundle = runCatching {
            get(s.pipelineUrl.trimEnd('/') + "/channels.json").use { r ->
                // Served from the HTTP cache (fresh, or revalidated with a 304): same file as last time.
                unchanged = r.cacheResponse != null && (r.networkResponse == null || r.networkResponse?.code == 304)
                if (unchanged && m3uSources.isEmpty() && s.catalogOrigin == "pipeline" && db.catalog().channelCount() > 0) return@runCatching null
                unchanged = false
                r.body.byteStream().use { json.decodeFromStream(Bundle.serializer(), it) }
            }
        }.onFailure { Log.w(TAG, "pipeline failed", it) }.getOrNull()
        if (unchanged) {
            // Rewriting 12k channels and reloading them takes a while on the TV; skip it when nothing changed.
            Log.i(TAG, "channel list unchanged")
            settings.update { it.copy(lastChannelSync = System.currentTimeMillis()) }
            if (!repo.loaded.value) repo.reload()
            return
        }

        if (bundle != null && bundle.channels.isNotEmpty()) {
            origin = "pipeline"
            CatalogMetaStore.write(CatalogMeta(bundle.categories, bundle.countries))
            for (c in bundle.channels) {
                channels[c.id] = ChannelEntity(c.id, c.name, c.country, c.cats.joinToString(","), c.langs.joinToString(","), c.logo, c.nsfw, c.epg, origin)
                streams[c.id] = c.streams.mapIndexed { i, st ->
                    StreamEntity(
                        c.id, st.url, st.ref, st.ua, st.q, st.labels.joinToString(","), st.st, st.lastOk?.times(1000), st.fails, i,
                        languages = st.langs.joinToString(","), title = st.title, height = st.h,
                    )
                }.toMutableList()
            }
        } else {
            // Pipeline not published yet (or offline): fall back to the raw iptv-org playlist.
            origin = "fallback"
            status("Pipeline unavailable, using iptv-org playlist")
            val entries = get(FALLBACK_M3U).use { r -> M3uParser.parse(r.body.charStream()) }
            addM3u(entries, "fallback", channels, streams)
        }

        for (src in m3uSources) {
            status("Loading ${src.name}")
            runCatching {
                val entries = get(src.url).use { r -> M3uParser.parse(r.body.charStream()) }
                addM3u(entries, "m3u:${src.id}", channels, streams)
            }.onFailure { Log.w(TAG, "source ${src.url} failed", it) }
        }

        status("Saving ${channels.size} channels")
        db.catalog().replaceCatalog(channels.values.toList(), streams.values.flatten())
        settings.update { it.copy(lastChannelSync = System.currentTimeMillis(), catalogOrigin = origin) }
        repo.reload()
    }

    private fun addM3u(
        entries: List<M3uEntry>,
        origin: String,
        channels: MutableMap<String, ChannelEntity>,
        streams: MutableMap<String, MutableList<StreamEntity>>,
    ) {
        val byName = channels.values.associateBy { normalizeName(it.name) }
        for (e in entries) {
            val tvg = e.tvgId?.substringBefore('@')
            val clean = M3uParser.cleanTitle(e.name)
            val existing = tvg?.let { channels[it] } ?: if (origin != "fallback") byName[normalizeName(clean)] else null
            val id = existing?.id ?: tvg ?: "m3u:${origin.substringAfter(':')}:${normalizeName(clean).ifEmpty { e.url.hashCode().toString() }}"
            if (existing == null && id !in channels) {
                channels[id] = ChannelEntity(
                    id = id, name = clean, country = tvg?.substringAfterLast('.', "")?.uppercase()?.takeIf { it.length == 2 },
                    categories = e.groups.joinToString(",") { it.lowercase() }, languages = "", logo = e.logo,
                    nsfw = e.groups.any { it.equals("xxx", true) }, hasEpg = false, origin = origin,
                )
            }
            val list = streams.getOrPut(id) { mutableListOf() }
            if (list.none { it.url == e.url }) {
                val labels = Regex("""\[([^\]]+)]""").findAll(e.name).map { it.groupValues[1] }.joinToString(",")
                list += StreamEntity(id, e.url, e.referrer, e.userAgent, M3uParser.qualityOf(e.name), labels, "unchecked", null, 0, list.size, title = e.name)
            }
        }
    }

    // ------------------------------------------------------------------ guide

    /**
     * Downloads each guide source only when it changed (ETag / Last-Modified, kept on disk between
     * syncs) and re-parses only when a source or the channel list changed. Programmes are parsed
     * straight into the database in batches, so the whole guide is never held in memory.
     */
    private suspend fun syncGuideLocked() {
        val s = settings.value
        val channels = db.catalog().channels()
        val known = channels.mapTo(HashSet()) { it.id }
        val byName = HashMap<String, String>()
        channels.forEach { byName.putIfAbsent(normalizeName(it.name), it.id) }
        val now = System.currentTimeMillis()
        val from = now - 6 * 3_600_000L
        val to = now + 3 * 86_400_000L

        val urls = buildList {
            if (s.usePipelineGuide) add("Guide" to s.pipelineUrl.trimEnd('/') + "/guide.xml.gz")
            db.user().sources().filter { it.enabled && it.type == "XMLTV" }.forEach { add(it.name to it.url) }
        }
        if (urls.isEmpty()) return

        guideDir.mkdirs()
        val validators = s.guideValidators.toMutableMap()
        var changed = false
        val files = urls.mapNotNull { (name, url) ->
            status("Loading guide: $name")
            val file = File(guideDir, "${url.hashCode().toUInt()}.xml")
            runCatching {
                when (val v = download(url, file, validators[url]?.takeIf { file.exists() })) {
                    null -> Unit // 304: the copy on disk is current
                    else -> { validators[url] = v; changed = true }
                }
            }.onFailure { Log.w(TAG, "guide $url failed${if (file.exists()) ", using the last copy" else ""}", it) }
            if (file.exists()) file else null
        }
        if (files.isEmpty()) throw IOException("No guide source could be loaded")

        // The parse matches guide channels against ours, so a new channel list means a new parse even
        // when the files didn't change. Re-parse daily anyway so the time window keeps moving.
        val fingerprint = channels.map { it.id + '\u0000' + it.name }.sorted().hashCode() * 31 + files.map { it.name }.hashCode()
        val programs = db.programs()
        if (!changed && fingerprint == s.guideFingerprint && now - s.lastGuideParse < 20 * 3_600_000L && programs.count() > 0) {
            programs.pruneBefore(from)
            settings.update { it.copy(lastGuideSync = now, guideValidators = validators) }
            Log.i(TAG, "guide unchanged, kept the stored programmes")
            repo.applyWatchlist()
            return
        }

        status("Saving the guide")
        val seen = HashSet<Long>() // channel + start: the first source wins
        val batch = ArrayList<ProgramEntity>(BATCH)
        var saved = 0
        db.runInTransaction {
            programs.clearBlocking()
            fun flush() { if (batch.isNotEmpty()) { programs.insertBlocking(batch); saved += batch.size; batch.clear() } }
            for (file in files) {
                runCatching {
                    file.inputStream().use { input ->
                        XmltvParser(known, byName, from, to).parse(input) { p ->
                            val key = (p.channelId.hashCode().toLong() shl 32) or ((p.start / 1000) and 0xffffffffL)
                            if (seen.add(key)) { batch += p; if (batch.size >= BATCH) flush() }
                        }
                    }
                }.onFailure { Log.w(TAG, "guide ${file.name} could not be parsed", it) }
                flush()
            }
        }
        Log.i(TAG, "guide saved: $saved programmes")
        settings.update {
            it.copy(lastGuideSync = now, lastGuideParse = now, guideFingerprint = fingerprint, guideValidators = validators.filterKeys { u -> urls.any { it.second == u } })
        }
        repo.applyWatchlist()
        // Old sources' files would otherwise pile up.
        guideDir.listFiles()?.filter { it !in files && !it.name.endsWith(".tmp") }?.forEach { it.delete() }
    }

    /**
     * Saves [url] to [file] unless the server says the copy we have (described by [validator]) is current.
     * Returns the new validator ("etag\nlast-modified"), or null when nothing changed (HTTP 304).
     */
    private fun download(url: String, file: File, validator: String?): String? {
        val req = Request.Builder().url(url).header("User-Agent", "ipgtv/1.0")
            // Our own copy on disk is the cache; don't keep a second one in OkHttp's.
            .cacheControl(CacheControl.Builder().noStore().build())
        validator?.split('\n')?.let { (etag, modified) ->
            if (etag.isNotEmpty()) req.header("If-None-Match", etag)
            if (modified.isNotEmpty()) req.header("If-Modified-Since", modified)
        }
        http.newCall(req.build()).execute().use { r ->
            if (r.code == 304) return null
            if (!r.isSuccessful) throw IOException("HTTP ${r.code} for $url")
            val tmp = File(file.path + ".tmp")
            tmp.outputStream().use { out -> r.body.byteStream().copyTo(out, 65536) }
            if (!tmp.renameTo(file)) { file.delete(); tmp.renameTo(file) }
            return (r.header("ETag") ?: "") + "\n" + (r.header("Last-Modified") ?: "")
        }
    }

    // ------------------------------------------------------------------ probing

    /**
     * Checks streams from this home network (catches geo-blocking the server-side check can't see).
     * Probes favorites, auto favorites, recently watched and home-country channels.
     */
    suspend fun probe(all: Boolean = false, onProgress: (Int, Int) -> Unit = { _, _ -> }) = withContext(Dispatchers.IO) {
        val c = withTimeoutOrNull(60_000) { repo.catalog.first { it.all.isNotEmpty() } } ?: return@withContext 0
        val s = settings.value
        val targets = if (all) {
            c.lineup
        } else {
            (c.favorites + c.autoFavorites + c.recent + c.all.values.filter { it.country == s.homeCountry }).distinctBy { it.id }
        }
        val streams = targets.flatMap { it.streams.take(3) }.map { it.entity }.distinctBy { it.url }.take(if (all) 5000 else 600)
        val prober = StreamProber(http)
        val sem = Semaphore(12)
        var done = 0
        coroutineScope {
            streams.map { st ->
                async {
                    sem.withPermit {
                        val ok = prober.check(st.url, st.userAgent, st.referrer)
                        repo.recordProbe(st.url, ok)
                        synchronized(this@SyncManager) { done++; onProgress(done, streams.size) }
                    }
                }
            }.awaitAll()
        }
        settings.update { it.copy(lastProbe = System.currentTimeMillis()) }
        streams.size
    }

    private fun get(url: String) = http.newCall(Request.Builder().url(url).header("User-Agent", "ipgtv/1.0").build()).execute().also {
        if (!it.isSuccessful) { it.close(); throw IOException("HTTP ${it.code} for $url") }
    }

    companion object {
        private const val TAG = "SyncManager"
        private const val BATCH = 2000
        const val FALLBACK_M3U = "https://iptv-org.github.io/iptv/index.m3u"
    }
}
