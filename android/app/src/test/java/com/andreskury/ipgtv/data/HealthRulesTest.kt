package com.andreskury.ipgtv.data

import com.andreskury.ipgtv.data.db.ChannelEntity
import com.andreskury.ipgtv.data.db.StreamEntity
import com.andreskury.ipgtv.data.db.StreamStat
import org.junit.Assert.assertEquals
import org.junit.Test

/** README "Health": local evidence (3 days) > server check > unverified. */
class HealthRulesTest {
    private val day = 86_400_000L
    private val hour = 3_600_000L
    private val now = 100 * day

    private fun stream(
        status: String = "unchecked",
        fails: Int = 0,
        url: String = "http://x/1",
        position: Int = 0,
        quality: String? = null,
        height: Int? = null,
    ) = StreamEntity("ch", url, null, null, quality, "", status, null, fails, position, height = height)

    private fun health(s: StreamEntity, stat: StreamStat?) = HealthRules.stream(s, stat, now)

    // ------------------------------------------------------------------ server only

    @Test
    fun serverStatusAlone() {
        assertEquals(Health.LIKELY, health(stream("ok"), null))
        assertEquals(Health.UNKNOWN, health(stream("blocked"), null))
        assertEquals(Health.UNKNOWN, health(stream("timeout"), null))
        assertEquals(Health.UNKNOWN, health(stream("unchecked"), null))
        assertEquals(Health.UNKNOWN, health(stream("something-new"), null))
    }

    @Test
    fun serverErrorIsDeadOnlyAfterThreeDaysInARow() {
        assertEquals(Health.UNKNOWN, health(stream("error", fails = 1), null))
        assertEquals(Health.UNKNOWN, health(stream("error", fails = 2), null))
        assertEquals(Health.DEAD, health(stream("error", fails = 3), null))
        assertEquals(Health.DEAD, health(stream("error", fails = 10), null))
    }

    @Test
    fun emptyStatFallsBackToServer() {
        assertEquals(Health.LIKELY, health(stream("ok"), StreamStat("http://x/1")))
        assertEquals(Health.DEAD, health(stream("error", fails = 3), StreamStat("http://x/1")))
    }

    // ------------------------------------------------------------------ local success

    @Test
    fun recentLocalPlayIsWorkingEvenIfServerSaysDead() {
        val stat = StreamStat("u", lastSuccess = now - 2 * day)
        assertEquals(Health.WORKING, health(stream("error", fails = 9), stat))
        assertEquals(Health.WORKING, health(stream("blocked"), stat))
    }

    @Test
    fun recentProbeSuccessIsWorking() {
        val stat = StreamStat("u", lastProbe = now - hour, probeOk = true)
        assertEquals(Health.WORKING, health(stream("error", fails = 5), stat))
    }

    @Test
    fun localSuccessExpiresAfterThreeDays() {
        val stat = StreamStat("u", lastSuccess = now - 3 * day)
        assertEquals(Health.LIKELY, health(stream("ok"), stat))
        assertEquals(Health.UNKNOWN, health(stream("blocked"), stat))
        assertEquals(Health.WORKING, health(stream("blocked"), StreamStat("u", lastSuccess = now - 3 * day + 1)))
    }

    @Test
    fun successAndFailureAtTheSameTimeCountsAsWorking() {
        val stat = StreamStat("u", lastSuccess = now - hour, lastFailure = now - hour, consecutiveFailures = 5)
        assertEquals(Health.WORKING, health(stream("error", fails = 3), stat))
    }

    @Test
    fun successAfterFailureIsWorking() {
        val stat = StreamStat("u", lastSuccess = now - hour, lastFailure = now - 2 * hour, consecutiveFailures = 3)
        assertEquals(Health.WORKING, health(stream("ok"), stat))
    }

    // ------------------------------------------------------------------ local failure

