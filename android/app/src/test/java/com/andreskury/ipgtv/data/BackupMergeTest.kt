package com.andreskury.ipgtv.data

import com.andreskury.ipgtv.data.db.FavoriteEntity
import com.andreskury.ipgtv.data.db.SourceEntity
import com.andreskury.ipgtv.data.db.StreamStat
import com.andreskury.ipgtv.data.db.WatchEvent
import org.junit.Assert.assertEquals
import org.junit.Test

class BackupMergeTest {
    @Test fun favoritesKeepLocalOrderAndAppendNewOnes() {
        val backup = listOf(FavoriteEntity("c", 1, 0), FavoriteEntity("a", 0, 0), FavoriteEntity("d", 2, 0))
        assertEquals(listOf("b", "a", "c", "d"), BackupMerge.favorites(listOf("b", "a"), backup))
    }

    @Test fun sourcesSkipSameTypeAndUrlAndGetFreshIds() {
        val here = listOf(SourceEntity(id = 1, type = "M3U", name = "x", url = "u1"))
        val backup = listOf(
            SourceEntity(id = 7, type = "M3U", name = "x", url = "u1"),
            SourceEntity(id = 8, type = "XMLTV", name = "g", url = "u1"),
        )
        assertEquals(listOf(SourceEntity(id = 0, type = "XMLTV", name = "g", url = "u1")), BackupMerge.sources(here, backup))
    }

    @Test fun watchSkipsEventsAlreadyHere() {
        val here = listOf(WatchEvent(1, "a", 100, 60))
        val backup = listOf(WatchEvent(5, "a", 100, 60), WatchEvent(6, "a", 200, 30))
        assertEquals(listOf(WatchEvent(0, "a", 200, 30)), BackupMerge.watch(here, backup))
    }

    @Test fun statsNewestEvidenceWins() {
        val here = listOf(StreamStat("old", lastSuccess = 100), StreamStat("new", lastFailure = 500))
        val backup = listOf(StreamStat("old", lastProbe = 200), StreamStat("new", lastSuccess = 300), StreamStat("only", lastSuccess = 1))
        assertEquals(listOf("old", "only"), BackupMerge.stats(here, backup).map { it.url })
    }

    @Test fun settingsKeepPinAndSyncBookkeeping() {
        val here = AppSettings(companionPin = "111111", lastChannelSync = 5, catalogOrigin = "here", homeCountry = "US")
        val backup = AppSettings(companionPin = "", lastChannelSync = 9, catalogOrigin = "there", homeCountry = "AR")
        val out = BackupMerge.settings(here, backup)
        assertEquals("111111", out.companionPin)
        assertEquals(5L, out.lastChannelSync)
        assertEquals("here", out.catalogOrigin)
        assertEquals("AR", out.homeCountry)
    }
}
