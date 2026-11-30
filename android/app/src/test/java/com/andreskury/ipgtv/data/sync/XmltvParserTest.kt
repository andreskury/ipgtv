package com.andreskury.ipgtv.data.sync

import com.andreskury.ipgtv.data.db.ProgramEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.kxml2.io.KXmlParser
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.time.OffsetDateTime
import java.util.zip.GZIPOutputStream

class XmltvParserTest {
    private val from = utc("2026-11-30T00:00:00Z")
    private val to = utc("2026-12-02T00:00:00Z")

    private fun utc(iso: String) = OffsetDateTime.parse(iso).toInstant().toEpochMilli()

    private fun parser(known: Set<String> = setOf("Telefe.ar", "TN.ar"), byName: Map<String, String> = emptyMap()) =
        XmltvParser(known, byName, from, to) { KXmlParser() }

    private fun run(xml: String, p: XmltvParser = parser()): List<ProgramEntity> =
        run(xml.trimIndent().toByteArray(), p)

    private fun run(bytes: ByteArray, p: XmltvParser): List<ProgramEntity> {
        val out = ArrayList<ProgramEntity>()
        p.parse(ByteArrayInputStream(bytes)) { out += it }
        return out
    }

    // ------------------------------------------------------------------ time

    @Test
    fun parseTimeWithOffsets() {
        val p = parser()
        assertEquals(utc("2026-11-30T12:00:00Z"), p.parseTime("20261130120000 +0000"))
        assertEquals(utc("2026-11-30T15:00:00Z"), p.parseTime("20261130120000 -0300"))
        assertEquals(utc("2026-11-30T06:30:00Z"), p.parseTime("20261130120000 +0530"))
        assertEquals(utc("2026-11-30T11:00:00Z"), p.parseTime("20261130120000+0100"))
    }

    @Test
    fun parseTimeWithoutOffsetIsUtc() {
        assertEquals(utc("2026-11-30T12:34:56Z"), parser().parseTime("20261130123456"))
    }

    @Test
    fun parseTimeRejectsBadInput() {
        val p = parser()
        assertNull(p.parseTime(null))
        assertNull(p.parseTime(""))
        assertNull(p.parseTime("202611301200"))
        assertNull(p.parseTime("2026113012000x +0000"))
        assertNull(p.parseTime("20261340120000 +0000"))
        assertNull(p.parseTime("20261130120000 +9900"))
    }

    // ------------------------------------------------------------------ documents

    @Test
    fun parsesProgrammeFields() {
        val list = run(
            """
            <?xml version="1.0" encoding="UTF-8"?>
            <tv>
              <channel id="Telefe.ar"><display-name>Telefe</display-name></channel>
              <programme start="20261130120000 -0300" stop="20261130130000 -0300" channel="Telefe.ar">
                <title lang="es"> Noticias </title>
                <title lang="en">News</title>
                <sub-title>Edición central</sub-title>
                <desc lang="es">Primera</desc>
                <desc lang="en">Second</desc>
                <category>News</category>
                <category>Current affairs</category>
                <icon src="http://img/p.png" />
                <credits><actor>Someone</actor></credits>
                <rating system="x"><value>G</value></rating>
              </programme>
            </tv>
            """,
        )
        val p = list.single()
        assertEquals("Telefe.ar", p.channelId)
        assertEquals(utc("2026-11-30T15:00:00Z"), p.start)
        assertEquals(utc("2026-11-30T16:00:00Z"), p.stop)
        assertEquals("Noticias", p.title)
        assertEquals("Edición central", p.subtitle)
        assertEquals("Primera", p.description)
        assertEquals("News", p.category)
        assertEquals("http://img/p.png", p.icon)
    }

    @Test
    fun decodesDoubleEscapedEntities() {
        val p = run(
            """
            <tv>
              <programme start="20261130120000 +0000" stop="20261130130000 +0000" channel="TN.ar">
                <title>Rock &amp;amp; Roll</title>
                <desc>Blues &amp;amp; Grunge &amp;#39;90s &amp;lt;live&amp;gt;</desc>
              </programme>
            </tv>
            """,
        ).single()
        assertEquals("Rock & Roll", p.title)
        assertEquals("Blues & Grunge '90s <live>", p.description)
    }

