package com.andreskury.ipgtv.data

import com.andreskury.ipgtv.data.db.WatchEvent
import kotlin.math.pow

/** A recommended channel and a short "why", e.g. "Because you watch News". */
data class Pick(val channel: Channel, val reason: String)

data class DiscoverRow(val key: String, val title: String, val picks: List<Pick>)

/**
 * Channel recommendations from viewing history. Everything runs on the TV: plays started from the phone
 * companion are played (and recorded) by the TV too, so both screens share one history.
 *
 * Taste = watch time per category, country and audio language (half-life of 14 days), plus favorites as a
 * smaller signal so a fresh install with a few favorites still gets picks. Recommendations only come from
 * the lineup and leave out favorites, channels already watched, hidden and broken ones.
 */
object Discover {
    private const val HALF_LIFE = 14 * 86_400_000L
    /** Total seconds after which a channel counts as already known (same bar as auto favorites). */
    private const val KNOWN_SECONDS = 120L
    /** A favorite counts like this many minutes of recent viewing. */
    private const val FAVORITE_MINUTES = 20.0
    private const val ROW = 16
    private const val MIN_ROW = 3

    private class Taste(
        val categories: Map<String, Double>,
        val countries: Map<String, Double>,
        val languages: Map<String, Double>,
        /** Channels watched, strongest first. */
        val seeds: List<Channel>,
    ) {
        val empty get() = categories.isEmpty() && countries.isEmpty() && languages.isEmpty()
    }

    fun build(
        all: Map<String, Channel>,
        lineup: List<Channel>,
        watch: List<WatchEvent>,
        now: Long,
        categoryNames: Map<String, String> = emptyMap(),
        countryNames: Map<String, String> = emptyMap(),
    ): List<DiscoverRow> {
        val catName = { id: String -> categoryNames[id] ?: id.replaceFirstChar { it.uppercase() } }
        val countryName = { code: String -> countryNames[code] ?: code }

        val totals = HashMap<String, Long>()
        for (e in watch) totals.merge(e.channelId, e.seconds, Long::plus)
        val known = totals.filterValues { it >= KNOWN_SECONDS }.keys
        val taste = taste(all, watch, now)

        // Channel.bestQuality and streamLanguages are recomputed on every read (regex per stream): read them once.
        val candidates = lineup.filter { !it.favorite && !it.hidden && it.health != Health.DEAD && it.id !in known }
            .map { c -> Candidate(c, quality(c), langsOf(c)).also { it.local = local(it, taste) } }
        if (candidates.isEmpty()) return emptyList()

        val used = HashSet<String>()
        val rows = ArrayList<DiscoverRow>()
        fun add(key: String, title: String, ranked: Sequence<Pick>) {
            val picks = ranked.filter { it.channel.id !in used }.take(ROW).toList()
            if (picks.size < MIN_ROW) return
            picks.mapTo(used) { it.channel.id }
            rows += DiscoverRow(key, title, picks)
        }

        if (!taste.empty) {
            // Top picks: best overall match with the taste profile.
            add("top", "Top picks for you", candidates.asSequence()
                .mapNotNull { k -> affinity(k, taste)?.let { it + k.quality to k } }
                .sortedByDescending { it.first }
                .map { (_, k) -> Pick(k.c, topReason(k, taste, catName, countryName)) })

            // Because you watched <channel>: closest channels to the three most watched.
            for (seed in taste.seeds.take(3)) {
                val seedLangs = langsOf(seed)
                add("seed:${seed.id}", "Because you watched ${seed.name}", candidates.asSequence()
                    .mapNotNull { k -> similarity(k, seed, seedLangs)?.let { it + k.quality to k.c } }
                    .sortedByDescending { it.first }
                    .map { (_, c) -> Pick(c, sharedReason(c, seed, catName, countryName)) })
            }

            // More of the two favourite categories.
            for (cat in taste.categories.entries.sortedByDescending { it.value }.take(2).map { it.key }) {
                add("cat:$cat", "More ${catName(cat)}", candidates.asSequence()
                    .filter { cat in it.c.categories }
                    .sortedByDescending { it.local }
                    .map { k -> Pick(k.c, k.c.country?.let(countryName) ?: catName(cat)) })
            }
        }

        // Something different: the best channel of each category never watched. Also the cold-start row.
        val byCategory = HashMap<String, MutableList<Candidate>>()
        for (k in candidates) for (cat in k.c.categories) if (cat !in taste.categories) byCategory.getOrPut(cat) { ArrayList() } += k
        add("new", if (taste.empty) "Good places to start" else "Something different", byCategory.entries.asSequence()
            .mapNotNull { (cat, list) -> list.filter { it.c.id !in used }.maxByOrNull { it.local }?.let { it to cat } }
            .distinctBy { it.first.c.id }
            .sortedByDescending { it.first.local }
            .map { (k, cat) -> Pick(k.c, "Try ${catName(cat)}") })

        return rows
    }

