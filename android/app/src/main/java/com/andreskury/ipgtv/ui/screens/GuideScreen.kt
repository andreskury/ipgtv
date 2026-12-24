package com.andreskury.ipgtv.ui.screens

import androidx.tv.material3.Icon
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.Icons
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import kotlinx.coroutines.delay
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Border
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import com.andreskury.ipgtv.data.Channel
import com.andreskury.ipgtv.data.channelFilters
import com.andreskury.ipgtv.data.filterBy
import com.andreskury.ipgtv.data.db.ProgramEntity
import com.andreskury.ipgtv.ui.GUIDE_AHEAD_H
import com.andreskury.ipgtv.ui.MainViewModel
import com.andreskury.ipgtv.ui.components.ChannelLogo
import com.andreskury.ipgtv.ui.components.Empty
import com.andreskury.ipgtv.ui.components.HealthDot
import com.andreskury.ipgtv.ui.components.ProgramProgress
import com.andreskury.ipgtv.ui.components.formatTime
import com.andreskury.ipgtv.ui.theme.Palette

private const val SLOT = 30 * 60_000L          // grid step
private const val VISIBLE_MIN = 150             // minutes visible at once
private val ROW_H = 60.dp
private val CHANNEL_COL = 230.dp

private fun floorSlot(t: Long) = t - t % SLOT

/** The visible time window of a [GuideGrid]. Hoisted so the time chips above the grid can move it. */
@Stable
class GuideWindow {
    var start by mutableLongStateOf(floorSlot(System.currentTimeMillis()))
        private set
    /** Set when a jump should pull focus back onto the focused channel's row. */
    var refocus by mutableStateOf(false)

    fun jumpTo(t: Long, refocus: Boolean = false) {
        val now = System.currentTimeMillis()
        val min = floorSlot(now) - SLOT
        val max = floorSlot(now) + GUIDE_AHEAD_H * 3_600_000L - VISIBLE_MIN * 60_000L
        start = floorSlot(t).coerceIn(min, max)
        this.refocus = refocus
    }
}

/** Today at [hour]:00 local time, or tomorrow's if [nextDay]. */
private fun atHour(hour: Int, nextDay: Boolean = false): Long = java.util.Calendar.getInstance().apply {
    if (nextDay) add(java.util.Calendar.DAY_OF_YEAR, 1)
    set(java.util.Calendar.HOUR_OF_DAY, hour); set(java.util.Calendar.MINUTE, 0); set(java.util.Calendar.SECOND, 0); set(java.util.Calendar.MILLISECOND, 0)
}.timeInMillis

/**
 * Classic TV grid: channels down the left, time across the top, one cell per programme.
 * ◀ ▶ move through time (the window scrolls in 30-minute steps; hold to move an hour at a time,
 * ⏩ ⏪ jump 3 hours), ▲ ▼ move between channels, OK watches the channel, holding OK on a future
 * programme sets a reminder. The chip row on top jumps in time, hides channels without guide
 * data, and picks favorites / all / a category.
 */
