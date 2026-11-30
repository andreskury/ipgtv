package com.andreskury.ipgtv.data.sync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.StringReader

class M3uParserTest {
    private fun parse(text: String) = M3uParser.parse(StringReader(text.trimIndent()))

    @Test
    fun parsesAttributesTitleAndUrl() {
        val e = parse(
            """
            #EXTM3U x-tvg-url="http://example.com/guide.xml"
            #EXTINF:-1 tvg-id="Telefe.ar@SD" tvg-logo="http://img/telefe.png" group-title="General;News",Telefe (720p) [Geo-blocked]
            http://example.com/telefe.m3u8
            """,
        ).single()
        assertEquals("Telefe (720p) [Geo-blocked]", e.name)
        assertEquals("Telefe.ar@SD", e.tvgId)
        assertEquals("http://img/telefe.png", e.logo)
        assertEquals(listOf("General", "News"), e.groups)
        assertEquals("http://example.com/telefe.m3u8", e.url)
        assertNull(e.userAgent)
        assertNull(e.referrer)
    }

    @Test
    fun commaInsideQuotedAttributeIsNotTheTitleSeparator() {
        val e = parse(
            """
            #EXTINF:-1 tvg-name="News, Sports" group-title="A",Real Title
            http://x/1
            """,
        ).single()
        assertEquals("Real Title", e.name)
        assertEquals(listOf("A"), e.groups)
    }

    @Test
    fun blankAttributesBecomeNullOrEmpty() {
        val e = parse(
            """
            #EXTINF:-1 tvg-id="" tvg-logo="" group-title=" ; ",Name
            http://x/1
            """,
        ).single()
        assertNull(e.tvgId)
        assertNull(e.logo)
        assertEquals(emptyList<String>(), e.groups)
    }

    @Test
    fun attributeNamesAreCaseInsensitive() {
        val e = parse(
            """
            #EXTINF:-1 TVG-ID="abc" Group-Title="Kids",Name
            http://x/1
            """,
        ).single()
        assertEquals("abc", e.tvgId)
        assertEquals(listOf("Kids"), e.groups)
    }

    @Test
    fun userAgentAndReferrerFromExtinfAttributes() {
        val e = parse(
            """
            #EXTINF:-1 http-user-agent="Mozilla/5.0" http-referrer="https://ref.example/",Name
            http://x/1
            """,
        ).single()
        assertEquals("Mozilla/5.0", e.userAgent)
        assertEquals("https://ref.example/", e.referrer)
    }

    @Test
    fun shortUserAgentAndReferrerAttributeNames() {
        val e = parse(
            """
            #EXTINF:-1 user-agent="UA" referrer="R",Name
            http://x/1
            """,
        ).single()
        assertEquals("UA", e.userAgent)
        assertEquals("R", e.referrer)
    }

    @Test
    fun extvlcoptOverridesAndKeepsEverythingAfterFirstEquals() {
        val e = parse(
            """
            #EXTINF:-1 http-user-agent="FromAttr",Name
            #EXTVLCOPT:http-user-agent=Mozilla/5.0 (X11; Linux x86_64) a=b
            #EXTVLCOPT:http-referrer=https://site.example/page?x=1
            http://x/1
            """,
        ).single()
        assertEquals("Mozilla/5.0 (X11; Linux x86_64) a=b", e.userAgent)
        assertEquals("https://site.example/page?x=1", e.referrer)
    }

    @Test
    fun optionsDoNotLeakIntoTheNextEntry() {
        val list = parse(
            """
            #EXTINF:-1,First
            #EXTVLCOPT:http-user-agent=UA1
            #EXTVLCOPT:http-referrer=R1
            http://x/1
            #EXTINF:-1 tvg-id="second",Second
            http://x/2
            """,
        )
        assertEquals(2, list.size)
        assertEquals("UA1", list[0].userAgent)
        assertNull(list[1].userAgent)
        assertNull(list[1].referrer)
        assertEquals("second", list[1].tvgId)
        assertNull(list[0].tvgId)
    }

    @Test
    fun skipsOrphanUrlsCommentsBlankLinesAndOtherTags() {
        val list = parse(
            """
            #EXTM3U
            http://orphan/without-extinf

            # a comment
            #EXTINF:-1,One
            #EXTGRP:ignored
            #KODIPROP:inputstream=adaptive

            http://x/1
            http://orphan/after-url
            """,
        )
        assertEquals(listOf("One"), list.map { it.name })
        assertEquals("http://x/1", list.single().url)
    }

    @Test
    fun handlesCrLfAndSurroundingWhitespace() {
        val list = M3uParser.parse(StringReader("#EXTM3U\r\n  #EXTINF:-1 tvg-id=\"a\",  Spaced Name  \r\n  http://x/1  \r\n"))
        val e = list.single()
        assertEquals("Spaced Name", e.name)
        assertEquals("http://x/1", e.url)
    }

    @Test
    fun lowercaseExtinfTagIsAccepted() {
        val list = parse(
            """
            #extinf:-1,Lower
            http://x/1
            """,
        )
        assertEquals("Lower", list.single().name)
    }

    @Test
    fun extinfWithoutCommaKeepsItsAttributes() {
        val e = parse(
            """
            #EXTINF:-1 tvg-id="abc" tvg-logo="http://img/a.png"
            http://x/1
            """,
        ).single()
        assertEquals("", e.name)
        assertEquals("abc", e.tvgId)
        assertEquals("http://img/a.png", e.logo)
    }

    @Test
    fun emptyInput() {
        assertTrue(parse("").isEmpty())
        assertTrue(parse("#EXTM3U").isEmpty())
    }

    @Test
    fun qualityAndCleanTitle() {
        assertEquals("720p", M3uParser.qualityOf("Telefe (720p) [Geo-blocked]"))
        assertEquals("1080p", M3uParser.qualityOf("X (1080p)"))
        assertNull(M3uParser.qualityOf("No quality"))
        assertNull(M3uParser.qualityOf("Channel (4K)"))
        assertEquals("Telefe", M3uParser.cleanTitle("Telefe (720p) [Geo-blocked]"))
        assertEquals("Canal 9", M3uParser.cleanTitle("Canal 9 [Not 24/7] [Geo-blocked]"))
        assertEquals("Plain", M3uParser.cleanTitle("  Plain "))
    }
}