    private class Candidate(val c: Channel, val quality: Double, val langs: List<String>) {
        /** Fit with where and in what language the user watches, plus playability. */
        var local = 0.0
    }

    private fun langsOf(c: Channel) = c.languages.ifEmpty { c.streamLanguages }

    private fun local(k: Candidate, t: Taste) = (t.countries[k.c.country] ?: 0.0) * 4 + langShare(k, t) * 3 + k.quality

    private fun taste(all: Map<String, Channel>, watch: List<WatchEvent>, now: Long): Taste {
        val weight = HashMap<String, Double>()
        for (e in watch) {
            val decay = 0.5.pow((now - e.startedAt).coerceAtLeast(0).toDouble() / HALF_LIFE)
            weight.merge(e.channelId, e.seconds / 60.0 * decay, Double::plus)
        }
        val seeds = weight.entries.sortedByDescending { it.value }
            .mapNotNull { all[it.key] }.filter { !it.hidden }
        for (c in all.values) if (c.favorite && !c.hidden) weight.merge(c.id, FAVORITE_MINUTES, Double::plus)

        val cats = HashMap<String, Double>()
        val countries = HashMap<String, Double>()
        val langs = HashMap<String, Double>()
        var total = 0.0
        for ((id, w) in weight) {
            val c = all[id] ?: continue
            total += w
            c.categories.forEach { cats.merge(it, w / c.categories.size, Double::plus) }
            c.country?.let { countries.merge(it, w, Double::plus) }
            val l = langsOf(c)
            l.forEach { langs.merge(it, w / l.size, Double::plus) }
        }
        if (total <= 0) return Taste(emptyMap(), emptyMap(), emptyMap(), emptyList())
        fun share(m: Map<String, Double>) = m.mapValues { it.value / total }.filterValues { it >= 0.05 }
        return Taste(share(cats), share(countries), share(langs), seeds)
    }

    private fun langShare(k: Candidate, t: Taste): Double = k.langs.maxOfOrNull { t.languages[it] ?: 0.0 } ?: 0.0

    /** Score against the taste profile, or null when no category matches. */
    private fun affinity(k: Candidate, t: Taste): Double? {
        // Category drives the match; country and language alone make weak picks.
        val catScore = k.c.categories.sumOf { t.categories[it] ?: 0.0 }
        if (catScore <= 0.0) return null
        return catScore * 10 + (t.countries[k.c.country] ?: 0.0) * 4 + langShare(k, t) * 3
    }

    /** The strongest part of [affinity]. Built only for channels that make it into the row. */
    private fun topReason(k: Candidate, t: Taste, catName: (String) -> String, countryName: (String) -> String): String {
        val c = k.c
        val bestCat = c.categories.maxBy { t.categories[it] ?: 0.0 }
        val catScore = c.categories.sumOf { t.categories[it] ?: 0.0 } * 10
        val countryScore = (t.countries[c.country] ?: 0.0) * 4
        return if (countryScore > catScore && c.country != null) "More from ${countryName(c.country)}" else "Because you watch ${catName(bestCat)}"
    }

    /** How close [c] is to [seed]; null when they share no category (or, for an uncategorized seed, no country). */
    private fun similarity(k: Candidate, seed: Channel, seedLangs: List<String>): Double? {
        val c = k.c
        val shared = c.categories.count { it in seed.categories }
        val sameCountry = c.country != null && c.country == seed.country
        if (shared == 0 && !(seed.categories.isEmpty() && sameCountry)) return null
        val sharedLang = k.langs.any { it in seedLangs }
        return shared * 10.0 + (if (sameCountry) 4 else 0) + (if (sharedLang) 2 else 0)
    }

    private fun sharedReason(c: Channel, seed: Channel, catName: (String) -> String, countryName: (String) -> String): String {
        val cat = c.categories.firstOrNull { it in seed.categories }?.let(catName)
        val country = c.country?.takeIf { it == seed.country }?.let(countryName)
        return listOfNotNull(cat, country).joinToString(" · ").ifEmpty { "Like ${seed.name}" }
    }

    /** Tie-breaker that favours channels likely to play well: health, picture quality, guide data. */
    private fun quality(c: Channel): Double {
        val health = when (c.health) { Health.WORKING -> 1.5; Health.LIKELY -> 1.0; else -> 0.0 }
        val q = when (c.bestQuality) { "4K", "1080p" -> 0.6; "720p" -> 0.4; null -> 0.0; else -> 0.2 }
        return health + q + (if (c.hasEpg) 0.3 else 0.0)
    }
}
