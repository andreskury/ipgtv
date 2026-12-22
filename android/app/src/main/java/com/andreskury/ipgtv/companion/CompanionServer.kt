package com.andreskury.ipgtv.companion

import android.content.Context
import android.media.AudioManager
import android.util.Log
import com.andreskury.ipgtv.AppGraph
import com.andreskury.ipgtv.IpgtvApp
import com.andreskury.ipgtv.RemoteCommand
import com.andreskury.ipgtv.data.AppSettings
import com.andreskury.ipgtv.data.Backup
import com.andreskury.ipgtv.data.Channel
import com.andreskury.ipgtv.data.FilterMode
import com.andreskury.ipgtv.data.Health
import com.andreskury.ipgtv.data.db.SourceEntity
import com.andreskury.ipgtv.data.db.ProgramEntity
import com.andreskury.ipgtv.data.channelFilters
import com.andreskury.ipgtv.data.filterBy
import com.andreskury.ipgtv.data.languageName
import com.andreskury.ipgtv.data.qualityLabel
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.createApplicationPlugin
import io.ktor.server.application.install
import io.ktor.server.cio.CIO
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.embeddedServer
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.response.respondBytes
import io.ktor.server.response.respondText
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import io.ktor.server.routing.routing
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.net.Inet4Address
import java.net.NetworkInterface

@Serializable
data class ChannelDto(
    val id: String, val name: String, val number: Int, val country: String?, val logo: String?,
    val health: Health, val favorite: Boolean, val hidden: Boolean, val categories: List<String>,
    val streams: Int, val quality: String?, val hasEpg: Boolean,
)

@Serializable
data class StateDto(
    val settings: AppSettings,
    val channels: Int,
    val lineup: Int,
    val favorites: List<ChannelDto>,
    val autoFavorites: List<ChannelDto>,
    val hidden: List<ChannelDto>,
    val sources: List<SourceEntityDto>,
    val nowPlaying: ChannelDto?,
    val sync: SyncDto,
    val health: Map<Health, Int>,
    val countries: Map<String, String>,
)

@Serializable data class ProgramDto(val start: Long, val stop: Long, val title: String, val subtitle: String?, val description: String?, val category: String?, val icon: String?)
@Serializable data class SourceDto(val index: Int, val quality: String?, val languages: List<String>, val health: Health, val labels: List<String>, val current: Boolean)
@Serializable data class TrackDto(val index: Int, val label: String, val selected: Boolean)
@Serializable data class RelatedDto(val channel: ChannelDto, val now: String?)
@Serializable data class PickDto(val channel: ChannelDto, val reason: String, val now: String?)
@Serializable data class DiscoverRowDto(val key: String, val title: String, val picks: List<PickDto>)
@Serializable data class NowDto(
    val channel: ChannelDto?,
    val status: String,
    val message: String?,
    val resolution: String?,
    val programs: List<ProgramDto>,
    val sources: List<SourceDto>,
    val audio: List<TrackDto>,
    val subtitles: List<TrackDto>,
    val subtitlesOn: Boolean,
    val related: List<RelatedDto>,
    val languages: List<String>,
)
@Serializable data class GuideRowDto(val channel: ChannelDto, val programs: List<ProgramDto>)
@Serializable data class GuideDto(val from: Long, val to: Long, val total: Int, val filters: List<List<String>>, val rows: List<GuideRowDto>)
@Serializable data class PlayerBody(val action: String, val index: Int? = null, val channelId: String? = null, val number: Int? = null)
@Serializable data class VolumeBody(val action: String)
@Serializable data class VolumeDto(val level: Int, val max: Int, val muted: Boolean, val fixed: Boolean)
/** Small status for the phone remote tab: polled often, so no related channels or tracks. */
@Serializable data class RemoteDto(
    val channel: ChannelDto?, val status: String, val program: ProgramDto?, val next: ProgramDto?, val volume: VolumeDto?,
    val paused: Boolean = false, val timeshifted: Boolean = false,
)
@Serializable data class SourceEntityDto(val id: Long, val type: String, val name: String, val url: String, val enabled: Boolean)
@Serializable data class SyncDto(val running: Boolean, val message: String, val error: String?)
@Serializable data class IdBody(val channelId: String, val on: Boolean = true)
@Serializable data class OrderBody(val ids: List<String>)
@Serializable data class SourceBody(val type: String, val name: String, val url: String)
@Serializable data class SettingsPatch(
    val pipelineUrl: String? = null,
    val usePipelineGuide: Boolean? = null,
    val filterMode: FilterMode? = null,
    val showNsfw: Boolean? = null,
    val homeCountry: String? = null,
    val countries: List<String>? = null,
    val languages: List<String>? = null,
    val autoFavorites: Int? = null,
)

