package com.andreskury.ipgtv.data

import com.andreskury.ipgtv.data.db.ChannelEntity
import com.andreskury.ipgtv.data.db.StreamEntity
import com.andreskury.ipgtv.data.db.StreamStat
import kotlinx.serialization.Serializable

/** Ordered best → worst. */
@Serializable
enum class Health { WORKING, LIKELY, UNKNOWN, DEAD }

data class Stream(
    val entity: StreamEntity,
    val stat: StreamStat?,
    val health: Health,
) {
    val url get() = entity.url

    /** Best known height: seen on this TV > advertised by the stream > playlist label. */
    val height: Int? get() = stat?.lastHeight ?: entity.height ?: entity.quality?.let { QUALITY_HEIGHT.find(it)?.groupValues?.get(1)?.toIntOrNull() }
    val qualityVerified: Boolean get() = stat?.lastHeight != null
    val languages: List<String> get() = entity.languages.split(',').filter { it.isNotBlank() }
    val labels: List<String> get() = entity.labels.split(',').filter { it.isNotBlank() }
}

/** "720p" → 720. Compiled once: [Stream.height] is read for every stream on each catalog build. */
private val QUALITY_HEIGHT = Regex("(\\d{3,4})p")

fun qualityLabel(h: Int?): String? = when {
    h == null -> null
    h >= 2000 -> "4K"
    h >= 1000 -> "1080p"
    h >= 700 -> "720p"
    h >= 520 -> "576p"
    else -> "${h}p"
}

private val LANG_NAMES = mapOf(
    "eng" to "English", "spa" to "Spanish", "por" to "Portuguese", "fra" to "French", "deu" to "German",
    "ita" to "Italian", "ara" to "Arabic", "rus" to "Russian", "zho" to "Chinese", "cmn" to "Mandarin",
    "yue" to "Cantonese", "hin" to "Hindi", "jpn" to "Japanese", "kor" to "Korean", "tur" to "Turkish",
    "nld" to "Dutch", "pol" to "Polish", "ukr" to "Ukrainian", "fas" to "Persian", "heb" to "Hebrew",
    "ell" to "Greek", "ron" to "Romanian", "hun" to "Hungarian", "ces" to "Czech", "swe" to "Swedish",
    "vie" to "Vietnamese", "tha" to "Thai", "ind" to "Indonesian", "msa" to "Malay", "tgl" to "Tagalog",
    "cat" to "Catalan", "glg" to "Galician", "eus" to "Basque", "srp" to "Serbian", "hrv" to "Croatian",
    "bul" to "Bulgarian", "urd" to "Urdu", "ben" to "Bengali", "tam" to "Tamil", "aze" to "Azerbaijani",
)

/** "spa" / "es" / "es-419" → "Spanish". */
fun languageName(code: String?): String? {
    if (code.isNullOrBlank() || code == "und" || code == "mul") return null
    val c = code.lowercase()
    LANG_NAMES[c]?.let { return it }
    val name = java.util.Locale.forLanguageTag(c).getDisplayLanguage(java.util.Locale.ENGLISH)
    return name.takeIf { it.isNotBlank() && !it.equals(c, true) } ?: code
}

data class Channel(
    val id: String,
    val name: String,
    val country: String?,
    val categories: List<String>,
    val languages: List<String>,
    val logo: String?,
    val nsfw: Boolean,
    val hasEpg: Boolean,
    val streams: List<Stream>,
    val health: Health,
    val favorite: Boolean,
    val hidden: Boolean,
    /** Position in the lineup (1-based). 0 when not in the lineup. */
    val number: Int = 0,
) {
    /** Best quality among streams that aren't known broken. */
    val bestQuality: String? get() = qualityLabel(streams.filter { it.health != Health.DEAD }.mapNotNull { it.height }.maxOrNull())
    /** All audio languages offered across sources. */
    val streamLanguages: List<String> get() = streams.flatMap { it.languages }.distinct()
}

object Fallback {
    /**
     * Which source to try after [failed] stops working, skipping [tried] URLs: first one of the
     * same quality and audio language(s), then one with the same language(s), then the next best
     * (streams are already ordered best first). null when every source was tried.
     */
    fun next(streams: List<Stream>, failed: Int, tried: Set<String>): Int? {
        val f = streams.getOrNull(failed)
        val left = streams.withIndex().filter { (i, s) -> i != failed && s.url !in tried }
        if (f == null) return left.firstOrNull()?.index
        val langs = f.languages.toSet()
        return (left.firstOrNull { (_, s) -> s.height == f.height && s.languages.toSet() == langs }
            ?: left.firstOrNull { (_, s) -> s.languages.toSet() == langs }
            ?: left.firstOrNull())?.index
    }
}

