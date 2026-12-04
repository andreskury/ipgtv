package com.andreskury.ipgtv.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import com.andreskury.ipgtv.data.DiscoverRow
import com.andreskury.ipgtv.data.Pick
import com.andreskury.ipgtv.ui.MainViewModel
import com.andreskury.ipgtv.ui.components.ChannelCard
import com.andreskury.ipgtv.ui.components.Empty
import com.andreskury.ipgtv.ui.components.SectionTitle
import com.andreskury.ipgtv.ui.theme.Palette

/** Channels the user hasn't watched yet, picked from viewing history (see [com.andreskury.ipgtv.data.Discover]). */
@Composable
fun DiscoverScreen(vm: MainViewModel) {
    val catalog by vm.catalog.collectAsState()
    // Recomputed (off the main thread) when the catalog changes while this screen is open.
    val computed by produceState<List<DiscoverRow>?>(null, catalog) { value = vm.repo.discover() }
    val now by vm.nowPrograms.collectAsState()
    var focused by remember { mutableStateOf<Pick?>(null) }

    val rows = computed ?: run { Empty("Finding channels for you…", "Looking at what you watch."); return }
    if (rows.isEmpty()) {
        Empty(
            if (catalog.lineup.isEmpty()) "No channels yet" else "Nothing new to suggest",
            if (catalog.lineup.isEmpty()) "Channels appear after the first sync." else "You've seen everything in your lineup. Try Show everything in Settings.",
        )
        return
    }
    val coldStart = rows.size == 1 && rows[0].key == "new"
    val hero = focused ?: rows.first().picks.first()

    Column(Modifier.fillMaxSize()) {
        // The catalog copy carries live health/favorite state; the pick's copy may be a few seconds old.
        Hero(catalog.all[hero.channel.id] ?: hero.channel, now[hero.channel.id], vm, note = hero.reason)
        LazyColumn(
            contentPadding = PaddingValues(top = 8.dp, bottom = 48.dp),
            verticalArrangement = Arrangement.spacedBy(22.dp),
            modifier = Modifier.fillMaxSize(),
        ) {
            if (coldStart) item(key = "hint") {
                Text(
                    "Watch a few channels and this fills in with picks based on what you watch.",
                    fontSize = 14.sp, color = Palette.muted, modifier = Modifier.padding(start = 48.dp),
                )
            }
            items(rows, key = { it.key }) { row ->
                Column {
                    SectionTitle(row.title, Modifier.padding(start = 48.dp, bottom = 10.dp))
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 48.dp),
                        horizontalArrangement = Arrangement.spacedBy(18.dp),
                    ) {
                        items(row.picks, key = { row.key + it.channel.id }) { pick ->
                            val ch = pick.channel
                            ChannelCard(
                                channel = ch,
                                onClick = { vm.play(ch, catalog.lineup) },
                                onLongClick = { vm.toggleFavorite(ch.id) },
                                onFocus = { focused = pick },
                                nowTitle = now[ch.id]?.title,
                                requestFocus = vm.restoreFocusId == ch.id,
                                onFocusRestored = { vm.restoreFocusId = null },
                            )
                        }
                    }
                }
            }
        }
    }
}
