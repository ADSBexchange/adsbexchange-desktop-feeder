package com.adsbexchange.feeder.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.adsbexchange.feeder.BuildInfo
import com.adsbexchange.feeder.data.AltitudeUnit
import com.adsbexchange.feeder.data.ConnectFailure
import com.adsbexchange.feeder.data.Appearance
import com.adsbexchange.feeder.data.FeedState
import com.adsbexchange.feeder.data.FeedWatchdog
import com.adsbexchange.feeder.data.FeederPaths
import com.adsbexchange.feeder.data.FeederSettings
import com.adsbexchange.feeder.data.FeederStatus
import com.adsbexchange.feeder.data.FeederStatus.DriverSetup
import com.adsbexchange.feeder.data.FeederStatus.Reason
import com.adsbexchange.feeder.data.FeederStatus.State
import com.adsbexchange.feeder.data.MLAT_ALTITUDE_RANGE_M
import com.adsbexchange.feeder.data.MlatReadiness
import com.adsbexchange.feeder.data.ReceiverSource
import com.adsbexchange.feeder.data.ReceiverStatus
import com.adsbexchange.feeder.data.RestartBudget
import com.adsbexchange.feeder.data.ShareStatus
import com.adsbexchange.feeder.data.Sharing
import com.adsbexchange.feeder.data.StationLocation
import com.adsbexchange.feeder.data.Tuners
import com.adsbexchange.feeder.data.TypedNumber
import com.adsbexchange.feeder.data.altitudeNeedsCheck
import com.adsbexchange.feeder.data.mlatAltitudeM
import com.adsbexchange.feeder.data.mlatReadiness
import com.adsbexchange.feeder.data.shownAltitudeUnit
import com.adsbexchange.feeder.service.Autostart
import com.adsbexchange.feeder.service.ResourceMonitor
import com.adsbexchange.feeder.service.SdrProbe
import com.adsbexchange.feeder.service.SdrStick
import com.adsbexchange.feeder.service.StickChoice
import com.adsbexchange.feeder.service.StatsUploader
import com.adsbexchange.feeder.service.UpdateChecker
import java.awt.Toolkit
import java.awt.datatransfer.StringSelection
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

// ---- Status --------------------------------------------------------------------------------

@Composable
fun StatusScreen(
    status: FeederStatus,
    receiver: ReceiverStatus?,
    feed: FeedStats,
    paths: FeederPaths,
    onStart: () -> Unit,
    onStop: () -> Unit,
    onSetUpDriver: () -> Unit,
    onOpenSettings: () -> Unit,
    onShowAircraft: () -> Unit,
    usage: ResourceMonitor.Usage? = null,
) {
    // Re-read with each status change, and after "The position is the antenna's" or the altitude check below.
    var settingsVersion by remember { mutableStateOf(0) }
    val settings = remember(status, settingsVersion) { FeederSettings.load(paths) }
    val (headline, detail, color) = describe(status)
    val needsDriver = status.state == State.STARTING && status.reason == Reason.NEEDS_DRIVER
    ScrollingColumn(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SectionCard(null) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                StatusDot(color)
                Spacer(Modifier.width(10.dp))
                Text(headline, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
            }
            if (detail != null) Text(detail, color = Brand.TextSecondary)
            if (needsDriver) driverSetupText(status.driverSetup)?.let { Text(it, color = Brand.Warn) }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (needsDriver) {
                    val running = status.driverSetup == DriverSetup.RUNNING
                    Button(onClick = onSetUpDriver, enabled = !running) {
                        Text(if (running) "Setting up the driver…" else "Set up the driver")
                    }
                }
                if (status.state == State.STOPPED) Button(onClick = onStart) { Text("Start feeding") }
                else OutlinedButton(onClick = onStop) { Text("Stop") }
            }
        }
        // A tray notification is easy to miss, so a problem stays here while it lasts.
        status.feedProblem?.let { p ->
            val at = status.source?.let(ReceiverSource::shown)
            SectionCard(null) {
                WarningRow(when (p) {
                    FeedWatchdog.Problem.SOURCE_DOWN -> "This PC hasn't been able to reach the receiver at $at for 15 " +
                        "minutes or more. Check that it's switched on and on this network; the feeder keeps retrying."
                    FeedWatchdog.Problem.FEED_DOWN -> "This PC hasn't been able to send to ADS-B Exchange for 15 minutes or " +
                        "more. Check its internet connection; the feeder keeps retrying."
                    FeedWatchdog.Problem.NO_AIRCRAFT -> if (at != null) "No aircraft heard from the receiver at $at for 2 " +
                        "hours or more. Check that its antenna is connected and that it's receiving."
                        else "No aircraft heard for 2 hours or more. Check that the antenna is connected and the RTL-SDR " +
                        "is firmly plugged in."
                })
            }
        }
        // A tuner that barely reaches 1090 MHz: it runs, but hears little (one that can't, stops; see describe).
        status.tuner?.takeIf { status.state == State.RUNNING && Tuners.poor(it) }?.let { t ->
            SectionCard(null) {
                WarningRow("This RTL-SDR's tuner, the $t, barely reaches 1090 MHz, the frequency aircraft transmit " +
                    "on, so it hears far fewer aircraft than it could. ${Tuners.ADVICE}")
            }
        }
        // On the first screen while it lasts: what's shared with the network shouldn't take finding.
        status.share?.takeIf { it.state == Sharing.ON }?.let { share ->
            SectionCard(null) {
                Text("Shared with your network at ${share.address}, port ${share.port}: ${devicesConnected(share.clients)}. " +
                    "Turn it off under Settings, Sharing.", color = Brand.TextSecondary)
            }
        }
        if (settings.location == null) {
            SectionCard("Set your receiver's position") {
                Text("readsb needs it to place aircraft, and MLAT needs it accurate to 15 m.", color = Brand.TextSecondary)
                LinkButton(onClick = onOpenSettings) { Text("Open Settings") }
            }
        }
        settings.mlatAltitudeM()?.takeIf { settings.altitudeNeedsCheck() }?.let { m ->
            SectionCard("Check your antenna altitude") {
                Text("It's set to ${AltitudeUnit.describe(m)}. Settings used to take metres only, so if you typed " +
                    "it in feet, MLAT has the wrong height for your antenna. Is it right?", color = Brand.TextSecondary)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = {
                        FeederSettings.update(paths) { it.copy(altitudeUnit = it.shownAltitudeUnit()) }
                        settingsVersion++
                    }) { Text("Yes, that's right") }
                    OutlinedButton(onClick = onOpenSettings) { Text("Change it in Settings") }
                }
            }
        }
        if (status.state == State.RUNNING && receiver != null) {
            LiveFeedCard(
                status, receiver, feed, settings,
                onShowAircraft = onShowAircraft,
                onOpenSettings = onOpenSettings,
                onConfirmAntenna = {
                    FeederSettings.update(paths) { it.copy(antennaConfirmed = true) }
                    settingsVersion++
                },
            )
        }
        val lastError = receiver?.lastError
        if (lastError != null && status.state != State.RUNNING) {
            SectionCard("Last message from readsb") {
                Text(lastError, fontFamily = FontFamily.Monospace, fontSize = 12.sp, color = Brand.TextSecondary)
            }
        }
        if (usage != null) ResourcesCard(usage, feeding = status.state == State.RUNNING && status.feeding)
        LinkButton(onClick = { openFolder(paths.root) }) { Text("Open the log folder") }
    }
}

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
private fun describe(s: FeederStatus): Headline = when {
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
    else -> describeState(s)
}

