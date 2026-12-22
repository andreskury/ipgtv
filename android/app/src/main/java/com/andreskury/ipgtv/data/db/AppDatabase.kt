package com.andreskury.ipgtv.data.db

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Transaction
import androidx.room.Upsert
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow

@Dao
interface CatalogDao {
    @Query("SELECT * FROM channels")
    suspend fun channels(): List<ChannelEntity>

    @Query("SELECT * FROM streams ORDER BY channelId, position")
    suspend fun streams(): List<StreamEntity>

    @Query("SELECT COUNT(*) FROM channels")
    suspend fun channelCount(): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertChannels(items: List<ChannelEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertStreams(items: List<StreamEntity>)

    @Query("DELETE FROM channels")
    suspend fun clearChannels()

    @Query("DELETE FROM streams")
    suspend fun clearStreams()

    @Transaction
    suspend fun replaceCatalog(channels: List<ChannelEntity>, streams: List<StreamEntity>) {
        clearStreams()
        clearChannels()
        channels.chunked(2000).forEach { insertChannels(it) }
        streams.chunked(2000).forEach { insertStreams(it) }
    }
}

@Dao
interface StatsDao {
    @Query("SELECT * FROM stream_stats")
    fun observeAll(): Flow<List<StreamStat>>

    @Query("SELECT * FROM stream_stats")
    suspend fun all(): List<StreamStat>

    @Upsert
    suspend fun upsertAll(stats: List<StreamStat>)

    @Insert
    suspend fun insertWatches(events: List<WatchEvent>)

    @Query("SELECT * FROM stream_stats WHERE url = :url")
    suspend fun get(url: String): StreamStat?

    @Upsert
    suspend fun upsert(stat: StreamStat)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertWatch(event: WatchEvent)

    @Query("SELECT * FROM watch_events WHERE startedAt >= :since")
    fun observeWatch(since: Long): Flow<List<WatchEvent>>

    @Query("SELECT * FROM watch_events WHERE startedAt >= :since")
    suspend fun watchSince(since: Long): List<WatchEvent>

    @Query("DELETE FROM watch_events WHERE startedAt < :before")
    suspend fun pruneWatch(before: Long)
}

@Dao
interface UserDao {
    @Query("SELECT * FROM favorites ORDER BY position")
    fun observeFavorites(): Flow<List<FavoriteEntity>>

    @Query("SELECT * FROM favorites ORDER BY position")
    suspend fun favorites(): List<FavoriteEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putFavorites(items: List<FavoriteEntity>)

    @Query("DELETE FROM favorites WHERE channelId = :id")
    suspend fun removeFavorite(id: String)

    @Query("DELETE FROM favorites")
    suspend fun clearFavorites()

    @Transaction
    suspend fun setFavoriteOrder(ids: List<String>) {
        val now = System.currentTimeMillis()
        val existing = favorites().associateBy { it.channelId }
        clearFavorites()
        putFavorites(ids.distinct().mapIndexed { i, id -> FavoriteEntity(id, i, existing[id]?.addedAt ?: now) })
    }

    @Query("SELECT * FROM hidden")
    fun observeHidden(): Flow<List<HiddenEntity>>

    @Query("SELECT * FROM hidden")
    suspend fun hidden(): List<HiddenEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun hide(item: HiddenEntity)

    @Query("DELETE FROM hidden WHERE channelId = :id")
    suspend fun unhide(id: String)

    @Query("SELECT * FROM sources ORDER BY id")
    fun observeSources(): Flow<List<SourceEntity>>

    @Query("SELECT * FROM sources ORDER BY id")
    suspend fun sources(): List<SourceEntity>

    @Insert
    suspend fun addSource(s: SourceEntity): Long

    @Query("DELETE FROM sources WHERE id = :id")
    suspend fun removeSource(id: Long)

    @Query("UPDATE sources SET enabled = :enabled WHERE id = :id")
    suspend fun setSourceEnabled(id: Long, enabled: Boolean)
}

@Dao
interface ProgramDao {
    @Query("SELECT * FROM programs WHERE channelId = :channelId AND stop > :from AND start < :to ORDER BY start")
    fun observeForChannel(channelId: String, from: Long, to: Long): Flow<List<ProgramEntity>>

    @Query("SELECT * FROM programs WHERE start <= :now AND stop > :now")
    fun observeNow(now: Long): Flow<List<ProgramEntity>>

    @Query("SELECT * FROM programs WHERE start <= :now AND stop > :now")
    suspend fun nowAll(now: Long): List<ProgramEntity>

    @Query("SELECT * FROM programs WHERE channelId = :channelId AND stop > :now ORDER BY start LIMIT :limit")
    suspend fun upcoming(channelId: String, now: Long, limit: Int): List<ProgramEntity>

    @Query("SELECT * FROM programs WHERE stop > :from AND start < :to AND channelId IN (:ids) ORDER BY channelId, start")
    suspend fun range(ids: List<String>, from: Long, to: Long): List<ProgramEntity>

    @Query("SELECT * FROM programs WHERE channelId = :channelId AND stop > :now ORDER BY start LIMIT 2")
    suspend fun nowNext(channelId: String, now: Long): List<ProgramEntity>

    @Query("SELECT * FROM programs WHERE stop > :from AND start < :to ORDER BY channelId, start")
    fun observeRange(from: Long, to: Long): Flow<List<ProgramEntity>>

    @Query("SELECT DISTINCT channelId FROM programs")
    fun observeChannelsWithPrograms(): Flow<List<String>>

    /** Programmes not over yet whose title contains [q] (ASCII case-insensitive), soonest first. */
    @Query("SELECT * FROM programs WHERE stop > :now AND title LIKE '%' || :q || '%' ORDER BY start LIMIT :limit")
    suspend fun searchTitles(q: String, now: Long, limit: Int): List<ProgramEntity>

    @Query("SELECT COUNT(*) FROM programs")
    suspend fun count(): Int

    @Query("DELETE FROM programs")
    suspend fun clear()

    /** Blocking versions for the guide import, which streams batches inside one transaction. */
    @Query("DELETE FROM programs")
    fun clearBlocking()

    @Insert
    fun insertBlocking(items: List<ProgramEntity>)

    @Query("DELETE FROM programs WHERE stop < :before")
    suspend fun pruneBefore(before: Long)
}

@Database(
    entities = [
        ChannelEntity::class, StreamEntity::class, StreamStat::class, FavoriteEntity::class,
        HiddenEntity::class, WatchEvent::class, ProgramEntity::class, SourceEntity::class,
    ],
    version = 2,
    exportSchema = false,
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun catalog(): CatalogDao
    abstract fun stats(): StatsDao
    abstract fun user(): UserDao
    abstract fun programs(): ProgramDao

    companion object {
        /** v2: stream languages/title/height, playback height. Keeps favorites and history. */
        private val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE streams ADD COLUMN languages TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE streams ADD COLUMN title TEXT")
                db.execSQL("ALTER TABLE streams ADD COLUMN height INTEGER")
                db.execSQL("ALTER TABLE stream_stats ADD COLUMN lastHeight INTEGER")
            }
        }

        fun create(context: Context): AppDatabase =
            Room.databaseBuilder(context, AppDatabase::class.java, "ipgtv.db")
                .addMigrations(MIGRATION_1_2)
                .fallbackToDestructiveMigration(dropAllTables = true)
                .build()
    }
}
