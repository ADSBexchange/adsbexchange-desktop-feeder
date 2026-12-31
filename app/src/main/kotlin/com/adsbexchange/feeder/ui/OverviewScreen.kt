package com.adsbexchange.feeder.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.adsbexchange.feeder.data.AltitudeUnit
import com.adsbexchange.feeder.data.ConnectFailure
import com.adsbexchange.feeder.data.FeedState
import com.adsbexchange.feeder.data.FeedTimeline
import com.adsbexchange.feeder.data.FeedWatchdog
import com.adsbexchange.feeder.data.FeederPaths
import com.adsbexchange.feeder.data.FeederSettings
import com.adsbexchange.feeder.data.FeederStatus
import com.adsbexchange.feeder.data.FeederStatus.DriverSetup
import com.adsbexchange.feeder.data.FeederStatus.Reason
import com.adsbexchange.feeder.data.FeederStatus.State
import com.adsbexchange.feeder.data.MlatReadiness
import com.adsbexchange.feeder.data.RadarTrails
import com.adsbexchange.feeder.data.ReceiverSource
import com.adsbexchange.feeder.data.ReceiverStatus
import com.adsbexchange.feeder.data.ReceptionField
import com.adsbexchange.feeder.data.RestartBudget
import com.adsbexchange.feeder.data.Sharing
import com.adsbexchange.feeder.data.Tuners
import com.adsbexchange.feeder.data.altitudeNeedsCheck
import com.adsbexchange.feeder.data.mlatAltitudeM
import com.adsbexchange.feeder.data.shownAltitudeUnit
import com.adsbexchange.feeder.service.ResourceMonitor
import com.adsbexchange.feeder.service.StatsUploader
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * The first page: is it feeding, what does it hear, and what needs attention. The layout follows the
 * ADS-B Exchange feeder image's Overview page (a design by Fillipe Romero), in this app's look: the
 * top is only green while all is well, so its colour says something.
 */
@Composable
fun OverviewScreen(
    status: FeederStatus,
    receiver: ReceiverStatus?,
    feed: FeedStats,
    timeline: FeedTimeline?,
    trails: Map<String, List<RadarTrails.Point>>,
    coverage: List<Double>?,
    paths: FeederPaths,
    onStart: () -> Unit,
    onStop: () -> Unit,
    onSetUpDriver: () -> Unit,
    /** Use the stick with this serial number from now on, or whichever is there (null). */
    onUseStick: (String?) -> Unit,
    onOpenSettings: () -> Unit,
    onShowAircraft: () -> Unit,
    onShowRadar: () -> Unit,
    onShowGraphs: () -> Unit,
    usage: ResourceMonitor.Usage? = null,
) {
    // Re-read with each status change, and after one of the answers below.
    var settingsVersion by remember { mutableStateOf(0) }
    val settings = remember(status, settingsVersion) { FeederSettings.load(paths) }
    fun save(change: (FeederSettings) -> FeederSettings) {
        FeederSettings.update(paths, change)
        settingsVersion++
    }
    val confirmAntenna = { save { it.copy(antennaConfirmed = true) } }
    val fixes = thingsToFix(status, receiver, settings)
    var showDetails by remember { mutableStateOf(false) }

    ScrollingColumn(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Hero(status, receiver, timeline, trails, coverage, fixes.size, onStart, onStop, onSetUpDriver, onUseStick, onOpenSettings,
            onShowRadar)
        for (fix in fixes) {
            SectionCard(fix.title) {
                Text(fix.text, color = Brand.TextSecondary)
                when (fix.action) {
                    Fix.Action.OPEN_SETTINGS -> OutlinedButton(onClick = onOpenSettings) { Text("Open Settings") }
                    Fix.Action.CONFIRM_ANTENNA -> Button(onClick = confirmAntenna) { Text("The position is the antenna's") }
                    Fix.Action.CONFIRM_ALTITUDE -> Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { save { it.copy(altitudeUnit = it.shownAltitudeUnit()) } }) { Text("Yes, that's right") }
                        OutlinedButton(onClick = onOpenSettings) { Text("Change it in Settings") }
                    }
                    null -> Unit
                }
            }
        }
        val lastError = receiver?.lastError
        if (lastError != null && status.state != State.RUNNING) {
            SectionCard("Last message from readsb") {
                Text(lastError, fontFamily = FontFamily.Monospace, fontSize = 12.sp, color = Brand.TextSecondary)
            }
        }
        LastDayCard(paths, timeline, onShowGraphs)
        BoxWithConstraints {
            val health = @Composable { m: Modifier -> HealthCard(healthItems(status, settings, usage), status, settings, m) }
            val week = @Composable { m: Modifier -> WeekCard(timeline, m) }
            if (maxWidth >= 900.dp) {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    health(Modifier.weight(1f))
                    week(Modifier.weight(1f))
                }
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    health(Modifier)
                    week(Modifier)
                }
            }
        }
        if (showDetails) {
            if (status.state == State.RUNNING && receiver != null) {
                LiveFeedCard(status, receiver, feed, settings, onShowAircraft = onShowAircraft,
                    onOpenSettings = onOpenSettings, onConfirmAntenna = confirmAntenna)
            }
            if (usage != null) ResourcesCard(usage, feeding = status.state == State.RUNNING && status.feeding)
        }
        Row {
            LinkButton(onClick = { showDetails = !showDetails }) { Text(if (showDetails) "Hide the details" else "Show the details") }
            LinkButton(onClick = { openFolder(paths.root) }) { Text("Open the log folder") }
        }
    }
}

