package com.andreskury.ipgtv.ui.screens

import com.andreskury.ipgtv.ui.components.programFraction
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Border
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import com.andreskury.ipgtv.data.Channel
import com.andreskury.ipgtv.data.sync.CatalogMeta
import com.andreskury.ipgtv.ui.MainViewModel
import com.andreskury.ipgtv.ui.components.ChannelCard
import com.andreskury.ipgtv.ui.components.Empty
import com.andreskury.ipgtv.ui.components.SectionTitle
import com.andreskury.ipgtv.ui.components.flagOf
import com.andreskury.ipgtv.ui.theme.Palette
import kotlinx.coroutines.delay

/** Browse keys: "cat:<categoryId>" or "country:<code>". */
fun categoryName(meta: CatalogMeta, id: String) = meta.categories[id] ?: id.replaceFirstChar { it.uppercase() }
fun countryName(meta: CatalogMeta, code: String) = meta.countries[code]?.name ?: code

fun browseTitle(meta: CatalogMeta, key: String): String = when {
    key.startsWith("cat:") -> categoryName(meta, key.removePrefix("cat:"))
    key.startsWith("country:") -> key.removePrefix("country:").let { "${flagOf(it)}  ${countryName(meta, it)}" }
    else -> key
}

// ----------------------------------------------------------------------------- Browse tab

@Composable
fun BrowseScreen(vm: MainViewModel) {
    val catalog by vm.catalog.collectAsState()
    val meta by vm.meta.collectAsState()
    val settings by vm.settings.collectAsState()

    val cats = remember(catalog) {
        catalog.lineup.flatMap { it.categories }.groupingBy { it }.eachCount().entries.sortedByDescending { it.value }
    }
    val countries = remember(catalog, settings.homeCountry) {
        catalog.lineup.mapNotNull { it.country }.groupingBy { it }.eachCount().entries
            .sortedWith(compareBy<Map.Entry<String, Int>> { if (it.key == settings.homeCountry) 0 else 1 }.thenByDescending { it.value })
    }
    if (catalog.lineup.isEmpty()) { Empty("No channels yet", "Channels appear after the first sync."); return }

    LazyVerticalGrid(
        columns = GridCells.Adaptive(220.dp),
        contentPadding = PaddingValues(start = 48.dp, end = 48.dp, top = 8.dp, bottom = 48.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
        modifier = Modifier.fillMaxSize(),
    ) {
        item(span = { GridItemSpan(maxLineSpan) }) { SectionTitle("Categories · ${catalog.lineup.size} channels") }
        items(cats, key = { "c" + it.key }) { (id, n) ->
            BrowseTile(categoryName(meta, id), "$n channels") { vm.openBrowse("cat:$id") }
        }
        item(span = { GridItemSpan(maxLineSpan) }) { SectionTitle("Countries", Modifier.padding(top = 12.dp)) }
        items(countries, key = { "k" + it.key }) { (code, n) ->
            BrowseTile("${flagOf(code)}  ${countryName(meta, code)}", "$n channels") { vm.openBrowse("country:$code") }
        }
    }
}

@Composable
private fun BrowseTile(title: String, subtitle: String, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth().height(96.dp),
        shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(16.dp)),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.06f),
        colors = ClickableSurfaceDefaults.colors(containerColor = Palette.surface, focusedContainerColor = Palette.surfaceHi),
        border = ClickableSurfaceDefaults.border(
            focusedBorder = Border(BorderStroke(3.dp, Brush.linearGradient(listOf(Palette.primary, Palette.secondary)))),
        ),
    ) {
        Column(Modifier.fillMaxSize().padding(horizontal = 20.dp), verticalArrangement = Arrangement.Center) {
            Text(title, fontSize = 18.sp, fontWeight = FontWeight.SemiBold, color = Palette.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(subtitle, fontSize = 14.sp, color = Palette.muted)
        }
    }
}

/** Last tile of a Home row. */
@Composable
fun SeeAllCard(total: Int, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        modifier = Modifier.width(196.dp).height(112.dp),
        shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(14.dp)),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.08f),
        colors = ClickableSurfaceDefaults.colors(containerColor = Palette.surface, focusedContainerColor = Palette.primary),
    ) {
        Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
            Text("See all", fontSize = 18.sp, fontWeight = FontWeight.SemiBold, color = Palette.text)
            Text("$total channels ›", fontSize = 14.sp, color = Palette.text.copy(alpha = 0.75f))
        }
    }
}

// ----------------------------------------------------------------------------- Category / country page

private data class Group(val key: String, val title: String, val channels: List<Channel>)

