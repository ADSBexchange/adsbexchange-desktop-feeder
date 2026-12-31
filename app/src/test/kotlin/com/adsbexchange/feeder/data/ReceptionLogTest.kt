package com.adsbexchange.feeder.data

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.LocalDateTime
import java.time.ZoneOffset

class ReceptionLogTest {
    @get:Rule val tmp = TemporaryFolder()

    private val minute = 60_000L
    private val day = 1440 * minute
    private fun utc(y: Int, m: Int, d: Int, h: Int = 0) = LocalDateTime.of(y, m, d, h, 0).toInstant(ZoneOffset.UTC).toEpochMilli()
    private val t0 = utc(2026, 12, 30)

    private fun sample(ms: Long, aircraft: Int = 40, rangeNm: Double = 100.0, sdr: Boolean = true, gain: Double = 43.9) = ReceptionSample.parse(JSONObject(
        """{"now":${ms / 1000.0}${if (sdr) ""","gain_db":$gain""" else ""},"aircraft_with_pos":${aircraft - 10},"aircraft_without_pos":10,
           "last1min":{"start":${ms / 1000.0 - 60},"end":${ms / 1000.0}${if (sdr) ""","local":{"signal":-12.5,"noise":-33.0}""" else ""},
           "messages_valid":30000,"max_distance":${(rangeNm * 1852).toInt()}}}"""))!!

    @Test
    fun readsReadsbsLastMinute() {
        val s = sample(t0)
        assertEquals(40.0, s[ReceptionField.AIRCRAFT], 0.0)
        assertEquals(30.0, s[ReceptionField.WITH_POSITION], 0.0)
        assertEquals("a second", 500.0, s[ReceptionField.MESSAGES], 1e-9)
        assertEquals(100.0, s[ReceptionField.RANGE], 0.01)
        assertEquals(-12.5, s[ReceptionField.SIGNAL], 0.0)
        assertEquals(43.9, s[ReceptionField.GAIN], 0.0)
        val network = sample(t0, sdr = false)
        assertTrue("another receiver's signal and gain aren't known here",
            network[ReceptionField.SIGNAL].isNaN() && network[ReceptionField.GAIN].isNaN())
        assertTrue("readsb's stand-in for the most a stick has", sample(t0, gain = 99999.9)[ReceptionField.GAIN].isNaN())
        assertTrue("a decoding error, not reception", sample(t0, rangeNm = 900.0)[ReceptionField.RANGE].isNaN())
        assertNull("too soon after starting", ReceptionSample.parse(JSONObject("""{"now":5,"last1min":{"start":0,"end":5}}""")))
    }

    @Test
    fun averagesFiveMinutesAndKeepsTheFurthest() {
        val log = ReceptionLog(tmp.root)
        for (i in 0 until 5) log.add(sample(t0 + i * minute, aircraft = 40 + i, rangeNm = 100.0 + 10 * i), t0 + i * minute)
        log.add(sample(t0 + 5 * minute), t0 + 5 * minute) // the next five: the first are written
        val lines = File(tmp.root, "reception-2026-12.csv").readLines()
        assertEquals(listOf("${t0 / 1000},42.0,32.0,500.0,140.0,-12.5,-33.0,43.9"), lines)
    }

    @Test
    fun aReadingIsCountedOnce() {
        val log = ReceptionLog(tmp.root)
        log.add(sample(t0, aircraft = 100), t0)
        repeat(3) { log.add(sample(t0 + minute, aircraft = 40), t0 + (it + 1) * minute) } // readsb stopped writing
        log.flush()
        assertEquals("70.0", File(tmp.root, "reception-2026-12.csv").readText().split(',')[1])
    }

    @Test
    fun pointsCoverEqualTimesAndGapsStayGaps() {
        val log = ReceptionLog(tmp.root)
        fun hourOf(aircraft: Int, from: Long) = (0 until 60 step 5).forEach { log.add(sample(from + it * minute, aircraft), from + it * minute) }
        hourOf(20, t0)
        hourOf(60, t0 + 2 * 60 * minute)
        log.flush()
        val series = ReceptionLog.read(tmp.root, t0, t0 + 4 * 60 * minute, 4)
        val heard = series[ReceptionField.AIRCRAFT]
        assertEquals(20.0, heard[0], 1e-9)
        assertTrue("nothing recorded", heard[1].isNaN() && heard[3].isNaN())
        assertEquals(60.0, heard[2], 1e-9)
        assertEquals(t0 + 30 * minute, series.timeAt(0))
        assertFalse(ReceptionLog.read(tmp.root, t0 - day, t0, 4).has(ReceptionField.AIRCRAFT))
    }

    @Test
    fun readsAcrossMonths() {
        val log = ReceptionLog(tmp.root)
        val newYear = utc(2027, 1, 1)
        log.add(sample(newYear - 5 * minute, aircraft = 30), newYear - 5 * minute)
        log.add(sample(newYear, aircraft = 50), newYear)
        log.flush()
        assertEquals(setOf("reception-2026-12.csv", "reception-2027-01.csv"), tmp.root.list()!!.toSet())
        assertEquals(listOf(30.0, 50.0), ReceptionLog.read(tmp.root, newYear - 60 * minute, newYear + 60 * minute, 2)[ReceptionField.AIRCRAFT].toList())
    }

    /** A power cut can cut the last line short: it's skipped, and the next one starts on a line of its own. */
    @Test
    fun aLineCutShortCostsOnlyItself() {
        File(tmp.root, "reception-2026-12.csv").writeText("${t0 / 1000},40.0,30.0,500.0,100.0,-12.5,-33.0,43.9\n${t0 / 1000 + 300},99.0,9")
        val log = ReceptionLog(tmp.root)
        log.add(sample(t0 + 10 * minute, aircraft = 60), t0 + 10 * minute)
        log.flush()
        val heard = ReceptionLog.read(tmp.root, t0, t0 + 15 * minute, 3)[ReceptionField.AIRCRAFT]
        assertEquals(40.0, heard[0], 0.0)
        assertTrue(heard[1].isNaN())
        assertEquals(60.0, heard[2], 0.0)
    }

    @Test
    fun keepsTwoYears() {
        listOf("reception-2024-11.csv", "reception-2024-12.csv", "notes.csv").forEach { File(tmp.root, it).writeText("") }
        ReceptionLog(tmp.root).apply { add(sample(t0), t0); flush() }
        assertEquals(setOf("reception-2024-12.csv", "reception-2026-12.csv", "notes.csv"), tmp.root.list()!!.toSet())
    }
}
