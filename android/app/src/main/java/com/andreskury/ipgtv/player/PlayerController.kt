package com.andreskury.ipgtv.player

import android.content.Context
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.UnrecognizedInputFormatException
import com.andreskury.ipgtv.AppGraph
import com.andreskury.ipgtv.data.Channel
import com.andreskury.ipgtv.data.languageName
import com.andreskury.ipgtv.data.sync.StreamProber
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

enum class PlayStatus { IDLE, LOADING, PLAYING, BUFFERING, FAILED }

/** One selectable audio or subtitle track inside the current stream. */
data class TrackOption(val group: Int, val track: Int, val label: String, val language: String?, val selected: Boolean)

data class PlayerState(
    val channel: Channel? = null,
    val streamIndex: Int = 0,
    val status: PlayStatus = PlayStatus.IDLE,
    val message: String? = null,
    val resolution: String? = null,
    val previousChannelId: String? = null,
    val audioTracks: List<TrackOption> = emptyList(),
    val textTracks: List<TrackOption> = emptyList(),
    val subtitlesOn: Boolean = false,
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
    private var reportedHeight = false
    private var tracks: Tracks = Tracks.EMPTY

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
                if (videoSize.height <= 0) return
                _state.value = _state.value.copy(resolution = "${videoSize.height}p")
                val s = _state.value
                val url = s.channel?.streams?.getOrNull(s.streamIndex)?.url
                if (url != null && !reportedHeight) {
                    reportedHeight = true
                    g.scope.launch { g.repo.recordPlayedHeight(url, videoSize.height) }
                }
            }

            override fun onTracksChanged(t: Tracks) {
                tracks = t
                publishTracks()
            }
        })
        applyTrackPreferences()
    }

    // ------------------------------------------------------------------ tracks

    private fun applyTrackPreferences() {
        val s = g.settings.value
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, !s.subtitlesEnabled)
            .setPreferredTextLanguage(s.subtitleLanguage)
            .apply { s.audioLanguage?.let { setPreferredAudioLanguage(it) } }
            .build()
    }

    private fun publishTracks() {
        fun options(type: Int): List<TrackOption> = tracks.groups.withIndex()
            .filter { it.value.type == type }
            .flatMap { (gi, grp) ->
                (0 until grp.length).filter { grp.isTrackSupported(it) }.map { ti ->
                    val f = grp.getTrackFormat(ti)
                    val lang = languageName(f.language)
                    val base = lang ?: f.label ?: if (type == C.TRACK_TYPE_TEXT) "Captions" else "Track ${ti + 1}"
                    val extra = buildList {
                        if (type == C.TRACK_TYPE_AUDIO && f.channelCount >= 6) add("5.1")
                        if (f.sampleMimeType?.contains("cea-608") == true || f.sampleMimeType?.contains("cea-708") == true) add("CC")
                        if (f.label != null && lang != null && !f.label.equals(lang, true)) add(f.label!!)
                    }
                    TrackOption(gi, ti, (listOf(base) + extra).joinToString(" · "), f.language, grp.isTrackSelected(ti))
                }
            }
        val textOn = !player.trackSelectionParameters.disabledTrackTypes.contains(C.TRACK_TYPE_TEXT)
        _state.value = _state.value.copy(audioTracks = options(C.TRACK_TYPE_AUDIO), textTracks = options(C.TRACK_TYPE_TEXT), subtitlesOn = textOn)
    }

    fun selectAudio(o: TrackOption) {
        val grp = tracks.groups.getOrNull(o.group) ?: return
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setOverrideForType(TrackSelectionOverride(grp.mediaTrackGroup, o.track))
            .apply { o.language?.let { setPreferredAudioLanguage(it) } }
            .build()
        g.settings.update { it.copy(audioLanguage = o.language ?: it.audioLanguage) }
    }

    /** null = subtitles off. */
    fun selectSubtitles(o: TrackOption?) {
        val b = player.trackSelectionParameters.buildUpon()
        if (o == null) {
            b.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).clearOverridesOfType(C.TRACK_TYPE_TEXT)
        } else {
            val grp = tracks.groups.getOrNull(o.group) ?: return
            b.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                .setOverrideForType(TrackSelectionOverride(grp.mediaTrackGroup, o.track))
                .setPreferredTextLanguage(o.language)
        }
        player.trackSelectionParameters = b.build()
        g.settings.update { it.copy(subtitlesEnabled = o != null, subtitleLanguage = o?.language ?: it.subtitleLanguage) }
        publishTracks()
    }

    fun playSource(index: Int) {
        val ch = _state.value.channel ?: return
        if (index in ch.streams.indices) startStream(index)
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
        reportedHeight = false
        // Overrides point at the previous stream's track groups; preferences (language, on/off) stay.
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .clearOverridesOfType(C.TRACK_TYPE_AUDIO).clearOverridesOfType(C.TRACK_TYPE_TEXT).build()
        _state.value = _state.value.copy(streamIndex = index, status = PlayStatus.LOADING, message = null, resolution = null, audioTracks = emptyList(), textTracks = emptyList())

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