@Composable
private fun describeState(s: FeederStatus): Headline = when (s.state) {
    State.RUNNING -> when {
        // Reading another receiver over the network: nothing to feed until that's connected.
        s.source != null && s.sourceState == FeedState.DISCONNECTED -> sourceProblem(s.source, s.sourceFailure)
        s.source != null && s.sourceState != FeedState.CONNECTED ->
            Headline("Connecting to your receiver…", "At ${ReceiverSource.shown(s.source)}.", Brand.Warn)
        !s.feeding -> Headline("Receiving (not feeding)", "Feeding ADS-B Exchange is off in Settings.", Brand.Warn)
        s.feedState == FeedState.CONNECTED -> Headline("Feeding ADS-B Exchange", null, Brand.Green)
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
        Reason.CHOSEN_STICK_MISSING -> Headline("Plug in your RTL-SDR",
            "The RTL-SDR chosen in Settings (serial ${s.stickSerial}) isn't plugged in. Feeding starts by itself " +
                "when you plug it in. To use another one, choose it under Settings, Receiver.", Brand.Warn)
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

// ---- Aircraft ------------------------------------------------------------------------------

@Composable
fun AircraftScreen(receiver: ReceiverStatus?) {
    val list = receiver?.aircraft.orEmpty()
    if (list.isEmpty()) {
        Text("No aircraft yet.", color = Brand.TextSecondary)
        return
    }
    ScrollingLazyColumn(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        item {
            Text("Click an aircraft to see it on the ADS-B Exchange map.", color = Brand.TextSecondary,
                fontSize = 13.sp, modifier = Modifier.padding(bottom = 4.dp))
            AircraftRow("Callsign", "Hex", "Altitude", "Speed", "Distance", header = true)
        }
        items(list, key = { it.hex }) { a ->
            AircraftRow(
                a.callsign ?: "–", a.hex,
                if (a.onGround) "ground" else a.altitudeFt?.let { "$it ft" } ?: "–",
                a.groundSpeedKt?.let { "%.0f kt".format(Locale.US, it) } ?: "–",
                a.distanceNm?.let { "%.1f nm".format(Locale.US, it) } ?: "–",
                // As on the phone: the whole row opens the aircraft on the globe.
                onClick = { openUrl(Links.aircraft(a.hex)) },
            )
        }
    }
}

@Composable
private fun AircraftRow(vararg cells: String, header: Boolean = false, onClick: (() -> Unit)? = null) {
    val link = if (onClick == null) Modifier else Modifier.clickable(onClick = onClick).pointerHoverIcon(PointerIcon.Hand)
    Row(Modifier.fillMaxWidth().then(link).padding(vertical = 2.dp)) {
        cells.forEachIndexed { i, text ->
            Text(text, Modifier.weight(1f),
                // The callsign in the link colour, so the rows read as links.
                color = when {
                    header -> Brand.TextSecondary
                    i == 0 && onClick != null -> Brand.Green
                    else -> Brand.Text
                },
                fontWeight = if (header) FontWeight.Medium else FontWeight.Normal)
        }
    }
}

// ---- Settings ------------------------------------------------------------------------------

/** Why MLAT can't use an altitude of [m] metres, with the likeliest mistake: feet typed as metres. */
private fun altitudeOutOfRange(m: Double): String =
    if (m > MLAT_ALTITUDE_RANGE_M.endInclusive) "${AltitudeUnit.describe(m)} is higher than MLAT can use. " +
        "If you typed it in feet, choose feet."
    else "${AltitudeUnit.describe(m)} is lower than MLAT can use."

/** What Settings' fields hold, as typed: compared with the saved settings' to show the save bar. */
private data class SettingsForm(
    val lat: String, val lon: String, val alt: String, val altUnit: AltitudeUnit, val confirmed: Boolean,
    val name: String, val feed: Boolean, val mlat: Boolean, val privacy: Boolean, val startWithWindows: Boolean,
    val feedAlerts: Boolean, val feedOnBattery: Boolean, val statsOnMetered: Boolean, val gain: String,
    val biasTee: Boolean, val appearance: Appearance, val source: ReceiverSource, val host: String, val port: String,
    val stick: String?,
    val share: Boolean,
) {
    companion object {
        fun of(s: FeederSettings): SettingsForm {
            val unit = s.shownAltitudeUnit()
            return SettingsForm(
                lat = s.location?.lat?.toString() ?: "", lon = s.location?.lon?.toString() ?: "",
                alt = s.mlatAltitudeM()?.let { unit.fieldText(it) } ?: "", altUnit = unit, confirmed = s.antennaConfirmed,
                name = s.name, feed = s.feedAdsbx, mlat = s.mlatEnabled, privacy = s.mlatPrivacy,
                startWithWindows = s.startWithWindows, feedAlerts = s.feedAlerts, feedOnBattery = s.feedOnBattery,
                statsOnMetered = s.statsOnMetered, gain = s.gain, biasTee = s.biasTee, appearance = s.appearance,
                source = s.source, host = s.networkHost, port = s.networkPort.toString(),
                stick = s.stickSerial,
                share = s.shareOnNetwork,
            )
        }
    }
}

/**
 * Settings' save bar, below the scrolling sections so it's always in view: shown while a field
 * differs from what's saved, with what saving did for a few seconds after, and why it couldn't.
 * The Save button used to sit below all the sections, far from the position at the top, and
 * nothing said a change wasn't saved yet.
 */
@Composable
private fun SaveBar(unsaved: Boolean, note: String?, problem: String?, onSave: () -> Unit, onDiscard: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(top = 12.dp).background(Brand.GreenDeep, RoundedCornerShape(8.dp))
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f)) {
            if (unsaved) Text("You have unsaved changes", color = Brand.Green, fontWeight = FontWeight.SemiBold)
            (problem ?: note)?.let { Text(it, color = if (problem != null) Brand.Warn else Brand.Text, fontSize = 13.sp) }
        }
        if (unsaved) {
            LinkButton(onClick = onDiscard) { Text("Discard") }
            Button(onClick = onSave,
                colors = ButtonDefaults.buttonColors(containerColor = Brand.GreenFill, contentColor = Brand.OnGreen)) { Text("Save") }
        }
    }
}

