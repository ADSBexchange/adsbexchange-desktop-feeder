package com.adsbexchange.feeder.ui

import com.adsbexchange.feeder.data.Aircraft
import com.adsbexchange.feeder.data.FlightPaths
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.sqrt

/** The 3D radar's geometry and the replay's clock. */
class TiltedRadarTest {
    private fun view(squash: Double = 0.5, yaw: Double = 0.0, w: Float = 700f, h: Float = 400f) = TiltedView(w, h, squash, yaw, 100, 0.0)

    @Test
    fun northIsUpAndHigherIsHigher() {
        val v = view()
        assertTrue(v.place(50.0, 0.0).y < v.center.y)
        assertEquals("east is to the right, level with the middle", v.center.y, v.place(50.0, 90.0).y, 0.01f)
        assertTrue(v.place(50.0, 90.0, 30_000).y < v.place(50.0, 90.0, 10_000).y)
        assertEquals(v.place(50.0, 90.0).x, v.place(50.0, 90.0, 30_000).x, 0.01f)
        assertEquals("turned a quarter, north is to the right", v.place(50.0, 90.0).x, view(yaw = 90.0).place(50.0, 0.0).x, 0.01f)
    }

    /** Seen straight from above, it's the flat radar: altitude makes no difference. */
    @Test
    fun fromAboveItIsFlat() {
        val v = view(squash = 1.0)
        assertEquals(v.place(50.0, 0.0), v.place(50.0, 0.0, 40_000))
        assertEquals(v.center.y - v.place(100.0, 0.0).y, v.place(100.0, 90.0).x - v.center.x, 0.01f)
    }

    @Test
    fun everythingFitsAtAnyAngleAndSize() {
        for ((w, h) in listOf(700f to 400f, 350f to 600f, 1400f to 800f)) for (squash in listOf(0.25, 0.5, 1.0)) for (bearing in 0 until 360 step 15) {
            for (alt in listOf(null, 45_000, 60_000)) {
                val p = view(squash, -24.0, w, h).place(100.0, bearing.toDouble(), alt)
                assertTrue("$w x $h, squash $squash, $bearing°, $alt ft: $p", p.x in 10f..w - 10 && p.y in 10f..h - 10)
            }
        }
    }

    @Test
    fun theDiscIsAtTheAntennasAltitude() {
        val v = TiltedView(700f, 400f, 0.5, 0.0, 100, 5_430.0)
        assertEquals(0.0, v.lift(5_430), 1e-9)
        assertEquals("below the antenna isn't below the disc", 0.0, v.lift(2_000), 1e-9)
    }

    @Test
    fun eachKindGetsItsShape() {
        assertEquals(AircraftModel.HELICOPTER, AircraftModel.of("A7"))
        assertEquals(AircraftModel.LIGHT, AircraftModel.of("A1"))
        assertEquals(AircraftModel.HEAVY, AircraftModel.of("A5"))
        assertEquals("doesn't say", AircraftModel.JET, AircraftModel.of(null))
        assertNull("a balloon", AircraftModel.of("B2"))
    }

    @Test
    fun modelsAreSymmetricalAndFitTheirPictures() {
        for (model in AircraftModel.entries) {
            assertTrue(model.name, model.faces.isNotEmpty())
            for (f in model.faces) {
                assertEquals("${model.name}: a direction of length 1", 1.0, sqrt(f.normal dot f.normal), 1e-6)
                assertTrue("${model.name}: within its picture", f.points.all { p -> model.size * sqrt(p dot p) < EXTENT - 0.5 })
            }
            val across = model.faces.flatMap { f -> f.points.map { it.x } }
            assertEquals("${model.name}: as wide to the left as to the right", across.max(), -across.min(), 0.2)
        }
    }

    @Test
    fun turningAnAircraft() {
        val nose = V3(0.0, 10.0, 0.0)
        val east = Turner(90.0, 0.0, 1.0).place(nose)
        assertEquals(10.0, east.x, 1e-9)
        assertEquals(0.0, east.y, 1e-9)
        assertTrue("nose up points up the picture", Turner(90.0, 20.0, 0.5).place(nose).y > Turner(90.0, 0.0, 0.5).place(nose).y)
        assertTrue(AircraftModel.pitch(2_000, 250.0) > 0)
        assertEquals("level flight wanders a little", 0.0, AircraftModel.pitch(-64, 250.0), 0.0)
        assertTrue(abs(AircraftModel.pitch(-30_000, 60.0)) <= 28)
    }

    @Test
    fun draggingTurnsAndTiltsWithinLimits() {
        val angle = RadarAngle()
        assertFalse(angle.changed)
        angle.drag(100f, 0f)
        assertEquals(RadarAngle.START_YAW - 35, angle.yaw, 1e-3)
        angle.drag(0f, 10_000f)
        assertEquals(1.0, angle.squash, 0.0)
        angle.drag(0f, -10_000f)
        assertEquals(RadarAngle.LOWEST, angle.squash, 0.0)
        angle.reset()
        assertFalse(angle.changed)
    }

    @Test
    fun theReplayRunsToNowAndGoesBackToLive() {
        val t0 = 1_798_700_400_000L
        val recorder = FlightPaths()
        fun plane(lat: Double) = Aircraft("abc123", "UAL1", 10_000, false, 300.0, 0.0, lat, -76.0, null, null, 0.0, 0.0)
        val paths = (0..30).map { recorder.update(listOf(plane(43.0 + it / 100.0)), t0 + it * 10_000L) }.last()
        assertEquals(5, RadarReplay.minutes(paths, t0 + 300_000))
        assertEquals("the feeder was stopped since", 17, RadarReplay.minutes(paths, t0 + 1_200_000))
        assertEquals("all of it too old", 0, RadarReplay.minutes(paths, t0 + 3_600_000))
        val replay = RadarReplay()
        replay.start(emptyMap(), t0)
        assertFalse("nothing to replay", replay.on)

        replay.start(paths, t0 + 300_000)
        assertEquals(t0, replay.timeMs)
        assertEquals(43.0, replay.aircraft().single().lat!!, 1e-9)
        replay.advance(1_000.0)
        assertEquals("30 times as fast", t0 + 30_000, replay.timeMs)
        assertEquals(43.03, replay.aircraft().single().lat!!, 1e-9)
        assertEquals(4, replay.trails().getValue("abc123").size)
        replay.seek(t0 + 100_000)
        replay.advance(1_000.0)
        assertEquals("waits where it was put", t0 + 100_000, replay.timeMs)
        replay.play()
        replay.advance(60_000.0)
        assertFalse(replay.on)
    }
}
