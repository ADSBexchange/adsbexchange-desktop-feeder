package com.adsbexchange.feeder.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.adsbexchange.feeder.data.FlightPath
import com.adsbexchange.feeder.data.FlightPaths
import com.adsbexchange.feeder.data.RadarTrails
import java.util.Locale
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/** Which way the 3D radar is seen from. Kept while the app is open, so changing pages doesn't lose it. */
class RadarAngle {
    /** How far the picture is turned, degrees clockwise. */
    var yaw by mutableStateOf(START_YAW)
        private set
    /** How flat the disc looks: 1 is from above, near 0 from the side. */
    var squash by mutableStateOf(START_SQUASH)
        private set
    val changed get() = yaw != START_YAW || squash != START_SQUASH

    fun drag(rightDp: Float, downDp: Float) {
        yaw = (yaw - rightDp * 0.35) % 360
        squash = (squash + downDp * 0.003).coerceIn(LOWEST, 1.0)
    }

    fun reset() {
        yaw = START_YAW
        squash = START_SQUASH
    }

    companion object {
        const val START_YAW = -24.0
        const val START_SQUASH = 0.5
        const val LOWEST = 0.25
    }
}

/**
 * Turns distance, bearing and altitude into a place on the screen: the receiver's surroundings as a
 * disc seen at an angle, with room above it for the altitudes. [unit] is the pixels in a dp.
 */
internal class TiltedView(
    width: Float, height: Float, private val squash: Double, private val yaw: Double, private val rangeNm: Int,
    /** The disc's altitude: the antenna's. */
    private val groundFt: Double, unit: Float = 1f,
) {
    private val tilt = sqrt(1 - squash * squash)
    private val room = (height - 60 * unit).coerceAtLeast(1f)
    val radius: Double = minOf(width / 2.0 - 24 * unit, room / (2 * squash + SKY * tilt)).coerceAtLeast(1.0)
    private val sky = SKY * tilt * radius
    val center = Offset(width / 2, (28 * unit + (room - 2 * squash * radius - sky).coerceAtLeast(0.0) / 2 + sky + squash * radius).toFloat())

    /** Pixels above the disc. The curve lifts low traffic a little and keeps high jets in the picture. */
    fun lift(altitudeFt: Int?): Double =
        if (altitudeFt == null) 0.0 else sky * ((altitudeFt - groundFt) / (HIGHEST_FT - groundFt)).coerceIn(0.0, 1.0).pow(0.7)

    fun place(distanceNm: Double, bearingDeg: Double, altitudeFt: Int? = null): Offset {
        val a = Math.toRadians(bearingDeg + yaw)
        val reach = distanceNm / rangeNm * radius
        return Offset((center.x + reach * sin(a)).toFloat(), (center.y - reach * cos(a) * squash - lift(altitudeFt)).toFloat())
    }

    fun ring(distanceNm: Double): Rect {
        val r = (distanceNm / rangeNm * radius).toFloat()
        val s = (r * squash).toFloat()
        return Rect(center.x - r, center.y - s, center.x + r, center.y + s)
    }

    companion object {
        /** Feet, at the top of the picture. */
        const val HIGHEST_FT = 45_000.0
        /** The room for the altitudes, in disc radiuses. */
        private const val SKY = 0.55
    }
}

/**
 * The radar in 3D: each aircraft floats above the disc at its altitude, on a line down to the place
 * it's over, with its path of the last few minutes behind it; the selected one's whole path is shown,
 * with a curtain down to the ground. Dragging turns and tilts it. After the ADS-B Exchange feeder
 * image's Radar page (a design by Fillipe Romero), with this app's altitude colours.
 *
 * @param timeMs the time shown: now, or a moment in a replay.
 */