@Composable
fun SettingsScreen(
    paths: FeederPaths, updates: UpdateChecker? = null, status: FeederStatus? = null,
    onAppearance: (Appearance) -> Unit = {}, sdrProbe: SdrProbe? = null,
) {
    val saved = remember { FeederSettings.load(paths) }
    // The saved settings as the fields show them; the fields differing from it means unsaved changes.
    var savedForm by remember { mutableStateOf(SettingsForm.of(saved)) }
    var lat by remember { mutableStateOf(savedForm.lat) }
    var lon by remember { mutableStateOf(savedForm.lon) }
    var altUnit by remember { mutableStateOf(savedForm.altUnit) }
    var alt by remember { mutableStateOf(savedForm.alt) }
    var confirmed by remember { mutableStateOf(savedForm.confirmed) }
    var name by remember { mutableStateOf(savedForm.name) }
    var feed by remember { mutableStateOf(savedForm.feed) }
    var mlat by remember { mutableStateOf(savedForm.mlat) }
    var privacy by remember { mutableStateOf(savedForm.privacy) }
    var startWithWindows by remember { mutableStateOf(savedForm.startWithWindows) }
    var feedAlerts by remember { mutableStateOf(savedForm.feedAlerts) }
    var feedOnBattery by remember { mutableStateOf(savedForm.feedOnBattery) }
    var statsOnMetered by remember { mutableStateOf(savedForm.statsOnMetered) }
    var gain by remember { mutableStateOf(savedForm.gain) }
    var biasTee by remember { mutableStateOf(savedForm.biasTee) }
    var appearance by remember { mutableStateOf(savedForm.appearance) }
    var source by remember { mutableStateOf(savedForm.source) }
    var host by remember { mutableStateOf(savedForm.host) }
    var port by remember { mutableStateOf(savedForm.port) }
    var stick by remember { mutableStateOf(savedForm.stick) }
    // The sticks plugged in, for Receiver's chooser: looked up again every few seconds, as they come and go.
    val sticks by produceState(emptyList<SdrStick>(), sdrProbe) {
        // Until Settings is left, which cancels this.
        while (sdrProbe != null && isActive) {
            withContext(Dispatchers.IO) { sdrProbe.scan() }?.let { value = it.sticks }
            delay(5_000)
        }
    }
    var share by remember { mutableStateOf(savedForm.share) }
    var note by remember { mutableStateOf<String?>(null) }
    var problem by remember { mutableStateOf<String?>(null) }
    var showLicenses by remember { mutableStateOf(false) }
    // What saving did shows for a few seconds; a problem stays until it's fixed or the changes discarded.
    LaunchedEffect(note) { if (note != null) { delay(5_000); note = null } }

    fun show(f: SettingsForm) {
        lat = f.lat; lon = f.lon; alt = f.alt; altUnit = f.altUnit; confirmed = f.confirmed; name = f.name
        feed = f.feed; mlat = f.mlat; privacy = f.privacy; startWithWindows = f.startWithWindows
        feedAlerts = f.feedAlerts; feedOnBattery = f.feedOnBattery; statsOnMetered = f.statsOnMetered
        gain = f.gain; biasTee = f.biasTee; appearance = f.appearance; source = f.source; host = f.host; port = f.port
        stick = f.stick; share = f.share
    }
    val unsaved = SettingsForm(lat, lon, alt, altUnit, confirmed, name, feed, mlat, privacy, startWithWindows,
        feedAlerts, feedOnBattery, statsOnMetered, gain, biasTee, appearance, source, host, port, stick, share) != savedForm

    fun save() {
        // "1,177" is 1177, not 1.177: TypedNumber reads thousands separators, and "3862 ft" is feet.
        val la = TypedNumber.coordinate(lat)
        val lo = TypedNumber.coordinate(lon)
        val al = alt.takeIf { it.isNotBlank() }?.let { TypedNumber.altitude(it, altUnit) }?.let { Math.round(it * 100) / 100.0 }
        val blank = lat.isBlank() && lon.isBlank()
        val location = if (blank) null else la?.let { a -> lo?.let { o -> StationLocation.manual(a, o, al) } }
        // "192.168.1.50:30005" in the address is the address and the port.
        val hostPort = Regex("(.+):([0-9]+)").matchEntire(host.trim())
        val h = hostPort?.groupValues?.get(1) ?: host.trim()
        val networkPort = (hostPort?.groupValues?.get(2) ?: port.trim()).toIntOrNull()
        val network = source == ReceiverSource.NETWORK
        problem = when {
            !blank && location == null -> "Latitude must be -90 to 90 and longitude -180 to 180."
            alt.isNotBlank() && al == null ->
                "Altitude must be a number of ${if (altUnit == AltitudeUnit.FEET) "feet" else "metres"}."
            al != null && al !in MLAT_ALTITUDE_RANGE_M -> altitudeOutOfRange(al)
            network && h.isEmpty() -> "Enter the address of the receiver to read."
            network && !ReceiverSource.validHost(h) -> "The receiver's address can only have letters, digits, dots and " +
                "hyphens, such as 192.168.1.50 or raspberrypi.local."
            network && (networkPort == null || !ReceiverSource.validPort(networkPort)) ->
                "The port must be a number from 1 to 65535 (30005 as standard)."
            else -> null
        }
        if (problem != null) return
        val before = FeederSettings.load(paths)
        val after = FeederSettings.update(paths) {
            it.copy(
                location = location, antennaAltitudeM = al, altitudeUnit = altUnit, antennaConfirmed = confirmed,
                name = FeederSettings.sanitizeName(name), feedAdsbx = feed,
                mlatEnabled = mlat, mlatPrivacy = privacy, startWithWindows = startWithWindows,
                feedAlerts = feedAlerts, gain = gain, biasTee = biasTee,
                feedOnBattery = feedOnBattery, statsOnMetered = statsOnMetered, appearance = appearance,
                source = source,
                // With the stick chosen, the address fields aren't checked, so they keep what was saved.
                networkHost = if (network) h else it.networkHost,
                networkPort = if (network) networkPort!! else it.networkPort,
                stickSerial = stick,
                shareOnNetwork = share,
            )
        }
        Autostart.apply(startWithWindows)
        onAppearance(appearance)
        note = when {
            after.networkSource() != before.networkSource() -> after.networkSource()?.let {
                "Saved. The receiver is restarting to read ${ReceiverSource.shown(it)}."
            } ?: "Saved. The receiver is restarting with the USB stick."
            !network && stick != before.stickSerial -> if (stick != null) "Saved. The receiver is restarting with the RTL-SDR you chose."
                else "Saved. The receiver is restarting, choosing the RTL-SDR by itself."
            gain != before.gain && biasTee != before.biasTee -> "Saved. The receiver is restarting with the new gain and bias tee."
            gain != before.gain -> "Saved. The receiver is restarting with the new gain."
            biasTee != before.biasTee -> "Saved. The receiver is restarting with the bias tee ${if (biasTee) "on" else "off"}."
            share != before.shareOnNetwork -> if (share) "Saved. Sharing with your network is on; Sharing, above, says where to connect."
                else "Saved. Sharing with your network is off."
            after.mlatReadiness() == MlatReadiness.READY && before.mlatReadiness() != MlatReadiness.READY ->
                "Saved. MLAT is starting."
            else -> "Saved. Feeding on/off applies the next time feeding starts."
        }
        // As saved: "51,05" shows as 51.05, and the name as it's sent.
        savedForm = SettingsForm.of(after)
        show(savedForm)
    }

    if (showLicenses) return LicensesScreen(onBack = { showLicenses = false })

    Column(Modifier.fillMaxSize()) {
        ScrollingColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            SectionCard("Receiver position") {
                Text("Where the antenna is. It stays on this PC, except that MLAT sends it to ADS-B Exchange (whose " +
                    "public MLAT map shows it rounded to about 1 km, or not at all while MLAT privacy is on).",
                    color = Brand.TextSecondary)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(lat, { lat = it }, Modifier.weight(1f), label = { Text("Latitude") }, singleLine = true, colors = fieldColors())
                    OutlinedTextField(lon, { lon = it }, Modifier.weight(1f), label = { Text("Longitude") }, singleLine = true, colors = fieldColors())
                    OutlinedTextField(alt, { alt = it }, Modifier.weight(1f), label = { Text("Antenna altitude (${altUnit.symbol})") }, singleLine = true,
                        colors = fieldColors())
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Altitude in", color = Brand.TextSecondary, fontSize = 13.sp)
                    AltitudeUnit.entries.forEach { u ->
                        FilterChip(
                            selected = altUnit == u, onClick = { altUnit = u },
                            colors = FilterChipDefaults.filterChipColors(selectedContainerColor = Brand.GreenDeep, selectedLabelColor = Brand.Green),
                            label = { Text(if (u == AltitudeUnit.FEET) "feet (ft)" else "metres (m)") },
                        )
                    }
                }
                // Both units as it's typed, so a height typed in the wrong one stands out.
                alt.takeIf { it.isNotBlank() }?.let { TypedNumber.altitude(it, altUnit) }?.let { m ->
                    if (m in MLAT_ALTITUDE_RANGE_M) Text("= ${AltitudeUnit.describe(m)}", color = Brand.TextSecondary, fontSize = 13.sp)
                    else Text(altitudeOutOfRange(m), color = Brand.Warn, fontSize = 13.sp)
                }
                Text("To find them: right-click the antenna's spot in an online map; most show the latitude and " +
                    "longitude. Altitude is the ground's height above sea level plus the antenna's height above the ground.",
                    color = Brand.TextSecondary, fontSize = 13.sp)
                LinkButton(onClick = { openUrl("https://www.openstreetmap.org/") }) { Text("Open a map in the browser") }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(confirmed, { confirmed = it })
                    Text("This position is within 15 m of the antenna (needed for MLAT)")
                }
            }
            SectionCard("Receiver") {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ReceiverSource.entries.forEach { r ->
                        FilterChip(
                            selected = source == r, onClick = { source = r },
                            colors = FilterChipDefaults.filterChipColors(selectedContainerColor = Brand.GreenDeep, selectedLabelColor = Brand.Green),
                            label = { Text(r.label) },
                        )
                    }
                }
                if (source == ReceiverSource.NETWORK) NetworkSourceFields(host, port, { host = it }, { port = it })
                else {
                    // Only when there's something to choose, or a choice to undo: with one stick it's plug and play.
                    if (sticks.size > 1 || stick != null) StickSelect(stick, sticks, inUse = status?.stickSerial) { stick = it }
                    StickFields(gain, biasTee, { gain = it }, { biasTee = it })
                }
            }
            SectionCard("Sharing") {
                SharingFields(share, saved = savedForm.share, status = status) { share = it }
            }
            SectionCard("Feeding") {
                Toggle("Feed ADS-B Exchange", feed) { feed = it }
                Toggle("Take part in MLAT", mlat) { mlat = it }
                Toggle("MLAT privacy (hide this feeder from the public MLAT map and the Leaderboard)", privacy) { privacy = it }
                Text("Still takes part in MLAT. Off, your feeder is listed on ADS-B Exchange's Leaderboard, and its " +
                    "MLAT map shows it at an approximate location (rounded to about 1 km). On, the map shows no " +
                    "location and the feeder isn't listed on the Leaderboard.", color = Brand.TextSecondary, fontSize = 13.sp)
                Toggle("Start with Windows (in the notification area)", startWithWindows) { startWithWindows = it }
                Toggle("Alert me if feeding stops", feedAlerts) { feedAlerts = it }
                Text("If this PC can't reach ADS-B Exchange, or the receiver it reads over the network, for 15 " +
                    "minutes, hears no aircraft for 2 hours, or the RTL-SDR is unplugged.",
                    color = Brand.TextSecondary, fontSize = 13.sp)
                Text("While feeding, the aircraft this PC hears also go to ADS-B Exchange every 5 seconds for your " +
                    "feeder's stats page, as with its Raspberry Pi feeders' stats package. That's roughly 1-10 GB a " +
                    "month, depending on how many aircraft are in range.",
                    color = Brand.TextSecondary, fontSize = 13.sp)
                LinkButton(onClick = { openUrl(StatsUploader.statsPageUrl(saved.uuid)) }) { Text("Open my stats page") }
                Toggle("Send stats on metered connections", statsOnMetered) { statsOnMetered = it }
                Text("Windows treats phone hotspots, and connections you've set as metered, this way. Off, the stats " +
                    "pause on them and feeding carries on.", color = Brand.TextSecondary, fontSize = 13.sp)
                Toggle("Keep feeding on battery", feedOnBattery) { feedOnBattery = it }
                Text("For laptops. Off, feeding pauses while the PC runs on its battery, and starts again by itself " +
                    "when it's plugged in.", color = Brand.TextSecondary, fontSize = 13.sp)
                OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth(), singleLine = true,
                    label = { Text("Feeder name (optional)") }, colors = fieldColors())
                Text("Shown on ADS-B Exchange's Leaderboard and MLAT map, through MLAT, unless MLAT privacy is on. " +
                    "Leave it blank to stay anonymous (MLAT then uses desktopfeeder-${saved.uuid.take(8)}).",
                    color = Brand.TextSecondary, fontSize = 13.sp)
            }
            SectionCard("Appearance") {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Appearance.entries.forEach { a ->
                        FilterChip(
                            selected = appearance == a, onClick = { appearance = a },
                            colors = FilterChipDefaults.filterChipColors(selectedContainerColor = Brand.GreenDeep, selectedLabelColor = Brand.Green),
                            label = { Text(a.label) },
                        )
                    }
                }
                Text("Match Windows follows Windows' app mode (Settings, Personalisation, Colours), and changes " +
                    "with it. The radar stays dark either way.", color = Brand.TextSecondary, fontSize = 13.sp)
            }
            HelpSection(paths)
            AboutSection(saved.uuid, onShowLicenses = { showLicenses = true }) {
                if (updates != null) {
                    var check by remember { mutableStateOf(saved.checkForUpdates) }
                    UpdateSettings(updates, check) { on ->
                        check = on
                        FeederSettings.update(paths) { it.copy(checkForUpdates = on) }
                    }
                }
            }
        }
        if (unsaved || note != null || problem != null) {
            SaveBar(unsaved, note, problem, onSave = ::save, onDiscard = { show(savedForm); problem = null })
        }
    }
}

