package com.andreskury.ipgtv.home

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.toBitmap
import androidx.tvprovider.media.tv.PreviewChannel
import androidx.tvprovider.media.tv.PreviewChannelHelper
import androidx.tvprovider.media.tv.PreviewProgram
import androidx.tvprovider.media.tv.TvContractCompat
import androidx.tvprovider.media.tv.WatchNextProgram
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.andreskury.ipgtv.AppGraph
import com.andreskury.ipgtv.R
import com.andreskury.ipgtv.data.Channel
import com.andreskury.ipgtv.data.Repository
import com.andreskury.ipgtv.data.db.ProgramEntity
import com.andreskury.ipgtv.graph
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** `ipgtv://channel/<id>`: opens the player on that channel (see MainActivity). */
fun channelUri(id: String): Uri = Uri.Builder().scheme("ipgtv").authority("channel").appendPath(id).build()

/** Channel id from a [channelUri], or null. */
fun channelIdFrom(uri: Uri?): String? =
    uri?.takeIf { it.scheme == "ipgtv" && it.host == "channel" }?.lastPathSegment?.takeIf { it.isNotBlank() }

/**
 * Google TV home screen: an "ipgtv Favorites" preview channel and Watch Next ("Continue watching")
 * entries for recently watched channels. The TV provider may be missing (phones, emulators) or
 * refuse us, so every call is wrapped: the home screen is a nicety, never a reason to crash.
 */
// tvprovider's public builder setters are inherited from @RestrictTo base classes, which lint misreads.
@SuppressLint("RestrictedApi")
class TvHome(private val context: Context, private val g: AppGraph) {
    private val helper = PreviewChannelHelper(context)
    private val mutex = Mutex()
    private val prefs = context.getSharedPreferences("tv_home", Context.MODE_PRIVATE)

    /** Refreshes when favorites, recent channels, the catalog or the guide change. */
    @OptIn(FlowPreview::class)
    fun observe() {
        val since = System.currentTimeMillis()
        g.scope.launch {
            combine(
                g.repo.catalog.map { c -> c.favorites.map { it.id } to c.recent.map { it.id } },
                g.settings.state.map { it.lastChannelSync to it.lastGuideSync },
                // Re-watching the channel already on top doesn't reorder "recent", but its engagement time moves.
                g.db.stats().observeWatch(since).map { it.size },
            ) { a, b, c -> Triple(a, b, c) }
                .distinctUntilChanged()
                .debounce(3_000)
                .collect { if (g.repo.catalog.value.all.isNotEmpty()) refresh() }
        }
    }

    suspend fun refresh() = mutex.withLock {
        withContext(Dispatchers.IO) {
            val c = withTimeoutOrNull(60_000) { g.repo.catalog.first { it.all.isNotEmpty() } } ?: return@withContext
            val now = System.currentTimeMillis()
            val onNow = runCatching { g.db.programs().nowAll(now).associateBy { it.channelId } }.getOrDefault(emptyMap())
            runCatching { syncFavorites(c.favorites, onNow) }.onFailure { Log.w(TAG, "favorites row failed", it) }
            runCatching { syncWatchNext(c.recent.take(MAX_WATCH_NEXT), onNow, now) }.onFailure { Log.w(TAG, "watch next failed", it) }
        }
    }

    private fun syncFavorites(favorites: List<Channel>, onNow: Map<String, ProgramEntity>) {
        val channelId = previewChannelId() ?: return
        val existing = programs(channelId)
        val wanted = favorites.take(MAX_FAVORITES)
        val keep = wanted.mapTo(HashSet()) { it.id }
        existing.filterKeys { it !in keep }.values.forEach { helper.deletePreviewProgram(it) }
        wanted.forEachIndexed { i, ch ->
            val p = PreviewProgram.Builder()
                .setChannelId(channelId)
                .setType(TvContractCompat.PreviewPrograms.TYPE_CHANNEL)
                .setLive(true)
                .setTitle(ch.name)
                .setDescription(describe(onNow[ch.id]))
                .setPosterArtUri(ch.logo?.let(Uri::parse))
                .setPosterArtAspectRatio(TvContractCompat.PreviewPrograms.ASPECT_RATIO_16_9)
                .setIntentUri(channelUri(ch.id))
                .setInternalProviderId(ch.id)
                // Higher weight sorts first, so the row keeps the user's favorite order.
                .setWeight(wanted.size - i)
                .build()
            val id = existing[ch.id]
            if (id != null) helper.updatePreviewProgram(id, p) else helper.publishPreviewProgram(p)
        }
    }

