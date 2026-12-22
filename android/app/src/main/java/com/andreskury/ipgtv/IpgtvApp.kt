package com.andreskury.ipgtv

import android.app.Application
import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.disk.DiskCache
import coil3.disk.directory
import coil3.memory.MemoryCache
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import coil3.request.crossfade
import com.andreskury.ipgtv.companion.CompanionServer
import com.andreskury.ipgtv.data.CatalogMetaStore
import com.andreskury.ipgtv.data.Repository
import com.andreskury.ipgtv.data.SettingsStore
import com.andreskury.ipgtv.data.db.AppDatabase
import com.andreskury.ipgtv.data.sync.SyncManager
import com.andreskury.ipgtv.home.HomeWorker
import com.andreskury.ipgtv.home.TvHome
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

/** Remote commands coming from the phone companion. */
sealed interface RemoteCommand {
    data class Play(val channelId: String) : RemoteCommand
    data class Step(val delta: Int) : RemoteCommand
    data object Previous : RemoteCommand
    data object Stop : RemoteCommand
    /** Same as typing [number] on the TV remote: jump to that channel number in the lineup. */
    data class Number(val number: Int) : RemoteCommand
    data object NextSource : RemoteCommand
    data object Guide : RemoteCommand
    data class Source(val index: Int) : RemoteCommand
    /** index into the current text tracks; null = subtitles off. */
    data class Subtitles(val index: Int?) : RemoteCommand
    data class Audio(val index: Int) : RemoteCommand
    data object Refresh : RemoteCommand
    data object PlayPause : RemoteCommand
    /** Moves through the stream's live window; positive past the newest moment goes live. */
    data class Seek(val deltaMs: Long) : RemoteCommand
    data object Live : RemoteCommand
}

class AppGraph(context: Context) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .followSslRedirects(true)
        .build()
    val db = AppDatabase.create(context)
    val settings = SettingsStore(context)
    val repo = Repository(db, settings, scope)
    val sync = SyncManager(db, repo, settings, http, context.cacheDir)
    val remote = MutableSharedFlow<RemoteCommand>(extraBufferCapacity = 8)
    val nowPlaying = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)
    /** Set by the UI while it exists, so the companion can read playback details. */
    @Volatile var player: com.andreskury.ipgtv.player.PlayerController? = null
    val companion = CompanionServer(context, this)
    val home = TvHome(context, this)
}

class IpgtvApp : Application(), SingletonImageLoader.Factory {
    lateinit var graph: AppGraph
        private set

    override fun onCreate() {
        super.onCreate()
        CatalogMetaStore.init(filesDir)
        graph = AppGraph(this)
        graph.companion.start()
        schedule(this)
        graph.home.observe()
        graph.scope.launch {
            val s = graph.settings.value
            val stale = System.currentTimeMillis() - s.lastChannelSync > 12 * 3_600_000L
            if (stale || graph.db.catalog().channelCount() == 0) graph.sync.syncAll()
        }
    }

    override fun newImageLoader(context: PlatformContext): ImageLoader =
        ImageLoader.Builder(context)
            .components { add(OkHttpNetworkFetcherFactory(callFactory = { graph.http })) }
            .memoryCache { MemoryCache.Builder().maxSizePercent(context, 0.2).build() }
            .diskCache { DiskCache.Builder().directory(cacheDir.resolve("logos")).maxSizeBytes(80L * 1024 * 1024).build() }
            .crossfade(true)
            .build()

    companion object {
        fun schedule(context: Context) {
            val wm = WorkManager.getInstance(context)
            val net = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
            wm.enqueueUniquePeriodicWork(
                "sync", ExistingPeriodicWorkPolicy.KEEP,
                // App start already syncs when stale, so the first periodic run can wait.
                PeriodicWorkRequestBuilder<SyncWorker>(12, TimeUnit.HOURS).setConstraints(net)
                    .setInitialDelay(12, TimeUnit.HOURS).build(),
            )
            wm.enqueueUniquePeriodicWork(
                "probe", ExistingPeriodicWorkPolicy.KEEP,
                PeriodicWorkRequestBuilder<ProbeWorker>(6, TimeUnit.HOURS).setConstraints(net)
                    .setInitialDelay(20, TimeUnit.MINUTES).build(),
            )
            // Home screen rows show "what's on now", which goes stale even when nothing else changes.
            wm.enqueueUniquePeriodicWork(
                "home", ExistingPeriodicWorkPolicy.KEEP,
                PeriodicWorkRequestBuilder<HomeWorker>(1, TimeUnit.HOURS).build(),
            )
        }

        fun probeNow(context: Context) {
            WorkManager.getInstance(context).enqueueUniqueWork(
                "probe-now", ExistingWorkPolicy.KEEP, OneTimeWorkRequestBuilder<ProbeWorker>().build(),
            )
        }
    }
}

val Context.graph: AppGraph get() = (applicationContext as IpgtvApp).graph

class SyncWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result = if (applicationContext.graph.sync.syncAll()) Result.success() else Result.retry()
}

class ProbeWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        val g = applicationContext.graph
        if (!g.repo.loaded.value) g.repo.reload()
        g.sync.probe()
        return Result.success()
    }
}