// ---- The top -------------------------------------------------------------------------------

@Composable
private fun Hero(
    status: FeederStatus, receiver: ReceiverStatus?, timeline: FeedTimeline?,
    trails: Map<String, List<RadarTrails.Point>>, coverage: List<Double>?, fixes: Int,
    onStart: () -> Unit, onStop: () -> Unit, onSetUpDriver: () -> Unit, onUseStick: (String?) -> Unit, onOpenSettings: () -> Unit,
    onShowRadar: () -> Unit,
) {
    val (headline, detail, color) = describe(status, fixes)
    val running = status.state == State.RUNNING
    val healthy = running && status.feeding && status.feedState == FeedState.CONNECTED && fixes == 0
    val blips = if (running && receiver != null) placeAround(receiver) else null
    // The one picked on the small radar, else the nearest in the air.
    var picked by remember { mutableStateOf<String?>(null) }
    val selected = blips?.firstOrNull { it.aircraft.hex == picked }
        ?: blips?.filter { !it.aircraft.onGround }?.minByOrNull { it.distanceNm }

    val words = @Composable { modifier: Modifier ->
        Column(modifier, verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                StatusDot(color)
                Spacer(Modifier.width(10.dp))
                Text(headline, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            }
            if (detail != null) Text(detail, color = Brand.TextSecondary)
            val needsDriver = status.state == State.STARTING && status.reason == Reason.NEEDS_DRIVER
            if (needsDriver) driverSetupText(status.driverSetup)?.let { Text(it, color = Brand.Warn) }
            if (running && receiver != null) {
                Text(heardText(receiver), color = Brand.TextSecondary)
                Row(Modifier.padding(vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    KeyFigure(receiver.messagesPerSecond?.let { "%,.0f".format(Locale.US, it) }, "messages a second", Modifier.weight(1f))
                    KeyFigure(receiver.maxRange15Nm?.let { "%.0f nm".format(Locale.US, it) }, "furthest, last 15 minutes", Modifier.weight(1f))
                    KeyFigure(timeline?.connectedPercent(System.currentTimeMillis() - WEEK_MS)?.let(::percentText),
                        "connected while on, last 7 days", Modifier.weight(1f))
                }
                if (selected != null) {
                    Column {
                        Text(selected.aircraft.callsign ?: selected.aircraft.hex.uppercase(Locale.US), fontWeight = FontWeight.SemiBold)
                        Text(aircraftLine(selected), style = MaterialTheme.typography.bodyMedium, color = Brand.TextSecondary)
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (needsDriver) {
                    val settingUp = status.driverSetup == DriverSetup.RUNNING
                    Button(onClick = onSetUpDriver, enabled = !settingUp) {
                        Text(if (settingUp) "Setting up the driver…" else "Set up the driver")
                    }
                }
                val others = if (status.state == State.STARTING && status.reason == Reason.CHOSEN_STICK_MISSING) status.otherSticks else emptyList()
                if (others.isNotEmpty()) {
                    // One that can't be chosen by its serial number is used by leaving the choice to the feeder.
                    others.singleOrNull()?.let { Button(onClick = { onUseStick(it.serial) }) { Text("Use this one") } }
                    OutlinedButton(onClick = onOpenSettings) { Text(if (others.size == 1) "Open Settings" else "Choose in Settings") }
                }
                if (status.state == State.STOPPED) Button(onClick = onStart) { Text("Start feeding") }
                else OutlinedButton(onClick = onStop) { Text("Stop") }
                if (blips != null) LinkButton(onClick = onShowRadar) { Text("Open the radar") }
            }
        }
    }
    Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = if (healthy) Brand.GreenDeep else Brand.Panel,
        contentColor = Brand.Text)) {
        BoxWithConstraints(Modifier.padding(16.dp)) {
            val width = maxWidth
            when {
                blips == null || receiver == null -> words(Modifier.fillMaxWidth())
                width >= 600.dp -> {
                    val radar = (width * 0.42f).coerceAtMost(380.dp)
                    Row(horizontalArrangement = Arrangement.spacedBy(20.dp), verticalAlignment = Alignment.CenterVertically) {
                        words(Modifier.weight(1f))
                        SmallRadar(blips, trails, coverage, receiver, selected?.aircraft?.hex, { picked = it }, Modifier.size(radar))
                    }
                }
                else -> Column(verticalArrangement = Arrangement.spacedBy(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    words(Modifier.fillMaxWidth())
                    SmallRadar(blips, trails, coverage, receiver, selected?.aircraft?.hex, { picked = it }, Modifier.size(width.coerceAtMost(340.dp)))
                }
            }
        }
    }
}

@Composable
private fun KeyFigure(value: String?, label: String, modifier: Modifier) {
    Column(modifier) {
        Text(value ?: "–", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
        Text(label, style = MaterialTheme.typography.bodySmall, color = Brand.TextSecondary)
    }
}

/** The Radar page's picture, small: always on the range that fits what's heard, and without airports. */
@Composable
private fun SmallRadar(
    blips: List<Blip>, trails: Map<String, List<RadarTrails.Point>>, coverage: List<Double>?, receiver: ReceiverStatus,
    selected: String?, onSelect: (String?) -> Unit, modifier: Modifier,
) {
    var range by remember { mutableStateOf<Int?>(null) }
    val auto = RadarMath.autoRange(blips.maxOfOrNull { it.distanceNm }, range)
    SideEffect { range = auto }
    Box(modifier.background(DarkPalette.page, RoundedCornerShape(8.dp))) {
        RadarCanvas(blips, trails, coverageOutline(coverage), emptyList(), auto, selected,
            receiver.receiverLat ?: return@Box, receiver.receiverLon ?: return@Box, onSelect, namesOnly = true)
    }
}

/** "It hears 58 aircraft, 55 of them with a known position." */
internal fun heardText(r: ReceiverStatus): String = when (val n = r.aircraft.size) {
    0 -> "Listening. No aircraft heard at the moment."
    1 -> "It hears 1 aircraft" + if (r.withPosition == 1) ", with a known position." else "."
    else -> "It hears $n aircraft, ${if (r.withPosition == n) "all" else "${r.withPosition} of them"} with a known position."
}

private fun aircraftLine(b: Blip): String = buildList {
    if (b.aircraft.onGround) add("On the ground") else b.aircraft.altitudeFt?.let { add("%,d ft".format(Locale.US, it)) }
    b.aircraft.groundSpeedKt?.let { add("%.0f kt".format(Locale.US, it)) }
    add("%.0f nm %s of you".format(Locale.US, b.distanceNm, compassPoint(b.bearingDeg)))
}.joinToString(" · ")

/** Never "100%" when it isn't: 99.98 is "99.9%". */
internal fun percentText(p: Double): String =
    if (p >= 100.0) "100%" else "%.1f%%".format(Locale.US, kotlin.math.floor(p * 10) / 10)

private const val WEEK_MS = 7 * 86_400_000L

// ---- Things to fix -------------------------------------------------------------------------

/** Something the user can put right, with what to do about it. */
internal data class Fix(val title: String, val text: String, val action: Action? = null) {
    enum class Action { OPEN_SETTINGS, CONFIRM_ANTENNA, CONFIRM_ALTITUDE }
}

/** What needs the user, most pressing first. What the headline itself says ([describe]) isn't repeated here. */
internal fun thingsToFix(
    status: FeederStatus, receiver: ReceiverStatus?, settings: FeederSettings,
    altitudeNeedsCheck: Boolean = settings.altitudeNeedsCheck(),
): List<Fix> = buildList {
    val running = status.state == State.RUNNING
    // While it lasts, also when the tray notification was missed or notifications are off.
    status.feedProblem?.let { p ->
        // Reading another receiver: its address, so the advice is about that rather than a stick.
        val at = status.source?.let(ReceiverSource::shown)
        add(when (p) {
            FeedWatchdog.Problem.SOURCE_DOWN -> Fix("Your receiver can't be reached",
                "This PC hasn't been able to reach the receiver at $at for 15 minutes or more. Check that it's " +
                    "switched on and on this network; the feeder keeps retrying.")
            FeedWatchdog.Problem.FEED_DOWN -> Fix("Nothing is reaching ADS-B Exchange",
                "This PC hasn't been able to send to ADS-B Exchange for 15 minutes or more. Check its internet " +
                    "connection; the feeder keeps retrying.")
            FeedWatchdog.Problem.NO_AIRCRAFT -> Fix("No aircraft heard for 2 hours or more",
                if (at != null) "Nothing has come from the receiver at $at. Check that its antenna is connected and that it's receiving."
                else "Check that the antenna is connected and the RTL-SDR is firmly plugged in.")
        })
    }
    // A tuner that barely reaches 1090 MHz: it runs, but hears little (one that can't, stops; see describe).
    status.tuner?.takeIf { running && Tuners.poor(it) }?.let { t ->
        add(Fix("This RTL-SDR hears little", "Its tuner, the $t, barely reaches 1090 MHz, the frequency aircraft " +
            "transmit on, so it hears far fewer aircraft than it could. ${Tuners.ADVICE}"))
    }
    receiver?.samplesDropped?.takeIf { running && it > 0 }?.let {
        add(Fix("This PC can't keep up", "%,d samples were dropped in the last minute. The PC or its USB connection is too busy."
            .format(Locale.US, it)))
    }
    if (settings.location == null) {
        add(Fix("Set your receiver's position", "readsb needs it to place aircraft, and MLAT needs it accurate to 15 m.",
            Fix.Action.OPEN_SETTINGS))
    }
    if (altitudeNeedsCheck) {
        add(Fix("Check your antenna altitude", "It's set to ${AltitudeUnit.describe(settings.mlatAltitudeM()!!)}. Settings " +
            "used to take metres only, so if you typed it in feet, MLAT has the wrong height for your antenna. Is it right?",
            Fix.Action.CONFIRM_ALTITUDE))
    }
    val mlat = status.mlat?.takeIf { running && status.feeding }
    when (mlat?.readiness) {
        MlatReadiness.NOT_CONFIRMED, MlatReadiness.NO_ALTITUDE, MlatReadiness.IMPRECISE ->
            add(Fix("MLAT isn't working yet", mlatReadinessText(mlat.readiness, settings.location?.accuracyM, settings.mlatAltitudeM()) ?: "",
                if (mlat.readiness == MlatReadiness.NOT_CONFIRMED) Fix.Action.CONFIRM_ANTENNA else Fix.Action.OPEN_SETTINGS))
        // No position is on the list already; the rest is fine, or the user's choice.
        else -> if (mlat?.state == "DENIED") {
            add(Fix("The MLAT server refused the connection", mlat.message ?: "It gave no reason. The feeder keeps trying."))
        }
    }
}

// ---- The last 24 hours ---------------------------------------------------------------------

private enum class Metric(val label: String, val field: ReceptionField, val words: String) {
    AIRCRAFT("Aircraft", ReceptionField.AIRCRAFT, "aircraft at once"),
    MESSAGES("Messages", ReceptionField.MESSAGES, "messages a second"),
    RANGE("Range", ReceptionField.RANGE, "nm to the furthest aircraft"),
}

@Composable
private fun LastDayCard(paths: FeederPaths, timeline: FeedTimeline?, onShowGraphs: () -> Unit) {
    var metric by remember { mutableStateOf(Metric.AIRCRAFT) }
    var pointed by remember { mutableStateOf<Int?>(null) }
    val series = rememberReception(paths, Span.DAY) ?: return
    // A new feeder has nothing to show for its first minutes: no empty chart then.
    if (!series.has(ReceptionField.AIRCRAFT)) return
    val values = series[metric.field]
    val latest = values.indexOfLast { !it.isNaN() }
    val shown = pointed ?: latest
    SectionCard(null) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Last 24 hours", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f))
            Chips(Metric.entries, metric, { it.label }) { metric = it }
        }
        val v = values.getOrElse(shown) { Double.NaN }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(if (v.isNaN()) "–" else "%,.0f".format(Locale.US, v), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold,
                color = Brand.Text)
            Spacer(Modifier.width(8.dp))
            Text(metric.words + if (shown < 0) "" else if (pointed == null) ", latest" else " at ${ChartMath.time(series.timeAt(shown))}",
                style = MaterialTheme.typography.bodyMedium, color = Brand.TextSecondary)
        }
        val highest = values.filter { !it.isNaN() }.maxOrNull() ?: 0.0
        LineChart(series, listOf(ChartLine(metric.label, values, Brand.Green)), 0.0, ChartMath.roundUp(highest),
            timeline?.gaps.orEmpty(), shown.takeIf { it >= 0 }, { pointed = it }, fill = true)
        TimeAxis(series, Span.DAY)
        LinkButton(onClick = onShowGraphs) { Text("All graphs") }
    }
}

