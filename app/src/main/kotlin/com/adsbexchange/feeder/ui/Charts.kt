package com.adsbexchange.feeder.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.adsbexchange.feeder.data.FeedCondition
import com.adsbexchange.feeder.data.FeedGap
import com.adsbexchange.feeder.data.ReceptionSeries
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.pow

/** How far back a graph goes, and in how many points. */
enum class Span(val label: String, val ms: Long, val points: Int) {
    DAY("24 hours", 86_400_000L, 96),
    WEEK("7 days", 7 * 86_400_000L, 168),
    MONTH("30 days", 30 * 86_400_000L, 180),
    YEAR("1 year", 365 * 86_400_000L, 183),
}

/** The charts' arithmetic and wording, kept apart from the drawing so they can be tested. */
object ChartMath {
    /** The top of a scale that starts at zero: a round number, whose half is one too, at or above [highest]. */
    fun roundUp(highest: Double): Double {
        if (highest <= 0 || highest.isNaN()) return 1.0
        val power = 10.0.pow(floor(log10(highest)))
        return STEPS.firstOrNull { it * power >= highest - 1e-9 }?.times(power) ?: (10 * power)
    }

    private val STEPS = listOf(1.0, 1.2, 1.6, 2.0, 3.0, 4.0, 5.0, 6.0, 8.0, 10.0)

    /** The point under [x] on a chart [width] wide, of [count] points. */
    fun pointAt(x: Float, width: Float, count: Int): Int =
        if (width <= 0) 0 else (x / width * count).toInt().coerceIn(0, count - 1)

    fun number(v: Double): String = when {
        abs(v) >= 100 || v == floor(v) -> "%,.0f".format(Locale.US, v)
        else -> "%.1f".format(Locale.US, v)
    }

    private val clock = DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT)

    fun time(ms: Long, zone: ZoneId = ZoneId.systemDefault()): String = Instant.ofEpochMilli(ms).atZone(zone).format(clock)

    fun day(ms: Long, zone: ZoneId = ZoneId.systemDefault()): String =
        Instant.ofEpochMilli(ms).atZone(zone).format(DateTimeFormatter.ofPattern("EEE, MMM d"))

    /** A point's time, no finer than the point: on the year view, one covers two days. */
    fun moment(ms: Long, span: Span): String = when (span) {
        Span.YEAR -> Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("MMM d, yyyy"))
        else -> "${day(ms)}, ${time(ms)}"
    }

    fun tick(ms: Long, span: Span): String = Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).format(when (span) {
        Span.DAY -> clock
        Span.YEAR -> DateTimeFormatter.ofPattern("MMM yyyy")
        else -> DateTimeFormatter.ofPattern("MMM d")
    })
}

/** What a gap in feeding is called, on the Overview and beside the graphs. */
internal fun gapText(c: FeedCondition): String = when (c) {
    FeedCondition.FEEDING -> "feeding"
    FeedCondition.NO_CONNECTION -> "no connection to ADS-B Exchange"
    FeedCondition.NO_RECEIVER -> "receiver not running"
    FeedCondition.PAUSED -> "stopped or paused"
    FeedCondition.OFF -> "PC off or asleep, or the app closed"
}

class ChartLine(val name: String, val values: DoubleArray, val color: Color)

/**
 * Lines over time, on one scale from [low] to [high], with [gaps] in feeding shaded behind them.
 * Nothing is drawn where nothing was recorded. [shown] is the point with the cursor, shared by every
 * chart on a page; pointing at one calls [onPoint], and leaving it calls it with null.
 */
