package com.adsbexchange.feeder.data

import com.adsbexchange.feeder.data.FeedCondition.FEEDING
import com.adsbexchange.feeder.data.FeedCondition.NO_CONNECTION
import com.adsbexchange.feeder.data.FeedCondition.NO_RECEIVER
import com.adsbexchange.feeder.data.FeedCondition.OFF
import com.adsbexchange.feeder.data.FeedCondition.PAUSED
import com.adsbexchange.feeder.data.FeederStatus.Reason
import com.adsbexchange.feeder.data.FeederStatus.State
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.time.LocalDate
import java.time.ZoneId

class FeedLogTest {
    @get:Rule val tmp = TemporaryFolder()

    private val t0 = 1_798_700_400_000L
    private val minute = 60_000L
    private val hour = 60 * minute
    private var now = t0

    /** Checks every 10 s for [ms], as the engine does. */
    private fun FeedLogRecorder.run(condition: FeedCondition, ms: Long) {
        val end = now + ms
        while (now < end) {
            now += 10_000
            onCheck(condition, now)
        }
    }

    private fun recorder(saved: FeedTimeline? = null) = FeedLogRecorder(saved).also { if (saved == null) it.onCheck(FEEDING, now) }
    private fun FeedLogRecorder.gaps() = timeline!!.gaps.map { (it.endMs - it.startMs) / 1000 to it.condition }

    @Test
    fun aLostConnectionIsAGap() {
        val r = recorder()
        r.run(FEEDING, hour)
        r.run(NO_CONNECTION, 12 * minute)
        r.run(FEEDING, hour)
        assertEquals(listOf(12 * 60L to NO_CONNECTION), r.gaps())
        assertEquals(t0 + hour, r.timeline!!.gaps.single().startMs)
    }

    @Test
    fun aReconnectOfUnderAMinuteIsNot() {
        val r = recorder()
        repeat(5) {
            r.run(NO_CONNECTION, 50_000)
            r.run(FEEDING, 10_000)
        }
        assertEquals(emptyList<Any>(), r.gaps())
    }

    @Test
    fun noChecksMeansThePcWasOffOrAsleep() {
        val r = recorder()
        r.run(FEEDING, hour)
        now += 8 * hour
        r.onCheck(NO_CONNECTION, now) // the first check after waking, before it's reconnected
        r.run(NO_CONNECTION, 20_000)
        r.run(FEEDING, hour)
        assertEquals(listOf(8 * 3600L to OFF), r.gaps())
    }

    /** The app quits, and starts again later: the time in between comes from the saved timeline. */
    @Test
    fun theTimeTheAppWasClosedCounts() {
        val r = recorder()
        r.run(FEEDING, hour)
        val saved = r.timeline!!
        now += 3 * hour
        val again = recorder(saved)
        again.run(PAUSED, 10_000) // starting up
        again.run(FEEDING, hour)
        assertEquals(listOf(3 * 3600L + 10 to OFF), again.gaps())
        assertEquals("known since the first run", t0, again.timeline!!.sinceMs)
    }

    /** A crash loop switches between two kinds of trouble, neither lasting a minute. */
    @Test
    fun troubleThatKeepsChangingIsStillTrouble() {
        val r = recorder()
        r.run(FEEDING, hour)
        repeat(30) {
            r.run(NO_RECEIVER, 40_000)
            r.run(NO_CONNECTION, 20_000)
        }
        r.run(FEEDING, minute)
        val lost = r.timeline!!.gaps.sumOf { it.endMs - it.startMs }
        assertTrue("30 minutes, give or take the last piece: $lost", lost in 29 * minute..30 * minute)
        assertTrue(r.timeline!!.gaps.all { it.condition.isProblem })
    }

    @Test
    fun oneThingAfterAnotherIsTwoGaps() {
        val r = recorder()
        r.run(PAUSED, hour)
        r.run(NO_RECEIVER, 2 * hour)
        assertEquals(listOf(3600L to PAUSED, 7200L to NO_RECEIVER), r.gaps())
    }

    @Test
    fun aClockSetBackDropsWhatHasNotHappenedYet() {
        val r = recorder()
        r.run(FEEDING, hour)
        r.run(NO_CONNECTION, hour)
        now -= 90 * minute
        r.run(FEEDING, hour)
        assertEquals(emptyList<Any>(), r.gaps())
        assertTrue(r.timeline!!.sinceMs <= r.timeline!!.untilMs)
    }

