package com.adsbexchange.feeder.service

import com.adsbexchange.feeder.data.FeederPaths
import com.adsbexchange.feeder.data.FeederSettings
import com.adsbexchange.feeder.data.FeederStatus
import com.adsbexchange.feeder.data.FeederStatus.Reason
import com.adsbexchange.feeder.data.FeederStatus.State
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/**
 * The engine with more than one RTL-SDR plugged in (issue #42): which one readsb is started on,
 * that it keeps to it, and that a stick chosen in Settings is the only one used. No sticks and no
 * readsb here: a stand-in for the stick check, and Windows' cmd.exe for readsb (it ignores readsb's
 * arguments and stays up on the stdin the engine keeps open), as in [FeederEngineSdrTest].
 */
class FeederEngineStickTest {
    @get:Rule val tmp = TemporaryFolder()

    private lateinit var paths: FeederPaths
    private lateinit var engine: FeederEngine
    @Volatile private var scan = SdrScan(emptyList())
    private val starts = AtomicInteger()
    private val installedFor = CopyOnWriteArrayList<String>()
    private val power = object : PowerConditions {
        override fun onBattery() = false
        override fun metered() = false
    }
    private val cmd = File(System.getenv("SystemRoot"), "System32\\cmd.exe")

    private fun stick(serial: String?, winusb: Boolean = true, name: String = "Generic RTL2832U OEM") =
        SdrStick("0bda", "2838", name, "Bulk-In, Interface (Interface 0)", if (winusb) "WinUSB" else "RTL2832UBDA", winusb, serial)

    private val feeder = stick("00001090")
    private val other = stick("00000978", name = "RTL-SDR Blog V4")

    @Before
    fun setUp() {
        paths = FeederPaths(tmp.newFolder("app"))
        // Belt and braces: nothing here may reach ADS-B Exchange.
        FeederSettings.update(paths) { it.copy(feedAdsbx = false) }
        engine = newEngine(cmd)
    }

    private fun newEngine(readsb: File) = FeederEngine(
        paths,
        findReadsb = { starts.incrementAndGet(); readsb },
        sdrProbe = { scan },
        installDriver = { serial -> installedFor += serial ?: "every stick"; SdrDriver.Outcome.FAILED },
        autoSetUpDriver = false,
        conditions = power,
    )

    @After
    fun tearDown() = engine.shutdown()