/**
 * Settings > Receiver, with more than one RTL-SDR plugged in: which one the feeder uses
 * ([StickChoice]). Sticks are told apart by serial number, so two with the same one can't be.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun StickSelect(chosen: String?, sticks: List<SdrStick>, inUse: String?, onChange: (String?) -> Unit) {
    var open by remember { mutableStateOf(false) }
    ExposedDropdownMenuBox(expanded = open, onExpandedChange = { open = it }) {
        OutlinedTextField(
            stickLabel(chosen, sticks, inUse), {}, readOnly = true, singleLine = true, label = { Text("RTL-SDR") },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = open) },
            modifier = Modifier.width(460.dp).menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable),
            colors = fieldColors(),
        )
        ExposedDropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            stickOptions(chosen, sticks).forEach { serial ->
                DropdownMenuItem(text = { Text(stickLabel(serial, sticks, inUse)) }, onClick = { onChange(serial); open = false })
            }
        }
    }
    Text("Which RTL-SDR the feeder uses when more than one is plugged in. Automatic keeps to the one it used " +
        "last, while that's plugged in. Choose one, and the feeder uses only that stick, whatever else is plugged " +
        "in, and waits for it when it isn't there. Saving a change restarts the receiver.",
        color = Brand.TextSecondary, fontSize = 13.sp)
    stickNotes(sticks).forEach { Text(it, color = Brand.Warn, fontSize = 13.sp) }
}

/** The chooser's entries: automatic (null), each stick that can be picked by its serial, and the saved choice if it isn't plugged in. */
internal fun stickOptions(chosen: String?, sticks: List<SdrStick>): List<String?> {
    val plugged = sticks.mapNotNull { it.serial }.filter(StickChoice::selectable).distinctBy { it.lowercase() }
    return listOf<String?>(null) + plugged + listOfNotNull(chosen?.takeIf { c -> plugged.none { it.equals(c, ignoreCase = true) } })
}

