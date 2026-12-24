package com.andreskury.ipgtv.player

import android.app.ActivityManager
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
import androidx.media3.exoplayer.DefaultLivePlaybackSpeedControl
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.LivePlaybackSpeedControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.UnrecognizedInputFormatException
import androidx.media3.exoplayer.trackselection.AdaptiveTrackSelection
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.session.MediaSession
import com.andreskury.ipgtv.AppGraph
import com.andreskury.ipgtv.data.Channel
import com.andreskury.ipgtv.data.Fallback
import com.andreskury.ipgtv.data.Health
import com.andreskury.ipgtv.data.Zap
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
    /** Distinct video heights the stream offers (highest first). More than one = quality can be picked. */
    val qualityOptions: List<Int> = emptyList(),
    /** Max video height in use; null = Auto. */
    val qualityCap: Int? = null,
    /** Short-lived hint shown over the video (e.g. quality lowered after stalls). */
    val notice: String? = null,
    /** Paused by the user. */
    val paused: Boolean = false,
    /** Watching behind the live edge after a pause or rewind; cleared by Go live, a zap or a new source. */
    val timeshifted: Boolean = false,
)

/** Where playback is inside the stream's live window (what can be rewound). */
data class Timeshift(
    /** Length of the window the stream keeps available; 0 when it can't be rewound. */
    val windowMs: Long,
    val positionMs: Long,
) {
    val canSeek: Boolean get() = windowMs >= MIN_SEEKABLE_WINDOW_MS
    /** How far behind the newest available moment playback is. */
    val behindMs: Long get() = (windowMs - positionMs).coerceAtLeast(0)

    companion object { const val MIN_SEEKABLE_WINDOW_MS = 20_000L }
}

@OptIn(UnstableApi::class)
class PlayerController(context: Context, private val g: AppGraph) {
    private val _state = MutableStateFlow(PlayerState())
    val state: StateFlow<PlayerState> = _state.asStateFlow()

    // Adaptive (multi-variant) streams: only trust 60% of the measured bandwidth and wait
    // longer before stepping quality up, so shaky links settle on a variant they can sustain.
    private val trackSelector = DefaultTrackSelector(
        context,
        AdaptiveTrackSelection.Factory(15_000, 25_000, 25_000, 0.6f),
    )

