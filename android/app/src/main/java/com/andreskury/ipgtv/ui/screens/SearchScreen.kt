package com.andreskury.ipgtv.ui.screens

import com.andreskury.ipgtv.ui.components.IconLabel
import com.andreskury.ipgtv.ui.components.AppIcons
import androidx.tv.material3.Icon
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.Icons
import android.app.Activity
import android.content.Intent
import android.speech.RecognizerIntent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Border
import androidx.tv.material3.Button
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import com.andreskury.ipgtv.data.Channel
import com.andreskury.ipgtv.data.db.ProgramEntity
import com.andreskury.ipgtv.ui.MainViewModel
import com.andreskury.ipgtv.ui.components.ChannelCard
import com.andreskury.ipgtv.ui.components.ChannelLogo
import com.andreskury.ipgtv.ui.components.formatTime
import com.andreskury.ipgtv.ui.theme.Palette
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun SearchScreen(vm: MainViewModel) {
    val catalog by vm.catalog.collectAsState()
    val settings by vm.settings.collectAsState()
    val query = vm.searchQuery
    var includeAll by remember { mutableStateOf(false) }
    var fieldFocused by remember { mutableStateOf(false) }
    val kb = LocalSoftwareKeyboardController.current
    val context = LocalContext.current
    val results = remember(query, includeAll, catalog) { vm.repo.search(query, 120, includeAll) }
    var programs by remember { mutableStateOf<List<Pair<Channel, ProgramEntity>>>(emptyList()) }
    LaunchedEffect(query, includeAll, catalog) {
        delay(250) // typing on the on-screen keyboard: wait for a pause
        programs = vm.repo.searchPrograms(query, includeAll)
    }

    val speechIntent = remember {
        Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_PROMPT, "Say a channel or show")
    }
    val canSpeak = remember { speechIntent.resolveActivity(context.packageManager) != null }
    val voice = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        if (r.resultCode == Activity.RESULT_OK) {
            r.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.let { vm.searchQuery = it }
        }
    }

    val watching = settings.watchKeywords.any { it.equals(query.trim(), true) }

    Column(Modifier.fillMaxSize().padding(horizontal = 48.dp, vertical = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.width(520.dp).height(52.dp)
                    .background(Palette.surface, RoundedCornerShape(26.dp))
                    .border(2.dp, if (fieldFocused) Palette.primary else Palette.surfaceHi, RoundedCornerShape(26.dp))
                    .padding(horizontal = 22.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                if (query.isEmpty()) Text("Search channels and shows…", color = Palette.muted, fontSize = 18.sp)
                BasicTextField(
                    value = query,
                    onValueChange = { vm.searchQuery = it },
                    singleLine = true,
                    textStyle = TextStyle(color = Palette.text, fontSize = 18.sp),
                    cursorBrush = SolidColor(Palette.secondary),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { kb?.hide() }),
                    modifier = Modifier.onFocusChanged { fieldFocused = it.isFocused },
                )
            }
            if (canSpeak) {
                Spacer(Modifier.width(14.dp))
                Button(onClick = { runCatching { voice.launch(speechIntent) } }) { IconLabel(AppIcons.Mic, "Voice") }
            }
            Spacer(Modifier.width(14.dp))
            Button(onClick = { includeAll = !includeAll }) {
                Text(if (includeAll) "All channels" else "Your lineup", maxLines = 1, softWrap = false)
            }
            if (query.trim().length >= 2) {
                Spacer(Modifier.width(14.dp))
                Button(onClick = { vm.toggleWatchKeyword(query) }) {
                    IconLabel(Icons.Filled.Notifications, if (watching) "Watching “${query.trim()}”" else "Remind me of “${query.trim()}”")
                }
            }
        }
        Spacer(Modifier.height(10.dp))
        Text(
            if (query.isBlank()) "Type or say a channel or show. Searching ${if (includeAll) catalog.all.size else catalog.lineup.size} channels and the guide."
            else "${results.size} channels · ${programs.size} shows",
            color = Palette.muted, fontSize = 14.sp,
        )
        if (settings.watchKeywords.isNotEmpty()) {
            Spacer(Modifier.height(10.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Watchlist", color = Palette.muted, fontSize = 14.sp)
                Spacer(Modifier.width(12.dp))
                LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    items(settings.watchKeywords, key = { it }) { kw ->
                        Button(onClick = { vm.toggleWatchKeyword(kw) }) { IconLabel(Icons.Filled.Close, kw) }
                    }
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        LazyVerticalGrid(
            columns = GridCells.Adaptive(196.dp),
            contentPadding = PaddingValues(bottom = 48.dp, top = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(18.dp),
            verticalArrangement = Arrangement.spacedBy(22.dp),
        ) {
            if (programs.isNotEmpty()) {
                item(span = { GridItemSpan(maxLineSpan) }, key = "programs") {
                    Column {
                        Text("On the guide", fontSize = 18.sp, fontWeight = FontWeight.SemiBold, color = Palette.text)
                        Text("OK watches what's on now, or sets a reminder for later · long-press OK to toggle a reminder", fontSize = 14.sp, color = Palette.muted)
                        Spacer(Modifier.height(10.dp))
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(14.dp), contentPadding = PaddingValues(end = 24.dp, top = 4.dp, bottom = 4.dp)) {
                            items(programs, key = { (_, p) -> "${p.channelId}|${p.start}" }) { (ch, p) ->
                                val onNow = p.start <= System.currentTimeMillis()
                                ProgramCard(
                                    ch, p, onNow, reminded = vm.isReminded(p, settings),
                                    onClick = { if (onNow) vm.play(ch) else vm.toggleReminder(p) },
                                    onLongClick = { if (!onNow) vm.toggleReminder(p) },
                                )
                            }
                        }
                        if (results.isNotEmpty()) {
                            Spacer(Modifier.height(18.dp))
                            Text("Channels", fontSize = 18.sp, fontWeight = FontWeight.SemiBold, color = Palette.text)
                        }
                    }
                }
            }
            items(results, key = { it.id }) { ch ->
                ChannelCard(ch, onClick = { vm.play(ch, results) }, onLongClick = { vm.toggleFavorite(ch.id) })
            }
        }
    }
}

/** "On now", "20:00", "Tomorrow 20:00" or "Tue 20:00". */
private fun whenLabel(p: ProgramEntity): String {
    val now = System.currentTimeMillis()
    if (p.start <= now) return "On now · until ${formatTime(p.stop)}"
    val zone = java.time.ZoneId.systemDefault()
    val days = java.time.temporal.ChronoUnit.DAYS.between(
        java.time.LocalDate.now(zone), java.time.Instant.ofEpochMilli(p.start).atZone(zone).toLocalDate(),
    )
    return when (days) {
        0L -> formatTime(p.start)
        1L -> "Tomorrow ${formatTime(p.start)}"
        else -> "${SimpleDateFormat("EEE", Locale.getDefault()).format(Date(p.start))} ${formatTime(p.start)}"
    }
}

@Composable
private fun ProgramCard(ch: Channel, p: ProgramEntity, onNow: Boolean, reminded: Boolean, onClick: () -> Unit, onLongClick: () -> Unit) {
    Surface(
        onClick = onClick,
        onLongClick = onLongClick,
        modifier = Modifier.width(310.dp).height(112.dp),
        shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(14.dp)),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.05f),
        colors = ClickableSurfaceDefaults.colors(containerColor = Palette.surface, focusedContainerColor = Palette.surfaceHi),
        border = ClickableSurfaceDefaults.border(focusedBorder = Border(BorderStroke(3.dp, Palette.primary))),
    ) {
        Row(Modifier.fillMaxSize().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            ChannelLogo(ch, Modifier.size(width = 64.dp, height = 40.dp))
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        whenLabel(p), fontSize = 14.sp, maxLines = 1,
                        color = if (onNow) Palette.secondary else Palette.muted, fontWeight = FontWeight.SemiBold,
                    )
                    if (reminded) { Spacer(Modifier.width(6.dp)); Icon(Icons.Filled.Notifications, "Reminder set", Modifier.size(16.dp), tint = Palette.secondary) }
                }
                Text(p.title, fontSize = 15.sp, color = Palette.text, maxLines = 2, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Medium)
                Text(ch.name, fontSize = 14.sp, color = Palette.muted, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.fillMaxWidth())
            }
        }
    }
}