internal fun stickLabel(serial: String?, sticks: List<SdrStick>, inUse: String?): String {
    if (serial == null) return "Automatic (the one used last)"
    val stick = sticks.firstOrNull { it.serial.equals(serial, ignoreCase = true) }
    val state = when {
        stick == null -> " (not plugged in)"
        !stick.winusb -> " (needs its driver)"
        serial.equals(inUse, ignoreCase = true) -> " (in use)"
        else -> ""
    }
    return "${stick?.name?.takeIf { it.isNotBlank() } ?: "RTL-SDR"}, serial $serial$state"
}

/** What the chooser can't do for the sticks plugged in, if anything: two alike, or one with no usable serial. */
internal fun stickNotes(sticks: List<SdrStick>): List<String> = buildList {
    StickChoice.sharedSerials(sticks).forEach { serial ->
        add("More than one of these sticks has the serial number $serial, so the feeder can't tell them apart: it takes " +
            "whichever Windows lists first. Give one of them a different serial number (the rtl_eeprom tool can), " +
            "then plug it in again.")
    }
    val unlisted = sticks.count { !StickChoice.selectable(it.serial) }
    if (unlisted > 0) {
        add((if (unlisted == 1) "One stick isn't listed" else "$unlisted sticks aren't listed") +
            ": a stick with no serial number, or one that's only a number under 100, can't be chosen by it.")
    }
}

