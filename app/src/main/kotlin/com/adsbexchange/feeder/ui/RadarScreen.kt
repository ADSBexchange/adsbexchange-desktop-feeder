package com.adsbexchange.feeder.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.adsbexchange.feeder.data.Aircraft
import com.adsbexchange.feeder.data.Airports
import com.adsbexchange.feeder.data.FlightPath
import com.adsbexchange.feeder.data.RadarTrails
import com.adsbexchange.feeder.data.ReceiverStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/** An aircraft with a position, placed relative to the receiver. */
internal class Blip(val aircraft: Aircraft, val distanceNm: Double, val bearingDeg: Double) {
    val stale get() = (aircraft.seenPosSecondsAgo ?: 0.0) > RadarMath.STALE_POSITION_S
}

/** The aircraft with a position recent enough to show, or null when the receiver's own isn't known. */
internal fun placeAround(r: ReceiverStatus): List<Blip>? {
    val rxLat = r.receiverLat ?: return null
    val rxLon = r.receiverLon ?: return null
    return placeAround(r.aircraft, rxLat, rxLon)
}

internal fun placeAround(aircraft: List<Aircraft>, rxLat: Double, rxLon: Double): List<Blip> = aircraft.mapNotNull { a ->
    val lat = a.lat ?: return@mapNotNull null
    val lon = a.lon ?: return@mapNotNull null
    if ((a.seenPosSecondsAgo ?: 0.0) > RadarMath.MAX_POSITION_AGE_S) return@mapNotNull null
    val (d, b) = RadarMath.distanceBearing(rxLat, rxLon, lat, lon)
    Blip(a, d, b)
}

/** Until most directions have heard something it's a star of spokes rather than an outline, so wait. */
internal fun coverageOutline(coverage: List<Double>?): List<Double>? = coverage?.takeIf { it.count { nm -> nm > 0 } * 2 >= it.size }

/**
 * What this receiver hears, around it, north at the top. Positions only, with no map underneath,
 * plus the coverage outline from History, short trails and, if [showAirports], nearby airports
 * (OurAirports, bundled). The range is a fixed choice or Auto; clicking an aircraft shows its details. Ported from the phone feeder (611c5a5, 877d6b9), with a
 * side column instead of the phone's single column when the window is wider than tall.
 * It's drawn from above, or with [tilted] in 3D ([TiltedRadar]); either can replay the last 17 minutes.
 *
 * @param rangeNm the saved choice: 0 for Auto, else one of [RadarMath.CHOICES_NM].
 * @param coverage History's range plot, by direction, when it's been read.
 * @param paths the last 17 minutes of every aircraft, for the replay and the 3D paths.
 * @param groundFt the antenna's altitude, where the 3D view's disc is.
 */
