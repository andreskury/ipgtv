package com.andreskury.ipgtv.ui.screens

import com.andreskury.ipgtv.ui.components.Spinner
import com.andreskury.ipgtv.ui.components.AppIcons
import androidx.tv.material3.Icon
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.draw.alpha
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.Icons
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.border
import androidx.activity.compose.BackHandler
import androidx.annotation.OptIn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.ui.focus.focusProperties
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import androidx.tv.material3.Border
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import com.andreskury.ipgtv.data.Channel
import com.andreskury.ipgtv.player.PlayerState
import com.andreskury.ipgtv.data.qualityLabel
import com.andreskury.ipgtv.data.languageName
import com.andreskury.ipgtv.data.db.ProgramEntity
import com.andreskury.ipgtv.player.PlayStatus
import com.andreskury.ipgtv.ui.MainViewModel
import com.andreskury.ipgtv.ui.components.ChannelLogo
import com.andreskury.ipgtv.ui.components.Chip
import com.andreskury.ipgtv.ui.components.HealthDot
import com.andreskury.ipgtv.ui.components.ProgramProgress
import com.andreskury.ipgtv.ui.components.flagOf
import com.andreskury.ipgtv.ui.components.formatTime
import com.andreskury.ipgtv.player.SubtitleSize
import com.andreskury.ipgtv.player.SubtitleStyle
import com.andreskury.ipgtv.player.applyStyle
import com.andreskury.ipgtv.ui.theme.Palette
import com.andreskury.ipgtv.ui.theme.color
import com.andreskury.ipgtv.ui.theme.label
import kotlinx.coroutines.delay

private enum class Overlay { NONE, INFO, ACTIONS, LIST, SOURCES, AUDIO, SUBS, SUB_STYLE, SUB_SIZE, QUALITY, GUIDE }

/**
 * One row of a [PickerPanel]. A row with a [value] is a setting rather than a choice: it shows its current value and a
 * chevron instead of a radio dot, and opens a sub-list. [header] starts a new section above the row.
 */
private data class PickOption(
    val label: String,
    val detail: String?,
    val selected: Boolean,
    val value: String? = null,
    val header: String? = null,
    val onClick: () -> Unit,
)

