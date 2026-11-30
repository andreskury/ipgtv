package com.andreskury.ipgtv.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Button
import androidx.tv.material3.Text
import com.andreskury.ipgtv.ui.MainViewModel
import com.andreskury.ipgtv.ui.components.ChannelCard
import com.andreskury.ipgtv.ui.theme.Palette

@Composable
fun SearchScreen(vm: MainViewModel) {
    val catalog by vm.catalog.collectAsState()
    var query by remember { mutableStateOf("") }
    var includeAll by remember { mutableStateOf(false) }
    var fieldFocused by remember { mutableStateOf(false) }
    val kb = LocalSoftwareKeyboardController.current
    val results = remember(query, includeAll, catalog) { vm.repo.search(query, 120, includeAll) }

    Column(Modifier.fillMaxSize().padding(horizontal = 48.dp, vertical = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.width(560.dp).height(52.dp)
                    .background(Palette.surface, RoundedCornerShape(26.dp))
                    .border(2.dp, if (fieldFocused) Palette.primary else Palette.surfaceHi, RoundedCornerShape(26.dp))
                    .padding(horizontal = 22.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                if (query.isEmpty()) Text("Search channels…", color = Palette.muted, fontSize = 18.sp)
                BasicTextField(
                    value = query,
                    onValueChange = { query = it },
                    singleLine = true,
                    textStyle = TextStyle(color = Palette.text, fontSize = 18.sp),
                    cursorBrush = SolidColor(Palette.secondary),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { kb?.hide() }),
                    modifier = Modifier.onFocusChanged { fieldFocused = it.isFocused },
                )
            }
            Spacer(Modifier.width(18.dp))
            Button(onClick = { includeAll = !includeAll }) {
                Text(if (includeAll) "Searching all channels" else "Searching your lineup")
            }
            Spacer(Modifier.width(18.dp))
            Text(if (query.isBlank()) "Type to search ${if (includeAll) catalog.all.size else catalog.lineup.size} channels" else "${results.size} results", color = Palette.muted)
        }
        Spacer(Modifier.height(20.dp))
        LazyVerticalGrid(
            columns = GridCells.Adaptive(196.dp),
            contentPadding = PaddingValues(bottom = 48.dp, top = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(18.dp),
            verticalArrangement = Arrangement.spacedBy(22.dp),
        ) {
            items(results, key = { it.id }) { ch ->
                ChannelCard(ch, onClick = { vm.play(ch, results) }, onLongClick = { vm.toggleFavorite(ch.id) })
            }
        }
    }
}
