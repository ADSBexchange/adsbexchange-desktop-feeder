package com.adsbexchange.feeder.ui

import com.adsbexchange.feeder.service.SdrStick
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Settings > Receiver's stick chooser: what it offers and how it names the sticks. */
class StickTextTest {
    private fun stick(serial: String?, winusb: Boolean = true, name: String = "Generic RTL2832U OEM") =
        SdrStick("0bda", "2838", name, "Bulk-In, Interface (Interface 0)", if (winusb) "WinUSB" else "RTL2832UBDA", winusb, serial)

    private val feeder = stick("00001090")
    private val other = stick("00000978", name = "RTL-SDR Blog V4")

    @Test
    fun offersAutomaticAndEachStickThatCanBeToldApart() {
        assertEquals(listOf(null, "00001090", "00000978"), stickOptions(null, listOf(feeder, other)))
        // One entry for two sticks with the same serial; none for a stick without one, or with a bare small number.
        assertEquals(listOf(null, "00000001", "00001090"),
            stickOptions(null, listOf(stick("00000001"), stick("00000001"), stick(null), stick("1"), feeder)))
        // The saved choice stays in the list while its stick isn't plugged in, and isn't listed twice when it is.
        assertEquals(listOf(null, "00000978", "00001090"), stickOptions("00001090", listOf(other)))
        assertEquals(listOf(null, "00001090", "00000978"), stickOptions("00001090", listOf(feeder, other)))
    }

    @Test
    fun namesEachStickAndItsState() {
        val sticks = listOf(feeder, other.copy(driver = "RTL2832UBDA", winusb = false))
        assertEquals("Automatic (the one used last)", stickLabel(null, sticks, inUse = "00001090"))
        assertEquals("Generic RTL2832U OEM, serial 00001090 (in use)", stickLabel("00001090", sticks, inUse = "00001090"))
        assertEquals("Generic RTL2832U OEM, serial 00001090", stickLabel("00001090", sticks, inUse = null))
        assertEquals("RTL-SDR Blog V4, serial 00000978 (needs its driver)", stickLabel("00000978", sticks, inUse = "00001090"))
        assertEquals("RTL-SDR, serial 77777777 (not plugged in)", stickLabel("77777777", sticks, inUse = "00001090"))
    }

    @Test
    fun saysWhatItCannotDo() {
        assertEquals(emptyList<String>(), stickNotes(listOf(feeder, other)))
        val alike = stickNotes(listOf(stick("00000001"), stick("00000001")))
        assertEquals(1, alike.size)
        assertTrue(alike[0], alike[0].contains("serial number 00000001") && alike[0].contains("can't tell them apart"))
        val unlisted = stickNotes(listOf(feeder, stick(null), stick("2")))
        assertEquals(1, unlisted.size)
        assertTrue(unlisted[0], unlisted[0].startsWith("2 sticks aren't listed"))
        assertTrue(stickNotes(listOf(feeder, stick(null)))[0].startsWith("One stick isn't listed"))
    }
}
