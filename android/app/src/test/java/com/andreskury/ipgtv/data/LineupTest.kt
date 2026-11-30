package com.andreskury.ipgtv.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LineupTest {
    private fun ch(
        id: String,
        name: String = id,
        country: String? = "US",
        health: Health = Health.LIKELY,
        favorite: Boolean = false,
        hidden: Boolean = false,
        nsfw: Boolean = false,
        languages: List<String> = emptyList(),
    ) = Channel(id, name, country, emptyList(), languages, null, nsfw, false, emptyList(), health, favorite, hidden)

    private fun lineup(channels: List<Channel>, favorites: List<String> = emptyList(), s: AppSettings = AppSettings(homeCountry = "AR")): List<Channel> {
        val all = channels.associateBy { it.id }
        return buildLineup(all, favorites.map { all.getValue(it) }, s)
    }

    @Test
    fun favoritesFirstInSavedOrderThenHomeCountryThenHealthThenName() {
        val list = lineup(
            listOf(
                ch("us-working", "Zeta", "US", Health.WORKING),
                ch("ar-unknown", "alpha", "AR", Health.UNKNOWN),
                ch("ar-likely-b", "Beta", "AR", Health.LIKELY),
                ch("ar-likely-a", "aardvark", "AR", Health.LIKELY),
                ch("ar-working", "Omega", "AR", Health.WORKING),
                ch("us-likely", "Alpha", "US", Health.LIKELY),
                ch("nocountry", "Middle", null, Health.WORKING),
                ch("fav-2", "Fav two", "US", Health.UNKNOWN, favorite = true),
                ch("fav-1", "Fav one", "AR", Health.WORKING, favorite = true),
            ),
            favorites = listOf("fav-2", "fav-1"),
        )
        assertEquals(
            listOf(
                "fav-2", "fav-1",
                "ar-working", "ar-likely-a", "ar-likely-b", "ar-unknown",
                "nocountry", "us-working", "us-likely",
            ),
            list.map { it.id },
        )
        assertEquals((1..9).toList(), list.map { it.number })
    }

    @Test
    fun nameOrderIgnoresCase() {
        val list = lineup(listOf(ch("b", "bravo"), ch("a", "Alpha"), ch("c", "CHARLIE")))
        assertEquals(listOf("a", "b", "c"), list.map { it.id })
    }

    @Test
    fun favoritesAreNotRepeatedAndBypassFilters() {
        // A broken favorite still keeps its slot; it is not listed again further down.
        val list = lineup(
            listOf(ch("fav", health = Health.DEAD, favorite = true), ch("other")),
            favorites = listOf("fav"),
        )
        assertEquals(listOf("fav", "other"), list.map { it.id })
    }

    @Test
    fun emptyCatalog() {
        assertTrue(lineup(emptyList()).isEmpty())
    }

    // ------------------------------------------------------------------ visibility

    @Test
    fun filterModes() {
        val working = ch("w", health = Health.WORKING)
        val likely = ch("l", health = Health.LIKELY)
        val unknown = ch("u", health = Health.UNKNOWN)
        val dead = ch("d", health = Health.DEAD)
        val all = listOf(working, likely, unknown, dead)
        fun ids(mode: FilterMode) = all.filter { visible(it, AppSettings(filterMode = mode)) }.map { it.id }
        assertEquals(listOf("w", "l"), ids(FilterMode.WORKING_ONLY))
        assertEquals(listOf("w", "l", "u"), ids(FilterMode.HIDE_DEAD))
        assertEquals(listOf("w", "l", "u", "d"), ids(FilterMode.ALL))
    }

    @Test
    fun hiddenIsNeverVisible() {
        assertFalse(visible(ch("h", hidden = true, health = Health.WORKING), AppSettings(filterMode = FilterMode.ALL)))
    }

    @Test
    fun nsfwOnlyWhenEnabled() {
        val c = ch("x", nsfw = true)
        assertFalse(visible(c, AppSettings()))
        assertTrue(visible(c, AppSettings(showNsfw = true)))
    }

    @Test
    fun countryFilter() {
        val s = AppSettings(countries = listOf("AR", "UY"))
        assertTrue(visible(ch("a", country = "AR"), s))
        assertFalse(visible(ch("b", country = "US"), s))
        assertFalse(visible(ch("c", country = null), s))
        assertTrue(visible(ch("d", country = null), AppSettings()))
    }

    @Test
    fun languageFilterKeepsChannelsWithUnknownLanguage() {
        val s = AppSettings(languages = listOf("spa"))
        assertTrue(visible(ch("a", languages = listOf("eng", "spa")), s))
        assertFalse(visible(ch("b", languages = listOf("eng")), s))
        assertTrue(visible(ch("c", languages = emptyList()), s))
    }

    @Test
    fun filteredChannelsAreLeftOutOfTheLineup() {
        val list = lineup(
            listOf(ch("ok"), ch("dead", health = Health.DEAD), ch("hidden", hidden = true), ch("adult", nsfw = true)),
        )
        assertEquals(listOf("ok"), list.map { it.id })
        assertEquals(1, list.single().number)
    }
}