@Composable
fun BrowsePage(vm: MainViewModel, key: String) {
    val catalog by vm.catalog.collectAsState()
    val meta by vm.meta.collectAsState()
    val settings by vm.settings.collectAsState()
    val now by vm.nowPrograms.collectAsState()

    val groups = remember(catalog, meta, key, settings.homeCountry) {
        val home = settings.homeCountry
        if (key.startsWith("cat:")) {
            val cat = key.removePrefix("cat:")
            val all = catalog.lineup.filter { cat in it.categories }
            // Sub-groups by country: home country first, then biggest.
            val byCountry = all.groupBy { it.country ?: "??" }.entries
                .sortedWith(compareBy<Map.Entry<String, List<Channel>>> { if (it.key == home) 0 else 1 }.thenByDescending { it.value.size })
                .map { (c, list) -> Group(c, if (c == "??") "Other" else "${flagOf(c)}  ${countryName(meta, c)}", list) }
            listOf(Group("all", "All", all)) + byCountry
        } else {
            val code = key.removePrefix("country:")
            val all = catalog.lineup.filter { it.country == code }
            // Sub-groups by category.
            val byCat = all.flatMap { ch -> ch.categories.ifEmpty { listOf("other") }.map { it to ch } }
                .groupBy({ it.first }, { it.second }).entries.sortedByDescending { it.value.size }
                .map { (c, list) -> Group(c, categoryName(meta, c), list) }
            listOf(Group("all", "All", all)) + byCat
        }
    }
    var selected by remember(key) { mutableStateOf("all") }
    val group = groups.firstOrNull { it.key == selected } ?: groups.first()
    val firstFocus = remember { FocusRequester() }
    LaunchedEffect(key) { delay(100); runCatching { firstFocus.requestFocus() } }
    val gridState = rememberLazyGridState()
    LaunchedEffect(selected) { gridState.scrollToItem(0) }

    Column(Modifier.fillMaxSize().background(Palette.bg)) {
        Row(Modifier.padding(start = 48.dp, top = 28.dp, bottom = 12.dp), verticalAlignment = Alignment.Bottom) {
            Text(browseTitle(meta, key), style = MaterialTheme.typography.headlineMedium, color = Palette.text)
            Spacer(Modifier.width(16.dp))
            Text("${groups.first().channels.size} channels · Back to return", color = Palette.muted, fontSize = 14.sp)
        }
        if (groups.first().channels.isEmpty()) { Empty("Nothing here", "No channels in your lineup match. Try the Show everything filter in Settings."); return@Column }
        Row(Modifier.fillMaxSize()) {
            LazyColumn(
                Modifier.width(300.dp).fillMaxHeight(),
                contentPadding = PaddingValues(start = 40.dp, end = 12.dp, bottom = 48.dp, top = 4.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                items(groups, key = { it.key }) { g ->
                    val isSel = g.key == group.key
                    Surface(
                        onClick = { selected = g.key },
                        modifier = Modifier.fillMaxWidth().height(48.dp)
                            .then(if (g.key == "all") Modifier.focusRequester(firstFocus) else Modifier)
                            .onFocusChanged { if (it.isFocused) selected = g.key },
                        shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(10.dp)),
                        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.02f),
                        colors = ClickableSurfaceDefaults.colors(
                            containerColor = if (isSel) Palette.primary.copy(alpha = 0.22f) else androidx.compose.ui.graphics.Color.Transparent,
                            focusedContainerColor = Palette.surfaceHi,
                        ),
                        border = ClickableSurfaceDefaults.border(focusedBorder = Border(BorderStroke(2.dp, Palette.primary))),
                    ) {
                        Row(Modifier.fillMaxSize().padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(g.title, fontSize = 15.sp, color = Palette.text, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                            Text("${g.channels.size}", fontSize = 14.sp, color = Palette.muted)
                        }
                    }
                }
            }
            Box(Modifier.weight(1f)) {
                LazyVerticalGrid(
                    state = gridState,
                    columns = GridCells.Adaptive(196.dp),
                    contentPadding = PaddingValues(start = 20.dp, end = 48.dp, top = 12.dp, bottom = 48.dp),
                    horizontalArrangement = Arrangement.spacedBy(18.dp),
                    verticalArrangement = Arrangement.spacedBy(22.dp),
                ) {
                    items(group.channels, key = { it.id }) { ch ->
                        ChannelCard(
                            ch,
                            onClick = { vm.play(ch, group.channels) },
                            onLongClick = { vm.toggleFavorite(ch.id) },
                            nowTitle = now[ch.id]?.title, progress = now[ch.id]?.let(::programFraction),
                            requestFocus = vm.restoreFocusId == ch.id,
                            onFocusRestored = { vm.restoreFocusId = null },
                        )
                    }
                }
            }
        }
    }
}