@OptIn(UnstableApi::class)
@Composable
fun PlayerScreen(vm: MainViewModel) {
    val st by vm.player.state.collectAsState()
    val catalog by vm.catalog.collectAsState()
    val ch = st.channel?.let { catalog.all[it.id] ?: it }
    val settings by vm.settings.collectAsState()
    val subStyle = SubtitleStyle.of(settings.subtitleStyle)
    val subSize = SubtitleSize.of(settings.subtitleSize)
    var overlay by remember { mutableStateOf(Overlay.INFO) }
    var infoTick by remember { mutableIntStateOf(0) }
    var digits by remember { mutableStateOf("") }
    val rootFocus = remember { FocusRequester() }
    var nowNext by remember { mutableStateOf<List<ProgramEntity>>(emptyList()) }

    // Show the info bar briefly on every channel change.
    LaunchedEffect(st.channel?.id) {
        st.channel?.id?.let { nowNext = vm.nowNext(it) }
        if (overlay != Overlay.LIST) { overlay = Overlay.INFO; infoTick++ }
    }
    LaunchedEffect(infoTick, overlay) {
        if (overlay == Overlay.INFO) { delay(5_000); if (overlay == Overlay.INFO) overlay = Overlay.NONE }
    }
    LaunchedEffect(overlay) { if (overlay == Overlay.NONE || overlay == Overlay.INFO) runCatching { rootFocus.requestFocus() } }
    // Number entry: jump after a short pause.
    LaunchedEffect(digits) {
        if (digits.isEmpty()) return@LaunchedEffect
        delay(1_800)
        val n = digits.toIntOrNull()
        digits = ""
        catalog.lineup.getOrNull((n ?: 0) - 1)?.let { vm.play(it, catalog.lineup) }
    }

    // Guide asked for from the phone remote.
    val guideRequest = vm.guideRequest
    val guideRequestAtOpen = remember { guideRequest }
    LaunchedEffect(guideRequest) { if (guideRequest != guideRequestAtOpen) overlay = Overlay.GUIDE }

    // Back goes through the system back dispatcher (predictive back), not key events.
    BackHandler {
        when (overlay) {
            Overlay.SUB_STYLE, Overlay.SUB_SIZE -> overlay = Overlay.SUBS
            Overlay.NONE -> vm.closePlayer()
            else -> overlay = Overlay.NONE
        }
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black)
            .focusRequester(rootFocus)
            .onPreviewKeyEvent { e ->
                val k = e.key
                val isOk = k == Key.DirectionCenter || k == Key.Enter || k == Key.NumPadEnter
                val bare = overlay == Overlay.NONE || overlay == Overlay.INFO
                // Open the action bar on key *up*: opening it on key down let the same press's
                // key up "click" the newly focused button.
                if (isOk && bare) {
                    if (e.type == KeyEventType.KeyUp) overlay = Overlay.ACTIONS
                    return@onPreviewKeyEvent true
                }
                if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                // Keep focus inside the player: the screens underneath are still composed.
                if (overlay == Overlay.ACTIONS && (k == Key.DirectionUp || k == Key.DirectionDown)) return@onPreviewKeyEvent true
                if (overlay == Overlay.LIST && k == Key.DirectionRight) { overlay = Overlay.NONE; return@onPreviewKeyEvent true }
                val picker = overlay in setOf(Overlay.SOURCES, Overlay.AUDIO, Overlay.SUBS, Overlay.SUB_STYLE, Overlay.SUB_SIZE, Overlay.QUALITY)
                if (picker && (k == Key.DirectionLeft || k == Key.DirectionRight)) return@onPreviewKeyEvent true
                // Digits always work.
                val digit = when (k) {
                    Key.Zero, Key.NumPad0 -> 0; Key.One, Key.NumPad1 -> 1; Key.Two, Key.NumPad2 -> 2
                    Key.Three, Key.NumPad3 -> 3; Key.Four, Key.NumPad4 -> 4; Key.Five, Key.NumPad5 -> 5
                    Key.Six, Key.NumPad6 -> 6; Key.Seven, Key.NumPad7 -> 7; Key.Eight, Key.NumPad8 -> 8
                    Key.Nine, Key.NumPad9 -> 9; else -> null
                }
                if (digit != null) { if (digits.length < 4) digits += digit; return@onPreviewKeyEvent true }
                when (k) {
                    Key.MediaPlayPause -> { vm.player.togglePause(); true }
                    Key.MediaPlay -> { vm.player.resume(); true }
                    Key.MediaPause -> { vm.player.pause(); true }
                    Key.MediaRewind, Key.MediaSkipBackward -> { vm.player.seekBy(-SEEK_LONG_MS); true }
                    Key.MediaFastForward, Key.MediaSkipForward -> { vm.player.seekBy(SEEK_LONG_MS); true }
                    Key.ChannelUp -> { vm.player.channelStep(1); true }
                    Key.ChannelDown -> { vm.player.channelStep(-1); true }
                    Key.LastChannel -> { vm.player.previousChannel(); true }
                    Key.Guide, Key.TvDataService -> { overlay = if (overlay == Overlay.GUIDE) Overlay.NONE else Overlay.GUIDE; true }
                    else -> if (overlay == Overlay.NONE || overlay == Overlay.INFO) when {
                        k == Key.DirectionUp -> { vm.player.channelStep(-1); true }
                        k == Key.DirectionDown -> { vm.player.channelStep(1); true }
                        // Behind live (paused or rewound), ◀ ▶ move through the stream instead.
                        (k == Key.DirectionLeft || k == Key.DirectionRight) && st.timeshifted && vm.player.timeshift().canSeek -> {
                            vm.player.seekBy(if (k == Key.DirectionLeft) -SEEK_SHORT_MS else SEEK_SHORT_MS); true
                        }
                        k == Key.DirectionLeft -> { overlay = Overlay.LIST; true }
                        k == Key.DirectionRight || k == Key.Info || k == Key.Menu -> { overlay = Overlay.INFO; infoTick++; true }
                        else -> false
                    } else false
                }
            }
            .focusable(),
    ) {
        AndroidView(
            factory = { ctx ->
                PlayerView(ctx).apply {
                    useController = false
                    resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                    setShutterBackgroundColor(android.graphics.Color.BLACK)
                    setKeepContentOnPlayerReset(false)
                    player = vm.player.player
                    isFocusable = false
                    keepScreenOn = true
                }
            },
            // Hide captions while panels cover the bottom of the screen.
            update = { v ->
                v.subtitleView?.applyStyle(subStyle, subSize)
                v.subtitleView?.visibility =
                    if (overlay == Overlay.ACTIONS || overlay == Overlay.GUIDE || overlay == Overlay.INFO) android.view.View.INVISIBLE else android.view.View.VISIBLE
            },
            modifier = Modifier.fillMaxSize(),
        )

        if (st.status == PlayStatus.LOADING || st.status == PlayStatus.BUFFERING) {
            Column(Modifier.align(Alignment.Center).padding(bottom = if (st.status == PlayStatus.LOADING) 140.dp else 0.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                // Buffering: just the spinner over the picture. Tuning: there is no picture yet, so show whose it will be.
                if (st.status == PlayStatus.LOADING) {
                    ch?.let { ChannelLogo(it, Modifier.size(width = 220.dp, height = 110.dp)) }
                    Spacer(Modifier.height(20.dp))
                }
                Spinner()
                Spacer(Modifier.height(12.dp))
                st.message?.let { Text(it, color = Palette.muted, fontSize = 14.sp) }
            }
        }

        if (st.status == PlayStatus.FAILED) {
            Column(
                Modifier.align(Alignment.Center).background(Palette.surface.copy(alpha = 0.92f), RoundedCornerShape(20.dp)).padding(32.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text("Can't play this channel", fontSize = 22.sp, color = Palette.text, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(6.dp))
                Text(st.message ?: "", color = Palette.muted, fontSize = 14.sp)
                Spacer(Modifier.height(6.dp))
                Text("▲▼ change channel · OK for options", color = Palette.muted, fontSize = 14.sp)
            }
        }

        st.notice?.let { notice ->
            LaunchedEffect(notice) { kotlinx.coroutines.delay(7_000); vm.player.clearNotice() }
            Text(
                notice, fontSize = 15.sp, color = Palette.text,
                modifier = Modifier.align(Alignment.TopStart).padding(40.dp)
                    .background(Color.Black.copy(alpha = 0.6f), RoundedCornerShape(12.dp)).padding(horizontal = 16.dp, vertical = 10.dp),
            )
        }

        if (st.timeshifted && ch != null && overlay != Overlay.GUIDE) {
            TimeshiftBar(vm, st.paused, Modifier.align(Alignment.TopCenter).padding(top = 32.dp))
        }

        if (digits.isNotEmpty()) {
            Text(
                digits, fontSize = 64.sp, fontWeight = FontWeight.Bold, color = Palette.text,
                modifier = Modifier.align(Alignment.TopEnd).padding(40.dp)
                    .background(Color.Black.copy(alpha = 0.5f), RoundedCornerShape(16.dp)).padding(horizontal = 24.dp, vertical = 8.dp),
            )
        }

        AnimatedVisibility(
            visible = ch != null && (overlay == Overlay.INFO || overlay == Overlay.ACTIONS),
            enter = slideInVertically { it } + fadeIn(), exit = slideOutVertically { it } + fadeOut(),
            modifier = Modifier.align(Alignment.BottomCenter),
        ) {
            ch?.let { InfoBar(it, st, nowNext, overlay == Overlay.ACTIONS, vm, open = { o -> overlay = o }) { overlay = Overlay.NONE } }
        }

        AnimatedVisibility(
            visible = overlay == Overlay.LIST,
            enter = slideInHorizontally { -it } + fadeIn(), exit = slideOutHorizontally { -it } + fadeOut(),
        ) {
            ChannelListPanel(vm.player.zapList.ifEmpty { catalog.lineup }, ch?.id, vm) { overlay = Overlay.NONE }
        }

        AnimatedVisibility(
            visible = overlay == Overlay.GUIDE,
            enter = slideInVertically { it } + fadeIn(), exit = slideOutVertically { it } + fadeOut(),
            modifier = Modifier.align(Alignment.BottomCenter),
        ) {
            PlayerGuide(vm, ch?.id) { overlay = Overlay.NONE }
        }

        val pick: Pair<String, List<PickOption>>? = when (overlay) {
            Overlay.SOURCES -> ch?.let { c ->
                "Sources" to c.streams.mapIndexed { i, sv ->
                    val head = listOfNotNull("Source ${i + 1}", qualityLabel(sv.height), sv.languages.mapNotNull { languageName(it) }.joinToString("/").ifBlank { null })
                    val detail = listOfNotNull(
                        sv.health.label(), if (sv.qualityVerified) "quality seen on this TV" else null,
                        sv.labels.joinToString(", ").ifBlank { null },
                    ).joinToString(" · ")
                    PickOption(head.joinToString(" · "), detail, i == st.streamIndex) { vm.player.playSource(i); overlay = Overlay.NONE }
                }
            }
            Overlay.AUDIO -> "Audio" to st.audioTracks.map { t -> PickOption(t.label, null, t.selected) { vm.player.selectAudio(t); overlay = Overlay.NONE } }
            Overlay.SUBS -> "Subtitles" to (
                listOf(PickOption("Off", null, !st.subtitlesOn, header = "Track") { vm.player.selectSubtitles(null); overlay = Overlay.NONE }) +
                    st.textTracks.map { t -> PickOption(t.label, null, st.subtitlesOn && t.selected) { vm.player.selectSubtitles(t); overlay = Overlay.NONE } } +
                    PickOption("Style", subStyle.detail, false, value = subStyle.label, header = "Settings") { overlay = Overlay.SUB_STYLE } +
                    PickOption("Size", null, false, value = subSize.label) { overlay = Overlay.SUB_SIZE }
                )
            // These stay open so each choice can be seen on the video; Back returns to Subtitles.
            Overlay.SUB_STYLE -> "Subtitle style" to SubtitleStyle.entries.map { s ->
                PickOption(s.label, s.detail, s == subStyle) { vm.setSubtitleStyle(s) }
            }
            Overlay.SUB_SIZE -> "Subtitle size" to SubtitleSize.entries.map { s ->
                PickOption(s.label, null, s == subSize) { vm.setSubtitleSize(s) }
            }
            Overlay.QUALITY -> "Quality" to (
                listOf(PickOption("Auto", "Adapts to your connection", st.qualityCap == null) { vm.player.selectQuality(null); overlay = Overlay.NONE }) +
                    st.qualityOptions.map { h -> PickOption("Up to ${h}p", null, st.qualityCap == h) { vm.player.selectQuality(h); overlay = Overlay.NONE } }
                )
            else -> null
        }
        AnimatedVisibility(
            visible = pick != null,
            enter = slideInHorizontally { it } + fadeIn(), exit = slideOutHorizontally { it } + fadeOut(),
            modifier = Modifier.align(Alignment.CenterEnd),
        ) {
            pick?.let { (title, options) -> PickerPanel(title, options) }
        }
    }
}

/** Guide over the playing video: the channel keeps playing until you pick another one. */
@Composable
private fun PlayerGuide(vm: MainViewModel, currentId: String?, close: () -> Unit) {
    val catalog by vm.catalog.collectAsState()
    val settings by vm.settings.collectAsState()
    val withGuide by vm.channelsWithGuide.collectAsState()
    val channels = remember(catalog, withGuide, settings.guideHideEmpty) {
        vm.player.zapList.ifEmpty { catalog.lineup }.map { catalog.all[it.id] ?: it }
            .filter { !settings.guideHideEmpty || it.id in withGuide || it.id == currentId }
    }
    var focused by remember { mutableStateOf<Pair<Channel, ProgramEntity?>?>(null) }
    var focusId by remember { mutableStateOf(currentId?.takeIf { id -> channels.any { it.id == id } } ?: channels.firstOrNull()?.id) }

    Column(
        Modifier.fillMaxWidth().fillMaxHeight(0.64f)
            .background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.6f), Color.Black.copy(alpha = 0.9f), Color.Black.copy(alpha = 0.97f))))
            .padding(start = 48.dp, end = 32.dp, top = 36.dp)
            // Keep D-pad focus inside the overlay (the screens underneath are still composed).
            .focusProperties { onExit = { cancelFocusChange() } }
            .focusGroup(),
    ) {
        if (channels.isEmpty()) {
            Text("No channels", color = Palette.muted, fontSize = 16.sp)
            return@Column
        }
        GuideDetails(focused, Modifier.fillMaxWidth().height(84.dp),
            reminded = focused?.second?.let { p -> settings.reminders.any { it.channelId == p.channelId && it.start == p.start } } == true)
        GuideGrid(
            vm = vm,
            channels = channels,
            onFocus = { focused = it },
            onPick = { ch -> vm.play(ch, channels); close() },
            focusChannelId = focusId,
            onFocusRestored = { focusId = null },
            modifier = Modifier.fillMaxSize(),
            rowHeight = 52.dp,
        )
    }
}

