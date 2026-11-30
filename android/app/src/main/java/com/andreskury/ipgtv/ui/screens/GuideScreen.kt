package com.andreskury.ipgtv.ui.screens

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
import com.andreskury.ipgtv.data.db.ProgramEntity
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

/**
 * Classic TV grid: channels down the left, time across the top, one cell per programme.
 * ◀ ▶ move through time (the window scrolls in 30-minute steps), ▲ ▼ move between channels,
 * OK watches the channel. A filter row on top picks favorites / all / a category.
 */
@Composable
fun GuideScreen(vm: MainViewModel) {
    val catalog by vm.catalog.collectAsState()
    val withGuide by vm.channelsWithGuide.collectAsState()
    val meta by vm.meta.collectAsState()

    val guideChannels = remember(catalog, withGuide) { catalog.lineup.filter { it.id in withGuide } }
    val filters = remember(guideChannels, meta) {
        val cats = guideChannels.flatMap { it.categories }.groupingBy { it }.eachCount().entries.sortedByDescending { it.value }.take(10)
        buildList {
            if (guideChannels.any { it.favorite }) add("fav" to "Favorites")
            add("all" to "All")
            cats.forEach { (id, _) -> add("cat:$id" to categoryName(meta, id)) }
        }
    }
    var filter by remember { mutableStateOf(if (guideChannels.any { it.favorite }) "fav" else "all") }
    val channels = remember(guideChannels, filter) {
        when {
            filter == "fav" -> guideChannels.filter { it.favorite }
            filter.startsWith("cat:") -> guideChannels.filter { filter.removePrefix("cat:") in it.categories }
            else -> guideChannels
        }
    }

    var focused by remember { mutableStateOf<Pair<Channel, ProgramEntity?>?>(null) }

    if (guideChannels.isEmpty()) {
        Empty("No guide data yet", "The guide loads from the daily data job. Add XMLTV sources from your phone (Settings → companion) or wait for the next refresh.")
        return
    }

    Column(Modifier.fillMaxSize().padding(start = 48.dp, end = 32.dp)) {
        // Filter chips
        LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(vertical = 6.dp)) {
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
        GuideDetails(focused, Modifier.fillMaxWidth().height(96.dp).padding(vertical = 8.dp))

        GuideGrid(
            vm = vm,
            channels = channels,
            onFocus = { focused = it },
            onPick = { ch -> vm.play(ch, channels) },
            // Coming back from the player: land on the channel that was playing.
            focusChannelId = vm.restoreFocusId?.takeIf { id -> channels.any { it.id == id } },
            onFocusRestored = { vm.restoreFocusId = null },
            modifier = Modifier.fillMaxSize(),
        )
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
) {
    val programs by vm.guidePrograms.collectAsState()
    val now = System.currentTimeMillis()
    val minStart = floorSlot(now) - SLOT
    var windowStart by remember { mutableLongStateOf(floorSlot(now)) }
    val windowEnd = windowStart + VISIBLE_MIN * 60_000L
    val listState = rememberLazyListState()

    LaunchedEffect(focusChannelId, channels) {
        val idx = channels.indexOfFirst { it.id == focusChannelId }
        if (idx >= 0) listState.scrollToItem((idx - 1).coerceAtLeast(0))
    }

    BoxWithConstraints(modifier) {
        val gridWidth = maxWidth - CHANNEL_COL
        val dpPerMin = gridWidth / VISIBLE_MIN
        fun x(t: Long): Dp = dpPerMin * ((t - windowStart) / 60_000f)

        Column(Modifier.fillMaxSize()) {
            // Time ruler
            Row(Modifier.fillMaxWidth().height(28.dp)) {
                Text(java.text.SimpleDateFormat("EEE d MMM", java.util.Locale.getDefault()).format(java.util.Date(windowStart)), fontSize = 13.sp, color = Palette.muted, modifier = Modifier.width(CHANNEL_COL))
                Box(Modifier.width(gridWidth).fillMaxHeight().clipToBounds()) {
                    var t = windowStart
                    while (t < windowEnd) {
                        Text(formatTime(t), fontSize = 13.sp, color = Palette.muted, modifier = Modifier.offset(x = x(t) + 6.dp))
                        t += SLOT
                    }
                    if (now in windowStart..windowEnd) {
                        Box(Modifier.offset(x = x(now)).width(2.dp).fillMaxHeight().background(Palette.secondary))
                    }
                }
            }
            if (channels.isEmpty()) {
                Text("No channels with guide data in this filter.", color = Palette.muted, modifier = Modifier.padding(top = 24.dp))
            }
            LazyColumn(Modifier.fillMaxSize(), state = listState, contentPadding = PaddingValues(bottom = 48.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                items(channels, key = { it.id }) { ch ->
                    val rowFocus = remember { FocusRequester() }
                    if (ch.id == focusChannelId) {
                        LaunchedEffect(Unit) { delay(80); runCatching { rowFocus.requestFocus() }; onFocusRestored() }
                    }
                    Row(Modifier.fillMaxWidth().height(rowHeight)) {
                        ChannelHeader(ch, Modifier.width(CHANNEL_COL).fillMaxHeight())
                        Box(Modifier.width(gridWidth).fillMaxHeight().clipToBounds()) {
                            val list = programs[ch.id].orEmpty().filter { it.stop > windowStart && it.start < windowEnd }
                            // The cell to focus when jumping to this row: on now, else the first visible.
                            val target = list.firstOrNull { it.start <= now && it.stop > now } ?: list.firstOrNull()
                            if (list.isEmpty()) {
                                Cell(
                                    title = "No information", time = null, live = false, past = false,
                                    modifier = Modifier.fillMaxSize().focusRequester(rowFocus),
                                    onFocus = { onFocus(ch to null) },
                                    onClick = { onPick(ch) },
                                    onEdge = { dir -> if (dir > 0) windowStart += SLOT else if (windowStart > minStart) windowStart -= SLOT; true },
                                )
                            }
                            list.forEach { p ->
                                val start = maxOf(p.start, windowStart)
                                val end = minOf(p.stop, windowEnd)
                                val live = p.start <= now && p.stop > now
                                Cell(
                                    title = p.title,
                                    time = "${formatTime(p.start)}–${formatTime(p.stop)}",
                                    live = live,
                                    past = p.stop <= now,
                                    modifier = Modifier.offset(x = x(start)).width((x(end) - x(start) - 3.dp).coerceAtLeast(8.dp)).fillMaxHeight()
                                        .then(if (p == target) Modifier.focusRequester(rowFocus) else Modifier),
                                    onFocus = { onFocus(ch to p) },
                                    onClick = { onPick(ch) },
                                    onEdge = { dir ->
                                        // Scroll time when moving past the visible window's edge.
                                        when {
                                            dir > 0 && p.stop >= windowEnd -> { windowStart += SLOT; true }
                                            dir < 0 && p.start <= windowStart && windowStart > minStart -> { windowStart -= SLOT; true }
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
        Text("${ch.number}", color = Palette.muted, fontSize = 11.sp, modifier = Modifier.width(34.dp))
        ChannelLogo(ch, Modifier.size(width = 52.dp, height = 34.dp))
        Spacer(Modifier.width(8.dp))
        Text(ch.name, fontSize = 13.sp, color = Palette.text, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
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
    onFocus: () -> Unit,
    onClick: () -> Unit,
    /** dir = +1 right, -1 left; return true when the window scrolled (consumes the key). */
    onEdge: (Int) -> Boolean,
) {
    Surface(
        onClick = onClick,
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
        Column(Modifier.fillMaxSize().padding(horizontal = 10.dp, vertical = 6.dp), verticalArrangement = Arrangement.Center) {
            Text(title, fontSize = 14.sp, color = if (past) Palette.muted else Palette.text, fontWeight = if (live) FontWeight.SemiBold else FontWeight.Normal, maxLines = 1, overflow = TextOverflow.Ellipsis)
            time?.let { Text(it, fontSize = 11.sp, color = Palette.muted, maxLines = 1) }
        }
    }
}

@Composable
fun GuideDetails(sel: Pair<Channel, ProgramEntity?>?, modifier: Modifier) {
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
                        p.start > now -> "Starts in ${(p.start - now) / 60_000} min"
                        else -> "Ended"
                    },
                ).joinToString("  ·  "),
                fontSize = 13.sp, color = Palette.secondary, maxLines = 1,
            )
        }
        if (p != null && p.start <= now && p.stop > now) { Spacer(Modifier.height(4.dp)); ProgramProgress(p, Modifier.width(360.dp)) }
        Text(p?.description ?: p?.subtitle ?: "", fontSize = 13.sp, color = Palette.muted, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp))
    }
}
