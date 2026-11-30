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
    val bestQuality: String? get() = streams.firstOrNull()?.entity?.quality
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
            .sortedWith(compareBy<Stream> { it.health.ordinal }.thenBy { it.entity.position })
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