/** Settings > Receiver for the USB stick: its gain and bias tee, which readsb reads when it starts. */
@Composable
private fun StickFields(gain: String, biasTee: Boolean, onGain: (String) -> Unit, onBiasTee: (Boolean) -> Unit) {
    GainSelect(gain, onGain)
    Text("Auto suits most setups: readsb adjusts the gain as conditions change. A lower setting can help " +
        "near an airport, where strong signals swamp the stick; a higher one can pick up more distant " +
        "aircraft. Saving a new gain restarts the receiver, which takes a few seconds.",
        color = Brand.TextSecondary, fontSize = 13.sp)
    Toggle("Power an amplifier through the antenna cable (bias tee)", biasTee, onBiasTee)
    Text("Only for an amplifier (LNA) at the antenna that takes its power through the cable, with a stick " +
        "that can supply it (the RTL-SDR Blog V3 or V4, or a Nooelec SMArTee, say). Without it, such an " +
        "amplifier passes little or no signal. Leave it off otherwise: it puts about 4.5 V on the antenna " +
        "socket, which can damage an antenna or splitter that shorts it. The ADS-B Exchange stick doesn't " +
        "need it. Saving a change restarts the receiver.",
        color = Brand.TextSecondary, fontSize = 13.sp)
}

/**
 * Settings > Receiver for another receiver on the network: where its Beast output is. A receiver
 * that feeds ADS-B Exchange already shouldn't be fed again from here, which only the user can tell.
 */
