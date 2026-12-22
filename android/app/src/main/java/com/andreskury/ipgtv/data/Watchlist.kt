package com.andreskury.ipgtv.data

import com.andreskury.ipgtv.data.db.ProgramEntity

/**
 * Keyword watchlist: programmes whose title contains a watched keyword get a reminder
 * automatically after each guide update.
 */
object Watchlist {
    /** How far ahead matches are reminded. */
    const val AHEAD_MS = 36 * 3_600_000L
    /** Reminders added per keyword and update, so a broad word can't flood the TV with pop-ups. */
    const val MAX_PER_KEYWORD = 8

    fun key(channelId: String, start: Long) = "$channelId|$start"

    fun matches(keyword: String, title: String): Boolean = normalizeName(title).contains(normalizeName(keyword))

    /**
     * Which of [programs] (already matched by the database) to remind for [keyword]: upcoming, on
     * [channels] the user has, not yet [handled], and only the first airing of each title (reruns
     * would otherwise each pop up).
     */
    fun pick(
        keyword: String,
        programs: List<ProgramEntity>,
        channels: Set<String>,
        handled: Set<String>,
        now: Long,
    ): List<ProgramEntity> = programs.asSequence()
        .filter { it.start > now && it.start <= now + AHEAD_MS && it.channelId in channels && matches(keyword, it.title) }
        .sortedBy { it.start }
        .distinctBy { normalizeName(it.title) }
        .filter { key(it.channelId, it.start) !in handled }
        .take(MAX_PER_KEYWORD)
        .toList()
}
