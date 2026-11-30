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
import okhttp3.OkHttpClient
import okhttp3.Request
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
) {
    private val http = http.newBuilder().readTimeout(120, TimeUnit.SECONDS).callTimeout(10, TimeUnit.MINUTES).build()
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
        val bundle = runCatching {
            get(s.pipelineUrl.trimEnd('/') + "/channels.json").use { r -> r.body.byteStream().use { json.decodeFromStream(Bundle.serializer(), it) } }
        }.onFailure { Log.w(TAG, "pipeline failed", it) }.getOrNull()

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

        for (src in db.user().sources().filter { it.enabled && it.type == "M3U" }) {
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

        val programs = ArrayList<ProgramEntity>(50_000)
        val seen = HashSet<String>() // channelId|start — first source wins
        var anyOk = false
        for ((name, url) in urls) {
            status("Loading guide: $name")
            runCatching {
                val parser = XmltvParser(known, byName, from, to)
                get(url).use { r ->
                    parser.parse(r.body.byteStream()) { p ->
                        if (seen.add(p.channelId + "|" + p.start)) programs += p
                    }
                }
                anyOk = true
            }.onFailure { Log.w(TAG, "guide $url failed", it) }
        }
        if (!anyOk) throw IOException("No guide source could be loaded")
        status("Saving ${programs.size} programs")
        db.programs().replaceAll(programs)
        settings.update { it.copy(lastGuideSync = System.currentTimeMillis()) }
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
        const val FALLBACK_M3U = "https://iptv-org.github.io/iptv/index.m3u"
    }
}
