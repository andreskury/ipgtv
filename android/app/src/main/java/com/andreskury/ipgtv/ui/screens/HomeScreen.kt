package com.andreskury.ipgtv.ui.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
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
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.andreskury.ipgtv.data.Catalog
import com.andreskury.ipgtv.data.Channel
import com.andreskury.ipgtv.data.Health
import com.andreskury.ipgtv.data.db.ProgramEntity
import com.andreskury.ipgtv.ui.MainViewModel
import com.andreskury.ipgtv.ui.components.ChannelCard
import com.andreskury.ipgtv.ui.components.ChannelLogo
import com.andreskury.ipgtv.ui.components.Chip
import com.andreskury.ipgtv.ui.components.Empty
import com.andreskury.ipgtv.ui.components.ProgramProgress
import com.andreskury.ipgtv.ui.components.SectionTitle
import com.andreskury.ipgtv.ui.components.flagOf
import com.andreskury.ipgtv.ui.components.formatTime
import com.andreskury.ipgtv.ui.theme.Palette
import com.andreskury.ipgtv.ui.theme.color
import com.andreskury.ipgtv.ui.theme.label

/** [browseKey] set = row has a "See all" page; [total] = channels on that page. */
private data class HomeRow(val key: String, val title: String, val channels: List<Channel>, val browseKey: String? = null, val total: Int = channels.size)

private val CATEGORY_ORDER = listOf("news", "sports", "movies", "series", "entertainment", "general", "music", "kids", "documentary", "culture", "lifestyle", "religious")

private fun buildRows(c: Catalog, home: String, countryName: String?, categories: Map<String, String>): List<HomeRow> {
    val rows = ArrayList<HomeRow>()
    if (c.favorites.isNotEmpty()) rows += HomeRow("fav", "Favorites", c.favorites)
    if (c.autoFavorites.isNotEmpty()) rows += HomeRow("auto", "For you right now", c.autoFavorites)
    if (c.recent.isNotEmpty()) rows += HomeRow("recent", "Recently watched", c.recent)
    val homeCh = c.lineup.filter { it.country == home && !it.favorite }
    if (homeCh.isNotEmpty()) rows += HomeRow("home", "${flagOf(home)}  ${countryName ?: home}", homeCh.take(40), "country:$home", homeCh.size)
    val working = c.lineup.filter { it.health == Health.WORKING && !it.favorite }
    if (working.isNotEmpty()) rows += HomeRow("working", "Verified on this TV", working.take(60))
    val byCat = HashMap<String, MutableList<Channel>>()
    for (ch in c.lineup) if (!ch.favorite) for (cat in ch.categories) byCat.getOrPut(cat) { mutableListOf() } += ch
    val cats = byCat.keys.sortedWith(compareBy<String> { CATEGORY_ORDER.indexOf(it).let { i -> if (i < 0) 99 else i } }.thenByDescending { byCat[it]!!.size })
    for (cat in cats) {
        val list = byCat[cat]!!
        if (list.size < 4) continue
        rows += HomeRow("cat:$cat", categories[cat] ?: cat.replaceFirstChar { it.uppercase() }, list.take(40), "cat:$cat", list.size)
    }
    return rows
}

@Composable
fun HomeScreen(vm: MainViewModel) {
    val catalog by vm.catalog.collectAsState()
    val settings by vm.settings.collectAsState()
    val meta by vm.meta.collectAsState()
    val now by vm.nowPrograms.collectAsState()
    val sync by vm.syncStatus.collectAsState()
    var focused by remember { mutableStateOf<Channel?>(null) }

    if (catalog.lineup.isEmpty()) {
        Empty(
            if (sync.running) "Loading channels…" else "No channels yet",
            if (sync.running) sync.message else sync.error?.let { "Last sync failed: $it\nOpen Settings to retry." } ?: "Channels will appear after the first sync.",
        )
        return
    }

    val rows = remember(catalog, settings.homeCountry, meta) {
        buildRows(catalog, settings.homeCountry, meta.countries[settings.homeCountry]?.name, meta.categories)
    }
    val hero = focused?.let { catalog.all[it.id] } ?: rows.firstOrNull()?.channels?.firstOrNull()

    Column(Modifier.fillMaxSize()) {
        hero?.let { Hero(it, now[it.id], vm) }
        LazyColumn(
            contentPadding = PaddingValues(top = 8.dp, bottom = 48.dp),
            verticalArrangement = Arrangement.spacedBy(22.dp),
            modifier = Modifier.fillMaxSize(),
        ) {
            items(rows, key = { it.key }) { row ->
                Column {
                    SectionTitle(if (row.browseKey != null) "${row.title}  ·  ${row.total}" else row.title, Modifier.padding(start = 48.dp, bottom = 10.dp))
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 48.dp),
                        horizontalArrangement = Arrangement.spacedBy(18.dp),
                    ) {
                        items(row.channels, key = { row.key + it.id }) { ch ->
                            ChannelCard(
                                channel = ch,
                                onClick = { vm.play(ch, if (row.key == "fav") catalog.favorites else catalog.lineup) },
                                onLongClick = { vm.toggleFavorite(ch.id) },
                                onFocus = { focused = it },
                                nowTitle = now[ch.id]?.title,
                                requestFocus = vm.restoreFocusId == ch.id,
                                onFocusRestored = { vm.restoreFocusId = null },
                            )
                        }
                        row.browseKey?.let { bk -> item(key = row.key + ":all") { SeeAllCard(row.total) { vm.openBrowse(bk) } } }
                    }
                }
            }
        }
    }
}