@Composable
fun RadarScreen(
    receiver: ReceiverStatus?, running: Boolean, trails: Map<String, List<RadarTrails.Point>>,
    coverage: List<Double>?, rangeNm: Int, onSetRange: (Int) -> Unit,
    showAirports: Boolean, onSetAirports: (Boolean) -> Unit,
    paths: Map<String, FlightPath> = emptyMap(), tilted: Boolean = false, onSetTilted: (Boolean) -> Unit = {},
    angle: RadarAngle = remember { RadarAngle() }, groundFt: Double = 0.0,
) {
    // Read once, off the UI thread (half a megabyte); the airports appear a moment after the radar.
    val airportList by produceState<Airports?>(null) { value = withContext(Dispatchers.IO) { Airports.bundled } }
    val r = receiver
    val rxLat = r?.receiverLat
    val rxLon = r?.receiverLon
    if (!running || r == null) return CenteredMessage("The radar shows aircraft around this PC while the receiver is running.")
    if (rxLat == null || rxLon == null) {
        return CenteredMessage("The radar needs the receiver's position. Set it in Settings, under Receiver position.")
    }

    val replay = remember { RadarReplay() }
    val blips = if (replay.on) placeAround(replay.aircraft(), rxLat, rxLon) else placeAround(r).orEmpty()
    var autoNm by remember { mutableStateOf<Int?>(null) }
    // One range for all of a replay, or it would keep zooming.
    val replayed = replay.paths
    val furthest = if (replay.on) remember(replayed) {
        replayed.values.maxOfOrNull { path -> path.points.maxOf { RadarMath.distanceBearing(rxLat, rxLon, it.lat, it.lon).first } }
    } else blips.maxOfOrNull { it.distanceNm }
    val auto = RadarMath.autoRange(furthest, autoNm)
    SideEffect { autoNm = auto }
    val shownNm = rangeNm.takeIf { it > 0 } ?: auto
    val list = airportList
    val airports = remember(list, rxLat, rxLon, shownNm, showAirports) {
        if (list == null || !showAirports) emptyList() else RadarMath.airportsToShow(list, rxLat, rxLon, shownNm)
    }
    var selected by remember { mutableStateOf<String?>(null) }
    val selectedBlip = blips.firstOrNull { it.aircraft.hex == selected }
    val outline = coverageOutline(coverage)
    val beyond = blips.count { it.distanceNm > shownNm }
    val header = buildString {
        append(if (replay.on) "Replay: ${blips.size - beyond} on the radar" else "${r.aircraft.size} aircraft · ${blips.size - beyond} on the radar")
        if (beyond > 0) append(" · $beyond beyond $shownNm nm")
    }

    // The radar keeps the dark look in either Appearance: its aircraft colours are set for it.
    val radar = @Composable { modifier: Modifier ->
        Box(modifier.background(DarkPalette.page, RoundedCornerShape(8.dp))) {
            if (tilted) {
                TiltedRadar(blips, if (replay.on) replayed else paths, if (replay.on) replay.timeMs else System.currentTimeMillis(),
                    outline, airports, shownNm, groundFt, angle, selected, rxLat, rxLon, onSelect = { selected = it })
            } else {
                RadarCanvas(blips, if (replay.on) replay.trails() else trails, outline, airports, shownNm, selected, rxLat, rxLon,
                    onSelect = { selected = it })
            }
            if (blips.isEmpty() && !replay.on) {
                Text(
                    if (r.aircraft.isEmpty()) "Listening… no aircraft heard yet."
                    else "Aircraft heard, but none has sent its position yet.",
                    style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center,
                    color = DarkPalette.textSecondary,
                    modifier = Modifier.align(Alignment.BottomCenter).padding(horizontal = 32.dp, vertical = 8.dp),
                )
            }
        }
    }
    val count = @Composable { modifier: Modifier ->
        Text(header, modifier, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    // [wide]: the count beside the chips rather than below them, as any height it saves is the radar's.
    val panel = @Composable { scope: ColumnScope, wide: Boolean ->
        with(scope) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), itemVerticalAlignment = Alignment.CenterVertically) {
                Chips(listOf(false, true), tilted, { if (it) "3D" else "Flat" }, onSetTilted)
                Spacer(Modifier.width(8.dp))
                FilterChip(
                    selected = showAirports, onClick = { onSetAirports(!showAirports) },
                    colors = FilterChipDefaults.filterChipColors(selectedContainerColor = Brand.GreenDeep, selectedLabelColor = Brand.Green),
                    label = { Text("Airports") },
                )
                if (wide) count(Modifier.padding(start = 8.dp))
            }
            RangeChips(rangeNm, auto, onSetRange)
            if (!wide) count(Modifier)
        }
    }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        // In 3D the picture is wider than it's tall, so in a window that isn't it goes above the rest.
        if (maxWidth > maxHeight && (!tilted || maxWidth >= 900.dp)) {
            // A desktop window: the radar as large as the height allows, the rest beside it.
            val radarWidth = maxWidth - 320.dp - 16.dp
            val radarHeight = maxHeight - 56.dp // the replay's controls below it
            // In a window of the default size the radar's panel is taller than its circle. The altitude colours
            // go in that room, if it's enough for them (34 dp) and the text for no aircraft (two lines, 48 dp).
            val legendBelow = !tilted && (radarHeight - radarWidth) / 2 >= 82.dp
            Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                Column(Modifier.weight(1f).fillMaxHeight()) {
                    Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                        radar(Modifier.fillMaxSize())
                        if (legendBelow) {
                            AltitudeLegend(Modifier.padding(horizontal = 12.dp).offset(y = radarWidth / 2 + 20.dp), DarkPalette.textSecondary)
                        }
                    }
                    ReplayBar(replay, paths, Modifier.height(56.dp))
                }
                ScrollingColumn(
                    Modifier.width(320.dp).fillMaxHeight(),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    panel(this, false)
                    if (!legendBelow) AltitudeLegend()
                    selectedBlip?.let { DetailCard(it, onClose = { selected = null }) }
                }
            }
        } else {
            Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                panel(this, true)
                radar(Modifier.weight(1f).fillMaxWidth())
                ReplayBar(replay, paths)
                AltitudeLegend()
                selectedBlip?.let { DetailCard(it, onClose = { selected = null }) }
            }
        }
    }
}

