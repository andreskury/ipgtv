package com.andreskury.ipgtv.data.sync

import android.util.Xml
import com.andreskury.ipgtv.data.db.ProgramEntity
import com.andreskury.ipgtv.data.normalizeName
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import org.xmlpull.v1.XmlPullParser
import java.io.BufferedInputStream
import java.io.InputStream
import java.io.Reader
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.zip.GZIPInputStream

// ----------------------------------------------------------------------------- pipeline bundle

@Serializable
data class Bundle(
    val v: Int = 1,
    val generatedAt: Long = 0,
    val categories: Map<String, String> = emptyMap(),
    val countries: Map<String, BundleCountry> = emptyMap(),
    val channels: List<BundleChannel> = emptyList(),
)

@Serializable
data class BundleCountry(val name: String, val flag: String? = null)

@Serializable
data class BundleChannel(
    val id: String,
    val name: String,
    val country: String? = null,
    val cats: List<String> = emptyList(),
    val langs: List<String> = emptyList(),
    val logo: String? = null,
    val nsfw: Boolean = false,
    val epg: Boolean = false,
    val streams: List<BundleStream> = emptyList(),
)

@Serializable
data class BundleStream(
    val url: String,
    val feed: String? = null,
    val ref: String? = null,
    val ua: String? = null,
    val q: String? = null,
    val labels: List<String> = emptyList(),
    val st: String = "unchecked",
    val lastOk: Long? = null,
    val fails: Int = 0,
    val title: String? = null,
    val langs: List<String> = emptyList(),
    /** Best advertised video height from the server check. */
    val h: Int? = null,
)

/** Small persisted lookup tables (category and country names). */
@Serializable
data class CatalogMeta(
    val categories: Map<String, String> = emptyMap(),
    val countries: Map<String, BundleCountry> = emptyMap(),
)

// ----------------------------------------------------------------------------- M3U

data class M3uEntry(
    val name: String,
    val tvgId: String?,
    val logo: String?,
    val groups: List<String>,
    val url: String,
    val userAgent: String?,
    val referrer: String?,
)