    val player: ExoPlayer = ExoPlayer.Builder(context)
        .setTrackSelector(trackSelector)
        // Prefer the device's own decoders but fall back to software ones, and to FFmpeg for audio
        // the TV can neither decode nor pass through (MP2, AC-3/E-AC-3 on some boxes, DTS, ...).
        .setRenderersFactory(
            DefaultRenderersFactory(context)
                .setEnableDecoderFallback(true)
                .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON),
        )
        .setLoadControl(
            DefaultLoadControl.Builder()
                // Start fast (zapping); after a stall, refill 5s before resuming so it doesn't stutter.
                .setBufferDurationsMs(12_000, 40_000, 1_000, 5_000)
                // Keep the last 30s so short rewinds are instant instead of re-downloading segments.
                .setBackBuffer(BACK_BUFFER_MS, true)
                // Cap memory, rewind buffer included; ordinary-bitrate channels still get the full durations.
                .setTargetBufferBytes(bufferCapBytes(context, maxMb = 96))
                .setPrioritizeTimeOverSizeThresholds(false)
                .build()
        )
        // A live buffer can never be larger than the distance to the live edge. Every stall pushes
        // the target 4s further back (up to LIVE_MAX_OFFSET_MS), so flaky channels earn a bigger cushion.
        .setLivePlaybackSpeedControl(
            TimeshiftAwareSpeedControl(
                DefaultLivePlaybackSpeedControl.Builder()
                    .setTargetLiveOffsetIncrementOnRebufferMs(4_000)
                    .setFallbackMinPlaybackSpeed(0.96f)
                    .setFallbackMaxPlaybackSpeed(1.03f)
                    .build()
            ) { _state.value.timeshifted }
        )
        .build().apply {
            playWhenReady = true
            setVideoScalingMode(C.VIDEO_SCALING_MODE_SCALE_TO_FIT)
        }

    // Google TV decides whether to start the screensaver / ambient mode from the active media
    // session, not only from the window's keep-screen-on flag, so publish our playback through one.
    private val session = MediaSession.Builder(context, player).build()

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
    private var playingHeight = 0
    private val stallTimes = ArrayDeque<Long>()
    private var hintedSource = false
    /** URLs tried since the last play or source pick, so automatic fallback doesn't go round in circles. */
    private val tried = mutableSetOf<String>()
    /** Mid-playback drops on the current source that were retried in place. */
    private var midRetries = 0
    /** Last user seek: the buffering it causes isn't a stall. */
    private var lastSeekAt = 0L
    /** Channels where every source failed since the app started; zapping skips them. */
    private val failedThisSession = mutableSetOf<String>()

    init {
        player.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                when (playbackState) {
                    Player.STATE_READY -> onReady()
                    Player.STATE_BUFFERING -> if (_state.value.status == PlayStatus.PLAYING) {
                        _state.value = _state.value.copy(status = PlayStatus.BUFFERING)
                        onStall()
                    }
                    else -> Unit
                }
            }

            override fun onPlayerError(error: PlaybackException) = onError(error)

            override fun onVideoSizeChanged(videoSize: VideoSize) {
                if (videoSize.height <= 0) return
                playingHeight = videoSize.height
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
        val heights = tracks.groups.filter { it.type == C.TRACK_TYPE_VIDEO }
            .flatMap { grp -> (0 until grp.length).filter { grp.isTrackSupported(it) }.map { grp.getTrackFormat(it).height } }
            .filter { it > 0 }.distinct().sortedDescending()
        _state.value = _state.value.copy(
            audioTracks = options(C.TRACK_TYPE_AUDIO), textTracks = options(C.TRACK_TYPE_TEXT), subtitlesOn = textOn,
            qualityOptions = heights,
        )
    }

    // ------------------------------------------------------------------ quality

    private fun applyQualityCap(maxHeight: Int?) {
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .apply { if (maxHeight == null) clearVideoSizeConstraints() else setMaxVideoSize(Int.MAX_VALUE, maxHeight) }
            .build()
        _state.value = _state.value.copy(qualityCap = maxHeight)
    }

    /** User pick from the Quality menu; remembered per channel. null = Auto. */
    fun selectQuality(maxHeight: Int?) {
        val id = _state.value.channel?.id ?: return
        stallTimes.clear()
        applyQualityCap(maxHeight)
        g.settings.update { s -> s.copy(qualityCaps = if (maxHeight == null) s.qualityCaps - id else s.qualityCaps + (id to maxHeight)) }
    }

    fun clearNotice() { _state.value = _state.value.copy(notice = null) }

    /**
     * Mid-playback stall. Three within two minutes means the link can't keep up: step down one
     * quality level for this session, or, on a single-quality stream, suggest another source.
     */
    private fun onStall() {
        val now = System.currentTimeMillis()
        if (now - lastSeekAt < 5_000) return
        stallTimes.addLast(now)
        while (stallTimes.isNotEmpty() && now - stallTimes.first() > STALL_WINDOW_MS) stallTimes.removeFirst()
        if (stallTimes.size < STALLS_TO_ACT) return
        stallTimes.clear()
        val s = _state.value
        val current = playingHeight.takeIf { it > 0 } ?: s.qualityCap ?: return
        val lower = s.qualityOptions.firstOrNull { it < current }
        when {
            lower != null -> {
                applyQualityCap(lower)
                _state.value = _state.value.copy(notice = "Buffering a lot: lowered quality to ${lower}p (OK › Quality to change)")
            }
            !hintedSource && (s.channel?.streams?.size ?: 0) > 1 -> {
                hintedSource = true
                _state.value = _state.value.copy(notice = "Buffering a lot: try another source (OK › Sources)")
            }
        }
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

    // ------------------------------------------------------------------ pause / rewind

    fun timeshift(): Timeshift {
        val seekable = player.isCurrentMediaItemSeekable
        val window = player.duration.takeIf { seekable && it != C.TIME_UNSET && it > 0 } ?: 0L
        return Timeshift(window, if (window > 0) player.currentPosition.coerceIn(0, window) else 0L)
    }

    fun togglePause() = if (_state.value.paused) resume() else pause()

    fun pause() {
        val s = _state.value
        if (s.channel == null || s.paused || s.status == PlayStatus.FAILED) return
        player.pause()
        endWatch()
        _state.value = s.copy(paused = true, timeshifted = true)
    }

    fun resume() {
        val s = _state.value
        if (!s.paused) return
        player.play()
        if (reportedSuccess) { playingSince = System.currentTimeMillis(); watchChannelId = s.channel?.id }
        _state.value = s.copy(paused = false)
    }

    /** Moves [deltaMs] through the stream's live window; forward past the newest moment goes live. */
    fun seekBy(deltaMs: Long) {
        val t = timeshift()
        if (!t.canSeek || _state.value.channel == null) return
        val target = t.positionMs + deltaMs
        if (deltaMs > 0 && target >= t.windowMs - LIVE_SNAP_MS) return goLive()
        lastSeekAt = System.currentTimeMillis()
        player.seekTo(target.coerceIn(0, t.windowMs))
        _state.value = _state.value.copy(timeshifted = true)
    }

    fun goLive() {
        val s = _state.value
        if (s.channel == null) return
        lastSeekAt = System.currentTimeMillis()
        player.seekToDefaultPosition()
        _state.value = s.copy(timeshifted = false)
        if (s.paused) resume()
    }

    fun playSource(index: Int) {
        val ch = _state.value.channel ?: return
        if (index in ch.streams.indices) { tried.clear(); startStream(index) }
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
        tried.clear()
        startStream(0)
    }

    /**
     * Zaps [delta] channels through the list, skipping channels known to be broken (every source
     * Not working) and ones that already failed on every source this session. If nothing else in
     * the list works, it lands on the adjacent channel as before.
     */
    fun channelStep(delta: Int) {
        val cur = _state.value.channel ?: return
        val list = zapList.ifEmpty { return }
        val idx = list.indexOfFirst { it.id == cur.id }
        val all = g.repo.catalog.value.all
        val next = Zap.step(list, idx, delta) { ch ->
            ch.id != cur.id && ch.id !in failedThisSession && (all[ch.id] ?: ch).health != Health.DEAD
        }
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
        tried.clear()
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
        session.release()
        player.release()
    }

    // ------------------------------------------------------------------ internals

    private fun startStream(index: Int, forceHls: Boolean = false, retry: Boolean = false) {
        val ch = _state.value.channel ?: return
        val stream = ch.streams.getOrNull(index)
        if (stream == null) {
            _state.value = _state.value.copy(status = PlayStatus.FAILED, message = "No working source for ${ch.name}")
            return
        }
        tried += stream.url
        if (!retry) midRetries = 0
        forcedHls = forceHls
        reportedSuccess = false
        reportedHeight = false
        // Overrides point at the previous stream's track groups; preferences (language, on/off) stay.
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .clearOverridesOfType(C.TRACK_TYPE_AUDIO).clearOverridesOfType(C.TRACK_TYPE_TEXT).build()
        _state.value = _state.value.copy(
            streamIndex = index, status = PlayStatus.LOADING, message = null, resolution = null, audioTracks = emptyList(),
            textTracks = emptyList(), qualityOptions = emptyList(), notice = null, paused = false, timeshifted = false,
        )
        playingHeight = 0
        stallTimes.clear()
        hintedSource = false
        applyQualityCap(g.settings.value.qualityCaps[ch.id])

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
            setLiveConfiguration(
                MediaItem.LiveConfiguration.Builder().setTargetOffsetMs(LIVE_TARGET_OFFSET_MS).setMaxOffsetMs(LIVE_MAX_OFFSET_MS).build()
            )
        }.build()

        loadStartedAt = System.currentTimeMillis()
        player.setMediaSource(
            DefaultMediaSourceFactory(ds)
                // Retry a missing/slow segment more times before giving up on the source.
                .setLoadErrorHandlingPolicy(DefaultLoadErrorHandlingPolicy(LOAD_RETRIES))
                .createMediaSource(item)
        )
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
            failedThisSession -= ch.id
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
        // Live window slipped (e.g. paused longer than the stream keeps): jump back to the live edge.
        if (error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW) {
            val s = _state.value
            player.seekToDefaultPosition(); player.prepare()
            if (s.timeshifted) {
                if (s.paused) player.pause() // stay paused, now at the live edge
                _state.value = s.copy(timeshifted = s.paused, notice = "This channel only keeps a short delay: back to live")
            }
            return
        }
        // Playlist URL without .m3u8 extension: retry the same URL as HLS once.
        if (!forcedHls && error.cause is UnrecognizedInputFormatException) {
            return startStream(_state.value.streamIndex, forceHls = true)
        }
        // Mid-playback drop on a stream that was working: reconnect to the same source once
        // before moving on. A source that never started goes straight to the fallback.
        if (reportedSuccess && midRetries < MAX_MID_RETRIES) {
            midRetries++
            endWatch() // onReady starts a new watch segment after the reconnect
            _state.value = _state.value.copy(status = PlayStatus.BUFFERING, message = "Reconnecting…")
            return startStream(_state.value.streamIndex, forceHls = forcedHls, retry = true)
        }
        fail(error.errorCodeName)
    }

    private fun fail(reason: String) {
        val s = _state.value
        val ch = s.channel ?: return
        val url = ch.streams.getOrNull(s.streamIndex)?.url
        if (url != null && !reportedSuccess) g.scope.launch { g.repo.recordPlayFailure(url, reason) }
        val next = Fallback.next(ch.streams, s.streamIndex, tried)
        if (next != null) {
            _state.value = s.copy(message = "Source ${s.streamIndex + 1} failed, trying ${next + 1}/${ch.streams.size}")
            startStream(next)
        } else {
            startTimeoutJob?.cancel()
            player.stop()
            failedThisSession += ch.id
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
        private const val MAX_MID_RETRIES = 1
        /** Start ~15s behind live: room for a few segments of buffer on shaky links. */
        private const val LIVE_TARGET_OFFSET_MS = 15_000L
        private const val LIVE_MAX_OFFSET_MS = 45_000L
        private const val LOAD_RETRIES = 6
        private const val STALL_WINDOW_MS = 120_000L
        private const val STALLS_TO_ACT = 3
        private const val BACK_BUFFER_MS = 30_000
        /** Seeking forward to within this of the newest moment counts as going live. */
        private const val LIVE_SNAP_MS = 8_000L
    }
}

/**
 * Live speed control that holds normal speed while the user watches behind live on purpose:
 * the default one would otherwise speed up to creep back to its target offset.
 */
@OptIn(UnstableApi::class)
private class TimeshiftAwareSpeedControl(
    private val base: LivePlaybackSpeedControl,
    private val timeshifted: () -> Boolean,
) : LivePlaybackSpeedControl by base {
    override fun getAdjustedPlaybackSpeed(liveOffsetUs: Long, bufferedDurationUs: Long): Float =
        if (timeshifted()) 1f else base.getAdjustedPlaybackSpeed(liveOffsetUs, bufferedDurationUs)
}

/**
 * Media buffers live on the Java heap, so cap them at half of what this device allows the app
 * ([maxMb] at most). Filling the heap causes GC pauses, heard as audio pops, or an out-of-memory crash.
 */
private fun bufferCapBytes(context: Context, maxMb: Int): Int {
    val heapMb = context.getSystemService(ActivityManager::class.java).memoryClass
    return (heapMb / 2).coerceAtMost(maxMb) * 1024 * 1024
}
