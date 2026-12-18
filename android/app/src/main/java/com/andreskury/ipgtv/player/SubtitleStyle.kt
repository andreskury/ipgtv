package com.andreskury.ipgtv.player

import android.graphics.Color
import android.graphics.Typeface
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.CaptionStyleCompat
import androidx.media3.ui.SubtitleView

/** Looks offered for subtitles. Stored in settings by [name]. */
enum class SubtitleStyle(val label: String, val detail: String) {
    OUTLINE("Outline", "White text, black outline, no background"),
    SHADOW("Shadow", "White text with a soft drop shadow"),
    YELLOW("Yellow", "Yellow text, black outline"),
    RAISED("Raised", "White text with an embossed edge"),
    TRANSLUCENT("Translucent box", "White text on a see-through dark box"),
    BOXED("Black box", "White text on a solid black box"),
    ;

    @OptIn(UnstableApi::class)
    fun caption(): CaptionStyleCompat {
        val none = Color.TRANSPARENT
        val bold = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        return when (this) {
            OUTLINE -> CaptionStyleCompat(Color.WHITE, none, none, CaptionStyleCompat.EDGE_TYPE_OUTLINE, Color.BLACK, bold)
            SHADOW -> CaptionStyleCompat(Color.WHITE, none, none, CaptionStyleCompat.EDGE_TYPE_DROP_SHADOW, Color.BLACK, bold)
            YELLOW -> CaptionStyleCompat(Color.rgb(255, 230, 70), none, none, CaptionStyleCompat.EDGE_TYPE_OUTLINE, Color.BLACK, bold)
            RAISED -> CaptionStyleCompat(Color.WHITE, none, none, CaptionStyleCompat.EDGE_TYPE_RAISED, Color.BLACK, bold)
            TRANSLUCENT -> CaptionStyleCompat(Color.WHITE, Color.argb(140, 0, 0, 0), none, CaptionStyleCompat.EDGE_TYPE_NONE, Color.BLACK, Typeface.SANS_SERIF)
            BOXED -> CaptionStyleCompat(Color.WHITE, Color.BLACK, none, CaptionStyleCompat.EDGE_TYPE_NONE, Color.BLACK, Typeface.SANS_SERIF)
        }
    }

    companion object {
        fun of(name: String?): SubtitleStyle = entries.firstOrNull { it.name == name } ?: OUTLINE
    }
}

/** Text height as a fraction of the video height. */
enum class SubtitleSize(val label: String, val fraction: Float) {
    SMALL("Small", 0.045f),
    MEDIUM("Medium", 0.0533f),
    LARGE("Large", 0.065f),
    XLARGE("Extra large", 0.08f),
    ;

    companion object {
        fun of(name: String?): SubtitleSize = entries.firstOrNull { it.name == name } ?: MEDIUM
    }
}

/**
 * Applies the chosen look. Styles embedded in the subtitle file (colors, backgrounds) are dropped so the choice
 * always shows; sizes from the file are dropped too, so [size] applies.
 */
@OptIn(UnstableApi::class)
fun SubtitleView.applyStyle(style: SubtitleStyle, size: SubtitleSize) {
    setApplyEmbeddedStyles(false)
    setApplyEmbeddedFontSizes(false)
    setStyle(style.caption())
    setFractionalTextSize(size.fraction)
}