@Composable
private fun CenteredMessage(text: String) {
    Box(Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
        Text(text, style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun RangeChips(chosen: Int, auto: Int, onChoose: (Int) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        val colors = FilterChipDefaults.filterChipColors(
            selectedContainerColor = Brand.GreenDeep, selectedLabelColor = Brand.Green,
        )
        val isAuto = chosen !in RadarMath.CHOICES_NM
        FilterChip(
            selected = isAuto, onClick = { onChoose(0) }, colors = colors,
            label = { Text(if (isAuto) "Auto · $auto nm" else "Auto") },
        )
        RadarMath.CHOICES_NM.forEach { nm ->
            FilterChip(selected = chosen == nm, onClick = { onChoose(nm) }, colors = colors, label = { Text("$nm nm") })
        }
    }
}

/** The radar itself. [namesOnly] leaves the altitudes out of the labels, for the Overview's small one. */
@Composable
internal fun RadarCanvas(
    blips: List<Blip>, trails: Map<String, List<RadarTrails.Point>>, coverage: List<Double>?,
    airports: List<RadarMath.PlacedAirport>, rangeNm: Int,
    selected: String?, rxLat: Double, rxLon: Double, onSelect: (String?) -> Unit, namesOnly: Boolean = false,
) {
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val ringColor = DarkPalette.outline
    val labelColor = DarkPalette.textSecondary
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val w = constraints.maxWidth.toFloat()
        val h = constraints.maxHeight.toFloat()
        val center = Offset(w / 2, h / 2)
        val radius = (min(w, h) / 2 - with(density) { 20.dp.toPx() }).coerceAtLeast(1f)
        val pxPerNm = radius / rangeNm
        fun toScreen(nm: Double, bearingDeg: Double): Offset {
            val a = Math.toRadians(bearingDeg)
            return Offset(center.x + (nm * pxPerNm * sin(a)).toFloat(), center.y - (nm * pxPerNm * cos(a)).toFloat())
        }
        // Nearest first: they get the labels when space runs out. The selected one goes first of all, then emergencies.
        val placed = blips.filter { it.distanceNm <= rangeNm }
            .sortedWith(compareBy<Blip>({ it.aircraft.hex != selected }, { emergencyText(it.aircraft) == null }, { it.distanceNm }))
            .map { it to toScreen(it.distanceNm, it.bearingDeg) }
        val hits by rememberUpdatedState(placed)
        val select by rememberUpdatedState(onSelect)
        // A mouse is more precise than a finger (the phone uses 28 dp).
        val hitRadius = with(density) { 16.dp.toPx() }
        fun hitAt(at: Offset) = hits.minByOrNull { (it.second - at).getDistance() }
            ?.takeIf { (it.second - at).getDistance() <= hitRadius }
        var overAircraft by remember { mutableStateOf(false) }
        val icon = remember(density) { planePath(with(density) { 9.dp.toPx() }) }

        Canvas(
            Modifier.fillMaxSize()
                .pointerInput(Unit) { detectTapGestures { select(hitAt(it)?.first?.aircraft?.hex) } }
                .pointerInput(Unit) {
                    awaitPointerEventScope {
                        while (true) {
                            val event = awaitPointerEvent()
                            overAircraft = event.type != PointerEventType.Exit &&
                                event.changes.firstOrNull()?.let { hitAt(it.position) } != null
                        }
                    }
                }
                .pointerHoverIcon(if (overAircraft) PointerIcon.Hand else PointerIcon.Default)
        ) {
            val disc = Path().apply { addOval(Rect(center, radius)) }
            val ringLabels = drawRings(measurer, center, radius, rangeNm, ringColor, labelColor)
            clipPath(disc) {
                coverage?.let { drawCoverageOutline(it, ::toScreen) }
                // Under the trails and aircraft, so the traffic stays on top.
                for (a in airports) drawAirport(a.airport, toScreen(a.distanceNm, a.bearingDeg))
                for ((blip, p) in placed) {
                    val trail = trails[blip.aircraft.hex] ?: continue
                    if (trail.size < 2 && blip.stale) continue
                    val line = Path()
                    trail.forEachIndexed { i, t ->
                        val (d, b) = RadarMath.distanceBearing(rxLat, rxLon, t.lat, t.lon)
                        val q = toScreen(d, b)
                        if (i == 0) line.moveTo(q.x, q.y) else line.lineTo(q.x, q.y)
                    }
                    line.lineTo(p.x, p.y)
                    drawPath(line, aircraftColor(blip.aircraft).copy(alpha = 0.45f),
                        style = Stroke(1.5.dp.toPx(), cap = StrokeCap.Round))
                }
            }
            // The receiver.
            drawCircle(DarkPalette.green, 3.dp.toPx(), center)
            drawCircle(DarkPalette.green, 7.dp.toPx(), center, style = Stroke(1.dp.toPx()))
            for ((blip, p) in placed.asReversed()) drawAircraft(blip, p, icon, blip.aircraft.hex == selected)
            // Aircraft labels keep clear of the ring labels and the receiver; airport codes keep clear
            // of those and of the aircraft and their labels, and are the ones left out when space runs out.
            val receiver = Rect(center, 8.dp.toPx())
            val taken = drawLabels(measurer, placed, selected, ringLabels + receiver, namesOnly)
            val icons = placed.map { (_, p) -> Rect(p, 10.dp.toPx()) }
            drawAirportLabels(measurer, airports.map { it.airport.code to toScreen(it.distanceNm, it.bearingDeg) }, taken + icons)
        }
    }
}

/** Draws the range rings and compass points; returns where the ring labels went. */
private fun DrawScope.drawRings(
    measurer: TextMeasurer, center: Offset, radius: Float, rangeNm: Int, ringColor: Color, labelColor: Color,
): List<Rect> {
    val step = RadarMath.ringStepNm(rangeNm)
    val style = TextStyle(color = labelColor, fontSize = 11.sp)
    val labels = ArrayList<Rect>()
    var nm = step
    while (nm <= rangeNm + 1e-9) {
        val r = (nm / rangeNm * radius).toFloat()
        val outer = nm > rangeNm - step + 1e-9
        drawCircle(ringColor, r, center, style = Stroke(if (outer) 1.5.dp.toPx() else 1.dp.toPx()))
        val label = measurer.measure(if (nm % 1.0 == 0.0) "%.0f".format(Locale.US, nm) else "%.1f".format(Locale.US, nm), style)
        // Along the north-east diagonal, just inside the ring.
        val d = r * 0.7071f
        val topLeft = Offset(center.x + d + 2f, center.y - d - label.size.height)
        drawText(label, topLeft = topLeft)
        labels += Rect(topLeft, Size(label.size.width.toFloat(), label.size.height.toFloat()))
        nm += step
    }
    drawLine(ringColor.copy(alpha = 0.6f), Offset(center.x, center.y - radius), Offset(center.x, center.y + radius), 1f)
    drawLine(ringColor.copy(alpha = 0.6f), Offset(center.x - radius, center.y), Offset(center.x + radius, center.y), 1f)
    val compass = TextStyle(color = labelColor, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
    listOf("N" to 0.0, "E" to 90.0, "S" to 180.0, "W" to 270.0).forEach { (text, bearing) ->
        val layout = measurer.measure(text, if (text == "N") compass.copy(color = DarkPalette.green) else compass)
        val a = Math.toRadians(bearing)
        val gap = 11.dp.toPx()
        val p = Offset(center.x + ((radius + gap) * sin(a)).toFloat(), center.y - ((radius + gap) * cos(a)).toFloat())
        drawText(layout, topLeft = p - Offset(layout.size.width / 2f, layout.size.height / 2f))
    }
    return labels
}

/** The furthest each direction has been heard (History's range plot), as a faint outline. */
internal fun DrawScope.drawCoverageOutline(rangeNm: List<Double>, toScreen: (Double, Double) -> Offset) {
    val sector = 360.0 / rangeNm.size
    val shape = Path()
    rangeNm.forEachIndexed { i, nm ->
        val p = toScreen(nm, (i + 0.5) * sector)
        if (i == 0) shape.moveTo(p.x, p.y) else shape.lineTo(p.x, p.y)
    }
    shape.close()
    drawPath(shape, DarkPalette.green.copy(alpha = 0.06f))
    drawPath(shape, DarkPalette.green.copy(alpha = 0.3f), style = Stroke(1.dp.toPx()))
}

private fun DrawScope.drawAircraft(blip: Blip, p: Offset, icon: Path, selected: Boolean) {
    val a = blip.aircraft
    val alpha = if (blip.stale) 0.45f else 1f
    val color = aircraftColor(a).copy(alpha = alpha)
    val track = a.trackDeg
    when {
        a.onGround -> {
            val s = 3.dp.toPx()
            drawRect(color, Offset(p.x - s, p.y - s), Size(2 * s, 2 * s))
        }
        track == null -> {
            drawCircle(Color.Black.copy(alpha = alpha), 5.dp.toPx(), p)
            drawCircle(color, 4.dp.toPx(), p)
        }
        else -> translate(p.x, p.y) {
            rotate(track.toFloat(), pivot = Offset.Zero) {
                drawPath(icon, Color.Black.copy(alpha = alpha), style = Stroke(1.5.dp.toPx()))
                drawPath(icon, color)
            }
        }
    }
    // An emergency gets a ring too, not a red icon: the icon's colour is the altitude, and that can be red.
    if (selected || emergencyText(a) != null) {
        drawCircle(if (selected) Color.White else DarkPalette.red, 14.dp.toPx(), p, style = Stroke(1.5.dp.toPx()))
    }
}

/**
 * Callsign (or hex) and altitude beside each aircraft, nearest first; a label that would overlap
 * one already drawn tries the other side, then below, and is left out if those are taken too.
 * [gap] is the room for the aircraft itself. An emergency goes on top of the label, as on air traffic control's displays.
 * Returns [avoid] plus where the labels went.
 */
internal fun DrawScope.drawLabels(
    measurer: TextMeasurer, placed: List<Pair<Blip, Offset>>, selected: String?, avoid: List<Rect>, namesOnly: Boolean,
    gap: Dp = 11.dp,
): List<Rect> {
    val shadow = Shadow(Color.Black, blurRadius = 4f)
    val taken = ArrayList(avoid)
    val bounds = Rect(0f, 0f, size.width, size.height)
    for ((blip, p) in placed) {
        val a = blip.aircraft
        val emergency = emergencyText(a)
        // With a ring around the aircraft (14 dp), the label starts outside it.
        val gapPx = (if (a.hex == selected || emergency != null) gap + 6.dp else gap).toPx()
        val text = buildAnnotatedString {
            emergency?.let {
                withStyle(SpanStyle(color = Color.White, background = DarkPalette.red, fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold)) { append("\u00A0$it\u00A0") }
                append("\n")
            }
            withStyle(SpanStyle(color = if (a.hex == selected) Color.White else DarkPalette.text, fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold, shadow = shadow)) {
                append(a.callsign ?: a.hex.uppercase(Locale.US))
            }
            altitudeText(a)?.takeUnless { namesOnly }?.let {
                append("\n")
                withStyle(SpanStyle(color = DarkPalette.textSecondary, fontSize = 11.sp, shadow = shadow)) { append(it) }
            }
        }
        val layout = measurer.measure(text, TextStyle(lineHeight = 13.sp))
        val lw = layout.size.width.toFloat()
        val lh = layout.size.height.toFloat()
        val spot = listOf(
            Offset(p.x + gapPx, p.y - lh / 2),
            Offset(p.x - gapPx - lw, p.y - lh / 2),
            Offset(p.x - lw / 2, p.y + gapPx),
        ).map { Rect(it, Size(lw, lh)) }
            .filter { r -> r.left >= bounds.left && r.right <= bounds.right && r.top >= bounds.top && r.bottom <= bounds.bottom }
            // The selected one always has its label, even over another aircraft.
            .let { spots -> spots.firstOrNull { r -> taken.none { it.overlaps(r) } } ?: spots.firstOrNull().takeIf { a.hex == selected } }
            ?: continue
        taken += spot
        drawText(layout, topLeft = spot.topLeft)
    }
    return taken
}

/** Airport markers: a ring, larger for larger airports, with a dot in the large ones. */
internal fun DrawScope.drawAirport(airport: Airports.Airport, p: Offset) {
    val r = when (airport.size) {
        Airports.Size.LARGE -> 5.dp
        Airports.Size.MEDIUM -> 4.dp
        Airports.Size.SMALL -> 3.dp
    }.toPx()
    drawCircle(AIRPORT_COLOR, r, p, style = Stroke(1.5.dp.toPx()))
    if (airport.size == Airports.Size.LARGE) drawCircle(AIRPORT_COLOR, 1.5.dp.toPx(), p)
}

/**
 * Each airport's code beside its marker, in the order given; left out where it would overlap [avoid],
 * another airport's marker, or a code already placed.
 */
internal fun DrawScope.drawAirportLabels(measurer: TextMeasurer, airports: List<Pair<String, Offset>>, avoid: List<Rect>) {
    val style = TextStyle(color = AIRPORT_COLOR, fontSize = 10.sp, shadow = Shadow(Color.Black, blurRadius = 3f))
    val taken = ArrayList(avoid)
    val markers = airports.map { (_, p) -> Rect(p, 6.dp.toPx()) }
    val bounds = Rect(0f, 0f, size.width, size.height)
    val gap = 8.dp.toPx()
    for ((i, airport) in airports.withIndex()) {
        val (code, p) = airport
        val layout = measurer.measure(code, style)
        val lw = layout.size.width.toFloat()
        val lh = layout.size.height.toFloat()
        val spot = listOf(
            Offset(p.x + gap, p.y - lh / 2),
            Offset(p.x - gap - lw, p.y - lh / 2),
            Offset(p.x - lw / 2, p.y + gap),
        ).map { Rect(it, Size(lw, lh)) }
            .firstOrNull { r ->
                taken.none { it.overlaps(r) } && markers.withIndex().none { (j, m) -> j != i && m.overlaps(r) } &&
                    r.left >= bounds.left && r.right <= bounds.right && r.top >= bounds.top && r.bottom <= bounds.bottom
            }
            ?: continue
        taken += spot
        drawText(layout, topLeft = spot.topLeft)
    }
}

/** Airports in a muted blue-grey, apart from the altitude colours. */
private val AIRPORT_COLOR = Color(0xFF8FA6B8)

private fun altitudeText(a: Aircraft): String? = when {
    a.onGround -> "ground"
    a.altitudeFt != null -> "%,d ft".format(Locale.US, a.altitudeFt)
    else -> null
}

/** The altitude colour; grey on the ground or with no altitude. */
internal fun aircraftColor(a: Aircraft): Color {
    val alt = a.altitudeFt
    return when {
        a.onGround -> Color(0xFF8C8C8C)
        alt == null -> Color(0xFFBDBDBD)
        else -> altitudeColor(alt)
    }
}

private fun altitudeColor(altitudeFt: Int): Color {
    val hue = RadarMath.altitudeHue(altitudeFt).coerceIn(0f, 360f)
    return Color.hsl(hue, 0.88f, RadarMath.lightness(hue))
}

/** A plane seen from above, nose up (rotate by the track), about [half] px from the centre to the nose. */
private fun planePath(half: Float): Path {
    // Right half, nose to tail, in units of [half]; mirrored for the left.
    val right = listOf(
        0f to -1f, 0.13f to -0.78f, 0.13f to -0.25f, 1f to 0.2f, 1f to 0.36f, 0.13f to 0.12f,
        0.1f to 0.62f, 0.42f to 0.84f, 0.42f to 0.96f, 0f to 0.86f,
    )
    val outline = right + right.dropLast(1).drop(1).reversed().map { (x, y) -> -x to y }
    return Path().apply {
        outline.forEachIndexed { i, (x, y) -> if (i == 0) moveTo(x * half, y * half) else lineTo(x * half, y * half) }
        close()
    }
}

/** The altitude scale, as on the ADS-B Exchange map, with a swatch for aircraft on the ground. */
@Composable
private fun AltitudeLegend(modifier: Modifier = Modifier, textColor: Color = Brand.TextSecondary) {
    val measurer = rememberTextMeasurer()
    val style = TextStyle(color = textColor, fontSize = 11.sp)
    Canvas(modifier.fillMaxWidth().height(36.dp).padding(vertical = 4.dp)) {
        val groundLabel = measurer.measure("Ground", style)
        val swatch = 10.dp.toPx()
        drawRect(Color(0xFF8C8C8C), Offset(0f, 0f), Size(swatch, swatch))
        drawText(groundLabel, topLeft = Offset(0f, swatch + 2.dp.toPx()))
        val left = maxOf(swatch, groundLabel.size.width.toFloat()) + 12.dp.toPx()
        val width = size.width - left - 12.dp.toPx()
        val top = RadarMath.LEGEND_TOP_FT
        val colors = (0..24).map { altitudeColor(it * top / 24) }
        drawRect(Brush.horizontalGradient(colors, startX = left, endX = left + width), Offset(left, 0f), Size(width, swatch))
        RadarMath.LEGEND_FT.forEach { ft ->
            val text = if (ft == 0) "0" else "${ft / 1000}k" + if (ft == RadarMath.LEGEND_FT.last()) " ft" else ""
            val layout = measurer.measure(text, style)
            val x = left + width * ft / top - if (ft == 0) 0f else layout.size.width / 2f
            drawText(layout, topLeft = Offset(x, swatch + 2.dp.toPx()))
        }
    }
}

@Composable
private fun DetailCard(blip: Blip, onClose: () -> Unit) {
    val a = blip.aircraft
    val mapLink = @Composable {
        LinkButton(onClick = { openUrl(Links.aircraft(a.hex)) }) { Text("Open on the ADS-B Exchange map") }
    }
    Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = Brand.Panel)) {
        // The buttons have 12 dp of their own around their text; with the same around the rest, it all lines up.
        BoxWithConstraints(Modifier.padding(4.dp)) {
            // One to a line beside the radar. Under it the card is wide, and any height it saves is the radar's.
            val perLine = (maxWidth / 200.dp).toInt().coerceAtLeast(1)
            Column {
                Row(Modifier.padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            buildString {
                                append(a.callsign ?: a.hex.uppercase(Locale.US))
                                if (a.callsign != null) append("  ").append(a.hex.uppercase(Locale.US))
                            },
                            style = MaterialTheme.typography.titleMedium,
                        )
                        categoryText(a.category)?.let {
                            Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    if (perLine > 2) mapLink()
                    // No material-icons dependency on the desktop, so a plain button rather than the phone's ✕ icon.
                    LinkButton(onClick = onClose) { Text("Close") }
                }
                Column(Modifier.padding(horizontal = 12.dp, vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    emergencyText(a)?.let { StatusLine(Brand.Red, it) }
                    details(blip).chunked(perLine).forEach { line ->
                        Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                            line.forEach { (label, value) -> Box(Modifier.weight(1f)) { DetailRow(label, value) } }
                            repeat(perLine - line.size) { Spacer(Modifier.weight(1f)) }
                        }
                    }
                }
                if (perLine <= 2) mapLink()
            }
        }
    }
}