/**
 * Small HTTP server on the home network. The TV shows a QR code with
 * http://<tv-ip>:8765/?pin=NNNNNN and the phone page talks to the /api endpoints.
 */
class CompanionServer(private val context: Context, private val g: AppGraph) {
    private var server: EmbeddedServer<*, *>? = null

    fun start() {
        if (server != null) return
        server = runCatching {
            embeddedServer(CIO, port = PORT, host = "0.0.0.0") {
                install(ContentNegotiation) { json(Json { encodeDefaults = true; ignoreUnknownKeys = true }) }
                install(createApplicationPlugin("pin") {
                    onCall { call ->
                        val path = call.request.local.uri
                        if (path.startsWith("/api/")) {
                            val pin = call.request.headers["X-Pin"] ?: call.request.queryParameters["pin"]
                            if (pin != g.settings.value.companionPin) call.respond(HttpStatusCode.Unauthorized, mapOf("error" to "bad pin"))
                        }
                    }
                })
                routing {
                    get("/") { call.respondText(page(), ContentType.Text.Html) }
                    get("/apple-touch-icon.png") {
                        call.respondBytes(context.assets.open("companion/apple-touch-icon.png").use { it.readBytes() }, ContentType.Image.PNG)
                    }
                    get("/api/state") { call.respond(state()) }
                    get("/api/channels") {
                        val q = call.request.queryParameters["q"].orEmpty()
                        val all = call.request.queryParameters["all"] == "1"
                        call.respond(g.repo.search(q, 80, includeFiltered = all).map { it.dto() })
                    }
                    post("/api/favorites") {
                        val b = call.receive<IdBody>(); g.repo.setFavorite(b.channelId, b.on)
                        call.respond(mapOf("ok" to true, "favorite" to b.on))
                    }
                    get("/api/now") { call.respond(now()) }
                    get("/api/discover") { call.respond(discover()) }
                    get("/api/guide") {
                        val q = call.request.queryParameters
                        call.respond(guide(q["filter"] ?: "fav", q["offset"]?.toIntOrNull() ?: 0, q["limit"]?.toIntOrNull()?.coerceIn(1, 100) ?: 40, q["hours"]?.toIntOrNull()?.coerceIn(1, 12) ?: 4))
                    }
                    get("/api/remote") { call.respond(remoteStatus()) }
                    post("/api/volume") {
                        val dir = when (call.receive<VolumeBody>().action) {
                            "up" -> AudioManager.ADJUST_RAISE
                            "down" -> AudioManager.ADJUST_LOWER
                            "mute" -> AudioManager.ADJUST_TOGGLE_MUTE
                            else -> null
                        }
                        if (dir == null) return@post call.respond(HttpStatusCode.BadRequest, mapOf("error" to "bad action"))
                        val v = withContext(Dispatchers.Main) {
                            runCatching { audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, dir, AudioManager.FLAG_SHOW_UI) }
                            volume()
                        }
                        if (v == null) call.respond(HttpStatusCode.ServiceUnavailable, mapOf("error" to "volume unavailable")) else call.respond(v)
                    }
                    post("/api/player") {
                        val b = call.receive<PlayerBody>()
                        // The player lives in the activity; without it commands would be dropped silently.
                        if (g.remote.subscriptionCount.value == 0) {
                            return@post call.respond(HttpStatusCode.ServiceUnavailable, mapOf("error" to "TV app is not open"))
                        }
                        if (b.action == "number") {
                            val n = b.number ?: return@post call.respond(HttpStatusCode.BadRequest, mapOf("error" to "missing number"))
                            val ch = g.repo.catalog.value.lineup.getOrNull(n - 1)
                                ?: return@post call.respond(HttpStatusCode.NotFound, mapOf("error" to "no channel $n"))
                            g.remote.tryEmit(RemoteCommand.Number(n))
                            return@post call.respond(ch.dto())
                        }
                        val cmd = when (b.action) {
                            "play" -> b.channelId?.let { RemoteCommand.Play(it) }
                            "up" -> RemoteCommand.Step(1)
                            "down" -> RemoteCommand.Step(-1)
                            "previous" -> RemoteCommand.Previous
                            "stop" -> RemoteCommand.Stop
                            "next-source" -> RemoteCommand.NextSource
                            "guide" -> RemoteCommand.Guide
                            "source" -> b.index?.let { RemoteCommand.Source(it) }
                            "subtitles" -> RemoteCommand.Subtitles(b.index)
                            "audio" -> b.index?.let { RemoteCommand.Audio(it) }
                            "pause" -> RemoteCommand.PlayPause
                            "rewind" -> RemoteCommand.Seek(-30_000)
                            "forward" -> RemoteCommand.Seek(30_000)
                            "live" -> RemoteCommand.Live
                            else -> null
                        }
                        if (cmd == null) call.respond(HttpStatusCode.BadRequest, mapOf("error" to "bad action"))
                        else { g.remote.tryEmit(cmd); call.respond(ok()) }
                    }
                    put("/api/favorites/order") {
                        g.repo.setFavoriteOrder(call.receive<OrderBody>().ids); call.respond(ok())
                    }
                    post("/api/hidden") {
                        val b = call.receive<IdBody>(); g.repo.setHidden(b.channelId, b.on); call.respond(ok())
                    }
                    post("/api/settings") {
                        val p = call.receive<SettingsPatch>()
                        g.settings.update { s ->
                            s.copy(
                                pipelineUrl = p.pipelineUrl?.trim()?.let { if (it.endsWith("/")) it else "$it/" } ?: s.pipelineUrl,
                                usePipelineGuide = p.usePipelineGuide ?: s.usePipelineGuide,
                                filterMode = p.filterMode ?: s.filterMode,
                                showNsfw = p.showNsfw ?: s.showNsfw,
                                homeCountry = p.homeCountry?.uppercase()?.trim() ?: s.homeCountry,
                                countries = p.countries?.map { it.uppercase().trim() }?.filter { it.isNotEmpty() } ?: s.countries,
                                languages = p.languages?.map { it.lowercase().trim() }?.filter { it.isNotEmpty() } ?: s.languages,
                                autoFavorites = p.autoFavorites?.coerceIn(0, 40) ?: s.autoFavorites,
                            )
                        }
                        call.respond(ok())
                    }
                    post("/api/sources") {
                        val b = call.receive<SourceBody>()
                        val type = if (b.type.uppercase() == "XMLTV") "XMLTV" else "M3U"
                        g.db.user().addSource(SourceEntity(type = type, name = b.name.ifBlank { b.url.substringAfter("//").substringBefore('/') }, url = b.url.trim()))
                        call.respond(ok())
                    }
                    delete("/api/sources/{id}") {
                        call.parameters["id"]?.toLongOrNull()?.let { g.db.user().removeSource(it) }; call.respond(ok())
                    }
                    post("/api/refresh") {
                        val what = call.request.queryParameters["what"] ?: "all"
                        g.scope.launch { if (what == "guide") g.sync.syncGuide() else g.sync.syncAll() }
                        call.respond(ok())
                    }
                    get("/api/backup") {
                        call.response.headers.append("Content-Disposition", "attachment; filename=\"ipgtv-backup.json\"")
                        call.respond(g.repo.backup())
                    }
                    post("/api/restore") {
                        val b = runCatching { call.receive<Backup>() }.getOrElse {
                            Log.w("Companion", "bad backup", it)
                            return@post call.respond(HttpStatusCode.BadRequest, mapOf("error" to "Not an ipgtv backup"))
                        }
                        if (g.repo.restore(b)) g.scope.launch { g.sync.syncAll() }
                        call.respond(ok())
                    }
                    post("/api/probe") { IpgtvApp.probeNow(context); call.respond(ok()) }
                    post("/api/play") {
                        g.remote.tryEmit(RemoteCommand.Play(call.receive<IdBody>().channelId)); call.respond(ok())
                    }
                }
            }.start(wait = false)
        }.onFailure { Log.e("Companion", "server failed", it) }.getOrNull()
    }

    private fun ok() = mapOf("ok" to true)

    private val audio by lazy { context.getSystemService(AudioManager::class.java) }

    private fun volume(): VolumeDto? = runCatching {
        val s = AudioManager.STREAM_MUSIC
        VolumeDto(audio.getStreamVolume(s), audio.getStreamMaxVolume(s), audio.isStreamMute(s), audio.isVolumeFixed)
    }.getOrNull()

    private suspend fun remoteStatus(): RemoteDto {
        val c = g.repo.catalog.value
        val st = g.player?.state?.value
        val ch = g.nowPlaying.value?.let { c.all[it] } ?: st?.channel
        val nowMs = System.currentTimeMillis()
        val progs = ch?.let { g.db.programs().upcoming(it.id, nowMs, 2) }.orEmpty()
        val cur = progs.firstOrNull { it.start <= nowMs && it.stop > nowMs }
        val next = progs.firstOrNull { it.start > nowMs }
        return RemoteDto(
            ch?.dto(), if (ch == null) "IDLE" else st?.status?.name ?: "IDLE", cur?.dto(), next?.dto(), volume(),
            paused = ch != null && st?.paused == true, timeshifted = ch != null && st?.timeshifted == true,
        )
    }

    private suspend fun state(): StateDto {
        val c = g.repo.catalog.value
        val st = g.sync.status.value
        return StateDto(
            settings = g.settings.value,
            channels = c.all.size,
            lineup = c.lineup.size,
            favorites = c.favorites.map { it.dto() },
            autoFavorites = c.autoFavorites.map { it.dto() },
            hidden = c.all.values.filter { it.hidden }.map { it.dto() },
            sources = g.db.user().sources()
                .map { SourceEntityDto(it.id, it.type, it.name, it.url, it.enabled) },
            nowPlaying = g.nowPlaying.value?.let { c.all[it] }?.dto(),
            sync = SyncDto(st.running, st.message, st.error),
            health = c.lineup.groupingBy { it.health }.eachCount(),
            countries = g.repo.meta.value.countries.mapValues { it.value.name },
        )
    }

    private fun ProgramEntity.dto() = ProgramDto(start, stop, title, subtitle, description, category, icon)

    private suspend fun now(): NowDto {
        val c = g.repo.catalog.value
        val st = g.player?.state?.value
        val id = g.nowPlaying.value
        val ch = id?.let { c.all[it] } ?: st?.channel
        if (ch == null || st == null) {
            return NowDto(null, "IDLE", null, null, emptyList(), emptyList(), emptyList(), emptyList(), false, emptyList(), emptyList())
        }
        val nowMs = System.currentTimeMillis()
        val programs = g.db.programs().upcoming(ch.id, nowMs, 6)
        val related = g.repo.related(ch, 12)
        val nowTitles = g.db.programs().nowAll(nowMs).associate { it.channelId to it.title }
        return NowDto(
            channel = ch.dto(),
            status = st.status.name,
            message = st.message,
            resolution = st.resolution,
            programs = programs.map { it.dto() },
            sources = ch.streams.mapIndexed { i, s ->
                SourceDto(i, qualityLabel(s.height), s.languages.mapNotNull { languageName(it) }, s.health, s.labels, i == st.streamIndex)
            },
            audio = st.audioTracks.mapIndexed { i, t -> TrackDto(i, t.label, t.selected) },
            subtitles = st.textTracks.mapIndexed { i, t -> TrackDto(i, t.label, st.subtitlesOn && t.selected) },
            subtitlesOn = st.subtitlesOn,
            related = related.map { RelatedDto(it.dto(), nowTitles[it.id]) },
            languages = ch.streamLanguages.mapNotNull { languageName(it) },
        )
    }

    private suspend fun discover(): List<DiscoverRowDto> {
        val rows = g.repo.discover()
        val all = g.repo.catalog.value.all
        val nowTitles = if (rows.isEmpty()) emptyMap() else g.db.programs().nowAll(System.currentTimeMillis()).associate { it.channelId to it.title }
        return rows.map { r ->
            DiscoverRowDto(r.key, r.title, r.picks.map { p -> PickDto((all[p.channel.id] ?: p.channel).dto(), p.reason, nowTitles[p.channel.id]) })
        }
    }

    private suspend fun guide(filter: String, offset: Int, limit: Int, hours: Int): GuideDto {
        val c = g.repo.catalog.value
        // Every channel gets a row; ones without guide data come back with no programmes.
        val base = c.lineup
        val list = if (filter == "fav") base.filterBy(filter).ifEmpty { base } else base.filterBy(filter)
        val nowMs = System.currentTimeMillis()
        val from = nowMs - nowMs % (30 * 60_000L)
        val to = from + hours * 3_600_000L
        val page = list.drop(offset).take(limit)
        val progs = if (page.isEmpty()) emptyMap() else g.db.programs().range(page.map { it.id }, from, to).groupBy { it.channelId }
        val filters = channelFilters(base, g.repo.meta.value.categories).map { listOf(it.first, it.second) }
        return GuideDto(from, to, list.size, filters, page.map { ch -> GuideRowDto(ch.dto(), progs[ch.id].orEmpty().map { it.dto() }) })
    }

    private fun Channel.dto() = ChannelDto(id, name, number, country, logo, health, favorite, hidden, categories, streams.size, bestQuality, hasEpg)

    private fun page(): String = context.assets.open("companion/index.html").bufferedReader().use { it.readText() }

    companion object {
        const val PORT = 8765

        fun localIp(): String? = runCatching {
            NetworkInterface.getNetworkInterfaces().toList()
                .filter { it.isUp && !it.isLoopback }
                .sortedBy { if (it.name.startsWith("wlan") || it.name.startsWith("eth")) 0 else 1 }
                .flatMap { it.inetAddresses.toList() }
                .firstOrNull { it is Inet4Address && !it.isLoopbackAddress }?.hostAddress
        }.getOrNull()

        fun url(pin: String): String? = localIp()?.let { "http://$it:$PORT/?pin=$pin" }
    }
}