    @Test
    fun forgetsAfterAMonth() {
        val r = recorder()
        r.run(NO_CONNECTION, hour)
        r.run(FEEDING, 10_000)
        now += FeedLogRecorder.KEEP_MS + hour
        r.onCheck(FEEDING, now)
        assertEquals("only the time off since", listOf(OFF), r.timeline!!.gaps.map { it.condition })
        assertEquals(now - FeedLogRecorder.KEEP_MS, r.timeline!!.sinceMs)
    }

    /** A laptop that's off half the day and never loses its connection is a feeder without a problem. */
    @Test
    fun timeOffOrPausedDoesNotCountAgainstIt() {
        fun timeline(vararg gaps: FeedGap) = FeedTimeline(t0, t0 + 10 * hour, gaps.toList())
        assertEquals(100.0, timeline(FeedGap(t0, t0 + 5 * hour, OFF)).connectedPercent(t0)!!, 1e-9)
        assertEquals("1 of the 5 hours it was meant to feed", 80.0,
            timeline(FeedGap(t0, t0 + 5 * hour, OFF), FeedGap(t0 + 6 * hour, t0 + 7 * hour, NO_CONNECTION)).connectedPercent(t0)!!, 1e-9)
        assertNull("off all the time", timeline(FeedGap(t0, t0 + 10 * hour, PAUSED)).connectedPercent(t0))
    }

    @Test
    fun daysAreLocalAndCutTheGapsAtMidnight() {
        val zone = ZoneId.of("America/Chicago")
        fun at(day: Int, h: Int) = LocalDate.of(2026, 11, day).atTime(h, 0).atZone(zone).toInstant().toEpochMilli()
        // The clocks go back on 1 November: a day of 25 hours.
        val timeline = FeedTimeline(at(1, 6), at(2, 12), listOf(FeedGap(at(1, 22), at(2, 1), NO_CONNECTION), FeedGap(at(2, 3), at(2, 5), OFF)))
        val (before, first, second) = timeline.days(at(2, 12), count = 3, zone)
        assertTrue("nothing known yet", !before.known)
        assertEquals(25 * hour, first.endMs - first.startMs)
        assertEquals(at(1, 6), first.knownFromMs)
        assertEquals(2 * hour, first.problemMs)
        assertEquals("the time off isn't a problem", hour, second.problemMs)
        assertEquals(at(2, 12), second.knownToMs)
    }

    @Test
    fun whatTheEngineSays() {
        fun of(state: State, reason: Reason = Reason.NONE, feeding: Boolean = false, feed: FeedState = FeedState.UNKNOWN,
               failing: Boolean = false, on: Boolean = true) =
            FeedCondition.of(FeederStatus(state, reason, feeding = feeding, feedState = feed, sdrFailing = failing), on)
        assertEquals(FEEDING, of(State.RUNNING, feeding = true, feed = FeedState.CONNECTED))
        assertEquals(NO_CONNECTION, of(State.RUNNING, feeding = true, feed = FeedState.DISCONNECTED))
        assertEquals(NO_RECEIVER, of(State.RUNNING, feeding = true, failing = true))
        assertEquals("feeding is off in Settings", PAUSED, of(State.RUNNING))
        assertEquals(NO_RECEIVER, of(State.STARTING, Reason.NO_SDR))
        assertEquals("nothing to miss", PAUSED, of(State.STARTING, Reason.NO_SDR, on = false))
        assertEquals(PAUSED, of(State.STARTING, Reason.ON_BATTERY))
        assertEquals(PAUSED, of(State.STOPPED, Reason.USER_STOPPED))
        assertEquals(NO_RECEIVER, of(State.STOPPED, Reason.UNSUPPORTED_TUNER))
    }

    @Test
    fun savedAndReadBack() {
        val paths = FeederPaths(tmp.root)
        val store = FeedLogStore(paths)
        assertNull(store.load())
        val timeline = FeedTimeline(t0, t0 + hour, listOf(FeedGap(t0, t0 + 5 * minute, NO_RECEIVER)))
        store.save(timeline)
        assertEquals(timeline, store.load())
        paths.feedLogFile.writeText("not a timeline")
        assertNull(store.load())
        assertTrue("kept a copy", tmp.root.listFiles()!!.any { it.name.startsWith("feed-log.json.unreadable-") })
    }
}
