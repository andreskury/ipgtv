package com.andreskury.ipgtv.player

import android.content.Context
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.UnrecognizedInputFormatException
import com.andreskury.ipgtv.AppGraph
import com.andreskury.ipgtv.data.Channel
import com.andreskury.ipgtv.data.sync.StreamProber
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

enum class PlayStatus { IDLE, LOADING, PLAYING, BUFFERING, FAILED }

data class PlayerState(
    val channel: Channel? = null,
    val streamIndex: Int = 0,
    val status: PlayStatus = PlayStatus.IDLE,
    val message: String? = null,
    val resolution: String? = null,
    val previousChannelId: String? = null,
)

@OptIn(UnstableApi::class)
class PlayerController(context: Context, private val g: AppGraph) {
    private val _state = MutableStateFlow(PlayerState())
    val state: StateFlow<PlayerState> = _state.asStateFlow()

    val player: ExoPlayer = ExoPlayer.Builder(context)
        .setLoadControl(
            DefaultLoadControl.Builder()
                // Start fast (zapping), keep a decent buffer once running.
                .setBufferDurationsMs(12_000, 40_000, 1_000, 2_500)
                .build()
        )
        .build().apply {
            playWhenReady = true
            setVideoScalingMode(C.VIDEO_SCALING_MODE_SCALE_TO_FIT)
        }

    /** The list we zap through with channel up/down. */
    var zapList: List<Channel> = emptyList()
        private set

    private var startTimeoutJob: Job? = null
    private var loadStartedAt = 0L
    private var playingSince = 0L
    private var watchChannelId: String? = null
    private var forcedHls = false
    private var reportedSuccess = false

    init {
        player.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                when (playbackState) {
                    Player.STATE_READY -> onReady()
                    Player.STATE_BUFFERING -> if (_state.value.status == PlayStatus.PLAYING) _state.value = _state.value.copy(status = PlayStatus.BUFFERING)
                    else -> Unit
                }
            }

            override fun onPlayerError(error: PlaybackException) = onError(error)