private const val SEEK_SHORT_MS = 10_000L
private const val SEEK_LONG_MS = 30_000L

private fun formatOffset(ms: Long): String {
    val total = ms / 1000
    return if (total >= 3600) "%d:%02d:%02d".format(total / 3600, total / 60 % 60, total % 60) else "%d:%02d".format(total / 60, total % 60)
}

/** Shown while paused or behind live: where playback sits in the part of the stream that can be rewound. */
@Composable
private fun TimeshiftBar(vm: MainViewModel, paused: Boolean, modifier: Modifier) {
    var t by remember { mutableStateOf(vm.player.timeshift()) }
    LaunchedEffect(Unit) { while (true) { t = vm.player.timeshift(); delay(500) } }
    Column(
        modifier.width(620.dp).background(Color.Black.copy(alpha = 0.7f), RoundedCornerShape(16.dp)).padding(horizontal = 22.dp, vertical = 14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(if (paused) AppIcons.Pause else AppIcons.Rewind, null, Modifier.size(20.dp), tint = Palette.text)
            Spacer(Modifier.width(8.dp))
            Text(if (paused) "Paused" else "Behind live", fontSize = 17.sp, color = Palette.text, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.weight(1f))
            if (t.canSeek) Text("−${formatOffset(t.behindMs)}", fontSize = 17.sp, color = Palette.secondary, fontWeight = FontWeight.SemiBold)
        }
        if (t.canSeek) {
            Spacer(Modifier.height(10.dp))
            Box(Modifier.fillMaxWidth().height(6.dp).background(Palette.muted.copy(alpha = 0.35f), RoundedCornerShape(3.dp))) {
                Box(Modifier.fillMaxWidth(t.positionMs.toFloat() / t.windowMs).fillMaxHeight().background(Palette.primary, RoundedCornerShape(3.dp)))
            }
            Spacer(Modifier.height(8.dp))
            Text(
                "◀ ▶ 10 s · OK for Resume / Go live · this channel keeps ${formatOffset(t.windowMs)}",
                fontSize = 14.sp, color = Palette.muted,
            )
        } else {
            Spacer(Modifier.height(6.dp))
            Text("This stream can't be rewound. OK › Resume", fontSize = 14.sp, color = Palette.muted)
        }
    }
}