    @Test
    fun decodeEntitiesLeavesPlainTextAlone() {
        assertEquals("AT&T 5 & 6", decodeEntities("AT&T 5 & 6"))
        assertEquals("&unknown;", decodeEntities("&unknown;"))
        assertEquals("é – ok", decodeEntities("&#233; &#x2013; ok"))
    }

    @Test
    fun missingOptionalFieldsAreNull() {
        val p = run(
            """
            <tv>
              <programme start="20261130120000 +0000" stop="20261130130000 +0000" channel="TN.ar"><title>Only title</title></programme>
            </tv>
            """,
        ).single()
        assertEquals("Only title", p.title)
        assertNull(p.subtitle)
        assertNull(p.description)
        assertNull(p.category)
        assertNull(p.icon)
    }

    @Test
    fun skipsProgrammesWithoutTitleOrTimesOrKnownChannel() {
        val list = run(
            """
            <tv>
              <programme start="20261130120000 +0000" stop="20261130130000 +0000" channel="TN.ar"><desc>No title</desc></programme>
              <programme start="20261130120000 +0000" stop="20261130130000 +0000" channel="TN.ar"><title>   </title></programme>
              <programme start="20261130120000 +0000" channel="TN.ar"><title>No stop</title></programme>
              <programme stop="20261130130000 +0000" channel="TN.ar"><title>No start</title></programme>
              <programme start="garbage" stop="20261130130000 +0000" channel="TN.ar"><title>Bad start</title></programme>
              <programme start="20261130120000 +0000" stop="20261130130000 +0000" channel="Unknown.us"><title>Unknown</title></programme>
              <programme start="20261130120000 +0000" stop="20261130130000 +0000"><title>No channel attr</title></programme>
              <programme start="20261130140000 +0000" stop="20261130150000 +0000" channel="TN.ar"><title>Kept</title></programme>
            </tv>
            """,
        )
        assertEquals(listOf("Kept"), list.map { it.title })
    }

    @Test
    fun keepsOnlyProgrammesOverlappingTheWindow() {
        val list = run(
            """
            <tv>
              <programme start="20261129200000 +0000" stop="20261129230000 +0000" channel="TN.ar"><title>Ended before</title></programme>
              <programme start="20261129230000 +0000" stop="20261130010000 +0000" channel="TN.ar"><title>Straddles start</title></programme>
              <programme start="20261201230000 +0000" stop="20261202010000 +0000" channel="TN.ar"><title>Straddles end</title></programme>
              <programme start="20261202010000 +0000" stop="20261202020000 +0000" channel="TN.ar"><title>Starts after</title></programme>
            </tv>
            """,
        )
        assertEquals(listOf("Straddles start", "Straddles end"), list.map { it.title })
    }

    @Test
    fun resolvesChannelIdsByFeedSuffixCaseAndDisplayName() {
        val p = parser(
            known = setOf("Telefe.ar", "TN.ar", "C5N.ar"),
            byName = mapOf("eltrece" to "ElTrece.ar", "c5n" to "C5N.ar"),
        )
        val list = run(
            """
            <tv>
              <channel id="xyz-123"><display-name>Unrelated</display-name><display-name>El Trece HD</display-name></channel>
              <programme start="20261130120000 +0000" stop="20261130130000 +0000" channel="Telefe.ar@SD"><title>Feed suffix</title></programme>
              <programme start="20261130120000 +0000" stop="20261130130000 +0000" channel="tn.AR"><title>Case</title></programme>
              <programme start="20261130120000 +0000" stop="20261130130000 +0000" channel="xyz-123"><title>Display name</title></programme>
              <programme start="20261130120000 +0000" stop="20261130130000 +0000" channel="C5N.us"><title>Id name part</title></programme>
            </tv>
            """,
            p,
        )
        assertEquals(
            listOf("Telefe.ar", "TN.ar", "ElTrece.ar", "C5N.ar"),
            list.map { it.channelId },
        )
    }

    @Test
    fun readsGzippedInput() {
        val xml = """<tv><programme start="20261130120000 +0000" stop="20261130130000 +0000" channel="TN.ar"><title>Gz</title></programme></tv>"""
        val bos = ByteArrayOutputStream()
        GZIPOutputStream(bos).use { it.write(xml.toByteArray()) }
        val list = run(bos.toByteArray(), parser())
        assertEquals("Gz", list.single().title)
    }

    @Test
    fun emptyGuideProducesNothing() {
        assertTrue(run("<tv></tv>").isEmpty())
        assertTrue(run("<tv/>").isEmpty())
    }
}
