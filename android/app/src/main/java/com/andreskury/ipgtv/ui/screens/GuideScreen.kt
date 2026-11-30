package com.andreskury.ipgtv.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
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
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val dayFmt = SimpleDateFormat("EEE d", Locale.getDefault())

@Composable
fun GuideScreen(vm: MainViewModel) {
    val catalog by vm.catalog.collectAsState()
    val withGuide by vm.channelsWithGuide.collectAsState()
    val now by vm.nowPrograms.collectAsState()
    val channels = remember(catalog, withGuide) { catalog.lineup.filter { it.id in withGuide } }
    var focused by remember { mutableStateOf<Channel?>(null) }

    if (channels.isEmpty()) {
        Empty("No guide data yet", "The guide loads from the daily data job. Add XMLTV sources from your phone (Settings → companion) or wait for the next refresh.")
        return
    }

    Row(Modifier.fillMaxSize().padding(start = 48.dp, end = 32.dp, top = 8.dp)) {
        LazyColumn(
            Modifier.width(420.dp).fillMaxHeight(),
            contentPadding = PaddingValues(vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(channels, key = { it.id }) { ch ->
                val p = now[ch.id]
                Surface(
                    onClick = { vm.play(ch, channels) },
                    onLongClick = { vm.toggleFavorite(ch.id) },
                    modifier = Modifier.fillMaxWidth().height(72.dp).onFocusChanged { if (it.isFocused) focused = ch },
                    shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(12.dp)),
                    scale = ClickableSurfaceDefaults.scale(focusedScale = 1.03f),
                    colors = ClickableSurfaceDefaults.colors(containerColor = Palette.surface, focusedContainerColor = Palette.surfaceHi),
                    border = ClickableSurfaceDefaults.border(focusedBorder = Border(BorderStroke(2.dp, Palette.primary))),
                ) {
                    Row(Modifier.fillMaxSize().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("${ch.number}", color = Palette.muted, fontSize = 12.sp, modifier = Modifier.width(36.dp))
                        ChannelLogo(ch, Modifier.size(width = 64.dp, height = 40.dp))
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(ch.name, fontSize = 15.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis, color = Palette.text)
                            Text(p?.title ?: "—", fontSize = 12.sp, color = Palette.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            if (p != null) { Spacer(Modifier.height(4.dp)); ProgramProgress(p, Modifier.fillMaxWidth()) }
                        }
                        Spacer(Modifier.width(10.dp))
                        HealthDot(ch.health)
                    }
                }
            }
        }
        Spacer(Modifier.width(28.dp))
        Box(Modifier.weight(1f).fillMaxHeight()) {
            (focused ?: channels.first()).let { Schedule(it, vm) }
        }
    }
}

@Composable
private fun Schedule(ch: Channel, vm: MainViewModel) {
    val programs by remember(ch.id) { vm.programsFor(ch.id) }.collectAsState(initial = emptyList())
    val listState = rememberLazyListState()
    val nowMs = System.currentTimeMillis()
    val currentIdx = programs.indexOfFirst { it.stop > nowMs }
    LaunchedEffect(ch.id, currentIdx) { if (currentIdx > 0) listState.scrollToItem(currentIdx) }

    Column(Modifier.fillMaxSize().padding(top = 12.dp)) {
        Text(ch.name, fontSize = 26.sp, fontWeight = FontWeight.SemiBold, color = Palette.text)
        Spacer(Modifier.height(12.dp))
        LazyColumn(state = listState, verticalArrangement = Arrangement.spacedBy(6.dp), contentPadding = PaddingValues(bottom = 48.dp)) {
            val rows = programs.mapIndexed { i, p ->
                val day = dayFmt.format(Date(p.start))
                p to day.takeIf { i == 0 || dayFmt.format(Date(programs[i - 1].start)) != it }
            }
            items(rows, key = { it.first.id }) { (p, header) ->
                ProgramRow(p, live = p.start <= nowMs && p.stop > nowMs, dayHeader = header)
            }
        }
    }
}

@Composable
private fun ProgramRow(p: ProgramEntity, live: Boolean, dayHeader: String?) {
    Column {
        if (dayHeader != null) Text(dayHeader.uppercase(), fontSize = 11.sp, color = Palette.secondary, modifier = Modifier.padding(top = 8.dp, bottom = 4.dp))
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
                .background(if (live) Palette.primary.copy(alpha = 0.18f) else Palette.surface.copy(alpha = 0.6f))
                .padding(horizontal = 14.dp, vertical = 10.dp),
        ) {
            Text("${formatTime(p.start)}", fontSize = 14.sp, color = if (live) Palette.secondary else Palette.muted, modifier = Modifier.width(64.dp))
            Column(Modifier.weight(1f)) {
                Text(p.title, fontSize = 15.sp, fontWeight = if (live) FontWeight.SemiBold else FontWeight.Normal, color = Palette.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                val sub = listOfNotNull(p.subtitle, p.category).joinToString(" · ")
                if (sub.isNotBlank()) Text(sub, fontSize = 12.sp, color = Palette.muted, maxLines = 1)
                if (live) {
                    p.description?.let { Text(it, fontSize = 12.sp, color = Palette.muted, maxLines = 3, overflow = TextOverflow.Ellipsis) }
                    Spacer(Modifier.height(6.dp)); ProgramProgress(p, Modifier.fillMaxWidth())
                }
            }
        }
    }
}
