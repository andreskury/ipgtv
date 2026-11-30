package com.andreskury.ipgtv.ui.theme

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.darkColorScheme
import com.andreskury.ipgtv.data.Health

object Palette {
    val bg = Color(0xFF0B0D12)
    val surface = Color(0xFF151923)
    val surfaceHi = Color(0xFF1E2330)
    val primary = Color(0xFF7C5CFF)
    val secondary = Color(0xFF22D3EE)
    val text = Color(0xFFF1F3F9)
    val muted = Color(0xFF9AA3B5)
    val working = Color(0xFF34D399)
    val likely = Color(0xFFA3E635)
    val unknown = Color(0xFFFBBF24)
    val dead = Color(0xFFF87171)
}

fun Health.color(): Color = when (this) {
    Health.WORKING -> Palette.working
    Health.LIKELY -> Palette.likely
    Health.UNKNOWN -> Palette.unknown
    Health.DEAD -> Palette.dead
}

fun Health.label(): String = when (this) {
    Health.WORKING -> "Working"
    Health.LIKELY -> "Likely working"
    Health.UNKNOWN -> "Unverified"
    Health.DEAD -> "Not working"
}

@Composable
fun IpgtvTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = Palette.primary,
            onPrimary = Color.White,
            secondary = Palette.secondary,
            background = Palette.bg,
            onBackground = Palette.text,
            surface = Palette.surface,
            onSurface = Palette.text,
            surfaceVariant = Palette.surfaceHi,
            onSurfaceVariant = Palette.muted,
            border = Palette.primary,
        ),
        content = content,
    )
}