/** What the card says about an aircraft, as labels and values. Aircraft send only some of it. */
internal fun details(blip: Blip): List<Pair<String, String>> {
    val a = blip.aircraft
    return buildList {
        if (a.emergency == "lifeguard") add("Priority" to "medical flight")
        when {
            a.onGround -> add("Altitude" to "on the ground")
            a.altitudeFt != null -> add("Altitude" to "%,d ft".format(Locale.US, a.altitudeFt))
        }
        // Not in level flight, where the rate wanders a step of 64 ft/min either way, nor on the ground:
        // readsb keeps the last rate for a while, so just after a landing it would still say descending.
        a.verticalRateFpm?.takeIf { !a.onGround && abs(it) >= 100 }?.let {
            add((if (it > 0) "Climbing" else "Descending") to "%,d fpm".format(Locale.US, abs(it)))
        }
        a.groundSpeedKt?.let { add("Speed" to "%.0f kt".format(Locale.US, it)) }
        a.trackDeg?.let { add("Track" to "%03.0f°".format(Locale.US, it)) }
        add("Distance" to "%.0f nm %s".format(Locale.US, blip.distanceNm, compassPoint(blip.bearingDeg)))
        a.squawk?.let { add("Squawk" to it) }
        a.rssi?.let { add("Signal" to "%.1f dBFS".format(Locale.US, it)) }
        a.seenPosSecondsAgo?.takeIf { it > RadarMath.STALE_POSITION_S }?.let { add("Position" to "${it.toInt()} s old") }
    }
}