// ---- Feeder health -------------------------------------------------------------------------

/** One part of the feeder and how it's doing. */
internal data class HealthItem(val name: String, val value: String, val note: String?, val level: Level) {
    enum class Level { GOOD, WAITING, BAD, OFF }
}

internal fun healthItems(
    s: FeederStatus, settings: FeederSettings, usage: ResourceMonitor.Usage?, nowMs: Long = System.currentTimeMillis(),
): List<HealthItem> = buildList {
    fun item(name: String, value: String, note: String?, level: HealthItem.Level) = add(HealthItem(name, value, note, level))
    val good = HealthItem.Level.GOOD
    val waiting = HealthItem.Level.WAITING
    val bad = HealthItem.Level.BAD
    val off = HealthItem.Level.OFF
    val running = s.state == State.RUNNING

    val feed = "ADS-B Exchange feed"
    when {
        !settings.feedAdsbx || (running && !s.feeding) -> item(feed, "Off", "Turned off in Settings", off)
        !running -> item(feed, "Not connected", "It connects once the receiver is running", off)
        s.feedState == FeedState.CONNECTED -> item(feed, "Connected", "For ${Format.duration(nowMs - (s.connectedSinceMs ?: nowMs))}" +
            if (s.reconnects > 0) ", after ${Format.plural(s.reconnects, "drop", "drops")}" else "", good)
        s.feedState == FeedState.DISCONNECTED -> item(feed, "Not connected", "It keeps trying by itself", bad)
        else -> item(feed, "Connecting", null, waiting)
    }

    val source = s.source?.let(ReceiverSource::shown)
    when {
        source != null && running -> when (s.sourceState) {
            FeedState.CONNECTED -> item("Receiver on your network", "Connected", "At $source", good)
            FeedState.DISCONNECTED -> item("Receiver on your network", "Not connected", "At $source; it keeps trying by itself", bad)
            else -> item("Receiver on your network", "Connecting", "At $source", waiting)
        }
        running && s.sdrFailing -> item("Receiver", "Keeps stopping", "It starts again by itself", bad)
        running -> item("Receiver", "Running", listOfNotNull(s.stickName, s.tuner?.let { "$it tuner" }).joinToString(", ").ifEmpty { null }, good)
        s.state == State.STOPPED && (s.reason == Reason.USER_STOPPED || s.reason == Reason.NONE) -> item("Receiver", "Stopped", null, off)
        s.reason == Reason.ON_BATTERY -> item("Receiver", "Paused", "On battery", off)
        s.reason == Reason.CHOSEN_STICK_MISSING && s.otherSticks.isNotEmpty() ->
            item("Receiver", "Different stick", "Waiting for serial ${s.stickSerial}", waiting)
        s.reason == Reason.NO_SDR || s.reason == Reason.CHOSEN_STICK_MISSING -> item("Receiver", "No stick", "Plug in the RTL-SDR", waiting)
        s.reason == Reason.NEEDS_DRIVER -> item("Receiver", "Needs its driver", s.stickName, waiting)
        s.reason == Reason.UNSUPPORTED_TUNER -> item("Receiver", "Wrong stick", "Its tuner can't receive 1090 MHz", bad)
        s.reason == Reason.NONE -> item("Receiver", "Starting", null, waiting)
        else -> item("Receiver", "Not running", if (s.state == State.STARTING) "It starts again by itself" else null, bad)
    }

    val m = s.mlat
    val mlat = "MLAT"
    if (running && s.feeding && m != null) when {
        m.readiness == MlatReadiness.OFF -> item(mlat, "Off", "Turned off in Settings", off)
        m.readiness != MlatReadiness.READY -> item(mlat, "Needs setting up", null, waiting)
        m.state == "CONNECTED" -> item(mlat, "Connected", m.peerCount?.let { "Synced with ${Format.plural(it, "nearby feeder", "nearby feeders")}" }
            ?: "Works out positions with nearby feeders", good)
        m.state == "DENIED" || m.state == "DISCONNECTED" -> item(mlat, "Not connected", "It keeps trying by itself", bad)
        else -> item(mlat, "Connecting", null, waiting)
    }

    val st = s.stats
    val lastOk = st?.lastOkMs
    when {
        s.statsPausedMetered -> item("Stats page", "Paused", "On a metered connection", off)
        st?.error != null -> item("Stats page", "Not sent", "${st.error}; it keeps trying by itself", bad)
        lastOk != null -> item("Stats page", "Up to date", "Sent ${Format.duration(nowMs - lastOk)} ago", good)
        st != null -> item("Stats page", "Starting", null, waiting)
    }

    // On the first page while it lasts: what's shared with the network shouldn't take finding.
    s.share?.takeIf { it.state == Sharing.ON }?.let {
        item("Sharing with your network", "On", "At ${it.address}, port ${it.port}: ${devicesConnected(it.clients)}. " +
            "Turn it off under Settings, Sharing", good)
    }
    usage?.let {
        val cpu = it.cpuPercent?.let { p -> if (p < 0.1) "under 0.1%" else "%.1f%%".format(Locale.US, p) }
        item("What it uses of this PC", cpu?.let { c -> "$c CPU" } ?: "Measuring", it.memoryBytes?.let { b -> "${Format.memory(b)} of memory" }, good)
    }
}