@Composable
private fun NetworkSourceFields(host: String, port: String, onHost: (String) -> Unit, onPort: (String) -> Unit) {
    Text("Read the aircraft another receiver hears, over your network: a Raspberry Pi or other receiver running " +
        "dump1090-fa, readsb, or a feeder image built on them. The feeder reads its Beast output, on port 30005 as " +
        "standard. No USB stick is needed on this PC.", color = Brand.TextSecondary, fontSize = 13.sp)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(host, onHost, Modifier.weight(2f), label = { Text("Receiver's address") }, singleLine = true,
            placeholder = { Text("192.168.1.50 or raspberrypi.local") }, colors = fieldColors())
        OutlinedTextField(port, onPort, Modifier.weight(1f), label = { Text("Port") }, singleLine = true, colors = fieldColors())
    }
    Text("Only for a receiver that doesn't already feed ADS-B Exchange itself. If it does, ADS-B Exchange gets its " +
        "aircraft twice, and with MLAT on, two stations at the same spot can upset MLAT for feeders nearby. The " +
        "receiver position above must be that receiver's antenna's. Saving a change restarts the receiver.",
        color = Brand.Warn, fontSize = 13.sp)
}

/**
 * Settings > Sharing: other programs reading what the receiver hears. On this PC they always can
 * (readsb's Beast output on 127.0.0.1); from other devices only with the switch on, which is off as
 * installed. See [Sharing] for what limits it.
 *
 * @param saved the switch as saved: what the engine acts on, and so what the status line is about.
 */
@Composable
private fun SharingFields(share: Boolean, saved: Boolean, status: FeederStatus?, onShare: (Boolean) -> Unit) {
    val localPort = status?.beastPort ?: FeederSettings.DEFAULT_BEAST_PORT
    Text("Other programs on this PC can read what the receiver hears, in Beast format, from 127.0.0.1, port " +
        "$localPort. Nothing outside this PC can, unless you turn this on.", color = Brand.TextSecondary, fontSize = 13.sp)
    Toggle("Let other devices on my network read it too", share, onShare)
    Text("For a tracking or logging program on another PC. Beast has no password: while this is on, any device on " +
        "your network can read the aircraft messages this receiver hears. They don't include your position, but " +
        "someone reading them could work out roughly where the receiver is. It's shared only while Windows has " +
        "your network set to Private, only with devices on that network, and one way: nothing they send is used.",
        color = if (share) Brand.Warn else Brand.TextSecondary, fontSize = 13.sp)
    if (saved && share) {
        val running = status?.state == State.RUNNING
        Text(sharingLine(status?.share, running), fontSize = 13.sp,
            color = if (status?.share?.state == Sharing.ON) Brand.Green else Brand.TextSecondary)
    }
}

/** Settings > Sharing's status line, while the switch is on: where to connect, or why it isn't shared. */
internal fun sharingLine(share: ShareStatus?, running: Boolean): String = when (share?.state) {
    null -> if (running) "Starting…" else "Sharing starts when the receiver is running."
    Sharing.ON -> "Sharing: connect the other device to ${share.address}, port ${share.port}. " +
        "${devicesConnected(share.clients).replaceFirstChar { it.uppercase() }}."
    Sharing.NOT_PRIVATE -> "Not sharing: Windows doesn't have this network set to Private. It sets every network " +
        "to Public until it's told otherwise. If this is your own network, set it to Private in Windows: Settings, " +
        "Network & internet, then your Wi-Fi's or Ethernet's properties, Network profile type. Sharing then starts " +
        "by itself."
    Sharing.NO_NETWORK -> "Not sharing: this PC isn't connected to a home or office network."
    Sharing.PORT_IN_USE -> "Not sharing: another program on this PC is using port ${share.port}. Close it, and " +
        "sharing starts by itself."
}

internal fun devicesConnected(n: Int): String = when (n) {
    0 -> "no devices connected"
    1 -> "1 device connected"
    else -> "$n devices connected"
}

/**
 * As the phone's Settings > Help: support is ADS-B Exchange's Discord server. Unlike the phone's
 * diagnostics, the log folder holds the location (json/gpsd.json, outline.json, aircraft.json's
 * distances), so the text asks for readsb.log alone, and privately: it has the feeder ID.
 */