/** ADS-B's emitter category in words, or null when the aircraft doesn't say (A0, B0 and the reserved ones). */
internal fun categoryText(category: String?): String? = when (category) {
    "A1" -> "Light aircraft"
    "A2" -> "Small aircraft"
    "A3", "A4" -> "Large aircraft" // A4 is a large one with a strong wake, such as the Boeing 757
    "A5" -> "Heavy aircraft"
    "A6" -> "High-performance aircraft"
    "A7" -> "Helicopter"
    "B1" -> "Glider"
    "B2" -> "Balloon or airship"
    "B3" -> "Skydiver"
    "B4" -> "Ultralight"
    "B6" -> "Drone"
    "B7" -> "Spacecraft"
    "C1" -> "Emergency vehicle"
    "C2" -> "Service vehicle"
    "C3", "C4", "C5" -> "Obstacle"
    else -> null
}

/** The emergency an aircraft reports, or null. Some only set the transponder code for it. */
internal fun emergencyText(a: Aircraft): String? = when {
    a.emergency == "unlawful" || a.squawk == "7500" -> "Unlawful interference"
    a.emergency == "nordo" || a.squawk == "7600" -> "Radio failure"
    a.emergency == "general" || a.squawk == "7700" -> "Emergency"
    a.emergency == "minfuel" -> "Minimum fuel"
    a.emergency == "downed" -> "Downed aircraft"
    else -> null
}

internal fun compassPoint(bearingDeg: Double): String =
    listOf("N", "NE", "E", "SE", "S", "SW", "W", "NW")[(((bearingDeg + 22.5) % 360) / 45).toInt()]