@Composable
private fun HealthCard(items: List<HealthItem>, status: FeederStatus, settings: FeederSettings, modifier: Modifier) {
    SectionCard("Feeder health", modifier) {
        items.forEachIndexed { i, item ->
            if (i > 0) HorizontalDivider(color = Brand.Outline)
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(item.name, style = MaterialTheme.typography.bodyMedium, color = Brand.Text)
                    item.note?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = Brand.TextSecondary) }
                }
                Spacer(Modifier.width(12.dp))
                StatusDot(when (item.level) {
                    HealthItem.Level.GOOD -> Brand.GreenFill
                    HealthItem.Level.WAITING -> Brand.Warn
                    HealthItem.Level.BAD -> Brand.Red
                    HealthItem.Level.OFF -> Brand.Outline
                })
                Spacer(Modifier.width(8.dp))
                Text(item.value, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, color = Brand.Text)
            }
        }
        if (status.stats != null) {
            LinkButton(onClick = { openUrl(StatsUploader.statsPageUrl(settings.uuid)) }) { Text("My stats page") }
        }
    }
}

// ---- When it was feeding -------------------------------------------------------------------

/** The last 7 days as bars, with the times it wasn't feeding. Pointing at a day lists them. */
@Composable
private fun WeekCard(timeline: FeedTimeline?, modifier: Modifier) {
    if (timeline == null) return
    val days = timeline.days(System.currentTimeMillis())
    var pointed by remember { mutableStateOf<Int?>(null) }
    SectionCard(weekTitle(days), modifier) {
        days.forEachIndexed { i, day -> DayRow(day, onPoint = { pointed = if (it) i else pointed.takeIf { p -> p != i } }) }
        val day = pointed?.let(days::getOrNull)
        // As tall for a few lines as for one, so the page doesn't jump while pointing.
        Column(Modifier.heightIn(min = 72.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (day == null) {
                GapLegend(withFeeding = true)
                Text("Breaks under a minute aren't shown. Point at a day to see its times.",
                    style = MaterialTheme.typography.bodySmall, color = Brand.TextSecondary)
            } else {
                dayLines(day).forEach { Text(it, style = MaterialTheme.typography.bodySmall, color = Brand.TextSecondary) }
            }
        }
    }
}

@Composable
private fun DayRow(day: FeedTimeline.Day, onPoint: (Boolean) -> Unit) {
    val point by rememberUpdatedState(onPoint)
    val empty = Brand.PanelHighest
    val feeding = Brand.GreenFill
    val problem = Brand.Red
    val away = awayColor()
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.pointerInput(Unit) {
        awaitPointerEventScope {
            while (true) when (awaitPointerEvent().type) {
                PointerEventType.Enter, PointerEventType.Move -> point(true)
                PointerEventType.Exit -> point(false)
            }
        }
    }) {
        Text(day.date.format(DateTimeFormatter.ofPattern("EEE d")), Modifier.width(56.dp), style = MaterialTheme.typography.bodySmall)
        Canvas(Modifier.weight(1f).height(14.dp)) {
            val length = (day.endMs - day.startMs).toFloat()
            fun part(from: Long, to: Long, color: Color, atLeast: Float = 0f) {
                val left = (from - day.startMs) / length * size.width
                drawRect(color, Offset(left, 0f), Size(((to - from) / length * size.width).coerceAtLeast(atLeast), size.height))
            }
            drawRect(empty)
            if (!day.known) return@Canvas
            part(day.knownFromMs, day.knownToMs, feeding)
            // Trouble last, so a short break isn't hidden behind the PC being off.
            day.gaps.sortedBy { it.condition.isProblem }.forEach {
                part(it.startMs, it.endMs, if (it.condition.isProblem) problem else away, atLeast = 3.dp.toPx())
            }
        }
        Text(if (!day.known) "–" else if (day.problemMs == 0L) "OK" else Format.duration(day.problemMs), Modifier.width(84.dp),
            style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.End,
            color = if (day.problemMs > 0) Brand.Text else Brand.TextSecondary)
    }
}

