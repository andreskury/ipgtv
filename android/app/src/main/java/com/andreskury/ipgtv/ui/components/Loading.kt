package com.andreskury.ipgtv.ui.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.andreskury.ipgtv.ui.theme.Palette

/** A turning arc, for waits with nothing to sketch. */
@Composable
fun Spinner(modifier: Modifier = Modifier, size: Dp = 48.dp) {
    val angle by rememberInfiniteTransition(label = "spinner").animateFloat(
        initialValue = 0f, targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(900, easing = LinearEasing), RepeatMode.Restart), label = "spinner",
    )
    Canvas(modifier.size(size)) {
        val stroke = Stroke(this.size.minDimension / 11f, cap = StrokeCap.Round)
        val inset = stroke.width / 2
        val area = Size(this.size.width - stroke.width, this.size.height - stroke.width)
        drawArc(Color.White.copy(alpha = 0.18f), 0f, 360f, false, Offset(inset, inset), area, style = stroke)
        drawArc(Palette.primary, angle, 90f, false, Offset(inset, inset), area, style = stroke)
    }
}
