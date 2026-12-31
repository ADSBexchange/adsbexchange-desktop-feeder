package com.adsbexchange.feeder.ui

import com.adsbexchange.feeder.data.FeedCondition
import com.adsbexchange.feeder.data.FeedGap
import com.adsbexchange.feeder.data.FeedState
import com.adsbexchange.feeder.data.FeedTimeline
import com.adsbexchange.feeder.data.FeedWatchdog
import com.adsbexchange.feeder.data.FeederSettings
import com.adsbexchange.feeder.data.FeederStatus
import com.adsbexchange.feeder.data.FeederStatus.Reason
import com.adsbexchange.feeder.data.FeederStatus.State
import com.adsbexchange.feeder.data.MlatReadiness
import com.adsbexchange.feeder.data.MlatStatus
import com.adsbexchange.feeder.data.ShareStatus
import com.adsbexchange.feeder.data.Sharing
import com.adsbexchange.feeder.data.StationLocation
import com.adsbexchange.feeder.data.StatsStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

/** What the Overview and Graphs pages say. */
class OverviewTest {
    private val settings = FeederSettings(name = "test", uuid = "test", location = StationLocation.manual(43.0, -76.0, 100.0), antennaConfirmed = true)
    private val feeding = FeederStatus(State.RUNNING, feeding = true, feedState = FeedState.CONNECTED, connectedSinceMs = 0,
        mlat = MlatStatus(MlatReadiness.READY, state = "CONNECTED", peerCount = 7))

    private fun fixes(status: FeederStatus, s: FeederSettings = settings, altitude: Boolean = false) = thingsToFix(status, null, s, altitude)
    private fun health(status: FeederStatus, s: FeederSettings = settings) =
        healthItems(status, s, null, nowMs = 3_600_000).associate { it.name to it.value }

    @Test
    fun nothingToFixWhenAllIsWell() {
        assertEquals(emptyList<Fix>(), fixes(feeding))
        assertEquals("Feeding normally", feedingHeadline(0))
        assertEquals("Feeding, with one thing to fix", feedingHeadline(1))
    }

    @Test
    fun eachThingToFixSaysWhatToDo() {
        assertEquals(Fix.Action.OPEN_SETTINGS, fixes(feeding, settings.copy(location = null)).single().action)
        assertEquals(Fix.Action.CONFIRM_ALTITUDE, fixes(feeding, altitude = true).single().action)
        assertEquals(Fix.Action.CONFIRM_ANTENNA, fixes(feeding.copy(mlat = MlatStatus(MlatReadiness.NOT_CONFIRMED))).single().action)
        assertTrue("stick" !in fixes(feeding.copy(feedProblem = FeedWatchdog.Problem.NO_AIRCRAFT, source = "192.168.1.5,30005")).single().text)
        assertEquals("the position is missing for MLAT too, but it's one thing", 1,
            fixes(feeding.copy(mlat = MlatStatus(MlatReadiness.NO_LOCATION)), settings.copy(location = null)).size)
        assertEquals("MLAT off is a choice", 0, fixes(feeding.copy(mlat = MlatStatus(MlatReadiness.OFF))).size)
    }

    @Test
    fun healthWhileFeeding() {
        val all = health(feeding.copy(stats = StatsStatus(3, 100, lastOkMs = 3_595_000, error = null),
            share = ShareStatus(Sharing.ON, "192.168.1.20", 30005, 1)))
        assertEquals(mapOf("ADS-B Exchange feed" to "Connected", "Receiver" to "Running", "MLAT" to "Connected",
            "Stats page" to "Up to date", "Sharing with your network" to "On"), all)
    }

    @Test
    fun healthWhenItIsNot() {
        assertEquals("Not connected", health(feeding.copy(feedState = FeedState.DISCONNECTED))["ADS-B Exchange feed"])
        assertEquals("No stick", health(FeederStatus(State.STARTING, Reason.NO_SDR))["Receiver"])
        assertEquals("Paused", health(FeederStatus(State.STARTING, Reason.ON_BATTERY))["Receiver"])
        assertEquals("Stopped", health(FeederStatus(State.STOPPED, Reason.USER_STOPPED))["Receiver"])
        assertEquals("a choice, not a fault", "Off", health(feeding, settings.copy(feedAdsbx = false))["ADS-B Exchange feed"])
        assertEquals("Not connected", health(feeding.copy(source = "192.168.1.5,30005", sourceState = FeedState.DISCONNECTED))["Receiver on your network"])
    }

    /** Someone who just plugged a stick in is told which one it is, not to plug one in. */
    @Test
    fun aDifferentStickPluggedInIsNamed() {
        fun waiting(vararg others: FeederStatus.OtherStick) =
            FeederStatus(State.STARTING, Reason.CHOSEN_STICK_MISSING, stickSerial = "1090", otherSticks = others.toList())
        val v5 = FeederStatus.OtherStick("Generic RTL2832U OEM", "56264437")
        assertEquals("Plug in your RTL-SDR", chosenStickMissing(waiting()).first)
        val (title, text) = chosenStickMissing(waiting(v5))
        assertEquals("A different RTL-SDR is plugged in", title)
        assertTrue(text, "serial 1090" in text && "serial 56264437" in text)
        assertTrue("null" !in chosenStickMissing(waiting(v5.copy(serial = null))).second)
        assertTrue("2 others" in chosenStickMissing(waiting(v5, v5)).second)
        assertEquals("Different stick", health(waiting(v5))["Receiver"])
        assertEquals("No stick", health(waiting())["Receiver"])
    }

    @Test
    fun percentagesNeverRoundUpToAll() {
        assertEquals("100%", percentText(100.0))
        assertEquals("99.9%", percentText(99.99))
    }

    @Test
    fun aDaysBreaksTroubleFirst() {
        val zone = ZoneId.of("UTC")
        val start = LocalDate.of(2026, 12, 27).atStartOfDay(zone).toInstant().toEpochMilli()
        val hour = 3_600_000L
        val timeline = FeedTimeline(start, start + 30 * hour, listOf(
            FeedGap(start + hour, start + 2 * hour, FeedCondition.OFF), FeedGap(start + 20 * hour, start + 25 * hour, FeedCondition.NO_CONNECTION)))
        val (before, day, next) = timeline.days(start + 30 * hour, count = 3, zone)
        assertTrue(dayLines(before, zone).single().endsWith("nothing was recorded"))
        val lines = dayLines(day, zone)
        assertTrue(lines[1], lines[1].endsWith("to midnight: no connection to ADS-B Exchange"))
        assertTrue(lines[2], lines[2].endsWith("PC off or asleep, or the app closed"))
        assertEquals("Not feeding for 5 h 0 min, last 7 days", weekTitle(listOf(before, day, next)))
        assertEquals("Feeding without a problem, last 7 days", weekTitle(listOf(before)))
    }

    @Test
    fun scalesEndOnRoundNumbers() {
        assertEquals(listOf(1.0, 0.8, 8.0, 12.0, 60.0, 300.0, 1000.0, 1200.0),
            listOf(0.0, 0.7, 7.5, 11.0, 52.3, 208.0, 830.0, 1130.0).map(ChartMath::roundUp).map { Math.round(it * 1e6) / 1e6 })
        assertEquals(0, ChartMath.pointAt(-3f, 100f, 96))
        assertEquals(95, ChartMath.pointAt(100f, 100f, 96))
    }
}