@Composable
private fun PickerPanel(title: String, options: List<PickOption>) {
    val fr = remember(title) { FocusRequester() }
    val sel = options.indexOfFirst { it.selected }.coerceAtLeast(0)
    LaunchedEffect(title) { delay(60); runCatching { fr.requestFocus() } }
    Column(
        Modifier.fillMaxHeight().width(480.dp)
            .background(Brush.horizontalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.85f), Color.Black.copy(alpha = 0.95f))))
            .padding(start = 48.dp, end = 40.dp, top = 48.dp, bottom = 32.dp),
    ) {
        Text(title, fontSize = 24.sp, fontWeight = FontWeight.SemiBold, color = Palette.text)
        Spacer(Modifier.height(16.dp))
        LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp), contentPadding = PaddingValues(bottom = 24.dp)) {
            itemsIndexed(options) { i, o ->
                o.header?.let { h ->
                    Column(Modifier.padding(top = if (i == 0) 0.dp else 14.dp, bottom = 4.dp)) {
                        Box(Modifier.fillMaxWidth().height(1.dp).background(Palette.muted.copy(alpha = 0.3f)))
                        Spacer(Modifier.height(12.dp))
                        Text(h.uppercase(), fontSize = 14.sp, fontWeight = FontWeight.Bold, color = Palette.muted, letterSpacing = 1.sp)
                    }
                }
                Surface(
                    onClick = o.onClick,
                    modifier = Modifier.fillMaxWidth().then(if (i == sel) Modifier.focusRequester(fr) else Modifier),
                    shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(10.dp)),
                    scale = ClickableSurfaceDefaults.scale(focusedScale = 1.02f),
                    colors = ClickableSurfaceDefaults.colors(
                        containerColor = if (o.selected) Palette.primary.copy(alpha = 0.25f) else Color.Transparent,
                        focusedContainerColor = Palette.surfaceHi,
                    ),
                    border = ClickableSurfaceDefaults.border(focusedBorder = Border(BorderStroke(2.dp, Palette.primary))),
                ) {
                    Row(Modifier.padding(horizontal = 14.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (o.value == null) {
                            Box(
                                Modifier.size(16.dp).border(2.dp, if (o.selected) Palette.secondary else Palette.muted, CircleShape).padding(4.dp)
                                    .background(if (o.selected) Palette.secondary else Color.Transparent, CircleShape),
                            )
                            Spacer(Modifier.width(12.dp))
                        }
                        Column(Modifier.weight(1f)) {
                            Text(o.label, fontSize = 16.sp, color = Palette.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            o.detail?.takeIf { it.isNotBlank() }?.let { Text(it, fontSize = 14.sp, color = Palette.muted, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                        }
                        o.value?.let { v ->
                            Spacer(Modifier.width(12.dp))
                            Text(v, fontSize = 15.sp, color = Palette.secondary, maxLines = 1)
                            Spacer(Modifier.width(8.dp))
                            Icon(AppIcons.Chevron, null, Modifier.size(20.dp), tint = Palette.muted)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun InfoBar(
    ch: Channel,
    st: PlayerState,
    nowNext: List<ProgramEntity>,
    actions: Boolean,
    vm: MainViewModel,
    open: (Overlay) -> Unit,
    close: () -> Unit,
) {
    val streamIndex = st.streamIndex
    val resolution = st.resolution
    val curStream = ch.streams.getOrNull(streamIndex)
    val audioNow = st.audioTracks.firstOrNull { it.selected && it.language != null }?.label
        ?: curStream?.languages?.mapNotNull { languageName(it) }?.joinToString("/")?.ifBlank { null }
    val now = nowNext.firstOrNull { it.start <= System.currentTimeMillis() }
    val next = nowNext.firstOrNull { it != now }
    val firstAction = remember { FocusRequester() }
    LaunchedEffect(actions) { if (actions) runCatching { firstAction.requestFocus() } }

    Column(
        Modifier.fillMaxWidth()
            .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.85f), Color.Black.copy(alpha = 0.95f))))
            .padding(start = 56.dp, end = 56.dp, top = 80.dp, bottom = 36.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(width = 150.dp, height = 84.dp).background(Palette.surface.copy(alpha = 0.8f), RoundedCornerShape(14.dp)), contentAlignment = Alignment.Center) {
                ChannelLogo(ch, Modifier.fillMaxSize().padding(14.dp))
            }
            Spacer(Modifier.width(24.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (ch.number > 0) { Text("${ch.number}", fontSize = 22.sp, color = Palette.secondary, fontWeight = FontWeight.Bold); Spacer(Modifier.width(12.dp)) }
                    Text(ch.name, fontSize = 28.sp, color = Palette.text, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Spacer(Modifier.height(6.dp))
                // Chips never wrap; if there are too many, the last ones are clipped instead of squeezed.
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.clipToBounds()) {
                    Chip(ch.health.label(), ch.health.color())
                    Spacer(Modifier.width(8.dp))
                    resolution?.let { Chip(it) }
                    Spacer(Modifier.width(8.dp))
                    if (ch.streams.size > 1) Chip("Source ${streamIndex + 1}/${ch.streams.size}")
                    Spacer(Modifier.width(8.dp))
                    audioNow?.let { Chip(it); Spacer(Modifier.width(8.dp)) }
                    if (st.textTracks.isNotEmpty()) { Chip(if (st.subtitlesOn) "CC on" else "CC", if (st.subtitlesOn) Palette.secondary else Palette.muted); Spacer(Modifier.width(8.dp)) }
                    ch.country?.let { Chip("${flagOf(it)} $it") }
                }
                Spacer(Modifier.height(8.dp))
                if (now != null) {
                    Text("${formatTime(now.start)} – ${formatTime(now.stop)}   ${now.title}", fontSize = 18.sp, color = Palette.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Spacer(Modifier.height(6.dp))
                    ProgramProgress(now, Modifier.width(560.dp))
                    next?.let { Spacer(Modifier.height(6.dp)); Text("Next  ${formatTime(it.start)}  ${it.title}", fontSize = 14.sp, color = Palette.muted, maxLines = 1) }
                } else {
                    Text("No guide information", fontSize = 15.sp, color = Palette.muted)
                }
            }
        }
        if (actions) {
            Spacer(Modifier.height(20.dp))
            val shift = remember(st.timeshifted, st.paused) { vm.player.timeshift() }
            val list = buildList<PlayerAction> {
                add(PlayerAction(if (st.paused) AppIcons.Play else AppIcons.Pause, if (st.paused) "Resume" else "Pause") { vm.player.togglePause(); close() })
                if (shift.canSeek) add(PlayerAction(AppIcons.Rewind, "Back 30 s") { vm.player.seekBy(-SEEK_LONG_MS) })
                if (st.timeshifted) add(PlayerAction(AppIcons.Live, "Go live") { vm.player.goLive(); close() })
                add(PlayerAction(Icons.Filled.Menu, "Channel list") { open(Overlay.LIST) })
                add(PlayerAction(AppIcons.Guide, "Guide") { open(Overlay.GUIDE) })
                if (ch.streams.size > 1) add(PlayerAction(AppIcons.Sources, "Sources (${ch.streams.size})") { open(Overlay.SOURCES) })
                if (st.qualityOptions.size > 1) add(PlayerAction(AppIcons.Quality, "Quality: ${st.qualityCap?.let { "${it}p" } ?: "Auto"}") { open(Overlay.QUALITY) })
                if (st.audioTracks.size > 1) add(PlayerAction(AppIcons.Audio, "Audio (${st.audioTracks.size})") { open(Overlay.AUDIO) })
                if (st.textTracks.isNotEmpty()) add(PlayerAction(AppIcons.Subtitles, if (st.subtitlesOn) "Subtitles: on" else "Subtitles: off") { open(Overlay.SUBS) })
                add(PlayerAction(Icons.Filled.Refresh, "Retry") { vm.player.retry() })
                add(PlayerAction(AppIcons.Previous, "Previous channel") { vm.player.previousChannel(); close() })
                add(PlayerAction(if (ch.favorite) Icons.Filled.Favorite else Icons.Filled.FavoriteBorder, if (ch.favorite) "Remove favorite" else "Add favorite") { vm.toggleFavorite(ch.id) })
                add(PlayerAction(AppIcons.Hide, "Hide channel") { vm.hide(ch.id); vm.player.channelStep(1); close() })
            }
            // Sized so that all 13 fit across a 960 dp screen.
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                list.forEachIndexed { i, a -> RoundButton(a, if (i == 0) Modifier.focusRequester(firstAction) else Modifier) }
            }
        }
    }
}

private class PlayerAction(val icon: ImageVector, val label: String, val onClick: () -> Unit)

/** A round icon button that names itself underneath while it has the focus. */
@Composable
private fun RoundButton(a: PlayerAction, modifier: Modifier) {
    var focused by remember { mutableStateOf(false) }
    Column(Modifier.width(52.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Surface(
            onClick = a.onClick,
            modifier = modifier.size(52.dp).onFocusChanged { focused = it.isFocused },
            shape = ClickableSurfaceDefaults.shape(CircleShape),
            scale = ClickableSurfaceDefaults.scale(focusedScale = 1.1f),
            colors = ClickableSurfaceDefaults.colors(
                containerColor = Color.White.copy(alpha = 0.14f), contentColor = Color.White,
                focusedContainerColor = Color.White, focusedContentColor = Color.Black,
            ),
        ) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Icon(a.icon, a.label, Modifier.size(26.dp)) }
        }
        Spacer(Modifier.height(8.dp))
        // Wider than the button: it spills over the neighbours' empty label space.
        Text(
            a.label, fontSize = 14.sp, color = Palette.text, maxLines = 1, softWrap = false,
            modifier = Modifier.wrapContentWidth(Alignment.CenterHorizontally, unbounded = true).alpha(if (focused) 1f else 0f),
        )
    }
}

@Composable
private fun ChannelListPanel(list: List<Channel>, currentId: String?, vm: MainViewModel, close: () -> Unit) {
    val start = list.indexOfFirst { it.id == currentId }.coerceAtLeast(0)
    val state = rememberLazyListState(initialFirstVisibleItemIndex = (start - 3).coerceAtLeast(0))
    val fr = remember { FocusRequester() }
    LaunchedEffect(Unit) { delay(50); runCatching { fr.requestFocus() } }
    val now by vm.nowPrograms.collectAsState()

    Box(
        Modifier.fillMaxHeight().width(460.dp)
            .background(Brush.horizontalGradient(listOf(Color.Black.copy(alpha = 0.95f), Color.Black.copy(alpha = 0.75f), Color.Transparent))),
    ) {
        LazyColumn(state = state, contentPadding = PaddingValues(start = 32.dp, end = 40.dp, top = 40.dp, bottom = 40.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            itemsIndexed(list, key = { _, c -> c.id }) { i, c ->
                Surface(
                    onClick = { vm.play(c, list); close() },
                    onLongClick = { vm.toggleFavorite(c.id) },
                    modifier = Modifier.fillMaxWidth().height(60.dp).then(if (i == start) Modifier.focusRequester(fr) else Modifier),
                    shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(10.dp)),
                    scale = ClickableSurfaceDefaults.scale(focusedScale = 1.03f),
                    colors = ClickableSurfaceDefaults.colors(
                        containerColor = if (c.id == currentId) Palette.primary.copy(alpha = 0.25f) else Color.Transparent,
                        focusedContainerColor = Palette.surfaceHi,
                    ),
                    border = ClickableSurfaceDefaults.border(focusedBorder = Border(BorderStroke(2.dp, Palette.primary))),
                ) {
                    Row(Modifier.fillMaxSize().padding(horizontal = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("${c.number.takeIf { it > 0 } ?: i + 1}", fontSize = 14.sp, color = Palette.muted, modifier = Modifier.width(34.dp))
                        ChannelLogo(c, Modifier.size(width = 54.dp, height = 34.dp))
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text(c.name, fontSize = 15.sp, color = Palette.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            now[c.id]?.let { Text(it.title, fontSize = 14.sp, color = Palette.muted, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                        }
                        HealthDot(c.health, 8)
                    }
                }
            }
        }
    }
}
