package com.andreskury.ipgtv.data

import com.andreskury.ipgtv.data.db.FavoriteEntity
import com.andreskury.ipgtv.data.db.HiddenEntity
import com.andreskury.ipgtv.data.db.SourceEntity
import com.andreskury.ipgtv.data.db.StreamStat
import com.andreskury.ipgtv.data.db.WatchEvent
import kotlinx.serialization.Serializable

/**
 * Everything on the TV that a reinstall would lose and a catalog refresh can't bring back:
 * settings, favorites (in order), hidden channels, custom M3U/XMLTV sources, watch history
 * (auto favorites and Discover learn from it) and what this TV learned about each stream.
 */
@Serializable
data class Backup(
    val app: String = "ipgtv",
    val version: Int = 1,
    val createdAt: Long = 0,
    val settings: AppSettings,
    val favorites: List<FavoriteEntity> = emptyList(),
    val hidden: List<HiddenEntity> = emptyList(),
    val sources: List<SourceEntity> = emptyList(),
    val watch: List<WatchEvent> = emptyList(),
    val streamStats: List<StreamStat> = emptyList(),
)

/** Pure merge rules for [Repository.restore], kept apart so they can be unit tested. */
object BackupMerge {
    /** Favorites here keep their order; ones only in the backup follow, in the backup's order. */
    fun favorites(here: List<String>, backup: List<FavoriteEntity>): List<String> =
        here + backup.sortedBy { it.position }.map { it.channelId }.filter { it !in here }.distinct()

    /** Sources from the backup that aren't here yet (same type and URL), with fresh ids. */
    fun sources(here: List<SourceEntity>, backup: List<SourceEntity>): List<SourceEntity> {
        val have = here.mapTo(HashSet()) { it.type to it.url }
        return backup.filter { (it.type to it.url) !in have }.distinctBy { it.type to it.url }.map { it.copy(id = 0) }
    }

    /** Watch events not already here (same channel and start), with fresh ids. */
    fun watch(here: List<WatchEvent>, backup: List<WatchEvent>): List<WatchEvent> {
        val have = here.mapTo(HashSet()) { it.channelId to it.startedAt }
        return backup.filter { (it.channelId to it.startedAt) !in have }.distinctBy { it.channelId to it.startedAt }.map { it.copy(id = 0) }
    }

    /** For a stream in both, the one with the most recent evidence (play or probe) wins. */
    fun stats(here: List<StreamStat>, backup: List<StreamStat>): List<StreamStat> {
        val have = here.associateBy { it.url }
        fun last(s: StreamStat) = maxOf(s.lastSuccess ?: 0, s.lastFailure ?: 0, s.lastProbe ?: 0)
        return backup.filter { b -> have[b.url]?.let { last(it) < last(b) } ?: true }
    }

    /** The backup's settings, except what belongs to this install: the PIN and sync bookkeeping. */
    fun settings(here: AppSettings, backup: AppSettings): AppSettings = backup.copy(
        companionPin = here.companionPin,
        lastChannelSync = here.lastChannelSync,
        lastGuideSync = here.lastGuideSync,
        lastProbe = here.lastProbe,
        catalogOrigin = here.catalogOrigin,
        version = maxOf(here.version, backup.version),
    )
}