/** Banner for the focused channel. [note] (e.g. why Discover picked it) shows above the channel name. */
@Composable
internal fun Hero(ch: Channel, nowProgram: ProgramEntity?, vm: MainViewModel, note: String? = null) {
    var next by remember(ch.id) { mutableStateOf<ProgramEntity?>(null) }
    LaunchedEffect(ch.id, nowProgram?.id) {
        next = vm.nowNext(ch.id).firstOrNull { it.start >= (nowProgram?.stop ?: System.currentTimeMillis()) }
    }
    Box(
        Modifier
            .fillMaxWidth()
            .height(240.dp)
            .background(Brush.horizontalGradient(listOf(Palette.primary.copy(alpha = 0.22f), Color.Transparent))),
    ) {
        AnimatedContent(targetState = ch, transitionSpec = { fadeIn() togetherWith fadeOut() }, label = "hero") { c ->
            Row(Modifier.fillMaxSize().padding(horizontal = 48.dp, vertical = 20.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    note?.let {
                        Text(it, fontSize = 14.sp, color = Palette.secondary, fontWeight = FontWeight.SemiBold, maxLines = 1)
                        Spacer(Modifier.height(4.dp))
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (c.number > 0) Text("${c.number}", color = Palette.secondary, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                        if (c.number > 0) Spacer(Modifier.width(12.dp))
                        Text(c.name, style = MaterialTheme.typography.displaySmall, maxLines = 1, overflow = TextOverflow.Ellipsis, color = Palette.text)
                    }
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.clipToBounds()) {
                        Chip(c.health.label(), c.health.color())
                        c.country?.let { Chip("${flagOf(it)} $it") }
                        c.bestQuality?.let { Chip(it, Palette.secondary) }
                        c.streamLanguages.mapNotNull { com.andreskury.ipgtv.data.languageName(it) }.take(3).joinToString(" / ").ifBlank { null }?.let { Chip("🔊 $it") }
                        if (c.streams.size > 1) Chip("${c.streams.size} sources")
                        if (c.favorite) Chip("Favorite", Palette.primary)
                    }
                    Spacer(Modifier.height(14.dp))
                    if (nowProgram != null) {
                        Text("NOW  ${formatTime(nowProgram.start)} – ${formatTime(nowProgram.stop)}", fontSize = 12.sp, color = Palette.secondary, fontWeight = FontWeight.SemiBold)
                        Text(nowProgram.title, fontSize = 20.sp, color = Palette.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Spacer(Modifier.height(6.dp))
                        ProgramProgress(nowProgram, Modifier.width(420.dp))
                        nowProgram.description?.let {
                            Spacer(Modifier.height(6.dp))
                            Text(it, fontSize = 13.sp, color = Palette.muted, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.width(720.dp))
                        }
                        next?.let {
                            Spacer(Modifier.height(6.dp))
                            Text("NEXT  ${formatTime(it.start)}  ${it.title}", fontSize = 13.sp, color = Palette.muted, maxLines = 1)
                        }
                    } else {
                        Text(
                            if (c.hasEpg) "No guide data loaded for this channel yet" else "No guide for this channel",
                            fontSize = 14.sp, color = Palette.muted,
                        )
                        Text("OK to watch · long-press OK to favorite", fontSize = 13.sp, color = Palette.muted.copy(alpha = 0.7f))
                    }
                }
                Box(
                    Modifier.size(width = 280.dp, height = 160.dp).clip(RoundedCornerShape(20.dp))
                        .background(Brush.linearGradient(listOf(Palette.surfaceHi, Palette.surface))),
                    contentAlignment = Alignment.Center,
                ) { ChannelLogo(c, Modifier.fillMaxSize().padding(28.dp)) }
            }
        }
    }
}