    @Test
    fun repeatedRecentLocalFailuresAreDeadEvenIfServerOk() {
        val stat = StreamStat("u", lastSuccess = now - 2 * day, lastFailure = now - hour, consecutiveFailures = 2)
        assertEquals(Health.DEAD, health(stream("ok"), stat))
    }

    @Test
    fun singleRecentLocalFailureIsUnverifiedNotLikely() {
        // Local evidence beats the server: one failure is not enough to call it dead, but it outranks "ok" from the US.
        val stat = StreamStat("u", lastFailure = now - hour, consecutiveFailures = 1)
        assertEquals(Health.UNKNOWN, health(stream("ok"), stat))
        assertEquals(Health.UNKNOWN, health(stream("error", fails = 5), stat))
    }

    @Test
    fun recentFailedProbeIsDead() {
        val stat = StreamStat("u", lastProbe = now - hour, probeOk = false)
        assertEquals(Health.DEAD, health(stream("ok"), stat))
    }

    @Test
    fun failedProbeAfterOlderSuccessfulPlayIsDead() {
        val stat = StreamStat("u", lastSuccess = now - day, lastProbe = now - hour, probeOk = false)
        assertEquals(Health.DEAD, health(stream("ok"), stat))
    }

    @Test
    fun oldLocalFailuresFallBackToServer() {
        val stat = StreamStat("u", lastFailure = now - 4 * day, consecutiveFailures = 10, lastProbe = now - 4 * day, probeOk = false)
        assertEquals(Health.LIKELY, health(stream("ok"), stat))
        assertEquals(Health.UNKNOWN, health(stream("blocked"), stat))
    }

    @Test
    fun probeTimeWithoutResultIsIgnored() {
        val stat = StreamStat("u", lastProbe = now - hour, probeOk = null)
        assertEquals(Health.LIKELY, health(stream("ok"), stat))
    }

    // ------------------------------------------------------------------ channel build

    private val entity = ChannelEntity("ch", "Channel", "AR", "news,general", "spa", null, false, true, "pipeline")

    @Test
    fun channelTakesHealthOfBestStreamAndSortsStreams() {
        val dead = stream("error", fails = 5, url = "http://dead", position = 0)
        val likelySd = stream("ok", url = "http://sd", position = 1, quality = "480p")
        val likelyHd = stream("ok", url = "http://hd", position = 2, height = 1080)
        val likelyHdLater = stream("ok", url = "http://hd2", position = 3, quality = "1080p")
        val working = stream("blocked", url = "http://w", position = 4)
        val stats = mapOf("http://w" to StreamStat("http://w", lastSuccess = now - hour))

        val c = HealthRules.build(entity, listOf(dead, likelySd, likelyHd, likelyHdLater, working), stats, now, fav = true, hidden = false)

        assertEquals(Health.WORKING, c.health)
        assertEquals(listOf("http://w", "http://hd", "http://hd2", "http://sd", "http://dead"), c.streams.map { it.url })
        assertEquals(listOf("news", "general"), c.categories)
        assertEquals(listOf("spa"), c.languages)
        assertEquals(true, c.favorite)
        assertEquals("1080p", c.bestQuality)
    }

    @Test
    fun channelWithoutStreamsIsDead() {
        val c = HealthRules.build(entity.copy(categories = "", languages = ""), emptyList(), emptyMap(), now, fav = false, hidden = false)
        assertEquals(Health.DEAD, c.health)
        assertEquals(emptyList<String>(), c.categories)
        assertEquals(emptyList<String>(), c.languages)
    }

    @Test
    fun locallySeenHeightBeatsAdvertisedHeight() {
        val s = stream("ok", height = 1080, quality = "720p")
        assertEquals(1080, Stream(s, null, Health.LIKELY).height)
        assertEquals(576, Stream(s, StreamStat("u", lastHeight = 576), Health.LIKELY).height)
        assertEquals(720, Stream(stream("ok", quality = "720p"), null, Health.LIKELY).height)
    }
}
