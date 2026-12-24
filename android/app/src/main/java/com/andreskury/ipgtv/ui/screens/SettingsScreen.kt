package com.andreskury.ipgtv.ui.screens

import com.andreskury.ipgtv.ui.components.HealthDot
import com.andreskury.ipgtv.ui.components.AppIcons
import androidx.tv.material3.ListItemDefaults
import androidx.tv.material3.Border
import androidx.compose.foundation.BorderStroke
import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Icon
import androidx.tv.material3.ListItem
import androidx.tv.material3.Text
import com.andreskury.ipgtv.companion.CompanionServer
import com.andreskury.ipgtv.data.FilterMode
import com.andreskury.ipgtv.data.Health
import com.andreskury.ipgtv.ui.MainViewModel
import com.andreskury.ipgtv.ui.theme.Palette
import com.andreskury.ipgtv.ui.theme.color
import com.andreskury.ipgtv.ui.theme.label
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val dateFmt = SimpleDateFormat("EEE d MMM, HH:mm", Locale.getDefault())
private fun ago(ms: Long) = if (ms == 0L) "never" else dateFmt.format(Date(ms))

fun qrBitmap(text: String, size: Int = 512): Bitmap {
    val m = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size, mapOf(EncodeHintType.MARGIN to 1))
    val px = IntArray(size * size) { i -> if (m[i % size, i / size]) 0xFF000000.toInt() else 0xFFFFFFFF.toInt() }
    return Bitmap.createBitmap(px, size, size, Bitmap.Config.ARGB_8888)
}

@Composable
fun SettingsScreen(vm: MainViewModel) {
    val s by vm.settings.collectAsState()
    val sync by vm.syncStatus.collectAsState()
    val catalog by vm.catalog.collectAsState()
    val url = remember(s.companionPin) { CompanionServer.url(s.companionPin) }
    val qr = remember(url) { url?.let { qrBitmap(it) } }
    val counts = remember(catalog) { catalog.lineup.groupingBy { it.health }.eachCount() }

    Row(Modifier.fillMaxSize().padding(horizontal = 48.dp, vertical = 8.dp)) {
        // Companion
        Column(
            Modifier.width(380.dp).fillMaxHeight().clip(RoundedCornerShape(20.dp)).background(Palette.surface).padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text("Phone companion", fontSize = 20.sp, fontWeight = FontWeight.SemiBold, color = Palette.text)
            Spacer(Modifier.height(4.dp))
            Text("Scan with your phone (same Wi-Fi)", fontSize = 14.sp, color = Palette.muted)
            Spacer(Modifier.height(16.dp))
            if (qr != null) {
                Image(qr.asImageBitmap(), "QR", Modifier.size(190.dp).clip(RoundedCornerShape(12.dp)))
                Spacer(Modifier.height(14.dp))
                Text(url!!.substringBefore("/?"), fontFamily = FontFamily.Monospace, color = Palette.secondary, fontSize = 15.sp)
            } else {
                Text("No network connection", color = Palette.dead)
            }
            Spacer(Modifier.height(8.dp))
            Text("PIN  ${s.companionPin}", fontFamily = FontFamily.Monospace, fontSize = 22.sp, color = Palette.text, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(16.dp))
            Text(
                "Manage favorites, playlists, guide sources and filters, or send a channel to the TV.",
                fontSize = 14.sp, color = Palette.muted,
            )
        }
        Spacer(Modifier.width(32.dp))
        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(bottom = 48.dp)) {
            item {
                // FlowRow: the settings column is narrow on TV; wrap whole labels to a new line instead of squeezing the last one.
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(18.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    modifier = Modifier.padding(bottom = 8.dp),
                ) {
                    Health.entries.forEach { h ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            HealthDot(h)
                            Spacer(Modifier.width(6.dp))
                            Text("${counts[h] ?: 0} ${h.label().lowercase()}", color = h.color(), fontSize = 14.sp, maxLines = 1, softWrap = false)
                        }
                    }
                }
            }
            item {
                SettingItem(
                    Icons.Filled.Refresh, "Refresh channels & guide",
                    if (sync.running) sync.message else "Channels ${ago(s.lastChannelSync)} · Guide ${ago(s.lastGuideSync)}" +
                        (sync.error?.let { " · Last error: $it" } ?: ""),
                ) { vm.refreshAll() }
            }
            item { SettingItem(AppIcons.Guide, "Refresh guide only", "${catalog.all.count { it.value.hasEpg }} channels have a guide source") { vm.refreshGuide() } }
            item {
                val p = vm.probeProgress
                SettingItem(
                    Icons.Filled.CheckCircle, "Check every stream from this TV",
                    if (p != null) "Checking ${p.first}/${p.second}…" else "Finds what works from your connection (geo-blocks). Last: ${ago(s.lastProbe)}",
                ) { if (vm.probeProgress == null) vm.probeAll() }
            }
            item {
                SettingItem(
                    Icons.Filled.List, "Channel filter: " + when (s.filterMode) {
                        FilterMode.WORKING_ONLY -> "Working only"
                        FilterMode.HIDE_DEAD -> "Hide broken"
                        FilterMode.ALL -> "Show everything"
                    },
                    "${catalog.lineup.size} of ${catalog.all.size} channels in your lineup. Press to change.",
                ) { vm.cycleFilter() }
            }
            item { SettingItem(AppIcons.Hide, "Adult channels: " + if (s.showNsfw) "shown" else "hidden", "Press to toggle") { vm.toggleNsfw() } }
            item {
                SettingItem(
                    AppIcons.Sources, "Data source: ${s.catalogOrigin.ifBlank { "—" }}",
                    "${s.pipelineUrl}\nHome country ${s.homeCountry}" +
                        (if (s.countries.isNotEmpty()) " · Countries ${s.countries.joinToString()}" else "") +
                        (if (s.languages.isNotEmpty()) " · Languages ${s.languages.joinToString()}" else "") +
                        " · Change these from the phone companion",
                ) {}
            }
        }
    }
}

@Composable
private fun SettingItem(icon: ImageVector, title: String, subtitle: String, onClick: () -> Unit) {
    ListItem(
        selected = false,
        onClick = onClick,
        // The default focus color is near white, on which the muted text and cyan icon can't be read.
        colors = ListItemDefaults.colors(focusedContainerColor = Palette.surfaceHi, focusedContentColor = Palette.text),
        border = ListItemDefaults.border(focusedBorder = Border(BorderStroke(2.dp, Palette.primary))),
        leadingContent = { Icon(icon, null, tint = Palette.secondary) },
        headlineContent = { Text(title, fontSize = 16.sp) },
        supportingContent = { Text(subtitle, fontSize = 14.sp, color = Palette.muted) },
    )
}