object M3uParser {
    private val attr = Regex("""([\w-]+)="([^"]*)"""")

    fun parse(reader: Reader): List<M3uEntry> {
        val out = ArrayList<M3uEntry>()
        var info: Map<String, String> = emptyMap()
        var title: String? = null
        var ua: String? = null
        var ref: String? = null
        reader.buffered().lineSequence().forEach { raw ->
            val line = raw.trim()
            when {
                line.isEmpty() -> Unit
                line.startsWith("#EXTINF", ignoreCase = true) -> {
                    val comma = findTitleComma(line)
                    info = attr.findAll(line.substring(0, comma)).associate { it.groupValues[1].lowercase() to it.groupValues[2] }
                    title = if (comma < line.length) line.substring(comma + 1).trim() else ""
                    ua = info["http-user-agent"] ?: info["user-agent"]
                    ref = info["http-referrer"] ?: info["referrer"]
                }
                line.startsWith("#EXTVLCOPT", ignoreCase = true) -> {
                    val opt = line.substringAfter(':')
                    when {
                        opt.startsWith("http-user-agent=") -> ua = opt.substringAfter('=')
                        opt.startsWith("http-referrer=") -> ref = opt.substringAfter('=')
                    }
                }
                line.startsWith("#") -> Unit
                else -> {
                    val t = title
                    if (t != null) {
                        out += M3uEntry(
                            name = t,
                            tvgId = info["tvg-id"]?.takeIf { it.isNotBlank() },
                            logo = info["tvg-logo"]?.takeIf { it.isNotBlank() },
                            groups = info["group-title"]?.split(';')?.map { it.trim() }?.filter { it.isNotEmpty() } ?: emptyList(),
                            url = line,
                            userAgent = ua,
                            referrer = ref,
                        )
                    }
                    title = null; info = emptyMap(); ua = null; ref = null
                }
            }
        }
        return out
    }

    /** The title starts after the first comma that is outside quotes; [line].length when there is none. */
    private fun findTitleComma(line: String): Int {
        var inQuotes = false
        for (i in line.indices) {
            val c = line[i]
            if (c == '"') inQuotes = !inQuotes
            if (c == ',' && !inQuotes) return i
        }
        return line.length
    }

    private val quality = Regex("""\((\d{3,4}p)\)""")
    fun qualityOf(title: String): String? = quality.find(title)?.groupValues?.get(1)
    fun cleanTitle(title: String): String = title.replace(Regex("""\s*\(\d{3,4}p\)|\s*\[[^\]]*]"""), "").trim()
}

// ----------------------------------------------------------------------------- XMLTV

class XmltvParser(
    /** Our channel ids. */
    knownIds: Set<String>,
    /** normalized name → our channel id, used when ids don't line up (e.g. epg.pw). */
    private val byName: Map<String, String>,
    private val from: Long,
    private val to: Long,
    /** Pull parser source; swappable so JVM unit tests can use kxml2 instead of the Android stub. */
    private val newParser: () -> XmlPullParser = { Xml.newPullParser() },
) {
    private val known = knownIds
    private val knownLower = knownIds.associateBy { it.lowercase() }
    private val fmt = DateTimeFormatter.ofPattern("yyyyMMddHHmmss")

    private fun clean(text: String?): String? = text?.let { decodeEntities(it).trim() }

    fun parse(input: InputStream, sink: (ProgramEntity) -> Unit) {
        val stream = maybeGunzip(input)
        val p = newParser()
        p.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
        p.setInput(stream, null)
        val idMap = HashMap<String, String?>()

        var ev = p.eventType
        while (ev != XmlPullParser.END_DOCUMENT) {
            if (ev == XmlPullParser.START_TAG) {
                when (p.name) {
                    "channel" -> {
                        val xmlId = p.getAttributeValue(null, "id") ?: ""
                        val names = ArrayList<String>()
                        readChildren(p, "channel") { tag -> if (tag == "display-name") names += p.nextText() }
                        idMap[xmlId] = resolve(xmlId, names)
                    }
                    "programme" -> {
                        val xmlId = p.getAttributeValue(null, "channel") ?: ""
                        val ch = idMap.getOrPut(xmlId) { resolve(xmlId, emptyList()) }
                        val start = parseTime(p.getAttributeValue(null, "start"))
                        val stop = parseTime(p.getAttributeValue(null, "stop"))
                        if (ch == null || start == null || stop == null || stop < from || start > to) {
                            skip(p)
                        } else {
                            var title = ""; var sub: String? = null; var desc: String? = null
                            var cat: String? = null; var icon: String? = null
                            readChildren(p, "programme") { tag ->
                                when (tag) {
                                    "title" -> if (title.isEmpty()) title = p.nextText() else skip(p)
                                    "sub-title" -> sub = p.nextText()
                                    "desc" -> if (desc == null) desc = p.nextText() else skip(p)
                                    "category" -> if (cat == null) cat = p.nextText() else skip(p)
                                    "icon" -> { icon = p.getAttributeValue(null, "src"); skip(p) }
                                    else -> skip(p)
                                }
                            }
                            if (title.isNotBlank()) sink(ProgramEntity(0, ch, start, stop, clean(title)!!, clean(sub), clean(desc), clean(cat), icon))
                        }
                    }
                }
            }
            ev = p.next()
        }
    }

    private fun resolve(xmlId: String, names: List<String>): String? {
        if (xmlId in known) return xmlId
        val base = xmlId.substringBefore('@')
        if (base in known) return base
        knownLower[base.lowercase()]?.let { return it }
        for (n in names) byName[normalizeName(n)]?.let { return it }
        return byName[normalizeName(base.substringBeforeLast('.'))]
    }

    private inline fun readChildren(p: XmlPullParser, parent: String, onTag: (String) -> Unit) {
        while (true) {
            val e = p.next()
            if (e == XmlPullParser.END_TAG && p.name == parent) return
            if (e == XmlPullParser.END_DOCUMENT) return
            if (e == XmlPullParser.START_TAG) onTag(p.name)
        }
    }

    private fun skip(p: XmlPullParser) {
        if (p.eventType != XmlPullParser.START_TAG) return
        var depth = 1
        while (depth != 0) {
            when (p.next()) {
                XmlPullParser.END_TAG -> depth--
                XmlPullParser.START_TAG -> depth++
                XmlPullParser.END_DOCUMENT -> return
            }
        }
    }

    /** XMLTV: "20261130120000 +0000" (offset optional). */
    internal fun parseTime(s: String?): Long? {
        if (s == null || s.length < 14) return null
        return runCatching {
            val dt = LocalDateTime.parse(s.substring(0, 14), fmt)
            val off = s.substring(14).trim()
            val zone = if (off.length >= 5) ZoneOffset.of(off.substring(0, 3) + ":" + off.substring(3, 5)) else ZoneOffset.UTC
            dt.toInstant(zone).toEpochMilli()
        }.getOrNull()
    }

    companion object {
        fun maybeGunzip(input: InputStream): InputStream {
            val b = BufferedInputStream(input, 65536)
            b.mark(2)
            val m1 = b.read(); val m2 = b.read()
            b.reset()
            return if (m1 == 0x1f && m2 == 0x8b) GZIPInputStream(b, 65536) else b
        }
    }
}

private val entity = Regex("&(#x[0-9a-fA-F]+|#[0-9]+|amp|lt|gt|quot|apos|nbsp);")

/**
 * Decodes HTML entities left in text. Some guide sources escape twice (`&amp;amp;`), so after
 * the XML parser's own decoding the text still reads `&amp;`. Repeats until nothing changes,
 * a few times at most, for sources that escape more than twice.
 */
internal fun decodeEntities(text: String): String {
    var s = text
    repeat(3) {
        if ('&' !in s) return s
        val next = entity.replace(s) { m ->
            when (val e = m.groupValues[1]) {
                "amp" -> "&"; "lt" -> "<"; "gt" -> ">"; "quot" -> "\""; "apos" -> "'"; "nbsp" -> "\u00A0"
                else -> {
                    val code = if (e.startsWith("#x")) e.drop(2).toIntOrNull(16) else e.drop(1).toIntOrNull()
                    if (code != null && Character.isValidCodePoint(code)) String(Character.toChars(code)) else m.value
                }
            }
        }
        if (next == s) return s
        s = next
    }
    return s
}