@Composable
fun GuideScreen(vm: MainViewModel) {
    val catalog by vm.catalog.collectAsState()
    val meta by vm.meta.collectAsState()
    val settings by vm.settings.collectAsState()
    val withGuide by vm.channelsWithGuide.collectAsState()

    // Every channel gets a row (empty when it has no guide data), unless the user hides those.
    val guideChannels = remember(catalog, withGuide, settings.guideHideEmpty) {
        if (settings.guideHideEmpty) catalog.lineup.filter { it.id in withGuide } else catalog.lineup
    }
    val window = remember { GuideWindow() }
    val filters = remember(guideChannels, meta) { channelFilters(guideChannels, meta.categories) }
    var filter by remember { mutableStateOf(if (guideChannels.any { it.favorite }) "fav" else "all") }
    val channels = remember(guideChannels, filter) { guideChannels.filterBy(filter) }

    var focused by remember { mutableStateOf<Pair<Channel, ProgramEntity?>?>(null) }

    if (guideChannels.isEmpty()) {
        Empty("No channels yet", "Channels load from the daily data job. Wait for the next refresh or check your sources from your phone (Settings → companion).")
        return
    }

    Column(Modifier.fillMaxSize().padding(start = 48.dp, end = 32.dp)) {
        // Time jumps, the hide-empty toggle, then filter chips
        val now = System.currentTimeMillis()
        val jumps = buildList {
            add("Now" to now)
            if (now < atHour(20)) add("Tonight 20:00" to atHour(20))
            add("Tomorrow 08:00" to atHour(8, nextDay = true))
            add("Tomorrow 20:00" to atHour(20, nextDay = true))
        }
        LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(vertical = 6.dp)) {
            items(jumps, key = { "t:" + it.first }) { (label, t) ->
                Chip(label, selected = false, onClick = { window.jumpTo(t) })
            }
            item(key = "hide") {
                Chip("Hide empty", selected = settings.guideHideEmpty, onClick = { vm.toggleGuideHideEmpty() })
            }
            items(filters, key = { it.first }) { (key, label) ->
                val sel = key == filter
                Surface(
                    onClick = { filter = key },
                    modifier = Modifier.onFocusChanged { if (it.isFocused) filter = key },
                    shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(50)),
                    colors = ClickableSurfaceDefaults.colors(
                        containerColor = if (sel) Palette.primary.copy(alpha = 0.35f) else Palette.surface,
                        focusedContainerColor = Palette.primary,
                    ),
                ) { Text(label, fontSize = 14.sp, color = Palette.text, modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) }
            }
        }

        // Details of the focused programme
        val reminders = settings.reminders
        GuideDetails(focused, Modifier.fillMaxWidth().height(100.dp).padding(vertical = 6.dp),
            reminded = focused?.second?.let { p -> reminders.any { it.channelId == p.channelId && it.start == p.start } } == true)

        GuideGrid(
            vm = vm,
            channels = channels,
            onFocus = { focused = it },
            onPick = { ch -> vm.play(ch, channels) },
            // Coming back from the player: land on the channel that was playing.
            focusChannelId = vm.restoreFocusId?.takeIf { id -> channels.any { it.id == id } },
            onFocusRestored = { vm.restoreFocusId = null },
            modifier = Modifier.fillMaxSize(),
            window = window,
        )
    }
}

@Composable
private fun Chip(label: String, selected: Boolean, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(50)),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = if (selected) Palette.primary.copy(alpha = 0.35f) else Palette.surface,
            focusedContainerColor = Palette.primary,
        ),
    ) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            if (selected) { Icon(Icons.Filled.Check, null, Modifier.size(16.dp), tint = Palette.text); Spacer(Modifier.width(6.dp)) }
            Text(label, fontSize = 14.sp, color = Palette.text, maxLines = 1, softWrap = false)
        }
    }
}

/**
 * The grid itself, shared by the Guide tab and the in-player guide overlay.
 * [focusChannelId]: scroll to that channel and focus what's on now.
 */