@Composable
fun LineChart(
    series: ReceptionSeries, lines: List<ChartLine>, low: Double, high: Double, gaps: List<FeedGap>,
    shown: Int?, onPoint: (Int?) -> Unit, modifier: Modifier = Modifier, fill: Boolean = false,
) {
    val measurer = rememberTextMeasurer()
    val grid = Brand.Outline
    val cursor = Brand.TextSecondary
    val labels = TextStyle(color = Brand.TextSecondary, fontSize = 11.sp)
    val problem = Brand.Red
    val away = Brand.TextSecondary
    val point by rememberUpdatedState(onPoint)
    val count by rememberUpdatedState(series.count)
    Canvas(modifier.fillMaxWidth().height(110.dp).pointerInput(Unit) {
        awaitPointerEventScope {
            while (true) {
                val event = awaitPointerEvent()
                val at = event.changes.firstOrNull()?.position ?: continue
                val plot = size.width - SCALE_ROOM.toPx()
                point(if (event.type == PointerEventType.Exit || at.x > plot) null else ChartMath.pointAt(at.x, plot, count))
            }
        }
    }) {
        val plot = size.width - SCALE_ROOM.toPx()
        val top = 7.dp.toPx() // room for half the top label
        val bottom = size.height - 7.dp.toPx()
        fun y(v: Double) = (bottom - (v.coerceIn(low, high) - low) / (high - low) * (bottom - top)).toFloat()
        fun x(i: Int) = ((i + 0.5f) / series.count) * plot

        for (gap in gaps) {
            val span = (series.toMs - series.fromMs).toFloat()
            val left = ((gap.startMs - series.fromMs) / span * plot).coerceIn(0f, plot)
            val right = ((gap.endMs - series.fromMs) / span * plot).coerceIn(0f, plot)
            if (gap.endMs <= series.fromMs || gap.startMs >= series.toMs) continue
            val isProblem = gap.condition.isProblem
            drawRect(if (isProblem) problem.copy(alpha = 0.45f) else away.copy(alpha = 0.18f),
                Offset(left, top), Size((right - left).coerceAtLeast(2.dp.toPx()), bottom - top))
        }
        for (v in listOf(high, (high + low) / 2, low)) {
            drawLine(grid, Offset(0f, y(v)), Offset(plot, y(v)), 1f)
            val label = measurer.measure(ChartMath.number(v), labels)
            drawText(label, topLeft = Offset(plot + 8.dp.toPx(), y(v) - label.size.height / 2f))
        }
        for (line in lines) {
            var i = 0
            while (i < line.values.size) {
                if (line.values[i].isNaN()) { i++; continue }
                val first = i
                val path = Path().apply { moveTo(x(i), y(line.values[i])) }
                while (++i < line.values.size && !line.values[i].isNaN()) path.lineTo(x(i), y(line.values[i]))
                val last = i - 1
                if (first == last) {
                    drawCircle(line.color, 1.5.dp.toPx(), Offset(x(first), y(line.values[first])))
                    continue
                }
                if (fill) {
                    drawPath(Path().apply { addPath(path); lineTo(x(last), y(low)); lineTo(x(first), y(low)); close() },
                        line.color.copy(alpha = 0.18f))
                }
                drawPath(path, line.color, style = Stroke(2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
            }
        }
        if (shown != null && shown < series.count) {
            drawLine(cursor, Offset(x(shown), top), Offset(x(shown), bottom), 1.dp.toPx())
            for (line in lines) {
                val v = line.values[shown]
                if (!v.isNaN()) drawCircle(line.color, 3.5.dp.toPx(), Offset(x(shown), y(v)))
            }
        }
    }
}

/** The dates or times under a chart, each below its place on it; the first and last stay within its width. */
@Composable
fun TimeAxis(series: ReceptionSeries, span: Span) {
    val measurer = rememberTextMeasurer()
    val style = TextStyle(color = Brand.TextSecondary, fontSize = 11.sp)
    Canvas(Modifier.fillMaxWidth().height(16.dp)) {
        val plot = size.width - SCALE_ROOM.toPx()
        for (part in 0..4) {
            val label = measurer.measure(ChartMath.tick(series.fromMs + (series.toMs - series.fromMs) * part / 4, span), style)
            val left = (plot * part / 4 - label.size.width / 2f).coerceIn(0f, (plot - label.size.width).coerceAtLeast(0f))
            drawText(label, topLeft = Offset(left, 0f))
        }
    }
}

/** A solid grey for time away, over the bars' green: well apart from the empty part of a bar. */
@Composable
internal fun awayColor(): Color = lerp(Brand.Panel, Brand.TextSecondary, 0.65f)

/** What the shading and the bars' colours mean. */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun GapLegend(withFeeding: Boolean) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (withFeeding) LegendItem(Brand.GreenFill, "Feeding")
        LegendItem(Brand.Red, "Should have been feeding, but wasn't")
        LegendItem(awayColor(), "PC off or asleep, or feeding paused")
    }
}

@Composable
private fun LegendItem(color: Color, text: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(10.dp).background(color, RoundedCornerShape(2.dp)))
        Spacer(Modifier.width(6.dp))
        Text(text, style = MaterialTheme.typography.bodySmall, color = Brand.TextSecondary)
    }
}

/** Beside the plot, for the scale's numbers. */
private val SCALE_ROOM = 52.dp

/** The green line's companion on a chart with two: a blue that reads on the panels in both looks. */
@Composable
internal fun secondLineColor(): Color = if (LocalPalette.current.dark) Color(0xFF8DBBFF) else Color(0xFF2F6BD8)
