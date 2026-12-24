package com.andreskury.ipgtv.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.BorderStroke
import androidx.tv.material3.Border
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.Icon
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import coil3.compose.AsyncImage
import com.andreskury.ipgtv.data.Channel
import com.andreskury.ipgtv.data.Health
import com.andreskury.ipgtv.data.db.ProgramEntity
import com.andreskury.ipgtv.ui.theme.Palette
import com.andreskury.ipgtv.ui.theme.color
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val timeFmt = SimpleDateFormat("HH:mm", Locale.getDefault())
fun formatTime(ms: Long): String = timeFmt.format(Date(ms))

/** iptv-org country codes that differ from the ISO codes flag emoji are built from. */
private val FLAG_ALIASES = mapOf("UK" to "GB")

fun flagOf(country: String?): String {
    val code = country?.uppercase()?.let { FLAG_ALIASES[it] ?: it } ?: return ""
    if (code.length != 2 || code.any { it !in 'A'..'Z' }) return ""
    val base = 0x1F1E6 - 'A'.code
    return String(Character.toChars(base + code[0].code)) + String(Character.toChars(base + code[1].code))
}

@Composable
fun HealthDot(health: Health, size: Int = 10) {
    Box(Modifier.size(size.dp).clip(CircleShape).background(health.color()))
}

@Composable
fun ChannelLogo(channel: Channel, modifier: Modifier = Modifier) {
    var failed by remember(channel.logo) { mutableStateOf(channel.logo == null) }
    Box(modifier, contentAlignment = Alignment.Center) {
        if (!failed) {
            AsyncImage(
                model = channel.logo,
                contentDescription = channel.name,
                contentScale = ContentScale.Fit,
                onError = { failed = true },
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            // Monogram fallback
            Text(
                channel.name.split(' ').filter { it.isNotBlank() }.take(2).joinToString("") { it.take(1) }.uppercase(),
                fontSize = 26.sp, fontWeight = FontWeight.Bold, color = Palette.text.copy(alpha = 0.85f),
            )
        }
    }
}

@Composable
fun ChannelCard(
    channel: Channel,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null,
    onFocus: (Channel) -> Unit = {},
    nowTitle: String? = null,
    /** How far along the programme on now is (0..1), drawn along the bottom. */
    progress: Float? = null,
    requestFocus: Boolean = false,
    onFocusRestored: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val fr = remember { FocusRequester() }
    if (requestFocus) LaunchedEffect(Unit) { runCatching { fr.requestFocus() }; onFocusRestored() }
    Column(modifier.width(196.dp)) {
        Surface(
            onClick = onClick,
            onLongClick = onLongClick,
            modifier = Modifier
                .fillMaxWidth()
                .height(112.dp)
                .focusRequester(fr)
                .onFocusChanged { if (it.isFocused) onFocus(channel) },
            shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(14.dp)),
            scale = ClickableSurfaceDefaults.scale(focusedScale = 1.08f),
            colors = ClickableSurfaceDefaults.colors(
                containerColor = Palette.surface,
                focusedContainerColor = Palette.surfaceHi,
            ),
            border = ClickableSurfaceDefaults.border(
                focusedBorder = Border(BorderStroke(3.dp, Brush.linearGradient(listOf(Palette.primary, Palette.secondary)))),
            ),
        ) {
            Box(Modifier.fillMaxSize()) {
                ChannelLogo(channel, Modifier.fillMaxSize().padding(horizontal = 26.dp, vertical = 18.dp))
                Row(Modifier.align(Alignment.TopEnd).padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (channel.favorite) {
                        Icon(Icons.Filled.Favorite, null, tint = Palette.primary, modifier = Modifier.size(14.dp))
                        Spacer(Modifier.width(6.dp))
                    }
                    HealthDot(channel.health, 9)
                }
                if (channel.number > 0) {
                    Text(
                        channel.number.toString(), fontSize = 12.sp, color = Palette.muted,
                        modifier = Modifier.align(Alignment.TopStart).padding(8.dp),
                    )
                }
                channel.bestQuality?.let { q ->
                    Text(
                        q, fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
                        color = if (q == "1080p" || q == "4K") Palette.secondary else Palette.muted,
                        modifier = Modifier.align(Alignment.BottomEnd).padding(horizontal = 6.dp, vertical = 8.dp)
                            .background(Color.Black.copy(alpha = 0.55f), RoundedCornerShape(4.dp))
                            .padding(horizontal = 5.dp, vertical = 1.dp),
                    )
                }
                if (progress != null) {
                    Box(Modifier.align(Alignment.BottomStart).fillMaxWidth().height(4.dp).background(Color.Black.copy(alpha = 0.5f))) {
                        Box(Modifier.fillMaxWidth(progress).height(4.dp).background(Palette.primary))
                    }
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(channel.name, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 15.sp, fontWeight = FontWeight.Medium, color = Palette.text)
        Text(
            nowTitle ?: listOfNotNull(flagOf(channel.country), channel.categories.firstOrNull()?.replaceFirstChar { it.uppercase() }).joinToString("  "),
            maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 14.sp, color = Palette.muted,
        )
    }
}

/** How much of [p] has aired, 0..1. */
fun programFraction(p: ProgramEntity): Float =
    ((System.currentTimeMillis() - p.start).toFloat() / (p.stop - p.start).coerceAtLeast(1)).coerceIn(0f, 1f)

@Composable
fun ProgramProgress(p: ProgramEntity, modifier: Modifier = Modifier) {
    val frac = programFraction(p)
    Box(modifier.height(4.dp).clip(RoundedCornerShape(2.dp)).background(Color.White.copy(alpha = 0.15f))) {
        Box(
            Modifier.fillMaxWidth(frac).height(4.dp)
                .background(Brush.horizontalGradient(listOf(Palette.primary, Palette.secondary))),
        )
    }
}

@Composable
fun Chip(text: String, color: Color = Palette.muted) {
    Box(
        Modifier.clip(RoundedCornerShape(50)).background(color.copy(alpha = 0.16f)).padding(horizontal = 10.dp, vertical = 3.dp),
    ) { Text(text, fontSize = 14.sp, color = if (color == Palette.muted) Palette.text.copy(alpha = 0.85f) else color, textAlign = TextAlign.Center, maxLines = 1, softWrap = false) }
}

@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier) {
    Text(text, style = MaterialTheme.typography.titleMedium, color = Palette.text, modifier = modifier)
}

@Composable
fun Empty(title: String, body: String, busy: Boolean = false) {
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        if (busy) { Spinner(); Spacer(Modifier.height(20.dp)) }
        Text(title, style = MaterialTheme.typography.headlineSmall, color = Palette.text)
        Spacer(Modifier.height(8.dp))
        Text(body, color = Palette.muted, textAlign = TextAlign.Center, modifier = Modifier.width(520.dp))
    }
}