@Composable
fun GuideGrid(
    vm: MainViewModel,
    channels: List<Channel>,
    onFocus: (Pair<Channel, ProgramEntity?>) -> Unit,
    onPick: (Channel) -> Unit,
    focusChannelId: String?,
    onFocusRestored: () -> Unit,
    modifier: Modifier = Modifier,
    rowHeight: Dp = ROW_H,
    window: GuideWindow = remember { GuideWindow() },
) {
    val programs by vm.guidePrograms.collectAsState()
    val reminders by vm.settings.collectAsState()
    val reminded = remember(reminders.reminders) { reminders.reminders.mapTo(HashSet()) { it.channelId to it.start } }
    val now = System.currentTimeMillis()
    val windowStart = window.start
    val windowEnd = windowStart + VISIBLE_MIN * 60_000L
    val listState = rememberLazyListState()
    // Row that had focus, so a time jump can put focus back on it.
    var focusedRowId by remember { mutableStateOf<String?>(null) }
    fun step(minutes: Int) = window.jumpTo(windowStart + minutes * 60_000L, refocus = minutes != 30 && minutes != -30)

    LaunchedEffect(focusChannelId, channels) {
        val idx = channels.indexOfFirst { it.id == focusChannelId }
        if (idx >= 0) listState.scrollToItem((idx - 1).coerceAtLeast(0))
    }

    BoxWithConstraints(modifier.onPreviewKeyEvent { e ->
        // Seen before the focused cell: fast time travel. A single ◀ ▶ press still goes to the cell.
        if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
        val repeat = e.nativeKeyEvent.repeatCount
        when (e.key) {
            Key.MediaFastForward -> { step(180); true }
            Key.MediaRewind -> { step(-180); true }
            Key.DirectionRight -> if (repeat > 0) { if (repeat % 4 == 0) step(60); true } else false
            Key.DirectionLeft -> if (repeat > 0) { if (repeat % 4 == 0) step(-60); true } else false
            else -> false
        }
    }) {
        val gridWidth = maxWidth - CHANNEL_COL
        val dpPerMin = gridWidth / VISIBLE_MIN
        fun x(t: Long): Dp = dpPerMin * ((t - windowStart) / 60_000f)

        Column(Modifier.fillMaxSize()) {
            // Time ruler
            Row(Modifier.fillMaxWidth().height(28.dp)) {
                Text(java.text.SimpleDateFormat("EEE d MMM", java.util.Locale.getDefault()).format(java.util.Date(windowStart)), fontSize = 14.sp, color = Palette.muted, modifier = Modifier.width(CHANNEL_COL))
                Box(Modifier.width(gridWidth).fillMaxHeight().clipToBounds()) {
                    var t = windowStart
                    while (t < windowEnd) {
                        Text(formatTime(t), fontSize = 14.sp, color = Palette.muted, modifier = Modifier.offset(x = x(t) + 6.dp))
                        t += SLOT
                    }
                    if (now in windowStart..windowEnd) {
                        Box(Modifier.offset(x = x(now)).width(2.dp).fillMaxHeight().background(Palette.secondary))
                    }
                }
            }
            if (channels.isEmpty()) {
                Text("No channels in this filter.", color = Palette.muted, modifier = Modifier.padding(top = 24.dp))
            }
            LazyColumn(Modifier.fillMaxSize(), state = listState, contentPadding = PaddingValues(bottom = 48.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                items(channels, key = { it.id }) { ch ->
                    val rowFocus = remember { FocusRequester() }
                    if (ch.id == focusChannelId) {
                        LaunchedEffect(Unit) { delay(80); runCatching { rowFocus.requestFocus() }; onFocusRestored() }
                    }
                    if (window.refocus && ch.id == focusedRowId) {
                        LaunchedEffect(windowStart) { delay(50); runCatching { rowFocus.requestFocus() }; window.refocus = false }
                    }
                    val focusCell = { p: ProgramEntity? -> focusedRowId = ch.id; onFocus(ch to p) }
                    Row(Modifier.fillMaxWidth().height(rowHeight)) {
                        ChannelHeader(ch, Modifier.width(CHANNEL_COL).fillMaxHeight())
                        Box(Modifier.width(gridWidth).fillMaxHeight().clipToBounds()) {
                            val list = programs[ch.id].orEmpty().filter { it.stop > windowStart && it.start < windowEnd }
                            // The cell to focus when jumping to this row: on now, else the first visible.
                            val target = list.firstOrNull { it.start <= now && it.stop > now } ?: list.firstOrNull()
                            if (list.isEmpty()) {
                                Cell(
                                    title = "", time = null, live = false, past = false,
                                    modifier = Modifier.fillMaxSize().focusRequester(rowFocus),
                                    onFocus = { focusCell(null) },
                                    onClick = { onPick(ch) },
                                    onEdge = { dir -> step(30 * dir); true },
                                )
                            }
                            list.forEach { p ->
                                val start = maxOf(p.start, windowStart)
                                val end = minOf(p.stop, windowEnd)
                                val live = p.start <= now && p.stop > now
                                val future = p.start > now
                                Cell(
                                    title = p.title,
                                    reminder = (p.channelId to p.start) in reminded,
                                    time = "${formatTime(p.start)}–${formatTime(p.stop)}",
                                    live = live,
                                    past = p.stop <= now,
                                    modifier = Modifier.offset(x = x(start)).width((x(end) - x(start) - 3.dp).coerceAtLeast(8.dp)).fillMaxHeight()
                                        .then(if (p == target) Modifier.focusRequester(rowFocus) else Modifier),
                                    onFocus = { focusCell(p) },
                                    onClick = { onPick(ch) },
                                    onLongClick = if (future) ({ vm.toggleReminder(p) }) else null,
                                    onEdge = { dir ->
                                        // Scroll time when moving past the visible window's edge.
                                        when {
                                            dir > 0 && p.stop >= windowEnd -> { step(30); true }
                                            dir < 0 && p.start <= windowStart -> { step(-30); true }
                                            else -> false
                                        }
                                    },
                                )
                            }
                            if (now in windowStart..windowEnd) {
                                Box(Modifier.offset(x = x(now)).width(2.dp).fillMaxHeight().background(Palette.secondary.copy(alpha = 0.7f)))
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ChannelHeader(ch: Channel, modifier: Modifier) {
    Row(modifier.padding(end = 8.dp).background(Palette.surface, RoundedCornerShape(10.dp)).padding(horizontal = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("${ch.number}", color = Palette.muted, fontSize = 14.sp, modifier = Modifier.width(34.dp))
        ChannelLogo(ch, Modifier.size(width = 52.dp, height = 34.dp))
        Spacer(Modifier.width(8.dp))
        Text(ch.name, fontSize = 14.sp, color = Palette.text, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        HealthDot(ch.health, 7)
    }
}

@Composable
private fun Cell(
    title: String,
    time: String?,
    live: Boolean,
    past: Boolean,
    modifier: Modifier,
    reminder: Boolean = false,
    onFocus: () -> Unit,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null,
    /** dir = +1 right, -1 left; return true when the window scrolled (consumes the key). */
    onEdge: (Int) -> Boolean,
) {
    Surface(
        onClick = onClick,
        onLongClick = onLongClick,
        modifier = modifier
            .onFocusChanged { if (it.isFocused) onFocus() }
            .onPreviewKeyEvent { e ->
                if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                when (e.key) {
                    Key.DirectionRight -> onEdge(1)
                    Key.DirectionLeft -> onEdge(-1)
                    else -> false
                }
            },
        shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(8.dp)),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1f),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = when {
                live -> Palette.primary.copy(alpha = 0.22f)
                past -> Palette.surface.copy(alpha = 0.5f)
                else -> Palette.surface
            },
            focusedContainerColor = Palette.surfaceHi,
        ),
        border = ClickableSurfaceDefaults.border(focusedBorder = Border(BorderStroke(2.dp, Palette.secondary))),
    ) {
        Column(Modifier.fillMaxSize().padding(horizontal = 10.dp, vertical = 4.dp), verticalArrangement = Arrangement.Center) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (reminder) { Icon(Icons.Filled.Notifications, "Reminder set", Modifier.size(14.dp), tint = Palette.secondary); Spacer(Modifier.width(4.dp)) }
                Text(title, fontSize = 14.sp, color = if (past) Palette.muted else Palette.text, fontWeight = if (live) FontWeight.SemiBold else FontWeight.Normal, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            time?.let { Text(it, fontSize = 14.sp, color = Palette.muted, maxLines = 1) }
        }
    }
}

@Composable
fun GuideDetails(sel: Pair<Channel, ProgramEntity?>?, modifier: Modifier, reminded: Boolean = false) {
    Column(modifier) {
        if (sel == null) {
            Text("Move down into the grid · ◀ ▶ time · ▲ ▼ channels · OK to watch", color = Palette.muted, fontSize = 14.sp)
            return@Column
        }
        val (ch, p) = sel
        val now = System.currentTimeMillis()
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(p?.title ?: ch.name, fontSize = 22.sp, fontWeight = FontWeight.SemiBold, color = Palette.text, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
            Spacer(Modifier.width(14.dp))
            Text(
                listOfNotNull(
                    ch.name,
                    p?.let { "${formatTime(it.start)}–${formatTime(it.stop)}" },
                    p?.category,
                    when {
                        p == null -> null
                        p.start <= now && p.stop > now -> "On now · OK to watch"
                        p.start > now -> startsIn(p.start - now) + if (reminded) " · reminder set · hold OK to cancel" else " · hold OK for a reminder"
                        else -> "Ended"
                    },
                ).joinToString("  ·  "),
                fontSize = 14.sp, color = Palette.secondary, maxLines = 1,
            )
        }
        if (p != null && p.start <= now && p.stop > now) { Spacer(Modifier.height(4.dp)); ProgramProgress(p, Modifier.width(360.dp)) }
        Text(p?.description ?: p?.subtitle ?: "", fontSize = 14.sp, color = Palette.muted, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp))
    }
}

private fun startsIn(ms: Long): String {
    val min = ms / 60_000
    return if (min < 60) "Starts in $min min" else "Starts in ${min / 60} h ${min % 60} min"
}