    private fun awaitStatus(what: String, test: (FeederStatus) -> Boolean): FeederStatus {
        val deadline = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < deadline) {
            engine.status.value.let { if (test(it)) return it }
            Thread.sleep(50)
        }
        throw AssertionError("timed out waiting for $what; status ${engine.status.value}; log:\n${paths.logFile.readText()}")
    }

    private fun awaitStarts(n: Int) {
        val deadline = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < deadline && starts.get() < n) Thread.sleep(50)
        assertEquals("readsb starts", n, starts.get())
        awaitStatus("running") { it.state == State.RUNNING }
    }

    /** readsb's command line, the last time it was started. */
    private fun startLine() = paths.logFile.readLines().last { "starting readsb:" in it }

    /** What readsb logs when it opens the stick. */
    private fun readsbOpens(serial: String) =
        paths.logFile.appendText("rtlsdr: using device #0: Generic RTL2832U OEM (Realtek, RTL2838UHIDIR, SN $serial)\n")

    /** A change to settings.json that the engine sees: its time must differ from the one it read. */
    private fun save(change: (FeederSettings) -> FeederSettings) {
        Thread.sleep(1_100)
        FeederSettings.update(paths, change)
    }

    @Test
    fun oneStickIsStartedAsBefore() {
        scan = SdrScan(listOf(feeder))
        engine.start()
        awaitStarts(1)
        assertFalse(startLine(), startLine().contains("--device=") || startLine().contains("--device "))
    }

    @Test
    fun aSecondStickPluggedInLaterDoesNotTakeOver() {
        scan = SdrScan(listOf(feeder))
        engine.start()
        awaitStarts(1)
        // readsb says which stick it opened; the feeder remembers it.
        readsbOpens("00001090")
        assertEquals("00001090", awaitStatus("the stick's serial") { it.stickSerial != null }.stickSerial)
        val deadline = System.currentTimeMillis() + 5_000
        while (System.currentTimeMillis() < deadline && FeederSettings.load(paths).lastStickSerial == null) Thread.sleep(50)
        assertEquals("00001090", FeederSettings.load(paths).lastStickSerial)
        assertEquals("remembering it doesn't restart readsb", 1, starts.get())

        // A second stick, for something else, which Windows now lists first. readsb starts again
        // (here for a new gain; a restart of the PC would do the same).
        scan = SdrScan(listOf(other, feeder))
        save { it.copy(gain = "38.6") }
        awaitStarts(2)
        assertTrue(startLine(), startLine().contains("--device-type rtlsdr --device=00001090 "))
    }

    @Test
    fun theStickChosenInSettingsIsWaitedFor() {
        FeederSettings.update(paths) { it.copy(stickSerial = "00001090") }
        // Only the other stick is plugged in: it isn't taken.
        scan = SdrScan(listOf(other))
        engine.start()
        val waiting = awaitStatus("waiting for the chosen stick") { it.reason == Reason.CHOSEN_STICK_MISSING }
        assertEquals(State.STARTING, waiting.state)
        assertEquals("00001090", waiting.stickSerial)
        assertEquals(listOf(FeederStatus.OtherStick("RTL-SDR Blog V4", "00000978")), waiting.otherSticks)
        Thread.sleep(4_000) // past the next checks
        assertEquals(0, starts.get())
        assertTrue(paths.logFile.readText().contains("the RTL-SDR chosen in Settings (serial 00001090) isn't plugged in"))
        assertEquals("the driver isn't set up for a stick that isn't the chosen one", emptyList<String>(), installedFor.toList())

        scan = SdrScan(listOf(other, feeder))
        awaitStarts(1)
        assertTrue(startLine(), startLine().contains("--device=00001090 "))
    }

    /** "Use this one" on the Overview: another stick plugged in while waiting for the chosen one. */
    @Test
    fun theOtherStickCanBeUsedInstead() {
        FeederSettings.update(paths) { it.copy(stickSerial = "00001090") }
        engine.start()
        assertEquals(emptyList<FeederStatus.OtherStick>(),
            awaitStatus("waiting for the chosen stick") { it.reason == Reason.CHOSEN_STICK_MISSING }.otherSticks)
        scan = SdrScan(listOf(other))
        awaitStatus("the other one noticed") { it.otherSticks.singleOrNull()?.serial == "00000978" }
        assertTrue(paths.logFile.readText().contains("plugged in instead: RTL-SDR Blog V4 (serial 00000978)"))

        FeederSettings.update(paths) { it.copy(stickSerial = "00000978") }
        engine.start()
        awaitStarts(1)
        assertTrue(startLine(), startLine().contains("--device=00000978 "))
        assertEquals("no longer waiting", emptyList<FeederStatus.OtherStick>(), engine.status.value.otherSticks)
    }

    @Test
    fun choosingAStickRestartsReadsbOnIt() {
        scan = SdrScan(listOf(feeder, other))
        engine.start()
        awaitStarts(1)
        assertTrue("automatic takes the first", startLine().contains("--device=00001090 "))

        save { it.copy(stickSerial = "00000978") }
        awaitStarts(2)
        assertTrue(startLine(), startLine().contains("--device=00000978 "))
        assertTrue(paths.logFile.readText().contains("RTL-SDR changed to serial 00000978; restarting readsb"))

        // Back to automatic: the one used last, which readsb hasn't named here, so the first again.
        save { it.copy(stickSerial = null) }
        awaitStarts(3)
        assertTrue(paths.logFile.readText().contains("RTL-SDR changed to automatic; restarting readsb"))
        Thread.sleep(3_000)
        assertEquals("and no more restarts", 3, starts.get())
    }

    @Test
    fun unpluggingTheChosenStickAlertsAndWaitsWithAnotherStillPluggedIn() {
        engine.shutdown()
        // readsb exits when its stick goes: where.exe rejects readsb's arguments and exits at once.
        engine = newEngine(File(System.getenv("SystemRoot"), "System32\\where.exe"))
        val events = CopyOnWriteArrayList<FeederEngine.Event>()
        val scope = CoroutineScope(Dispatchers.Default)
        scope.launch { engine.events.collect { events += it } }
        Thread.sleep(300) // subscribed before anything can be emitted
        try {
            FeederSettings.update(paths) { it.copy(stickSerial = "00001090") }
            scan = SdrScan(listOf(feeder, other))
            engine.start()
            awaitStatus("running") { it.state == State.RUNNING }
            scan = SdrScan(listOf(other)) // the chosen one pulled out
            val waiting = awaitStatus("waiting for the chosen stick") { it.reason == Reason.CHOSEN_STICK_MISSING }
            assertEquals("00001090", waiting.stickSerial)
            assertEquals(listOf<FeederEngine.Event>(FeederEngine.Event.StickUnplugged), events.toList())
            assertTrue(paths.logFile.readText().contains("the RTL-SDR was unplugged"))
            val startsThen = starts.get()
            Thread.sleep(4_000)
            assertEquals("the other stick isn't tried", startsThen, starts.get())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun theDriverIsSetUpForTheChosenStickOnly() {
        // The chosen stick still has Windows' TV driver; the other one is somebody else's business.
        FeederSettings.update(paths) { it.copy(stickSerial = "00001090") }
        scan = SdrScan(listOf(other, feeder.copy(driver = "RTL2832UBDA", winusb = false)))
        engine.start()
        val waiting = awaitStatus("needs its driver") { it.reason == Reason.NEEDS_DRIVER }
        assertEquals("RTL2832UBDA", waiting.stickDriver)
        engine.setUpDriver()
        val deadline = System.currentTimeMillis() + 5_000
        while (System.currentTimeMillis() < deadline && installedFor.isEmpty()) Thread.sleep(50)
        assertEquals(listOf("00001090"), installedFor.toList())
        assertEquals(0, starts.get())
    }

    @Test
    fun withoutAChoiceTheDriverSetupIsForEveryStick() {
        scan = SdrScan(listOf(feeder.copy(driver = null, winusb = false)))
        engine.start()
        awaitStatus("needs its driver") { it.reason == Reason.NEEDS_DRIVER }
        engine.setUpDriver()
        val deadline = System.currentTimeMillis() + 5_000
        while (System.currentTimeMillis() < deadline && installedFor.isEmpty()) Thread.sleep(50)
        assertEquals(listOf("every stick"), installedFor.toList())
    }

    @Test
    fun aSavedChoiceThatIsNotASerialNumberIsIgnored() {
        // settings.json edited by hand, or by something else: never onto a command line.
        FeederSettings.update(paths) { it.copy(stickSerial = "1090\" --net-bind-address 0.0.0.0 \"") }
        scan = SdrScan(listOf(feeder, other))
        engine.start()
        awaitStarts(1)
        assertFalse(startLine(), startLine().contains("0.0.0.0"))
        assertTrue("as automatic", startLine().contains("--device=00001090 "))
        assertNull(engine.status.value.reason.takeIf { it == Reason.CHOSEN_STICK_MISSING })
    }
}
