package com.andreskury.ipgtv.data

import com.andreskury.ipgtv.data.db.StreamEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FallbackTest {
    private fun stream(url: String, height: Int?, langs: String) =
        Stream(
            StreamEntity(
                channelId = "c", url = url, referrer = null, userAgent = null, quality = null, labels = "",
                serverStatus = "ok", serverLastOk = null, serverFails = 0, position = 0, languages = langs, height = height,
            ),
            null, Health.UNKNOWN,
        )

    @Test fun prefersSameQualityAndLanguage() {
        val s = listOf(stream("a", 1080, "spa"), stream("b", 720, "spa"), stream("c", 1080, "eng"), stream("d", 1080, "spa"))
        assertEquals(3, Fallback.next(s, 0, setOf("a")))
    }

    @Test fun thenSameLanguage() {
        val s = listOf(stream("a", 1080, "spa"), stream("b", 1080, "eng"), stream("c", 720, "spa"))
        assertEquals(2, Fallback.next(s, 0, setOf("a")))
    }

    @Test fun thenNextBestAndSkipsTried() {
        val s = listOf(stream("a", 1080, "spa"), stream("b", 1080, "eng"), stream("c", 720, "eng"))
        assertEquals(2, Fallback.next(s, 0, setOf("a", "b")))
    }

    @Test fun goesBackToEarlierSourcesNotTriedYet() {
        val s = listOf(stream("a", 720, "eng"), stream("b", 720, "eng"), stream("c", 720, "eng"))
        assertEquals(0, Fallback.next(s, 2, setOf("c")))
    }

    @Test fun nullWhenAllTried() {
        val s = listOf(stream("a", 720, "eng"), stream("b", 720, "eng"))
        assertNull(Fallback.next(s, 1, setOf("a", "b")))
    }
}
