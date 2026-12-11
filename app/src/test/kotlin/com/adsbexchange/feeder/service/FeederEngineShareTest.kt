package com.adsbexchange.feeder.service

import com.adsbexchange.feeder.data.FeederPaths
import com.adsbexchange.feeder.data.FeederSettings
import com.adsbexchange.feeder.data.FeederStatus
import com.adsbexchange.feeder.data.FeederStatus.State
import com.adsbexchange.feeder.data.Lan
import com.adsbexchange.feeder.data.Sharing
import com.adsbexchange.feeder.data.StationLocation
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Settings > Sharing end to end, with the real readsb.exe on the synthetic capture (as
 * [FeederEngineTest]): nothing listens until it's turned on, a device then reads readsb's Beast
 * output through the engine's [BeastRelay], and it stops when the network is no longer private.
 *
 * All on loopback: 127.0.0.2 plays the PC's network address, so nothing listens on a real network.
 * Skipped unless native/build/readsb.exe and tools/testdata/spike.iq exist.
 */
class FeederEngineShareTest {
    @get:Rule val tmp = TemporaryFolder()

    private val exe = System.getProperty("feeder.readsb")?.let(::File)
    private val testData = System.getProperty("feeder.testdata")?.let(::File)
    private val iq get() = File(testData, "spike.iq")
    private val networkAddress = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 2)) as Inet4Address
    private val isPrivate = AtomicBoolean(true)
    private val conditions = object : PowerConditions {
        override fun onBattery() = false
        override fun metered() = false
        override fun privateNetwork(lan: Lan) = isPrivate.get()
        override fun lan() = Lan(networkAddress, 8)
    }

    private lateinit var paths: FeederPaths
    private lateinit var engine: FeederEngine
    private var sharePort = 0

    @Before
    fun setUp() {
        assumeTrue("readsb.exe not built (tools/build-native.ps1)", exe?.isFile == true)
        assumeTrue("no capture (tools/spike-test.ps1 makes it)", iq.isFile)
        paths = FeederPaths(tmp.newFolder("app"))
        // A port that's free on the stand-in network address, known before the run so that "nothing
        // listens there" can be checked.
        sharePort = ServerSocket(0, 1, networkAddress).use { it.localPort }
        engine = FeederEngine(paths, findReadsb = { exe }, conditions = conditions, sharePort = sharePort, shareCheckMs = 0)
    }

    @After
    fun tearDown() {
        if (::engine.isInitialized) engine.shutdown()
    }

    private fun start() {
        val rx = JSONObject(File(testData, "expected.json").readText()).getJSONObject("receiver")
        engine.start(FeederEngine.TestRun(iq,
            StationLocation(rx.getDouble("lat"), rx.getDouble("lon"), null, null, 0, StationLocation.Source.MANUAL)))
    }

    private fun awaitStatus(timeoutMs: Long, what: String, test: (FeederStatus) -> Boolean): FeederStatus {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            val s = engine.status.value
            if (test(s)) return s
            Thread.sleep(100)
        }
        throw AssertionError("timed out waiting for $what; status ${engine.status.value}; log:\n${paths.logFile.readText()}")
    }

    /** Whether anything listens on the stand-in network address: if so, the port can't be had. */
    private fun listening(): Boolean = try {
        ServerSocket(sharePort, 1, networkAddress).close()
        false
    } catch (_: IOException) {
        true
    }

    @Test
    fun nothingListensOnTheNetworkAsInstalled() {
        start()
        awaitStatus(20_000, "running") { it.state == State.RUNNING }
        // Past a few of the engine's checks (every 2 s), with the network private and all.
        Thread.sleep(5_000)
        assertEquals(State.RUNNING, engine.status.value.state)
        assertNull(engine.status.value.share)
        assertTrue("something listens with sharing off", !listening())
        assertTrue(paths.logFile.readText(), !paths.logFile.readText().contains("sharing:"))
    }

    @Test
    fun sharesWhileTheNetworkIsPrivateAndStopsWhenItIsNot() {
        FeederSettings.update(paths) { it.copy(shareOnNetwork = true) }
        start()
        val on = awaitStatus(20_000, "sharing") { it.share?.state == Sharing.ON }.share!!
        assertEquals("127.0.0.2", on.address)
        assertEquals(sharePort, on.port)

        // A device on the network reads readsb's Beast output: frames starting with 0x1a.
        val device = Socket()
        device.connect(InetSocketAddress(networkAddress, sharePort), 5_000)
        device.soTimeout = 10_000
        val first = device.getInputStream().readNBytes(64)
        assertEquals(64, first.size)
        assertEquals(0x1a, first[0].toInt())
        awaitStatus(5_000, "the device to be counted") { it.share?.clients == 1 }

        // The laptop moves to a network Windows doesn't have as Private: the device is dropped and
        // nothing listens any more, without readsb restarting.
        val startedMs = engine.status.value.startedMs
        isPrivate.set(false)
        awaitStatus(5_000, "sharing to stop") { it.share?.state == Sharing.NOT_PRIVATE }
        assertNull(engine.status.value.share!!.address)
        device.soTimeout = 5_000
        val deadline = System.currentTimeMillis() + 3_000
        val buffer = ByteArray(4096)
        val dropped = try {
            // What was already on its way may still arrive, but one still being sent data is connected.
            var open = false
            while (!open && device.getInputStream().read(buffer) >= 0) open = System.currentTimeMillis() > deadline
            !open
        } catch (_: SocketTimeoutException) {
            false
        } catch (_: IOException) {
            true
        }
        assertTrue("the device is still connected", dropped)
        device.close()
        assertTrue("still listening on a network that isn't private", !listening())
        assertEquals(State.RUNNING, engine.status.value.state)
        assertEquals(startedMs, engine.status.value.startedMs)

        // Turned off in Settings: gone from the status too.
        isPrivate.set(true)
        awaitStatus(5_000, "sharing again") { it.share?.state == Sharing.ON }
        FeederSettings.update(paths) { it.copy(shareOnNetwork = false) }
        awaitStatus(5_000, "sharing off") { it.share == null }
        assertTrue("still listening with sharing turned off", !listening())
    }
}
