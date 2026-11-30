package com.andreskury.ipgtv.data

/**
 * The numbered lineup the user zaps through: [favorites] in their saved order, then every other
 * [visible] channel, home country first, then by health, then by name. Numbers start at 1.
 */
fun buildLineup(all: Map<String, Channel>, favorites: List<Channel>, s: AppSettings): List<Channel> {
    val favIds = favorites.mapTo(HashSet()) { it.id }
    val rest = all.values.asSequence()
        .filter { it.id !in favIds && visible(it, s) }
        .sortedWith(
            compareBy<Channel> { if (it.country == s.homeCountry) 0 else 1 }
                .thenBy { it.health.ordinal }
                .thenBy { it.name.lowercase() }
        ).toList()
    return (favorites + rest).mapIndexed { i, c -> c.copy(number = i + 1) }
}

/** Whether a non-favorite channel makes it into the lineup under the user's filters. */
fun visible(c: Channel, s: AppSettings): Boolean {
    if (c.hidden) return false
    if (c.nsfw && !s.showNsfw) return false
    if (s.countries.isNotEmpty() && c.country !in s.countries) return false
    if (s.languages.isNotEmpty() && c.languages.isNotEmpty() && c.languages.none { it in s.languages }) return false
    return when (s.filterMode) {
        FilterMode.WORKING_ONLY -> c.health.ordinal <= Health.LIKELY.ordinal
        FilterMode.HIDE_DEAD -> c.health != Health.DEAD
        FilterMode.ALL -> true
    }
}
