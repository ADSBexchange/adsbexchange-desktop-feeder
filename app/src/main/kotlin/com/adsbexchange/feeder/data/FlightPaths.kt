package com.adsbexchange.feeder.data

import kotlin.math.roundToInt

/** Where one aircraft was over the last [FlightPaths.KEEP_MS], oldest point first. */
class FlightPath(
    /** What it last said about itself; its position and movement at a time are in [points]. */
    val aircraft: Aircraft,
    val points: List<Point>,
) {
    class Point(
        val timeMs: Long, val lat: Double, val lon: Double, val altitudeFt: Int?, val onGround: Boolean,
        val speedKt: Double?, val trackDeg: Double?, val rateFpm: Int?,
    )

    /**
     * The aircraft as it was at [timeMs], or null if it wasn't heard then. Between two points it's
     * placed in proportion. As on the live radar, it's left where it was for up to a minute after the
     * last position ([Aircraft.seenPosSecondsAgo] says how old that is), and then it's gone.
     */
    fun at(timeMs: Long): Aircraft? {
        val i = points.indexOfLast { it.timeMs <= timeMs }
        if (i < 0) return null
        val p = points[i]
        val next = points.getOrNull(i + 1)?.takeIf { it.timeMs - p.timeMs <= MAX_GAP_MS }
        val age = timeMs - p.timeMs
        if (next == null && age > MAX_GAP_MS) return null
        val part = if (next == null) 0.0 else age.toDouble() / (next.timeMs - p.timeMs)
        fun between(a: Double, b: Double) = a + (b - a) * part
        // Longitudes meet at 180°.
        fun turn(from: Double, to: Double) = ((to - from + 540) % 360) - 180
        return aircraft.copy(
            lat = if (next == null) p.lat else between(p.lat, next.lat),
            lon = if (next == null) p.lon else ((p.lon + turn(p.lon, next.lon) * part + 540) % 360) - 180,
            altitudeFt = if (p.altitudeFt == null || next?.altitudeFt == null) p.altitudeFt
                else (between(p.altitudeFt.toDouble(), next.altitudeFt.toDouble()) / 25).roundToInt() * 25,
            onGround = p.onGround,
            groundSpeedKt = p.speedKt,
            trackDeg = if (p.trackDeg == null || next?.trackDeg == null) p.trackDeg
                else (p.trackDeg + turn(p.trackDeg, next.trackDeg) * part + 360) % 360,
            verticalRateFpm = p.rateFpm,
            distanceNm = null,
            seenPosSecondsAgo = if (next == null) age / 1000.0 else 0.0,
            // Known for now only: whether they applied back then isn't kept.
            rssi = null, squawk = null, emergency = null,
        )
    }

    companion object {
        /** Without a position for longer than this, an aircraft isn't shown: as RadarMath.MAX_POSITION_AGE_S. */
        const val MAX_GAP_MS = 60_000L
    }
}

/**
 * The last 17 minutes of every aircraft heard, for the radar's replay and its 3D paths. The engine
 * adds to it every 10 seconds, also with the window closed: otherwise there'd be nothing to replay
 * just after opening it. In memory only, never on disk.
 */
class FlightPaths(private val keepMs: Long = KEEP_MS) {
    private var paths = emptyMap<String, FlightPath>()

    /** Adds the positions in [aircraft], as read at [nowMs], and returns every path (a copy that doesn't change). */
    fun update(aircraft: List<Aircraft>, nowMs: Long): Map<String, FlightPath> {
        val next = HashMap(paths)
        for (a in aircraft) {
            val lat = a.lat ?: continue
            val lon = a.lon ?: continue
            val age = a.seenPosSecondsAgo ?: continue
            if (age > RadarTrails.FRESH_S) continue
            val old = next[a.hex]
            val t = nowMs - (age * 1000).toLong()
            // Said once and not repeated every time: the callsign and the kind of aircraft.
            val known = a.copy(callsign = a.callsign ?: old?.aircraft?.callsign, category = a.category ?: old?.aircraft?.category)
            val points = old?.points.orEmpty()
            val last = points.lastOrNull()
            // The same position again, or a clock set back.
            next[a.hex] = FlightPath(known, if (last != null && t <= last.timeMs) points else
                points + FlightPath.Point(t, lat, lon, a.altitudeFt, a.onGround, a.groundSpeedKt, a.trackDeg, a.verticalRateFpm))
        }
        paths = next.mapNotNull { (hex, path) ->
            // Not from the future either, after a clock was set back.
            val kept = path.points.filter { it.timeMs in nowMs - keepMs..nowMs }
            if (kept.isEmpty()) null else hex to if (kept.size == path.points.size) path else FlightPath(path.aircraft, kept)
        }.toMap()
        return paths
    }

    companion object {
        const val KEEP_MS = 17 * 60_000L
    }
}