            override fun onVideoSizeChanged(videoSize: VideoSize) {
                if (videoSize.height > 0) _state.value = _state.value.copy(resolution = "${videoSize.height}p")
            }
        })
    }

    fun play(channel: Channel, list: List<Channel> = zapList) {
        if (list.isNotEmpty()) zapList = list
        val prev = _state.value.channel
        endWatch()
        _state.value = PlayerState(
            channel = channel,
            status = PlayStatus.LOADING,
            previousChannelId = if (prev != null && prev.id != channel.id) prev.id else _state.value.previousChannelId,
        )
        g.nowPlaying.value = channel.id
        startStream(0)
    }

    fun channelStep(delta: Int) {
        val cur = _state.value.channel ?: return
        val list = zapList.ifEmpty { return }
        val idx = list.indexOfFirst { it.id == cur.id }
        val next = list[((if (idx < 0) 0 else idx + delta) % list.size + list.size) % list.size]
        play(next)
    }

    fun previousChannel() {
        val id = _state.value.previousChannelId ?: return
        val ch = g.repo.catalog.value.all[id] ?: return
        play(ch)
    }

    fun nextSource() {
        val s = _state.value
        val ch = s.channel ?: return
        if (ch.streams.size <= 1) return startStream(0)
        startStream((s.streamIndex + 1) % ch.streams.size)
    }

    fun retry() { _state.value.channel?.let { play(it) } }

    fun stop() {
        endWatch()
        startTimeoutJob?.cancel()
        player.stop()
        player.clearMediaItems()
        g.nowPlaying.value = null
        _state.value = PlayerState(previousChannelId = _state.value.channel?.id ?: _state.value.previousChannelId)
    }

    fun release() {
        stop()
        player.release()
    }

    // ------------------------------------------------------------------ internals

    private fun startStream(index: Int, forceHls: Boolean = false) {
        val ch = _state.value.channel ?: return
        val stream = ch.streams.getOrNull(index)
        if (stream == null) {
            _state.value = _state.value.copy(status = PlayStatus.FAILED, message = "No working source for ${ch.name}")
            return
        }
        forcedHls = forceHls
        reportedSuccess = false
        _state.value = _state.value.copy(streamIndex = index, status = PlayStatus.LOADING, message = null, resolution = null)

        val e = stream.entity
        val ds = OkHttpDataSource.Factory(g.http)
            .setUserAgent(e.userAgent ?: StreamProber.DEFAULT_UA)
            .apply { e.referrer?.let { setDefaultRequestProperties(mapOf("Referer" to it, "Origin" to it.trimEnd('/'))) } }
        val item = MediaItem.Builder().setUri(e.url).apply {
            val lower = e.url.lowercase()
            when {
                forceHls || lower.contains(".m3u8") -> setMimeType(MimeTypes.APPLICATION_M3U8)
                lower.contains(".mpd") -> setMimeType(MimeTypes.APPLICATION_MPD)
            }
            setLiveConfiguration(MediaItem.LiveConfiguration.Builder().setTargetOffsetMs(8_000).build())
        }.build()

        loadStartedAt = System.currentTimeMillis()
        player.setMediaSource(DefaultMediaSourceFactory(ds).createMediaSource(item))
        player.prepare()
        player.play()

        startTimeoutJob?.cancel()
        startTimeoutJob = g.scope.launch {
            delay(START_TIMEOUT_MS)
            if (!reportedSuccess && _state.value.channel?.id == ch.id && _state.value.streamIndex == index) {
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) { fail("Timed out after ${START_TIMEOUT_MS / 1000}s") }
            }
        }
    }

    private fun onReady() {
        val s = _state.value
        val ch = s.channel ?: return
        if (!reportedSuccess) {
            reportedSuccess = true
            startTimeoutJob?.cancel()
            val url = ch.streams.getOrNull(s.streamIndex)?.url ?: return
            val startMs = System.currentTimeMillis() - loadStartedAt
            g.scope.launch { g.repo.recordPlaySuccess(url, startMs) }
            playingSince = System.currentTimeMillis()
            watchChannelId = ch.id
        }
        _state.value = s.copy(status = PlayStatus.PLAYING, message = null)
    }

    private fun onError(error: PlaybackException) {
        Log.w(TAG, "playback error ${error.errorCodeName}", error)
        // Live window slipped: just jump back to the live edge.
        if (error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW) {
            player.seekToDefaultPosition(); player.prepare(); return
        }
        // Playlist URL without .m3u8 extension: retry the same URL as HLS once.
        if (!forcedHls && error.cause is UnrecognizedInputFormatException) {
            return startStream(_state.value.streamIndex, forceHls = true)
        }
        // Mid-playback drop on a stream that was working: retry same source once.
        fail(error.errorCodeName)
    }

    private fun fail(reason: String) {
        val s = _state.value
        val ch = s.channel ?: return
        val url = ch.streams.getOrNull(s.streamIndex)?.url
        if (url != null && !reportedSuccess) g.scope.launch { g.repo.recordPlayFailure(url, reason) }
        val next = s.streamIndex + 1
        if (next < ch.streams.size) {
            _state.value = s.copy(message = "Source ${s.streamIndex + 1} failed, trying ${next + 1}/${ch.streams.size}")
            startStream(next)
        } else {
            startTimeoutJob?.cancel()
            player.stop()
            _state.value = s.copy(status = PlayStatus.FAILED, message = "${ch.name} isn't working right now ($reason)")
        }
    }

    private fun endWatch() {
        val id = watchChannelId ?: return
        val since = playingSince
        val secs = (System.currentTimeMillis() - since) / 1000
        watchChannelId = null
        g.scope.launch { g.repo.recordWatch(id, since, secs) }
    }

    companion object {
        private const val TAG = "Player"
        const val START_TIMEOUT_MS = 15_000L
    }
}
