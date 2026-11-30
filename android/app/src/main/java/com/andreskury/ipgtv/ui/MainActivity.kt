package com.andreskury.ipgtv.ui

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
import androidx.lifecycle.lifecycleScope
import androidx.tv.material3.Tab
import androidx.tv.material3.TabDefaults
import androidx.tv.material3.TabRow
import androidx.tv.material3.TabRowDefaults
import androidx.tv.material3.Text
import com.andreskury.ipgtv.RemoteCommand
import com.andreskury.ipgtv.graph
import com.andreskury.ipgtv.ui.screens.GuideScreen
import com.andreskury.ipgtv.ui.screens.HomeScreen
import com.andreskury.ipgtv.ui.screens.PlayerScreen
import com.andreskury.ipgtv.ui.screens.SearchScreen
import com.andreskury.ipgtv.ui.screens.SettingsScreen
import com.andreskury.ipgtv.ui.theme.IpgtvTheme
import com.andreskury.ipgtv.ui.theme.Palette
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : ComponentActivity() {
    private val vm: MainViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { IpgtvTheme { App(vm) } }
        lifecycleScope.launch {
            graph.remote.collect { cmd ->
                when (cmd) {
                    is RemoteCommand.Play -> vm.playById(cmd.channelId)
                }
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
    Box(Modifier.fillMaxSize().background(Palette.bg)) {
        Column(Modifier.fillMaxSize()) {
            TopBar(vm)
            Crossfade(vm.tab, label = "tab") { tab ->
                when (tab) {
                    Tab.HOME -> HomeScreen(vm)
                    Tab.GUIDE -> GuideScreen(vm)
                    Tab.SEARCH -> SearchScreen(vm)
                    Tab.SETTINGS -> SettingsScreen(vm)
                }
            }
        }
        if (vm.playerOpen) PlayerScreen(vm)
    }
    BackHandler(enabled = !vm.playerOpen && vm.tab != Tab.HOME) { vm.tab = Tab.HOME }
}

@Composable
private fun TopBar(vm: MainViewModel) {
    val sync by vm.syncStatus.collectAsState()
    var clock by remember { mutableStateOf("") }
    LaunchedEffect(Unit) {
        val f = SimpleDateFormat("HH:mm", Locale.getDefault())
        while (true) { clock = f.format(Date()); delay(15_000) }
    }
    val tabFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) { delay(300); runCatching { tabFocus.requestFocus() } }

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
                    onFocus = { vm.tab = t },
                    modifier = if (i == 0) Modifier.focusRequester(tabFocus) else Modifier,
                    colors = TabDefaults.pillIndicatorTabColors(contentColor = Palette.muted, selectedContentColor = Palette.text, focusedContentColor = Palette.text),
                ) {
                    Text(t.title, fontSize = 15.sp, modifier = Modifier.padding(horizontal = 18.dp, vertical = 8.dp))
                }
            }
        }
        Spacer(Modifier.weight(1f))
        if (sync.running) {
            Text(sync.message, fontSize = 13.sp, color = Palette.secondary)
            Spacer(Modifier.width(20.dp))
        }
        Text(clock, fontSize = 20.sp, color = Palette.text, fontWeight = FontWeight.Medium)
    }
}
