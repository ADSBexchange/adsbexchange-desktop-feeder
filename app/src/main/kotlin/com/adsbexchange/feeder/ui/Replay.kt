package com.adsbexchange.feeder.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.adsbexchange.feeder.data.Aircraft
import com.adsbexchange.feeder.data.FlightPath
import com.adsbexchange.feeder.data.FlightPaths
import com.adsbexchange.feeder.data.RadarTrails
import kotlinx.coroutines.delay
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/** The radar's last 17 minutes again, 30 times as fast. What's replayed stands still: it's what there was when it began. */
class RadarReplay {
    private class Recording(val paths: Map<String, FlightPath>, val fromMs: Long, val untilMs: Long)

    private var recording by mutableStateOf<Recording?>(null)
    var timeMs by mutableStateOf(0L)
        private set
    var playing by mutableStateOf(false)
        private set

    val on get() = recording != null
    val fromMs get() = recording?.fromMs ?: 0
    val untilMs get() = recording?.untilMs ?: 0
    val paths get() = recording?.paths.orEmpty()

    fun start(paths: Map<String, FlightPath>, nowMs: Long) {
        val from = startOf(paths, nowMs) ?: return
        recording = Recording(paths, from, nowMs)
        timeMs = from
        playing = true
    }

    fun stop() {
        recording = null
        playing = false
    }

    fun pause() { playing = false }

    /** Plays on from here, or from the start once at the end. */
    fun play() {
        if (timeMs >= untilMs) timeMs = fromMs
        playing = on
    }

    /** To a time picked on the slider; it waits there. */
    fun seek(toMs: Long) {
        timeMs = toMs.coerceIn(fromMs, maxOf(fromMs, untilMs))
        playing = false
    }

    /** [ms] of real time have passed; at the end, back to live. */
    fun advance(ms: Double) {
        if (!playing) return
        timeMs += (ms * SPEED).toLong()
        if (timeMs >= untilMs) stop()
    }

    fun aircraft(): List<Aircraft> = paths.values.mapNotNull { it.at(timeMs) }

    /** For the flat radar: as [RadarTrails] would have had them. */
    fun trails(): Map<String, List<RadarTrails.Point>> = paths.mapValues { (_, path) ->
        path.points.filter { it.timeMs in timeMs - RadarTrails.KEEP_MS..timeMs }.map { RadarTrails.Point(it.lat, it.lon, it.timeMs) }
    }

    companion object {
        const val SPEED = 30.0

        /** Never further back than 17 minutes: nothing removes old points while the feeder is stopped. */
        fun startOf(paths: Map<String, FlightPath>, nowMs: Long): Long? {
            val since = nowMs - FlightPaths.KEEP_MS
            return paths.values.filter { it.points.last().timeMs > since }.minOfOrNull { it.points.first().timeMs }
                ?.coerceAtLeast(since)?.takeIf { it < nowMs }
        }

        /** The whole minutes there are to replay. */
        fun minutes(paths: Map<String, FlightPath>, nowMs: Long): Int =
            startOf(paths, nowMs)?.let { ((nowMs - it) / 60_000).toInt() } ?: 0
    }
}

@Composable
fun ReplayBar(replay: RadarReplay, paths: Map<String, FlightPath>, modifier: Modifier = Modifier) {
    LaunchedEffect(replay.playing) {
        var last = System.nanoTime()
        while (replay.playing) {
            delay(33)
            val now = System.nanoTime()
            replay.advance((now - last) / 1e6)
            last = now
        }
    }
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        if (!replay.on) {
            val minutes = RadarReplay.minutes(paths, System.currentTimeMillis())
            OutlinedButton(onClick = { replay.start(paths, System.currentTimeMillis()) }, enabled = minutes >= 1) {
                Text(if (minutes >= 1) "Replay the last ${Format.plural(minutes, "minute", "minutes")}" else "Replay")
            }
            if (minutes < 1) Text("Ready after a minute of aircraft.", style = MaterialTheme.typography.bodySmall, color = Brand.TextSecondary)
        } else {
            Button(onClick = replay::stop) { Text("Back to live") }
            OutlinedButton(onClick = if (replay.playing) replay::pause else replay::play) { Text(if (replay.playing) "Pause" else "Play") }
            Slider(
                value = (replay.timeMs - replay.fromMs).toFloat(), onValueChange = { replay.seek(replay.fromMs + it.toLong()) },
                valueRange = 0f..(replay.untilMs - replay.fromMs).toFloat(), modifier = Modifier.weight(1f),
            )
            Text(CLOCK.format(Instant.ofEpochMilli(replay.timeMs).atZone(ZoneId.systemDefault())), style = MaterialTheme.typography.bodyMedium)
        }
    }
}

private val CLOCK = DateTimeFormatter.ofLocalizedTime(FormatStyle.MEDIUM)
