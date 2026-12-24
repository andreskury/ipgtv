package com.andreskury.ipgtv.ui

import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.style.TextAlign
import android.app.Activity
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.animation.Crossfade
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.window.Dialog
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.tv.material3.Button
import com.andreskury.ipgtv.ui.screens.BrowsePage
import com.andreskury.ipgtv.ui.screens.BrowseScreen
import androidx.lifecycle.lifecycleScope
import androidx.tv.material3.Tab
import androidx.tv.material3.TabDefaults
import androidx.tv.material3.TabRow
import androidx.tv.material3.TabRowDefaults
import androidx.tv.material3.Text
import com.andreskury.ipgtv.RemoteCommand
import com.andreskury.ipgtv.graph
import com.andreskury.ipgtv.ui.screens.DiscoverScreen
import com.andreskury.ipgtv.ui.screens.GuideScreen
import com.andreskury.ipgtv.ui.screens.HomeScreen
import com.andreskury.ipgtv.ui.screens.PlayerScreen
import com.andreskury.ipgtv.ui.screens.SearchScreen
import com.andreskury.ipgtv.ui.screens.SettingsScreen
import com.andreskury.ipgtv.ui.theme.IpgtvTheme
import com.andreskury.ipgtv.ui.theme.Palette
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import com.andreskury.ipgtv.home.channelIdFrom
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : ComponentActivity() {
    private val vm: MainViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { IpgtvTheme { App(vm) } }
        handleIntent(intent)
        lifecycleScope.launch {
            graph.remote.collect { cmd ->
                when (cmd) {
                    is RemoteCommand.Play -> vm.playById(cmd.channelId)
                    is RemoteCommand.Step -> vm.remoteStep(cmd.delta)
                    RemoteCommand.Previous -> vm.remotePrevious()
                    RemoteCommand.Stop -> if (vm.playerOpen) vm.closePlayer()
                    is RemoteCommand.Number -> vm.playNumber(cmd.number)
                    RemoteCommand.NextSource -> if (vm.playerOpen) vm.player.nextSource()
                    RemoteCommand.Guide -> vm.openGuide()
                    is RemoteCommand.Source -> if (vm.playerOpen) vm.player.playSource(cmd.index)
                    is RemoteCommand.Subtitles -> if (vm.playerOpen) vm.player.selectSubtitles(cmd.index?.let { vm.player.state.value.textTracks.getOrNull(it) })
                    is RemoteCommand.Audio -> if (vm.playerOpen) vm.player.state.value.audioTracks.getOrNull(cmd.index)?.let { vm.player.selectAudio(it) }
                    RemoteCommand.Refresh -> vm.refreshAll()
                    RemoteCommand.PlayPause -> if (vm.playerOpen) vm.player.togglePause()
                    is RemoteCommand.Seek -> if (vm.playerOpen) vm.player.seekBy(cmd.deltaMs)
                    RemoteCommand.Live -> if (vm.playerOpen) vm.player.goLive()
                }
            }
        }
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    /** `adb shell am start -n com.andreskury.ipgtv/.ui.MainActivity --es action refresh` triggers a sync. */
    private fun handleIntent(intent: android.content.Intent?) {
        when (intent?.getStringExtra("action")) {
            "refresh" -> vm.refreshAll()
        }
        when (intent?.action) {
            android.content.Intent.ACTION_SEARCH -> vm.openSearch(intent.getStringExtra(android.app.SearchManager.QUERY).orEmpty())
            android.provider.MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH -> {
                val q = intent.getStringExtra(android.app.SearchManager.QUERY).orEmpty()
                lifecycleScope.launch {
                    withTimeoutOrNull(30_000) { graph.repo.catalog.first { it.all.isNotEmpty() } } ?: return@launch
                    vm.playFromSearch(q)
                }
            }
        }
        // Home screen program (ipgtv://channel/<id>). On a cold start the catalog is still loading, so wait for it.
        channelIdFrom(intent?.data)?.let { id ->
            lifecycleScope.launch {
                withTimeoutOrNull(30_000) { graph.repo.catalog.first { it.all.isNotEmpty() } } ?: return@launch
                vm.playById(id)
            }
        }
    }

    override fun onStop() {
        super.onStop()
        // Don't keep streaming in the background (e.g. after pressing Home).
        if (vm.playerOpen) vm.closePlayer()
    }
}