@Composable
internal fun TiltedRadar(
    blips: List<Blip>, paths: Map<String, FlightPath>, timeMs: Long, coverage: List<Double>?,
    airports: List<RadarMath.PlacedAirport>, rangeNm: Int, groundFt: Double, angle: RadarAngle,
    selected: String?, rxLat: Double, rxLon: Double, onSelect: (String?) -> Unit,
) {
    // Room for every label of a busy sky: while it's being turned, the same ones are drawn again and again.
    val measurer = rememberTextMeasurer(cacheSize = 1024)
    val pictures = remember { ModelPictures() }
    // Where the aircraft were drawn, for the mouse.
    val hits = remember { ArrayList<Pair<String, Offset>>() }
    val select by rememberUpdatedState(onSelect)
    var overAircraft by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxSize()) {
        Canvas(
            Modifier.fillMaxSize()
                .pointerInput(Unit) { detectTapGestures { at -> select(hitAt(hits, at, 20.dp.toPx())) } }
                .pointerInput(Unit) { detectDragGestures { _, by -> angle.drag(by.x / density, by.y / density) } }
                .pointerInput(Unit) {
                    awaitPointerEventScope {
                        while (true) {
                            val event = awaitPointerEvent()
                            overAircraft = event.type != PointerEventType.Exit &&
                                event.changes.firstOrNull()?.let { hitAt(hits, it.position, 20.dp.toPx()) } != null
                        }
                    }
                }
                .pointerHoverIcon(if (overAircraft) PointerIcon.Hand else PointerIcon.Default)
        ) {
            val view = TiltedView(size.width, size.height, angle.squash, angle.yaw, rangeNm, groundFt, density)
            val shown = blips.filter { it.distanceNm <= rangeNm }
                .sortedWith(compareBy({ it.aircraft.hex != selected }, { emergencyText(it.aircraft) == null }, { it.distanceNm }))
                .map { it to view.place(it.distanceNm, it.bearingDeg, it.aircraft.altitudeFt.takeUnless { _ -> it.aircraft.onGround }) }
            // Smaller on a small disc, where they'd hide each other. In steps: each size is another set of pictures.
            val bodyScale = ((view.radius / density / 400 * 10).roundToInt() / 10f).coerceIn(0.7f, 1f)
            hits.clear()
            shown.mapTo(hits) { (blip, p) -> blip.aircraft.hex to p }

            drawDisc(view, rangeNm)
            coverage?.let { drawCoverageOutline(it) { nm, bearing -> view.place(minOf(nm, rangeNm.toDouble()), bearing) } }
            val ringLabels = drawTiltedRings(measurer, view, rangeNm)
            for (a in airports) drawAirport(a.airport, view.place(a.distanceNm, a.bearingDeg))
            drawCircle(DarkPalette.green, 3.dp.toPx(), view.center)

            for ((blip, p) in shown) {
                val a = blip.aircraft
                val color = aircraftColor(a)
                val isSelected = a.hex == selected
                val since = timeMs - if (isSelected) FlightPathWindow.SELECTED_MS else FlightPathWindow.OTHERS_MS
                val points = paths[a.hex]?.points.orEmpty().filter { it.timeMs in since..timeMs }.mapNotNull { q ->
                    val (d, b) = RadarMath.distanceBearing(rxLat, rxLon, q.lat, q.lon)
                    if (d > rangeNm) null else view.place(d, b, q.altitudeFt.takeUnless { q.onGround }) to view.place(d, b)
                } + (p to view.place(blip.distanceNm, blip.bearingDeg))
                if (points.size > 1) {
                    if (isSelected) {
                        val curtain = Path().apply {
                            points.forEachIndexed { i, (up, _) -> if (i == 0) moveTo(up.x, up.y) else lineTo(up.x, up.y) }
                            points.asReversed().forEach { (_, foot) -> lineTo(foot.x, foot.y) }
                            close()
                        }
                        drawPath(curtain, color.copy(alpha = 0.14f))
                    }
                    val line = Path().apply { points.forEachIndexed { i, (up, _) -> if (i == 0) moveTo(up.x, up.y) else lineTo(up.x, up.y) } }
                    drawPath(line, color.copy(alpha = if (isSelected) 0.9f else 0.4f),
                        style = Stroke((if (isSelected) 2.dp else 1.5.dp).toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
                }
                // Down to the place it's over.
                val foot = points.last().second
                if (foot.y - p.y > 1) {
                    drawLine(DarkPalette.textSecondary.copy(alpha = 0.35f), p, foot, 1.dp.toPx())
                    val r = 3.dp.toPx()
                    val flat = (r * angle.squash).toFloat()
                    drawOval(DarkPalette.textSecondary.copy(alpha = 0.6f), Offset(foot.x - r, foot.y - flat), Size(2 * r, 2 * flat), style = Stroke(1.dp.toPx()))
                }
            }
            // Far ones first, so near ones are drawn over them; the selected one last.
            for ((blip, p) in shown.sortedWith(compareBy({ it.first.aircraft.hex == selected }, { view.place(it.first.distanceNm, it.first.bearingDeg).y }))) {
                drawTilted(pictures, blip, p, angle, blip.aircraft.hex == selected, bodyScale)
            }
            val bodies = shown.map { (_, p) -> Rect(p, 9.dp.toPx()) }
            val taken = drawLabels(measurer, shown, selected, ringLabels + bodies, namesOnly = false, gap = 21.dp * bodyScale)
            drawAirportLabels(measurer, airports.map { it.airport.code to view.place(it.distanceNm, it.bearingDeg) }, taken)
        }
        if (angle.changed) {
            TextButton(onClick = angle::reset, Modifier.align(Alignment.TopEnd)) { Text("Reset view", color = DarkPalette.green) }
        } else {
            Text("Drag to turn or tilt", Modifier.align(Alignment.TopEnd).padding(12.dp),
                style = MaterialTheme.typography.bodySmall, color = DarkPalette.textSecondary)
        }
    }
}

/** How much of the path to show behind an aircraft. */
private object FlightPathWindow {
    /** As the flat radar's trails: longer ones for every aircraft are a tangle. */
    const val OTHERS_MS = RadarTrails.KEEP_MS
    const val SELECTED_MS = FlightPaths.KEEP_MS
}

private fun hitAt(hits: List<Pair<String, Offset>>, at: Offset, within: Float): String? =
    hits.minByOrNull { (_, p) -> (p - at).getDistance() }?.takeIf { (_, p) -> (p - at).getDistance() <= within }?.first

private fun DrawScope.drawDisc(view: TiltedView, rangeNm: Int) {
    val r = view.ring(rangeNm.toDouble())
    drawOval(DarkPalette.greenDeep.copy(alpha = 0.35f), r.topLeft, r.size)
}

/** The range rings, their distances along the front, and the compass; returns where the distances went. */
private fun DrawScope.drawTiltedRings(measurer: TextMeasurer, view: TiltedView, rangeNm: Int): List<Rect> {
    val step = RadarMath.ringStepNm(rangeNm)
    val rings = generateSequence(step) { it + step }.takeWhile { it <= rangeNm + 1e-9 }.toList()
    for (nm in rings) {
        val r = view.ring(nm)
        drawOval(DarkPalette.outline, r.topLeft, r.size, style = Stroke((if (nm == rings.last()) 1.5.dp else 1.dp).toPx()))
    }
    val range = rangeNm.toDouble()
    for (bearing in listOf(0.0, 90.0)) {
        drawLine(DarkPalette.outline.copy(alpha = 0.6f), view.place(range, bearing), view.place(range, bearing + 180), 1f)
    }
    val compass = TextStyle(color = DarkPalette.textSecondary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
    listOf("N" to 0.0, "E" to 90.0, "S" to 180.0, "W" to 270.0).forEach { (text, bearing) ->
        val layout = measurer.measure(text, if (text == "N") compass.copy(color = DarkPalette.green) else compass)
        val edge = view.place(range, bearing)
        val out = (edge - view.center).let { it / it.getDistance().coerceAtLeast(1f) } * 11.dp.toPx()
        drawText(layout, topLeft = edge + out - Offset(layout.size.width / 2f, layout.size.height / 2f))
    }
    val style = TextStyle(color = DarkPalette.textSecondary, fontSize = 11.sp)
    val placed = ArrayList<Rect>()
    // From the outside in: seen from low down the inner ones run together, and are left out.
    for (nm in rings.asReversed()) {
        val label = measurer.measure((if (nm % 1.0 == 0.0) "%.0f" else "%.1f").format(Locale.US, nm) + if (nm == rings.last()) " nm" else "", style)
        val spot = Rect(Offset(view.center.x - label.size.width / 2f, view.ring(nm).bottom - label.size.height - 1.dp.toPx()),
            Size(label.size.width.toFloat(), label.size.height.toFloat()))
        if (placed.any { it.overlaps(spot) }) continue
        placed += spot
        drawText(label, topLeft = spot.topLeft)
    }
    return placed
}

private fun DrawScope.drawTilted(pictures: ModelPictures, blip: Blip, p: Offset, angle: RadarAngle, selected: Boolean, bodyScale: Float) {
    val a = blip.aircraft
    val color = aircraftColor(a.copy(altitudeFt = a.altitudeFt?.let { (it + 500) / 1000 * 1000 })) // fewer different pictures to keep
    val model = AircraftModel.of(a.category)
    val track = a.trackDeg
    when {
        a.onGround -> drawRect(color, p - Offset(3.dp.toPx(), 3.dp.toPx()), Size(6.dp.toPx(), 6.dp.toPx()))
        // Which way it points isn't known, or it's nothing like an aeroplane.
        track == null || model == null -> {
            drawCircle(Color.Black, 6.dp.toPx(), p)
            drawCircle(color, 5.dp.toPx(), p)
        }
        else -> pictures.draw(this, ModelLook(model, if (blip.stale) color.copy(red = color.red * 0.5f, green = color.green * 0.5f, blue = color.blue * 0.5f) else color,
            track + angle.yaw, AircraftModel.pitch(a.verticalRateFpm, a.groundSpeedKt), angle.squash), p, (if (selected) 2.0f else 1.5f) * bodyScale * density)
    }
    if (selected || emergencyText(a) != null) {
        drawCircle(if (selected) Color.White else DarkPalette.red, ((if (selected) 25.dp else 19.dp) * bodyScale).toPx(), p, style = Stroke(1.5.dp.toPx()))
    }
}