internal fun weekTitle(days: List<FeedTimeline.Day>): String {
    val problem = days.sumOf { it.problemMs }
    return if (problem == 0L) "Feeding without a problem, last 7 days" else "Not feeding for ${Format.duration(problem)}, last 7 days"
}

/** A day's breaks in words, trouble first; at most [MAX_DAY_LINES] of them. */
internal fun dayLines(day: FeedTimeline.Day, zone: ZoneId = ZoneId.systemDefault()): List<String> {
    val name = day.date.format(DateTimeFormatter.ofPattern("EEEE, MMMM d"))
    if (!day.known) return listOf("$name: nothing was recorded")
    if (day.gaps.isEmpty()) return listOf("$name: feeding all the time" + if (day.knownToMs < day.endMs) " so far" else "")
    val gaps = day.gaps.sortedBy { !it.condition.isProblem }
    val lines = gaps.take(MAX_DAY_LINES).map {
        val end = if (it.endMs == day.endMs) "midnight" else ChartMath.time(it.endMs, zone)
        "${ChartMath.time(it.startMs, zone)} to $end: ${gapText(it.condition)}"
    }
    return listOf(name) + lines + if (gaps.size > MAX_DAY_LINES) listOf("and ${gaps.size - MAX_DAY_LINES} more") else emptyList()
}

