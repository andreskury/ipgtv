package com.andreskury.ipgtv.data

import com.andreskury.ipgtv.data.db.WatchEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DiscoverTest {
    private val now = 1_800_000_000_000L
    private val day = 86_400_000L

    private fun ch(
        id: String,
        categories: List<String>,
        country: String? = "AR",
        health: Health = Health.LIKELY,
        favorite: Boolean = false,
        hidden: Boolean = false,
        languages: List<String> = listOf("spa"),
    ) = Channel(id, id, country, categories, languages, null, false, false, emptyList(), health, favorite, hidden)

    private fun watched(id: String, minutes: Long, daysAgo: Long = 1) = WatchEvent(channelId = id, startedAt = now - daysAgo * day, seconds = minutes * 60)

    private fun build(channels: List<Channel>, watch: List<WatchEvent>): List<DiscoverRow> =
        Discover.build(channels.associateBy { it.id }, channels, watch, now, mapOf("news" to "News", "sports" to "Sports"))

    private val catalog = listOf(
        ch("tn", listOf("news")),
        ch("c5n", listOf("news")),
        ch("a24", listOf("news")),
        ch("cronica", listOf("news"), health = Health.WORKING),
        ch("cnn", listOf("news"), country = "US", languages = listOf("eng")),
        ch("espn", listOf("sports")),
        ch("tyc", listOf("sports")),
        ch("fox", listOf("sports")),
        ch("disney", listOf("kids")),
        ch("nick", listOf("kids")),
        ch("cartoon", listOf("kids")),
        ch("mtv", listOf("music")),
    )

    @Test
    fun recommendsFromWatchedCategoryAndLeavesOutKnownChannels() {
        val rows = build(catalog, listOf(watched("tn", 90)))
        val top = rows.first()
        assertEquals("top", top.key)
        assertTrue(top.picks.all { "news" in it.channel.categories })
        assertEquals("Because you watch News", top.picks.first().reason)
        // Same country/language ranks above the foreign channel; verified channel first among equals.
        assertEquals("cronica", top.picks.first().channel.id)
        assertEquals("cnn", top.picks.last().channel.id)
        assertFalse(rows.flatMap { it.picks }.any { it.channel.id == "tn" })
    }

    @Test
    fun channelsAppearInOnlyOneRow() {
        val rows = build(catalog, listOf(watched("tn", 90), watched("espn", 60)))
        val ids = rows.flatMap { r -> r.picks.map { it.channel.id } }
        assertEquals(ids.distinct(), ids)
        assertTrue(rows.all { it.picks.size >= 3 })
    }

    @Test
    fun somethingDifferentOffersUnwatchedCategories() {
        val rows = build(catalog, listOf(watched("tn", 90)))
        val different = rows.single { it.key == "new" }
        assertEquals("Something different", different.title)
        assertTrue(different.picks.none { "news" in it.channel.categories })
        assertTrue(different.picks.all { it.reason.startsWith("Try ") })
    }

    @Test
    fun coldStartStillSuggests() {
        val rows = build(catalog, emptyList())
        assertEquals(listOf("new"), rows.map { it.key })
        assertEquals("Good places to start", rows.single().title)
    }

    @Test
    fun favoritesShapeTasteButAreNotRecommended() {
        val channels = catalog.map { if (it.id == "espn") it.copy(favorite = true) else it } + ch("dsports", listOf("sports"))
        val rows = build(channels, emptyList())
        val top = rows.first { it.key == "top" }
        assertTrue(top.picks.all { "sports" in it.channel.categories })
        assertFalse(rows.flatMap { it.picks }.any { it.channel.id == "espn" })
    }

    @Test
    fun skipsHiddenAndBrokenChannels() {
        val channels = catalog.map {
            when (it.id) { "c5n" -> it.copy(hidden = true); "a24" -> it.copy(health = Health.DEAD); else -> it }
        }
        val ids = build(channels, listOf(watched("tn", 90))).flatMap { r -> r.picks.map { it.channel.id } }
        assertFalse("c5n" in ids)
        assertFalse("a24" in ids)
    }

    @Test
    fun recentViewingOutweighsOld() {
        val rows = build(catalog, listOf(watched("tn", 60, daysAgo = 50), watched("espn", 30, daysAgo = 1)))
        assertTrue(rows.first().picks.first().channel.categories.contains("sports"))
    }
}
