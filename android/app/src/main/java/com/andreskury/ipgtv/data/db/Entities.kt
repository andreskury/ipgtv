package com.andreskury.ipgtv.data.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import kotlinx.serialization.Serializable
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(tableName = "channels")
data class ChannelEntity(
    @PrimaryKey val id: String,
    val name: String,
    val country: String?,
    /** Comma separated iptv-org category ids. */
    val categories: String,
    /** Comma separated ISO 639-3 codes. */
    val languages: String,
    val logo: String?,
    val nsfw: Boolean,
    val hasEpg: Boolean,
    /** "pipeline", "fallback" or "m3u:<sourceId>". */
    val origin: String,
)

@Entity(
    tableName = "streams",
    primaryKeys = ["channelId", "url"],
    indices = [Index("channelId"), Index("url")],
)
data class StreamEntity(
    val channelId: String,
    val url: String,
    val referrer: String?,
    val userAgent: String?,
    val quality: String?,
    /** Comma separated iptv-org labels, e.g. "Geo-blocked,Not 24/7". */
    val labels: String,
    /** Status from the daily server-side check: ok|blocked|timeout|error|unchecked. */
    val serverStatus: String,
    val serverLastOk: Long?,
    val serverFails: Int,
    val position: Int,
    /** Comma separated ISO 639-3 audio languages of this feed (from iptv-org). */
    @ColumnInfo(defaultValue = "") val languages: String = "",
    /** Source title from the playlist, e.g. "Comedy Central (720p) [Geo-blocked]". */
    val title: String? = null,
    /** Best video height advertised by the stream (server check), e.g. 1080. */
    val height: Int? = null,
)

/** What this TV (from this home network) has learned about a stream. Survives catalog refreshes. */
@Serializable
@Entity(tableName = "stream_stats")
data class StreamStat(
    @PrimaryKey val url: String,
    val lastSuccess: Long? = null,
    val lastFailure: Long? = null,
    val consecutiveFailures: Int = 0,
    val lastError: String? = null,
    val lastStartMs: Long? = null,
    val lastProbe: Long? = null,
    val probeOk: Boolean? = null,
    /** Video height actually seen when this TV played the stream. */
    val lastHeight: Int? = null,
)

@Serializable
@Entity(tableName = "favorites")
data class FavoriteEntity(
    @PrimaryKey val channelId: String,
    val position: Int,
    val addedAt: Long,
)

@Serializable
@Entity(tableName = "hidden")
data class HiddenEntity(@PrimaryKey val channelId: String)

@Serializable
@Entity(tableName = "watch_events", indices = [Index("channelId"), Index("startedAt")])
data class WatchEvent(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val channelId: String,
    val startedAt: Long,
    val seconds: Long,
)

@Entity(tableName = "programs", indices = [Index(value = ["channelId", "start"]), Index("stop")])
data class ProgramEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val channelId: String,
    val start: Long,
    val stop: Long,
    val title: String,
    val subtitle: String?,
    val description: String?,
    val category: String?,
    val icon: String?,
)

@Serializable
@Entity(tableName = "sources")
data class SourceEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    /** "M3U" or "XMLTV". */
    val type: String,
    val name: String,
    val url: String,
    val enabled: Boolean = true,
)
