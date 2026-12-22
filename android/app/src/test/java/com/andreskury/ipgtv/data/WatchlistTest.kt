package com.andreskury.ipgtv.data

import com.andreskury.ipgtv.data.db.ProgramEntity
import org.junit.Assert.assertEquals
import org.junit.Test

class WatchlistTest {
    private val now = 1_000_000_000L
    private val h = 3_600_000L
    private fun p(ch: String, startH: Long, title: String) = ProgramEntity(0, ch, now + startH * h, now + (startH + 1) * h, title, null, null, null, null)

    @Test fun keepsTheFirstAiringOfEachTitle() {
        val got = Watchlist.pick("news", listOf(p("a", 5, "World News"), p("b", 2, "World News"), p("a", 3, "Night News")), setOf("a", "b"), emptySet(), now)
        assertEquals(listOf("b" to "World News", "a" to "Night News"), got.map { it.channelId to it.title })
    }

    @Test fun skipsStartedFarAwayUnknownChannelsAndHandled() {
        val programs = listOf(p("a", -1, "News now"), p("a", 40, "News later"), p("x", 2, "News elsewhere"), p("a", 3, "News done"), p("a", 4, "News ok"))
        val got = Watchlist.pick("NEWS", programs, setOf("a"), setOf(Watchlist.key("a", now + 3 * h)), now)
        assertEquals(listOf("News ok"), got.map { it.title })
    }

    @Test fun capsPerKeyword() {
        val programs = (1L..20L).map { p("a", it, "Match $it") }
        assertEquals(Watchlist.MAX_PER_KEYWORD, Watchlist.pick("match", programs, setOf("a"), emptySet(), now).size)
    }
}