@Composable
private fun HelpSection(paths: FeederPaths) {
    SectionCard("Help") {
        Text("Having trouble? Ask on ADS-B Exchange's Discord server. If you're asked for the log, send " +
            "readsb.log privately rather than in a channel: it includes this feeder's ID. Don't share the whole " +
            "log folder, as other files in it include the receiver's location.",
            style = MaterialTheme.typography.bodySmall, color = Brand.TextSecondary)
        Text("Using an amplifier powered through the antenna cable, and seeing few or no aircraft? Turn on " +
            "\"Power an amplifier through the antenna cable\" under Receiver, above.",
            style = MaterialTheme.typography.bodySmall, color = Brand.TextSecondary)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { openUrl(Links.DISCORD) }) { Text("Get help on Discord") }
            OutlinedButton(onClick = { openFolder(paths.root) }) { Text("Open the log folder") }
        }
    }
}

/**
 * The receiver gain as a list rather than typed in: "auto", or one of the tuner's own steps. A value
 * set some other way (by hand in settings.json) stays in the list, so opening Settings never changes it.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun GainSelect(value: String, onChange: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val options = listOf("auto") + FeederSettings.RTL_SDR_GAINS +
        listOf(value).filter { it != "auto" && it !in FeederSettings.RTL_SDR_GAINS }
    ExposedDropdownMenuBox(expanded = open, onExpandedChange = { open = it }) {
        OutlinedTextField(
            gainLabel(value), {}, readOnly = true, singleLine = true, label = { Text("Gain") },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = open) },
            modifier = Modifier.width(300.dp).menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable),
            colors = fieldColors(),
        )
        ExposedDropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            options.forEach { g ->
                DropdownMenuItem(text = { Text(gainLabel(g)) }, onClick = { onChange(g); open = false })
            }
        }
    }
}

private fun gainLabel(g: String): String = when (g) {
    "auto" -> "Auto (recommended)"
    FeederSettings.RTL_SDR_GAINS.last() -> "$g dB (maximum)"
    else -> "$g dB"
}

/**
 * The feeder ID, with a button to copy it, for linking this feeder to an ADS-B Exchange account.
 * "Copied" shows for a moment after; the clipboard can be busy with another program, so that's said too.
 */
@Composable
private fun FeederIdRow(uuid: String) {
    var result by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(result) { if (result != null) { delay(2_000); result = null } }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Feeder ID: $uuid", fontFamily = FontFamily.Monospace, fontSize = 13.sp, color = Brand.TextSecondary)
        LinkButton(onClick = {
            result = if (runCatching { Toolkit.getDefaultToolkit().systemClipboard.setContents(StringSelection(uuid), null) }.isSuccess)
                "Copied" else "Couldn't copy; try again"
        }) { Text(result ?: "Copy to clipboard") }
    }
}

/** As the phone's Settings > About: version, what's shared, and the GPL's notices and source. */
@Composable
private fun AboutSection(uuid: String, onShowLicenses: () -> Unit, updates: @Composable () -> Unit = {}) {
    SectionCard("About") {
        Text("Version ${BuildInfo.version}${if (BuildInfo.beta) " beta" else ""} (${BuildInfo.commit})",
            style = MaterialTheme.typography.bodyMedium)
        if (BuildInfo.beta) {
            Text("This is a beta: it works, and it's being tested before a full release. If something doesn't, " +
                "tell us on Discord (Help, above).", style = MaterialTheme.typography.bodySmall, color = Brand.TextSecondary)
        }
        FeederIdRow(uuid)
        Text("What ADS-B Exchange receives", style = MaterialTheme.typography.titleSmall)
        Text("ADS-B Exchange receives the aircraft messages this PC hears, with a feeder ID that marks this as a " +
            "desktop feeder. With MLAT on, it also receives the position you entered, the antenna altitude and your " +
            "feeder name, which MLAT needs to work out aircraft positions. With MLAT privacy off, ADS-B Exchange's " +
            "Leaderboard and public MLAT map list your feeder by name, and the map shows it at an approximate location, " +
            "rounded to about 1 km, never the precise one; with it on, the feeder is left off both. Privacy is off " +
            "to start with. For your stats page, it also receives the list of aircraft this PC hears " +
            "every 5 seconds; each aircraft's distance and direction from the receiver are only included while " +
            "MLAT is on, since they reveal where the receiver is. The position isn't sent to anyone other than " +
            "ADS-B Exchange.",
            style = MaterialTheme.typography.bodySmall, color = Brand.TextSecondary)
        // The GPL's "appropriate legal notices": copyright, no warranty, the licence, and the source.
        Text(OSS_COMPONENTS.first().copyright, style = MaterialTheme.typography.bodySmall)
        Text("This app is free software: you can redistribute it and/or modify it under the terms of the GNU " +
            "General Public License, version 3 or (at your option) any later version. It comes with ABSOLUTELY NO " +
            "WARRANTY. It's built on readsb, librtlsdr, libusb, zstd, zlib, wepoll, libwdi and a port of " +
            "mlat-client; see Open-source licences.",
            style = MaterialTheme.typography.bodySmall, color = Brand.TextSecondary)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { openUrl(BuildInfo.sourceForThisBuild) }) { Text("Source code") }
            OutlinedButton(onClick = onShowLicenses) { Text("Open-source licences") }
        }
        updates()
    }
}

@Composable
internal fun Toggle(label: String, value: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Switch(value, onChange)
        Text(label)
    }
}