@Composable
private fun App(vm: MainViewModel) {
    val activity = LocalContext.current as? Activity
    var confirmExit by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxSize().background(Palette.bg)) {
        val browse = vm.browseKey
        if (browse != null) {
            // Rendered instead of the tabs (not on top) so D-pad focus can't wander behind it.
            BrowsePage(vm, browse)
        } else {
            Column(Modifier.fillMaxSize()) {
                TopBar(vm)
                Crossfade(vm.tab, label = "tab") { tab ->
                    when (tab) {
                        Tab.HOME -> HomeScreen(vm)
                        Tab.DISCOVER -> DiscoverScreen(vm)
                        Tab.BROWSE -> BrowseScreen(vm)
                        Tab.GUIDE -> GuideScreen(vm)
                        Tab.SEARCH -> SearchScreen(vm)
                        Tab.SETTINGS -> SettingsScreen(vm)
                    }
                }
            }
        }
        if (vm.playerOpen) PlayerScreen(vm)
    }
    // Window-level keep-screen-on while the player is up, in addition to the PlayerView's own flag:
    // some TVs only honour the window flag, and it also covers tuning/buffering before the first frame.
    androidx.compose.runtime.DisposableEffect(vm.playerOpen) {
        val window = activity?.window
        val flag = android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
        if (vm.playerOpen) window?.addFlags(flag)
        onDispose { window?.clearFlags(flag) }
    }
    ReminderWatcher(vm)
    BackHandler(enabled = !vm.playerOpen && vm.browseKey != null) { vm.closeBrowse() }
    BackHandler(enabled = !vm.playerOpen && vm.browseKey == null && vm.tab != Tab.HOME) { vm.tab = Tab.HOME }
    BackHandler(enabled = !vm.playerOpen && vm.browseKey == null && vm.tab == Tab.HOME) { confirmExit = true }
    if (confirmExit) ExitDialog(onStay = { confirmExit = false }, onExit = { activity?.finish() })
}

/**
 * Pops up when a programme with a reminder is about to start (from a minute before until it ends,
 * so opening the app late still shows it). Only while the app is open: Google TV doesn't show
 * notifications from apps, and starting an activity from the background isn't allowed.
 */