object Zap {
    /**
     * The channel [delta] steps from [from] in [list] (wrapping), passing over channels [playable]
     * rejects. Falls back to the plain adjacent channel when no other channel is playable.
     */
    fun <T> step(list: List<T>, from: Int, delta: Int, playable: (T) -> Boolean): T {
        val n = list.size
        val dir = if (delta < 0) -1 else 1
        fun at(i: Int) = list[((i % n) + n) % n]
        if (from < 0) return at(0)
        val start = from + delta
        for (k in 0 until n) {
            val c = at(start + k * dir)
            if (playable(c)) return c
        }
        return at(start)
    }
}

object HealthRules {
    private const val DAY = 86_400_000L

    fun stream(s: StreamEntity, stat: StreamStat?, now: Long): Health {
        if (stat != null) {
            val okAt = maxOf(stat.lastSuccess ?: 0, if (stat.probeOk == true) stat.lastProbe ?: 0 else 0)
            val failAt = maxOf(stat.lastFailure ?: 0, if (stat.probeOk == false) stat.lastProbe ?: 0 else 0)
            if (okAt > 0 && okAt >= failAt && now - okAt < 3 * DAY) return Health.WORKING
            if (failAt > okAt && now - failAt < 3 * DAY) {
                // Local evidence beats the server: this is what actually happens from this home network.
                return if (stat.consecutiveFailures >= 2 || stat.probeOk == false) Health.DEAD else Health.UNKNOWN
            }
        }
        return when (s.serverStatus) {
            "ok" -> Health.LIKELY
            "error" -> if (s.serverFails >= 3) Health.DEAD else Health.UNKNOWN
            // blocked/timeout from a US datacenter often still work from Argentina
            else -> Health.UNKNOWN
        }
    }

    fun build(c: ChannelEntity, streams: List<StreamEntity>, stats: Map<String, StreamStat>, now: Long, fav: Boolean, hidden: Boolean): Channel {
        val ss = streams.map { Stream(it, stats[it.url], stream(it, stats[it.url], now)) }
            // Best health first; among equals, highest quality; then playlist order.
            .sortedWith(compareBy<Stream> { it.health.ordinal }.thenByDescending { it.height ?: 0 }.thenBy { it.entity.position })
        return Channel(
            id = c.id,
            name = c.name,
            country = c.country,
            categories = c.categories.split(',').filter { it.isNotBlank() },
            languages = c.languages.split(',').filter { it.isNotBlank() },
            logo = c.logo,
            nsfw = c.nsfw,
            hasEpg = c.hasEpg,
            streams = ss,
            health = ss.firstOrNull()?.health ?: Health.DEAD,
            favorite = fav,
            hidden = hidden,
        )
    }
}

fun normalizeName(s: String): String =
    s.lowercase()
        .replace(Regex("\\(.*?\\)|\\[.*?]"), "")
        .replace(Regex("\\b(hd|sd|fhd|uhd|4k|tv|channel|canal)\\b"), "")
        .replace(Regex("[^\\p{L}\\p{N}]+"), "")

/**
 * Guide filter chips: favorites, all, then every category in [lineup] (biggest first, with its channel count),
 * then "Other" for channels without a category. Keys: "fav", "all", "cat:<id>", "cat:" (uncategorized).
 */
fun channelFilters(lineup: List<Channel>, categoryNames: Map<String, String>): List<Pair<String, String>> = buildList {
    if (lineup.any { it.favorite }) add("fav" to "Favorites")
    add("all" to "All · ${lineup.size}")
    lineup.flatMap { it.categories }.groupingBy { it }.eachCount().entries
        .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
        .forEach { (id, n) -> add("cat:$id" to "${categoryNames[id] ?: id.replaceFirstChar { it.uppercase() }} · $n") }
    lineup.count { it.categories.isEmpty() }.takeIf { it > 0 }?.let { add("cat:" to "Other · $it") }
}

/** Applies a [channelFilters] key. */
fun List<Channel>.filterBy(key: String): List<Channel> = when {
    key == "fav" -> filter { it.favorite }
    key == "cat:" -> filter { it.categories.isEmpty() }
    key.startsWith("cat:") -> key.removePrefix("cat:").let { c -> filter { c in it.categories } }
    else -> this
}
