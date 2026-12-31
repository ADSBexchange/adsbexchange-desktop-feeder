package com.adsbexchange.feeder.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class FlightPathsTest {
    private val t0 = 1_798_700_400_000L

    private fun plane(lat: Double, lon: Double = -76.0, alt: Int? = 10_000, track: Double? = 0.0, age: Double = 0.0, callsign: String? = "UAL1",
                      category: String? = null, squawk: String? = null) =
        Aircraft("abc123", callsign, alt, false, 300.0, track, lat, lon, null, -10.0, 0.0, age, 1000, squawk, category)

    private fun path(vararg at: Pair<Int, Aircraft>): FlightPath {
        val paths = FlightPaths()
        return at.map { (s, a) -> paths.update(listOf(a), t0 + s * 1000L) }.last().getValue("abc123")
    }

    @Test
    fun betweenTwoPointsItIsInProportion() {
        val path = path(0 to plane(43.0, alt = 10_000, track = 350.0), 10 to plane(43.2, alt = 12_000, track = 10.0))
        val a = path.at(t0 + 5_000)!!
        assertEquals(43.1, a.lat!!, 1e-9)
        assertEquals(11_000, a.altitudeFt)
        assertEquals("in steps of 25 ft, as they're sent", 10_600, path.at(t0 + 3_010)!!.altitudeFt)
        assertEquals("the short way round, through north", 0.0, a.trackDeg!!, 1e-9)
        assertNull("not heard yet", path.at(t0 - 1))
    }

    @Test
    fun acrossTheDateLine() {
        val a = path(0 to plane(0.0, lon = 179.9), 10 to plane(0.0, lon = -179.9)).at(t0 + 5_000)!!
        assertEquals(180.0, Math.abs(a.lon!!), 1e-9)
    }

    /** As the live radar: it stays where it was for a minute, then it's gone, until it's heard again. */
    @Test
    fun aGapIsNotFlownThrough() {
        val path = path(0 to plane(43.0), 300 to plane(44.0))
        val waiting = path.at(t0 + 40_000)!!
        assertEquals(43.0, waiting.lat!!, 0.0)
        assertEquals(40.0, waiting.seenPosSecondsAgo!!, 0.0)
        assertNull(path.at(t0 + 61_000))
        assertEquals(44.0, path.at(t0 + 300_000)!!.lat!!, 0.0)
        assertNull("nor after the end", path.at(t0 + 361_000))
    }

    @Test
    fun whatIsOnlyKnownForNowIsNotReplayed() {
        val a = path(0 to plane(43.0), 10 to plane(43.1, squawk = "7700")).at(t0)!!
        assertNull("it wasn't an emergency yet", a.squawk)
        assertNull(a.rssi)
    }

    @Test
    fun remembersWhatIsSaidOnlyOnce() {
        val a = path(0 to plane(43.0, category = "A7"), 10 to plane(43.1, callsign = null)).aircraft
        assertEquals("UAL1", a.callsign)
        assertEquals("A7", a.category)
    }

    @Test
    fun keepsSeventeenMinutesAndNoStalePositions() {
        val paths = FlightPaths()
        for (s in 0..1500 step 10) paths.update(listOf(plane(43.0 + s / 10_000.0)), t0 + s * 1000L)
        val points = paths.update(emptyList(), t0 + 1_500_000).getValue("abc123").points
        assertEquals(17 * 6 + 1, points.size)
        assertEquals("a position the receiver only repeats", points.size,
            paths.update(listOf(plane(43.0, age = 30.0)), t0 + 1_500_000).getValue("abc123").points.size)
        assertEquals("the same position again", points.last().timeMs,
            paths.update(listOf(plane(43.15, age = 5.0)), t0 + 1_505_000).getValue("abc123").points.last().timeMs)
        assertTrue("gone once it's all too old", paths.update(emptyList(), t0 + 1_500_000 + FlightPaths.KEEP_MS + 1).isEmpty())
    }

    @Test
    fun aClockSetBackStartsAgain() {
        val paths = FlightPaths()
        paths.update(listOf(plane(43.0)), t0)
        assertTrue(paths.update(emptyList(), t0 - 3_600_000).isEmpty())
        assertEquals(1, paths.update(listOf(plane(43.0)), t0 - 3_600_000).getValue("abc123").points.size)
    }

    /** The screen draws from what it was given while the engine adds more. */
    @Test
    fun aCopyDoesNotChange() {
        val paths = FlightPaths()
        val first = paths.update(listOf(plane(43.0)), t0)
        val path = first.getValue("abc123")
        paths.update(listOf(plane(43.1)), t0 + 10_000)
        assertSame(path, first["abc123"])
        assertEquals(1, path.points.size)
    }
}
