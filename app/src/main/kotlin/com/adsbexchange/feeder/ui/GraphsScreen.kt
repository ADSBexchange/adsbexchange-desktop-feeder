package com.adsbexchange.feeder.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.adsbexchange.feeder.data.FeedTimeline
import com.adsbexchange.feeder.data.FeederPaths
import com.adsbexchange.feeder.data.ReceptionField
import com.adsbexchange.feeder.data.ReceptionLog
import com.adsbexchange.feeder.data.ReceptionSeries
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** One chart: its lines on one scale, which starts at zero and fits the data unless [low] and [high] fix it. */
private class Graph(
    val name: String, val note: String, val unit: String, val lines: List<Pair<ReceptionField, String>>,
    val low: Double = 0.0, val high: Double? = null,
)

private val GRAPHS = listOf(
    Graph("Aircraft", "How many it hears at once.", "",
        listOf(ReceptionField.AIRCRAFT to "Heard", ReceptionField.WITH_POSITION to "With a position")),
    Graph("Messages", "Received each second.", "/s", listOf(ReceptionField.MESSAGES to "Messages")),
    Graph("Range", "The furthest aircraft heard.", " nm", listOf(ReceptionField.RANGE to "Furthest")),
    Graph("Signal", "Higher is stronger, and 0 is the most the receiver can take. The further the signal is above " +
        "the noise, the better.", " dBFS",
        listOf(ReceptionField.SIGNAL to "Signal", ReceptionField.NOISE to "Noise"), low = -50.0, high = 0.0),
    Graph("Gain", "How much the stick amplifies. On Auto, the receiver adjusts it by itself.", " dB",
        listOf(ReceptionField.GAIN to "Gain"), high = 60.0),
)

/** The points for [span], up to now, read again every minute; null until they've been read. */
@Composable
internal fun rememberReception(paths: FeederPaths, span: Span): ReceptionSeries? {
    // By span, so going back to one shows it at once.
    val read = remember { HashMap<Span, ReceptionSeries>() }
    var version by remember { mutableStateOf(0) }
    LaunchedEffect(span) {
        while (true) {
            val now = System.currentTimeMillis()
            read[span] = withContext(Dispatchers.IO) { ReceptionLog.read(paths.graphsDir, now - span.ms, now, span.points) }
            version++
            delay(60_000)
        }
    }
    return version.let { read[span] }
}

/**
 * What the receiver heard over time ([ReceptionLog]), to see whether a change to the antenna or the
 * gain helped. Every chart shares one timeline and one cursor, and shows when it wasn't feeding.
 */
@Composable
fun GraphsScreen(paths: FeederPaths, timeline: FeedTimeline?) {
    var span by remember { mutableStateOf(Span.DAY) }
    var pointed by remember { mutableStateOf<Int?>(null) }
    val series = rememberReception(paths, span)
    ScrollingColumn(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SpanChips(span) { span = it; pointed = null }
        if (series == null) return@ScrollingColumn
        if (!series.has(ReceptionField.AIRCRAFT)) {
            SectionCard("Nothing recorded yet") {
                Text("The graphs fill in while the receiver runs, with a new point about every 5 minutes. They're " +
                    "kept on this PC only.", color = Brand.TextSecondary)
            }
            return@ScrollingColumn
        }
        val latest = series[ReceptionField.AIRCRAFT].indexOfLast { !it.isNaN() }
        val shown = pointed?.takeIf { it < series.count } ?: latest
        Text((if (pointed == null) "Latest: " else "") + ChartMath.moment(series.timeAt(shown), span) +
            if (pointed == null) ". Point at a graph to read them all at that time." else "",
            style = MaterialTheme.typography.bodyMedium, color = Brand.TextSecondary)
        for (graph in GRAPHS) {
            val fields = graph.lines.filter { series.has(it.first) }
            // Reading another receiver over the network, there's no signal or gain to show.
            if (fields.isEmpty()) continue
            val colors = listOf(Brand.Green, secondLineColor())
            val lines = fields.mapIndexed { i, (field, name) -> ChartLine(name, series[field], colors[i]) }
            val high = graph.high ?: ChartMath.roundUp(lines.maxOf { l -> l.values.filter { !it.isNaN() }.max() })
            SectionCard(null) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    Text(graph.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f))
                    for (line in lines) Reading(line, shown, graph.unit, named = lines.size > 1)
                }
                Text(graph.note, style = MaterialTheme.typography.bodySmall, color = Brand.TextSecondary)
                LineChart(series, lines, graph.low, high, timeline?.gaps.orEmpty(), shown, { pointed = it },
                    fill = lines.size == 1 && graph.high == null)
                TimeAxis(series, span)
            }
        }
        GapLegend(withFeeding = false)
        Text("Recorded on this PC, and kept for two years. Nothing is drawn for times the receiver wasn't running. " +
            "The shading goes back 31 days.", style = MaterialTheme.typography.bodySmall, color = Brand.TextSecondary)
    }
}

/** A line's value at the cursor, in the line's colour. */
@Composable
private fun Reading(line: ChartLine, shown: Int, unit: String, named: Boolean) {
    val v = line.values.getOrElse(shown) { Double.NaN }
    Row(verticalAlignment = Alignment.CenterVertically) {
        if (named) {
            StatusDot(line.color)
            Spacer(Modifier.width(6.dp))
            Text(line.name, style = MaterialTheme.typography.bodyMedium, color = Brand.TextSecondary)
            Spacer(Modifier.width(6.dp))
        }
        Text(if (v.isNaN()) "–" else ChartMath.number(v) + unit, style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold, color = Brand.Text)
    }
}

@Composable
private fun SpanChips(span: Span, onChoose: (Span) -> Unit) = Chips(Span.entries, span, { it.label }, onChoose)

/** One of a few choices, as the radar's ranges. */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
internal fun <T> Chips(choices: List<T>, chosen: T, label: (T) -> String, onChoose: (T) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        choices.forEach { c ->
            FilterChip(selected = c == chosen, onClick = { onChoose(c) }, label = { Text(label(c)) },
                colors = FilterChipDefaults.filterChipColors(selectedContainerColor = Brand.GreenDeep, selectedLabelColor = Brand.Green))
        }
    }
}