@Composable
private fun ReminderWatcher(vm: MainViewModel) {
    var due by remember { mutableStateOf<com.andreskury.ipgtv.data.Reminder?>(null) }
    LaunchedEffect(Unit) {
        while (true) {
            if (due == null) {
                val now = System.currentTimeMillis()
                val r = vm.settings.value.reminders.filter { it.start - 60_000 <= now && it.stop > now }.minByOrNull { it.start }
                if (r != null) {
                    vm.clearReminder(r)
                    // Already watching that channel: nothing to remind.
                    if (!(vm.playerOpen && vm.player.state.value.channel?.id == r.channelId)) due = r
                }
            }
            delay(15_000)
        }
    }
    val r = due ?: return
    val ch = vm.catalog.collectAsState().value.all[r.channelId]
    if (ch == null) { due = null; return }
    val watch = remember { FocusRequester() }
    LaunchedEffect(r) { delay(80); runCatching { watch.requestFocus() } }
    Dialog(onDismissRequest = { due = null }) {
        Column(
            Modifier.background(Palette.surface, RoundedCornerShape(24.dp)).padding(horizontal = 40.dp, vertical = 32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(if (r.start > System.currentTimeMillis()) "Starting soon" else "On now", fontSize = 14.sp, color = Palette.secondary)
            Spacer(Modifier.height(6.dp))
            Text(r.title, fontSize = 24.sp, fontWeight = FontWeight.SemiBold, color = Palette.text)
            Text(ch.name, fontSize = 16.sp, color = Palette.muted)
            Spacer(Modifier.height(24.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                Button(onClick = { due = null; vm.play(ch) }, modifier = Modifier.focusRequester(watch)) { Text("Watch") }
                Button(onClick = { due = null }) { Text("Dismiss") }
            }
        }
    }
}

@Composable
private fun ExitDialog(onStay: () -> Unit, onExit: () -> Unit) {
    val stay = remember { FocusRequester() }
    LaunchedEffect(Unit) { delay(80); runCatching { stay.requestFocus() } }
    // Dialog is its own window: focus stays in it and Back dismisses it.
    Dialog(onDismissRequest = onStay) {
        Column(
            Modifier.background(Palette.surface, RoundedCornerShape(24.dp)).padding(horizontal = 40.dp, vertical = 32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text("Exit ipgtv?", fontSize = 24.sp, fontWeight = FontWeight.SemiBold, color = Palette.text)
            Spacer(Modifier.height(24.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                Button(onClick = onStay, modifier = Modifier.focusRequester(stay)) { Text("Stay") }
                Button(onClick = onExit) { Text("Exit") }
            }
        }
    }
}

@Composable
private fun TopBar(vm: MainViewModel) {
    val sync by vm.syncStatus.collectAsState()
    var clock by remember { mutableStateOf("") }
    LaunchedEffect(Unit) {
        val f = SimpleDateFormat("HH:mm", Locale.getDefault())
        while (true) { clock = f.format(Date()); delay(15_000) }
    }
    val tabFocus = remember { com.andreskury.ipgtv.ui.Tab.entries.map { FocusRequester() } }
    // Focus the current tab on start and when returning from a category page.
    LaunchedEffect(Unit) { delay(300); runCatching { tabFocus[vm.tab.ordinal].requestFocus() } }
    // After the player closes: if no card/cell claimed focus back, focus the current tab.
    LaunchedEffect(vm.playerOpen) {
        if (!vm.playerOpen && vm.restoreFocusId != null) {
            delay(400)
            if (vm.restoreFocusId != null) { vm.restoreFocusId = null; runCatching { tabFocus[vm.tab.ordinal].requestFocus() } }
        }
    }

    Row(
        Modifier.fillMaxWidth().padding(start = 48.dp, end = 48.dp, top = 24.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            buildAnnotatedString {
                withStyle(SpanStyle(brush = Brush.linearGradient(listOf(Palette.primary, Palette.secondary)), fontWeight = FontWeight.Black)) { append("ip") }
                withStyle(SpanStyle(color = Palette.text, fontWeight = FontWeight.Black)) { append("gtv") }
            },
            fontSize = 26.sp,
        )
        Spacer(Modifier.width(36.dp))
        val tabs = com.andreskury.ipgtv.ui.Tab.entries
        TabRow(
            selectedTabIndex = vm.tab.ordinal,
            indicator = { positions, focused ->
                TabRowDefaults.PillIndicator(
                    currentTabPosition = positions[vm.tab.ordinal],
                    doesTabRowHaveFocus = focused,
                    activeColor = Palette.primary,
                    inactiveColor = Palette.surfaceHi,
                )
            },
        ) {
            tabs.forEachIndexed { i, t ->
                Tab(
                    selected = vm.tab == t,
                    onFocus = { if (System.currentTimeMillis() > vm.tabFocusGuardUntil) vm.tab = t },
                    modifier = Modifier.focusRequester(tabFocus[i]),
                    colors = TabDefaults.pillIndicatorTabColors(contentColor = Palette.muted, selectedContentColor = Palette.text, focusedContentColor = Palette.text),
                ) {
                    Text(t.title, fontSize = 15.sp, modifier = Modifier.padding(horizontal = 18.dp, vertical = 8.dp))
                }
            }
        }
        // Takes what the tabs leave, so a long message is cut short instead of squeezing the clock.
        Text(
            if (sync.running) sync.message else "", fontSize = 14.sp, color = Palette.secondary, textAlign = TextAlign.End,
            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).padding(horizontal = 16.dp),
        )
        Text(clock, fontSize = 20.sp, color = Palette.text, fontWeight = FontWeight.Medium, maxLines = 1, softWrap = false)
    }
}