    /** Our preview channel, created on first use. The app's first channel is the default one, so it's browsable without asking. */
    private fun previewChannelId(): Long? {
        helper.allChannels.firstOrNull { it.internalProviderId == FAVORITES }?.let { return it.id }
        val logo = ContextCompat.getDrawable(context, R.mipmap.ic_launcher)?.toBitmap(256, 256) ?: return null
        val channel = PreviewChannel.Builder()
            .setDisplayName("ipgtv Favorites")
            .setDescription("Your favorite channels")
            .setAppLinkIntentUri(Uri.parse("ipgtv://home"))
            .setInternalProviderId(FAVORITES)
            .setLogo(logo)
            .build()
        // publishDefaultChannel also calls requestChannelBrowsable, which the launcher honours for the default channel.
        return helper.publishDefaultChannel(channel)
    }

    /** channelId (our internal provider id) → program row id. */
    private fun programs(channelId: Long): Map<String, Long> =
        context.contentResolver.query(TvContractCompat.buildPreviewProgramsUriForChannel(channelId), PreviewProgram.PROJECTION, null, null, null)
            ?.use { cur -> buildMap { while (cur.moveToNext()) PreviewProgram.fromCursor(cur).let { p -> p.internalProviderId?.let { put(it, p.id) } } } }
            .orEmpty()

    private suspend fun syncWatchNext(recent: List<Channel>, onNow: Map<String, ProgramEntity>, now: Long) {
        // The provider only returns our own rows.
        val existing = context.contentResolver.query(TvContractCompat.WatchNextPrograms.CONTENT_URI, WatchNextProgram.PROJECTION, null, null, null)
            ?.use { cur -> buildMap { while (cur.moveToNext()) WatchNextProgram.fromCursor(cur).let { p -> p.internalProviderId?.let { put(it, p.id) } } } }
            .orEmpty()
        val keep = recent.mapTo(HashSet()) { it.id }
        existing.filterKeys { it !in keep }.values.forEach { deleteWatchNext(it) }

        val lastWatched = g.db.stats().watchSince(now - 60 * Repository.DAY)
            .groupBy { it.channelId }.mapValues { (_, v) -> v.maxOf { it.startedAt + it.seconds * 1000 } }
        val edit = prefs.edit()
        for (ch in recent) {
            val watched = lastWatched[ch.id] ?: continue
            val id = existing[ch.id]
            // A missing row we had published means the user removed it from Continue watching:
            // respect that until they watch the channel again.
            if (id == null && watched <= prefs.getLong("wn:${ch.id}", 0)) continue
            val prog = onNow[ch.id]
            val b = WatchNextProgram.Builder()
                // Live TV has no "next episode"; CONTINUE is what puts it in Continue watching.
                .setWatchNextType(TvContractCompat.WatchNextPrograms.WATCH_NEXT_TYPE_CONTINUE)
                .setType(TvContractCompat.WatchNextPrograms.TYPE_CHANNEL)
                .setLive(true)
                .setTitle(ch.name)
                .setDescription(describe(prog))
                .setPosterArtUri(ch.logo?.let(Uri::parse))
                .setPosterArtAspectRatio(TvContractCompat.WatchNextPrograms.ASPECT_RATIO_16_9)
                .setIntentUri(channelUri(ch.id))
                .setInternalProviderId(ch.id)
                .setLastEngagementTimeUtcMillis(watched)
            // A progress bar for what's on now, when the guide knows it.
            if (prog != null) b.setDurationMillis((prog.stop - prog.start).toInt()).setLastPlaybackPositionMillis((now - prog.start).toInt())
            val p = b.build()
            if (id != null) helper.updateWatchNextProgram(p, id) else helper.publishWatchNextProgram(p)
            edit.putLong("wn:${ch.id}", watched)
        }
        edit.apply()
    }

    private fun deleteWatchNext(id: Long) {
        context.contentResolver.delete(TvContractCompat.buildWatchNextProgramUri(id), null, null)
    }

    private fun describe(p: ProgramEntity?): String? = p?.let { if (it.subtitle.isNullOrBlank()) "Now: ${it.title}" else "Now: ${it.title} · ${it.subtitle}" }

    companion object {
        private const val TAG = "TvHome"
        private const val FAVORITES = "favorites"
        private const val MAX_FAVORITES = 30
        private const val MAX_WATCH_NEXT = 10

        fun refreshNow(context: Context) {
            WorkManager.getInstance(context).enqueueUniqueWork(
                "home-now", ExistingWorkPolicy.REPLACE, OneTimeWorkRequestBuilder<HomeWorker>().build(),
            )
        }
    }
}

/** Keeps "what's on now" fresh while the app isn't running; also the target of the init broadcast. */
class HomeWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        runCatching { applicationContext.graph.home.refresh() }.onFailure { Log.w("TvHome", "refresh failed", it) }
        return Result.success()
    }
}

/** The launcher sends INITIALIZE_PROGRAMS after install so apps can create their channels before first launch. */
class HomeInitReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == TvContractCompat.ACTION_INITIALIZE_PROGRAMS) TvHome.refreshNow(context)
    }
}