private const val MAX_DAY_LINES = 6

// ---- In words ------------------------------------------------------------------------------

/**
 * What the feeder costs this PC (see [ResourceMonitor]). People hesitate to leave something
 * running in the background; the numbers show how little it uses, the same way Task Manager would.
 */
@Composable
private fun ResourcesCard(usage: ResourceMonitor.Usage, feeding: Boolean) {
    SectionCard("Desktop resources") {
        DetailRow("CPU", usage.cpuPercent?.let {
            if (it < 0.1) "under 0.1% of this PC" else "%.1f%% of this PC".format(Locale.US, it)
        } ?: "Measuring…")
        DetailRow("Memory", usage.memoryBytes?.let { Format.memory(it) } ?: "–")
        if (feeding) {
            DetailRow("Sent to ADS-B Exchange", usage.sentBytesPerSec?.let { rate ->
                "${Format.rate(rate)} · about ${Format.bytes(usage.sentBytesPerMonth!!.toLong())} a month"
            } ?: "Measuring…")
        }
        Text("The feeder and its decoder (readsb) together, measured as Task Manager does, with CPU as a share of " +
            "the whole PC. The figures include this window.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

private data class Headline(val text: String, val detail: String?, val color: Color)

@Composable
private fun describe(s: FeederStatus, fixes: Int): Headline = when {
    // A crash loop: shown through its restarts (including the brief runs between them) until a run
    // stays up or the feed connects. readsb's last line is in the card below.
    s.sdrFailing && s.state != State.STOPPED && s.feedState != FeedState.CONNECTED && s.source != null -> Headline(
        "The receiver keeps stopping",
        "readsb stopped ${RestartBudget.MAX_EXITS} times in ${RestartBudget.WINDOW_MS / 60_000} minutes. The feeder " +
            "keeps trying every minute; the details are in the log.",
        Brand.Red)
    s.sdrFailing && s.state != State.STOPPED && s.feedState != FeedState.CONNECTED -> Headline(
        "The RTL-SDR keeps failing",
        "The receiver stopped ${RestartBudget.MAX_EXITS} times in ${RestartBudget.WINDOW_MS / 60_000} minutes. Close " +
            "any other program that uses the stick (such as SDR#), and check its cable or try another USB port. " +
            "The feeder keeps trying every minute and starts feeding by itself once the stick works.",
        Brand.Red)
    else -> describeState(s, fixes)
}

@Composable
private fun describeState(s: FeederStatus, fixes: Int): Headline = when (s.state) {
    State.RUNNING -> when {
        // Reading another receiver over the network: nothing to feed until that's connected.
        s.source != null && s.sourceState == FeedState.DISCONNECTED -> sourceProblem(s.source, s.sourceFailure)
        s.source != null && s.sourceState != FeedState.CONNECTED ->
            Headline("Connecting to your receiver…", "At ${ReceiverSource.shown(s.source)}.", Brand.Warn)
        !s.feeding -> Headline("Receiving (not feeding)", "Feeding ADS-B Exchange is off in Settings.", Brand.Warn)
        s.feedState == FeedState.CONNECTED -> Headline(feedingHeadline(fixes), null, if (fixes == 0) Brand.GreenFill else Brand.Warn)
        else -> Headline("Connecting to ADS-B Exchange…", null, Brand.Warn)
    }
    State.STARTING -> when (s.reason) {
        Reason.NO_SDR -> Headline("Plug in your RTL-SDR",
            "No RTL-SDR stick found. Feeding starts by itself when you plug one in.", Brand.Warn)
        Reason.NEEDS_DRIVER -> Headline("Set up your RTL-SDR",
            "Windows is using ${s.stickDriver?.let { "the \"$it\" driver" } ?: "no driver"} for your " +
                "${s.stickName ?: "RTL-SDR"}. The feeder needs Windows' WinUSB driver on it instead. " +
                "Windows will ask for your permission once. Other programs that use the stick as a TV tuner won't work with it afterwards.",
            Brand.Warn)
        Reason.UNSUPPORTED_TUNER -> unsupportedTuner(s, "Feeding starts by itself when you plug one in.")
        Reason.CHOSEN_STICK_MISSING -> chosenStickMissing(s).let { (title, text) -> Headline(title, text, Brand.Warn) }
        Reason.ON_BATTERY -> Headline("Paused: on battery",
            "Feeding pauses while this PC runs on its battery, and starts again by itself when it's plugged in. " +
                "To keep feeding on battery, turn on Keep feeding on battery in Settings.", Brand.Warn)
        Reason.READSB_EXITED -> Headline("Restarting the receiver…", "readsb stopped (code ${s.exitCode}). Starting it again shortly.", Brand.Warn)
        Reason.ENGINE_ERROR -> Headline("Restarting after an error…",
            "Something unexpected stopped feeding. It starts again by itself shortly; the details are in the log.", Brand.Warn)
        else -> Headline("Starting…", null, Brand.Warn)
    }
    State.STOPPED -> when (s.reason) {
        Reason.START_FAILED -> Headline("Can't start the receiver", "readsb.exe is missing or couldn't run.", Brand.Red)
        Reason.ENGINE_ERROR -> Headline("Stopped after an error",
            "Something unexpected stopped the feeder. Start tries again; the details are in the log.", Brand.Red)
        Reason.USER_STOPPED -> Headline("Stopped", "Not feeding until you start it again.", Brand.TextSecondary)
        Reason.UNSUPPORTED_TUNER -> unsupportedTuner(s, "Plug one in, then click Start feeding.")
        else -> Headline("Stopped", null, Brand.TextSecondary)
    }
}

/**
 * Waiting for the stick chosen in Settings: title and text. With another one plugged in, "plug in your
 * RTL-SDR" would be no help to someone who just did, so it says which one is there.
 */
internal fun chosenStickMissing(s: FeederStatus): Pair<String, String> = when (s.otherSticks.size) {
    0 -> "Plug in your RTL-SDR" to "The RTL-SDR chosen in Settings (serial ${s.stickSerial}) isn't plugged in. Feeding starts by " +
        "itself when you plug it in. To use another one, choose it under Settings, Receiver."
    1 -> s.otherSticks.single().let {
        "A different RTL-SDR is plugged in" to "The feeder is set to use the one with serial ${s.stickSerial}. Plugged in is " +
            "${it.name}, ${it.serial?.let { sn -> "serial $sn" } ?: "which has no serial number to choose it by"}. " +
            "Use this one instead, or plug in the other."
    }
    else -> "Your chosen RTL-SDR isn't plugged in" to "The feeder is set to use the one with serial ${s.stickSerial}. " +
        "${s.otherSticks.size} others are plugged in; to use one of those, choose it under Settings, Receiver."
}

internal fun feedingHeadline(fixes: Int): String = when (fixes) {
    0 -> "Feeding normally"
    1 -> "Feeding, with one thing to fix"
    2 -> "Feeding, with two things to fix"
    else -> "Feeding, with $fixes things to fix"
}

/** The stick's tuner can't tune to 1090 MHz, so feeding stopped (FeederEngine's checkTuner). */
@Composable
private fun unsupportedTuner(s: FeederStatus, then: String) = Headline("This RTL-SDR can't receive ADS-B",
    "Its tuner, the ${s.tuner ?: "one it has"}, can't tune to 1090 MHz, the frequency aircraft transmit on, so it " +
        "would hear nothing. ${Tuners.ADVICE} $then",
    Brand.Red)

/** Reading another receiver over the network, and it can't be read: why, as far as readsb could tell. */
@Composable
private fun sourceProblem(source: String, failure: ConnectFailure?): Headline {
    val at = ReceiverSource.shown(source)
    val host = source.substringBefore(',')
    val port = source.substringAfter(',')
    return when (failure) {
        ConnectFailure.REFUSED -> Headline("Your receiver isn't sending data",
            "$host answered, but nothing on it accepts connections on port $port. Check that dump1090-fa or readsb " +
                "is running on it, with Beast output on that port (30005 as standard). The feeder keeps trying.",
            Brand.Warn)
        ConnectFailure.NO_ANSWER -> Headline("Can't reach your receiver",
            "Nothing answered at $at. Check that it's switched on, that the address is right, and that this PC is " +
                "on the same network: a firewall or a separate network between them stops it too. The feeder keeps trying.",
            Brand.Warn)
        ConnectFailure.UNKNOWN_HOST -> Headline("Can't find your receiver",
            "This PC can't find \"$host\" on the network. Check the name, or enter the receiver's IP address " +
                "instead (your router lists it). The feeder keeps trying.",
            Brand.Warn)
        null -> Headline("Can't reach your receiver",
            "Nothing from $at. Check that it's switched on and on this network, and that dump1090-fa or readsb on " +
                "it has Beast output on that port (30005 as standard). The feeder keeps trying.",
            Brand.Warn)
    }
}

private fun driverSetupText(d: DriverSetup): String? = when (d) {
    DriverSetup.CANCELLED -> "The driver wasn't set up: Windows needs your permission to install it."
    DriverSetup.FAILED -> "Setting up the driver failed. The log folder has the details."
    else -> null
}
