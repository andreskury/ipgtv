package com.andreskury.ipgtv.ui.components

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp

/** The space between the top of the list and a focused card: the row's title fits in it. */
private val ROW_LEAD = 42.dp

/** The scrolling that rows do sideways, kept while [RowsList] changes it for the list itself. */
@OptIn(ExperimentalFoundationApi::class)
private val LocalSidewaysScroll = compositionLocalOf<BringIntoViewSpec?> { null }

/** Rows of cards that scroll so that the row in focus always shows whole, starting with its title. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun RowsList(modifier: Modifier, padding: PaddingValues, content: LazyListScope.() -> Unit) {
    val sideways = LocalBringIntoViewSpec.current
    val lead = with(LocalDensity.current) { ROW_LEAD.toPx() }
    val spec = remember(lead) {
        object : BringIntoViewSpec {
            override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float) = offset - lead
        }
    }
    CompositionLocalProvider(LocalBringIntoViewSpec provides spec, LocalSidewaysScroll provides sideways) {
        LazyColumn(modifier, contentPadding = padding, verticalArrangement = Arrangement.spacedBy(20.dp), content = content)
    }
}

/** One row of cards inside [RowsList]. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun CardRow(content: LazyListScope.() -> Unit) {
    CompositionLocalProvider(LocalBringIntoViewSpec provides (LocalSidewaysScroll.current ?: LocalBringIntoViewSpec.current)) {
        LazyRow(contentPadding = PaddingValues(horizontal = 48.dp), horizontalArrangement = Arrangement.spacedBy(18.dp), content = content)
    }
}
