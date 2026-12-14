package com.adsbexchange.feeder.service

import com.adsbexchange.feeder.data.FeederPaths
import com.adsbexchange.feeder.data.FeederSettings
import com.adsbexchange.feeder.data.FeederStatus.Reason
import com.adsbexchange.feeder.service.StickChoice.Pick
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** Which RTL-SDR the feeder uses when more than one is plugged in (issue #42). */
class StickChoiceTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun stick(serial: String?, winusb: Boolean = true, name: String = "Generic RTL2832U OEM") =
        SdrStick("0bda", "2838", name, "Bulk-In, Interface (Interface 0)", if (winusb) "WinUSB" else "RTL2832UBDA", winusb, serial)

    private val feeder = stick("00001090")
    private val other = stick("00000978", name = "RTL-SDR Blog V4")

    private fun pick(vararg sticks: SdrStick, chosen: String? = null, lastUsed: String? = null) =
        StickChoice.pick(SdrScan(sticks.toList()), chosen, lastUsed)

    @Test
    fun oneStickIsPlugAndPlay() {
        // readsb is told nothing, as before: whatever was used last, and with or without a serial.
        assertEquals(Pick.Use(feeder, null), pick(feeder))
        assertEquals(Pick.Use(feeder, null), pick(feeder, lastUsed = "00000978"))
        val plain = stick(null)
        assertEquals(Pick.Use(plain, null), pick(plain))
    }

    @Test
    fun noStickOrNoDriverWaits() {
        assertEquals(Pick.Wait(Reason.NO_SDR, null), pick())
        val tv = stick("00000001", winusb = false)
        assertEquals(Pick.Wait(Reason.NEEDS_DRIVER, tv), pick(tv))
    }

    @Test
    fun withASecondStickItKeepsToTheOneUsedLast() {
        // Whichever order Windows lists them in.
        assertEquals(Pick.Use(feeder, "00001090"), pick(other, feeder, lastUsed = "00001090"))
        assertEquals(Pick.Use(feeder, "00001090"), pick(feeder, other, lastUsed = "00001090"))
        // Windows lists serial numbers in upper case; readsb logged the stick's own.
        val named = stick("STX:1090:0")
        assertEquals(Pick.Use(named, "STX:1090:0"), pick(other, named, lastUsed = "stx:1090:0"))
    }

    @Test
    fun withNothingToGoOnItTakesTheFirstAndSaysWhich() {
        assertEquals(Pick.Use(other, "00000978"), pick(other, feeder))
        // The one used last isn't plugged in: what's there is used.
        assertEquals(Pick.Use(other, "00000978"), pick(other, feeder, lastUsed = "77777777"))
    }

    @Test
    fun aStickWithoutItsDriverIsNotTaken() {
        // readsb's "device 0" could be the TV stick, which it can't open: it's told which one.
        val tv = stick("00000001", winusb = false)
        assertEquals(Pick.Use(feeder, "00001090"), pick(tv, feeder))
        // Even if the TV stick was the one used last (before its driver was changed back).
        assertEquals(Pick.Use(feeder, "00001090"), pick(tv, feeder, lastUsed = "00000001"))
    }

    @Test
    fun sticksWithTheSameSerialCannotBeToldApart() {
        val a = stick("00000001")
        val b = stick("00000001", name = "RTL-SDR Blog V4")
        // readsb takes the first, as it always did.
        assertEquals(Pick.Use(a, null), pick(a, b, lastUsed = "00000001"))
        assertEquals(setOf("00000001"), StickChoice.sharedSerials(listOf(a, b, feeder)))
        assertEquals(emptySet<String>(), StickChoice.sharedSerials(listOf(feeder, other, stick(null), stick(null))))
        // A third one with a serial of its own still can be.
        assertEquals(Pick.Use(feeder, "00001090"), pick(a, b, feeder, lastUsed = "00001090"))
    }

    @Test
    fun theStickChosenInSettingsIsTheOnlyOneUsed() {
        assertEquals(Pick.Use(other, "00000978"), pick(feeder, other, chosen = "00000978", lastUsed = "00001090"))
        // Also with nothing else plugged in.
        assertEquals(Pick.Use(other, "00000978"), pick(other, chosen = "00000978"))
        // Not plugged in: wait for it, whatever else is there.
        assertEquals(Pick.Wait(Reason.CHOSEN_STICK_MISSING, null), pick(feeder, chosen = "00000978"))
        assertEquals(Pick.Wait(Reason.CHOSEN_STICK_MISSING, null), pick(chosen = "00000978"))
        // Plugged in without its driver: that one needs setting up, not another one used.
        val tv = stick("00000978", winusb = false)
        assertEquals(Pick.Wait(Reason.NEEDS_DRIVER, tv), pick(feeder, tv, chosen = "00000978"))
    }

    @Test
    fun whatCountsAsASerialToPickBy() {
        listOf("00000001", "00001000", "1090", "978", "stx:1090:0", "ADSB-1", "a.b_c").forEach {
            assertTrue(it, StickChoice.selectable(it))
        }
        // readsb reads a short plain number as "the nth stick".
        listOf("0", "1", "2", "10", "99").forEach { assertFalse(it, StickChoice.selectable(it)) }
        assertTrue(StickChoice.selectable("00"))
        assertTrue(StickChoice.selectable("100"))
        // Nothing that would need quoting on a command line, or could be read as more than one argument.
        listOf(null, "", " ", "a b", "a\"b", "x --evil", "a&b", "a|b", "a%b", "a;b", "a\\b", "é1090", "a".repeat(65)).forEach {
            assertFalse(it.toString(), StickChoice.selectable(it))
        }
    }

    @Test
    fun readsbSaysWhichStickItOpened() {
        val log = """
            readsb version: 3.16.17 desktopfeeder
            rtlsdr: using device #0: Generic RTL2832U (Realtek, RTL2832U, SN 1090)
            Found Rafael Micro R820T tuner
        """.trimIndent()
        assertEquals("1090", StickChoice.serialUsed(log))
        assertEquals("stx:1090:0", StickChoice.serialUsed("rtlsdr: using device #1: Generic RTL2832U OEM (Realtek, RTL2838UHIDIR, SN stx:1090:0)\r\n"))
        // Not yet, and a stick with no serial number.
        assertNull(StickChoice.serialUsed("readsb starting up.\n"))
        assertNull(StickChoice.serialUsed("rtlsdr: using device #0: Generic RTL2832U (Realtek, RTL2832U, SN )\n"))
    }

    @Test
    fun readsbIsToldTheSerialAsOneArgument() {
        val paths = FeederPaths(tmp.newFolder("app"))
        val files = FeederPaths(File("files"))
        val settings = FeederSettings.load(paths)
        assertFalse(settings.readsbArgs(files, gpsdPort = 1, feedTo = null).any { it.startsWith("--device=") || it == "--device" })
        val args = settings.readsbArgs(files, gpsdPort = 1, feedTo = null, device = "-1090")
        assertTrue(args.toString(), "--device=-1090" in args)
        assertEquals(args.indexOf("rtlsdr") + 1, args.indexOf("--device=-1090"))
        // Not for another receiver on the network: there's no stick.
        assertFalse(settings.readsbArgs(files, 1, null, network = "192.168.1.50,30005", device = "1090").any { it.startsWith("--device=") })
    }

    @Test
    fun theChoiceIsSavedAndAutomaticIsTheDefault() {
        val paths = FeederPaths(tmp.newFolder("app"))
        assertNull(FeederSettings.load(paths).stickSerial)
        assertNull(FeederSettings.load(paths).lastStickSerial)
        FeederSettings.update(paths) { it.copy(stickSerial = "00001090", lastStickSerial = "00000978") }
        assertEquals("00001090", FeederSettings.load(paths).stickSerial)
        assertEquals("00000978", FeederSettings.load(paths).lastStickSerial)
        FeederSettings.update(paths) { it.copy(stickSerial = null) }
        assertNull(FeederSettings.load(paths).stickSerial)
    }
}
