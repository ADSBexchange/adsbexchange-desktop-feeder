package com.adsbexchange.feeder.service

import com.adsbexchange.feeder.data.ConnectFailure
import com.adsbexchange.feeder.data.FeedState
import com.adsbexchange.feeder.data.FeederPaths
import com.adsbexchange.feeder.data.FeederSettings
import com.adsbexchange.feeder.data.FeederStatus
import com.adsbexchange.feeder.data.History
import com.adsbexchange.feeder.data.HistorySamples
import com.adsbexchange.feeder.data.FeederStatus.Reason
import com.adsbexchange.feeder.data.FeederStatus.State
import com.adsbexchange.feeder.data.StationLocation
import com.sun.net.httpserver.HttpServer
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong
import java.util.zip.GZIPInputStream
import kotlin.concurrent.thread

/**
 * The engine end to end with the real readsb.exe on the synthetic capture from
 * tools/spike-test.ps1 (AdsbSim): feed to a local sink, position over the gpsd server, clean stop.
 * Skipped unless native/build/readsb.exe and tools/testdata/spike.iq exist. Nothing leaves 127.0.0.1.
 */
class FeederEngineTest {
    @get:Rule val tmp = TemporaryFolder()

    private val exe = System.getProperty("feeder.readsb")?.let(::File)
    private val testData = System.getProperty("feeder.testdata")?.let(::File)
    private val iq get() = File(testData, "spike.iq")
    private val expected get() = JSONObject(File(testData, "expected.json").readText())
    private val loopback = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))

    private lateinit var paths: FeederPaths
    private lateinit var engine: FeederEngine
    private lateinit var sink: ServerSocket
    private val received = ByteArrayOutputStream()

    @Before
    fun setUp() {
        assumeTrue("readsb.exe not built (tools/build-native.ps1)", exe?.isFile == true)
        assumeTrue("no capture (tools/spike-test.ps1 makes it)", iq.isFile)
        paths = FeederPaths(tmp.newFolder("app"))
        engine = FeederEngine(paths, findReadsb = { exe })
        sink = ServerSocket(0, 1, loopback)
        thread(isDaemon = true) {
            runCatching {
                sink.accept().use { s -> s.getInputStream().copyTo(received) }
            }
        }
    }

    @After
    fun tearDown() {
        if (::engine.isInitialized) engine.shutdown()
        if (::sink.isInitialized) sink.close()
    }

    private fun location(): StationLocation {
        val rx = expected.getJSONObject("receiver")
        return StationLocation(rx.getDouble("lat"), rx.getDouble("lon"), null, null, 0, StationLocation.Source.MANUAL)
    }

    private fun awaitStatus(timeoutMs: Long, what: String, test: (FeederStatus) -> Boolean): FeederStatus {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            val s = engine.status.value
            if (test(s)) return s
            Thread.sleep(200)
        }
        throw AssertionError("timed out waiting for $what; status ${engine.status.value}")
    }

    @Test
    fun decodesFeedsAndKeepsThePositionPrivate() {
        val rx = location()
        // As with the window open: history samples aircraft every 10 s (once a minute otherwise).
        engine.uiVisible = true
        // A stand-in for ADS-B Exchange's stats endpoint (StatsUploader).
        val statsBodies = CopyOnWriteArrayList<String>()
        val stats = HttpServer.create(InetSocketAddress(loopback, 0), 0).apply {
            createContext("/api/receive/") { ex ->
                statsBodies += GZIPInputStream(ex.requestBody).use { String(it.readBytes(), Charsets.UTF_8) }
                ex.sendResponseHeaders(200, -1)
                ex.close()
            }
            start()
        }
        engine.start(FeederEngine.TestRun(iq, rx, feedTo = "127.0.0.1,${sink.localPort}",
            statsUrl = "http://127.0.0.1:${stats.address.port}/api/receive/", statsIntervalMs = 1_000))
        val running = awaitStatus(20_000, "feed connected") { it.state == State.RUNNING && it.feedState == FeedState.CONNECTED }
        // Another program on the PC reading readsb's Beast output, as a viewer would on 127.0.0.1:30005.
        val otherReader = AtomicLong()
        thread(isDaemon = true) {
            runCatching {
                Socket(loopback, running.beastPort!!).use { s ->
                    val buf = ByteArray(8192)
                    val input = s.getInputStream()
                    while (true) otherReader.addAndGet(input.read(buf).takeIf { it >= 0 }?.toLong() ?: break)
                }
            }
        }

        // readsb got the position from the gpsd server (it's on no command line).
        val receiverJson = File(paths.jsonDir, "receiver.json")
        val deadline = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < deadline && !(receiverJson.isFile && JSONObject(receiverJson.readText()).has("lat"))) {
            Thread.sleep(200)
        }
        val r = JSONObject(receiverJson.readText())
        assertEquals(rx.lat, r.getDouble("lat"), 1e-4)
        assertEquals(rx.lon, r.getDouble("lon"), 1e-4)

        // Any other program connecting to the gpsd port gets nothing.
        val log = paths.logFile.readText()
        val gpsdPort = Regex("""127\.0\.0\.1,(\d+),gpsd_in""").find(log)!!.groupValues[1].toInt()
        Socket(loopback, gpsdPort).use { s ->
            s.soTimeout = 3_000
            val got = try { s.getInputStream().read() } catch (_: SocketTimeoutException) { -2 }
            assertTrue("gpsd answered a stranger ($got)", got == -1 || got == -2)
        }
        assertTrue("coordinates in the log", !log.contains("43.0000") && !log.contains("-76.0000") && !log.contains("--lat"))

        // At the end of the capture readsb exits; a test run isn't restarted.
        val end = awaitStatus(45_000, "end of capture") { it.state == State.STOPPED }
        assertEquals(Reason.READSB_EXITED, end.reason)
        val hexes = JSONObject(paths.aircraftJson.readText()).getJSONArray("aircraft").let { a ->
            (0 until a.length()).map { a.getJSONObject(it).getString("hex") }.toSet()
        }
        val want = expected.getJSONArray("aircraft").let { a -> (0 until a.length()).map { a.getJSONObject(it).getString("hex") } }
        assertTrue("decoded $hexes, expected $want", hexes.containsAll(want))
        // Where they were, for the radar's replay: in memory, whether the window is open or not.
        val flown = engine.flightPaths.value
        assertTrue("paths of ${flown.keys}", flown.isNotEmpty() && hexes.containsAll(flown.keys))
        Thread.sleep(500)
        assertTrue("feed reached the sink", received.size() > 1000)
        // readsb sent the feeder ID it read from --uuid-file, and the ID isn't in the log.
        val feederId = FeederSettings.load(paths).uuid
        assertTrue("feeder ID sent on the feed", String(received.toByteArray(), Charsets.ISO_8859_1).contains(feederId))
        assertFalse("feeder ID in the log", paths.logFile.readText().contains(feederId))
        assertTrue("history saved", paths.historyFile.isFile)
        // The range plot came from the simulated aircraft's positions (readsb's r_dst/r_dir).
        val range = History.read(paths)!!.rangeNm
        assertTrue("range plot recorded: $range", range.count { it > 0 } >= 3)
        // readsb's own furthest position (stats.json: Max range, Furthest aircraft), though it only
        // learnt the position over gpsd after starting (readsb-windows.patch, item 4).
        val maxDistanceM = HistorySamples.stats(paths)?.maxDistanceM
        assertTrue("readsb's max_distance: $maxDistanceM", (maxDistanceM ?: 0.0) > 1852.0)
        // "Sent to ADS-B Exchange" is the feed alone (readsb-windows.patch, item 6). readsb's total
        // also counts what the other program read.
        val remote = JSONObject(paths.statsJson.readText()).getJSONObject("total").getJSONObject("remote")
        val feedBytes = remote.getLong("bytes_out_beast_reduce")
        assertTrue("the other program read readsb's output: ${otherReader.get()}", otherReader.get() > 1000)
        assertTrue("feed counted: $feedBytes", feedBytes > 0)
        assertTrue("no more than reached the sink: $feedBytes of ${received.size()}", feedBytes <= received.size())
        // Both figures from the one stats.json, so they're of the same moment: the sink's own count
        // has moved on since readsb wrote it.
        assertTrue("readsb's total includes the other program: $remote", remote.getLong("bytes_out") > feedBytes)
        assertEquals(feedBytes, HistorySamples.stats(paths)!!.feedBytes)
        // History takes the feed's figure, never the larger total. How much of it a run this short
        // gets into the history depends on when it was sampled (HistoryTest covers the counting).
        val sentInHistory = History.read(paths)!!.bytesSent
        assertTrue("history's data sent is no more than the feed's: $sentInHistory of $feedBytes", sentInHistory in 0..feedBytes)

        // Stats went out with this feeder's UUID and the aircraft, but (no MLAT in this run) without
        // the distances from the receiver.
        stats.stop(0)
        assertTrue("stats uploads: ${statsBodies.size}", statsBodies.size >= 3)
        val uuid = FeederSettings.load(paths).uuid
        val withAircraft = statsBodies.map(::JSONObject).filter { it.getJSONArray("aircraft").length() > 0 }
        assertTrue("stats with aircraft", withAircraft.isNotEmpty())
        withAircraft.forEach { assertEquals(uuid, it.getString("uuid")) }
        assertTrue("receiver distances in stats", statsBodies.none { "r_dst" in it || "r_dir" in it })
        assertTrue("readsb wrote distances, so they were taken out", paths.aircraftJson.readText().contains("\"r_dst\""))
    }

    /**
     * MLAT end to end, against tools/mlat-sim/FakeMlatServer.java on 127.0.0.1: the client checks
     * that its Beast input is this engine's readsb (the listener's end of the connection belongs to
     * readsb's process; from the phone feeder, 37a3b8e), then forwards what it hears.
     */
    @Test
    fun mlatForwardsOnlyOurReadsb() {
        val javaExe = File(System.getProperty("java.home"), "bin/java.exe").path
        val fakeMlat = File(testData!!.parentFile, "mlat-sim/FakeMlatServer.java")
        val summary = File(tmp.root, "mlat-summary.json")
        val mlatPort = ServerSocket(0, 1, loopback).use { it.localPort }
        val hexes = expected.getJSONArray("aircraft").let { a -> (0 until a.length()).map { a.getJSONObject(it).getString("hex") } }
        val server = ProcessBuilder(listOf(javaExe, fakeMlat.path, "$mlatPort", summary.path, "90") + hexes)
            .redirectErrorStream(true).redirectOutput(File(tmp.root, "fake-mlat.log")).start()
        try {
            Thread.sleep(3_000) // single-file java compiles before it listens
            // MLAT's sync quality logged every 5 s instead of every 10 minutes.
            engine.shutdown()
            engine = FeederEngine(paths, findReadsb = { exe }, mlatLogEveryMs = 5_000)
            engine.start(FeederEngine.TestRun(iq, location(), feedTo = "127.0.0.1,${sink.localPort}",
                mlatServer = "127.0.0.1" to mlatPort))
            awaitStatus(60_000, "end of capture") { it.state == State.STOPPED }
            assertTrue("stand-in finished", server.waitFor(30, java.util.concurrent.TimeUnit.SECONDS))
            val s = JSONObject(summary.readText())
            assertTrue("MLAT input connected: $s", s.getBoolean("input_connected"))
            assertTrue("MLAT forwarded readsb's aircraft: $s", s.getJSONArray("seen").length() > 0)
            val log = paths.logFile.readText()
            assertFalse("our readsb was refused", log.contains("isn't this app's readsb"))
            // The stand-in reports 7 nearby feeders; the periodic line records it.
            assertTrue("MLAT sync logged", log.lines().any { "mlat: synced with 7 nearby feeders" in it && "sync pairs" in it })
        } finally {
            server.destroyForcibly()
        }
    }

    /**
     * Settings > Receiver's network source end to end: a second readsb.exe plays the Raspberry Pi,
     * decoding the capture and serving its Beast output on 127.0.0.1. The engine's readsb reads it
     * with no stick, decodes the same aircraft and feeds them on. When the "Pi" stops (the end of
     * the capture), the engine's readsb carries on and says it can't reach it.
     */
    @Test
    fun feedsWhatAnotherReceiverHears() {
        val (pi, piPort) = startStandInPi()
        try {
            engine.start(FeederEngine.TestRun(null, location(), feedTo = "127.0.0.1,${sink.localPort}",
                networkSource = "127.0.0.1,$piPort"))
            val running = awaitStatus(20_000, "reading the other receiver") {
                it.state == State.RUNNING && it.sourceState == FeedState.CONNECTED
            }
            assertEquals("127.0.0.1,$piPort", running.source)
            awaitStatus(20_000, "feed connected") { it.feedState == FeedState.CONNECTED }
            val log = paths.logFile.readText()
            assertTrue("no stick", log.lines().last { "starting readsb" in it }.contains("--device-type none"))

            val want = expected.getJSONArray("aircraft").let { a -> (0 until a.length()).map { a.getJSONObject(it).getString("hex") } }
            var hexes = emptySet<String>()
            val decoded = System.currentTimeMillis() + 40_000
            while (System.currentTimeMillis() < decoded && !hexes.containsAll(want)) {
                Thread.sleep(500)
                hexes = runCatching {
                    JSONObject(paths.aircraftJson.readText()).getJSONArray("aircraft").let { a ->
                        (0 until a.length()).map { a.getJSONObject(it).getString("hex") }.toSet()
                    }
                }.getOrDefault(emptySet())
            }
            assertTrue("decoded $hexes, expected $want", hexes.containsAll(want))

            assertTrue("the stand-in Pi reached the end of the capture", pi.waitFor(60, java.util.concurrent.TimeUnit.SECONDS))
            val gone = awaitStatus(20_000, "the other receiver gone") { it.sourceState == FeedState.DISCONNECTED }
            assertEquals("still running, and retrying", State.RUNNING, gone.state)
            // Trying again, readsb finds nothing listening on the port: refused, not "no answer".
            awaitStatus(30_000, "refused") { it.sourceFailure == ConnectFailure.REFUSED }
            assertTrue("fed what the other receiver heard", received.size() > 1000)
            val after = paths.logFile.readText()
            assertTrue(after.contains("connected to the receiver at 127.0.0.1:$piPort"))
            assertTrue(after.contains("can't reach the receiver at 127.0.0.1:$piPort: connection refused; readsb keeps trying"))
        } finally {
            pi.destroyForcibly()
        }
    }

    /**
     * MLAT with a network source: it needs the other receiver's own timestamps, passed through our
     * readsb untouched. The MLAT client drops a message without one (BeastReader.wanted), so sync
     * messages reaching the stand-in server (as in [mlatForwardsOnlyOurReadsb]) show they arrived.
     * The capture has DF17 only, so there are syncs and no MLAT messages, either way; and it
     * makes the client send a clock reset with a stick too, so that isn't checked.
     */
    @Test
    fun mlatWorksWithANetworkSource() {
        val javaExe = File(System.getProperty("java.home"), "bin/java.exe").path
        val fakeMlat = File(testData!!.parentFile, "mlat-sim/FakeMlatServer.java")
        val summary = File(tmp.root, "mlat-summary.json")
        val mlatPort = ServerSocket(0, 1, loopback).use { it.localPort }
        val hexes = expected.getJSONArray("aircraft").let { a -> (0 until a.length()).map { a.getJSONObject(it).getString("hex") } }
        val server = ProcessBuilder(listOf(javaExe, fakeMlat.path, "$mlatPort", summary.path, "120") + hexes)
            .redirectErrorStream(true).redirectOutput(File(tmp.root, "fake-mlat.log")).start()
        var pi: Process? = null
        try {
            Thread.sleep(3_000) // single-file java compiles before it listens
            val (p, piPort) = startStandInPi()
            pi = p
            engine.start(FeederEngine.TestRun(null, location(), feedTo = "127.0.0.1,${sink.localPort}",
                mlatServer = "127.0.0.1" to mlatPort, networkSource = "127.0.0.1,$piPort"))
            awaitStatus(20_000, "reading the other receiver") { it.sourceState == FeedState.CONNECTED }
            assertTrue("the stand-in Pi reached the end of the capture", p.waitFor(60, java.util.concurrent.TimeUnit.SECONDS))
            // The engine carries on without the Pi; stopping it ends the MLAT connection and the stand-in's summary.
            Thread.sleep(2_000)
            engine.stop()
            assertTrue("stand-in finished", server.waitFor(30, java.util.concurrent.TimeUnit.SECONDS))
            val s = JSONObject(summary.readText())
            assertTrue("MLAT input connected: $s", s.getBoolean("input_connected"))
            assertTrue("MLAT forwarded the other receiver's aircraft: $s", s.getJSONArray("seen").length() > 0)
            assertTrue("timestamped sync messages sent: $s", s.getInt("syncs") > 100)
            assertFalse("our readsb was refused", paths.logFile.readText().contains("isn't this app's readsb"))
        } finally {
            pi?.destroyForcibly()
            server.destroyForcibly()
        }
    }

    /**
     * A second readsb.exe playing a Raspberry Pi: it decodes the capture at real-time speed and
     * serves its Beast output on 127.0.0.1, as dump1090-fa or readsb on a Pi serve port 30005.
     * Returned once it's listening, since readsb waits a while before trying a connection again.
     */
    private fun startStandInPi(): Pair<Process, Int> {
        val port = ServerSocket(0, 1, loopback).use { it.localPort }
        val dir = tmp.newFolder("pi")
        val pi = ProcessBuilder(exe!!.path, "--device-type", "ifile", "--ifile", iq.path, "--iformat", "UC8", "--throttle",
            "--quiet", "--db-file", "none", "--net", "--net-bind-address", "127.0.0.1", "--net-bo-port", "$port",
            "--net-ro-port", "0", "--net-ri-port", "0", "--net-bi-port", "0", "--net-sbs-port", "0")
            .directory(dir).redirectErrorStream(true).redirectOutput(File(dir, "pi.log")).start()
        val deadline = System.currentTimeMillis() + 10_000
        while (runCatching { Socket(loopback, port).close() }.isFailure) {
            if (System.currentTimeMillis() > deadline) {
                pi.destroyForcibly()
                throw AssertionError("the stand-in Pi isn't listening")
            }
            Thread.sleep(100)
        }
        return pi to port
    }

    @Test(expected = IllegalArgumentException::class)
    fun aTestSourceMustBeLocal() {
        FeederEngine.TestRun(null, location(), networkSource = "192.168.1.50,30005")
    }

    @Test(expected = IllegalArgumentException::class)
    fun testStatsMustBeLocal() {
        FeederEngine.TestRun(iq, location(), statsUrl = "https://adsbexchange.com/api/receive/")
    }

    @Test
    fun stopsReadsbCleanly() {
        engine.start(FeederEngine.TestRun(iq, location()))
        awaitStatus(15_000, "running") { it.state == State.RUNNING }
        Thread.sleep(2_000)
        engine.stop()
        val s = engine.status.value
        assertEquals(State.STOPPED, s.state)
        assertEquals(Reason.USER_STOPPED, s.reason)
        assertEquals("readsb's exit code after closing its stdin", 0, s.exitCode)
        assertTrue(paths.logFile.readText().contains("Caught SIGTERM"))
    }
}
