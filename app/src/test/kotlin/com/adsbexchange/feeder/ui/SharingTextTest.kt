package com.adsbexchange.feeder.ui

import com.adsbexchange.feeder.data.ShareStatus
import com.adsbexchange.feeder.data.Sharing
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Settings > Sharing's status line: where to connect while it's shared, and why when it isn't. */
class SharingTextTest {
    @Test
    fun whileSharingItSaysWhereToConnectAndWhoIs() {
        val line = sharingLine(ShareStatus(Sharing.ON, address = "192.168.1.20", port = 30005, clients = 2), running = true)
        assertEquals("Sharing: connect the other device to 192.168.1.20, port 30005. 2 devices connected.", line)
        assertTrue(sharingLine(ShareStatus(Sharing.ON, "192.168.1.20", clients = 1), true).endsWith("1 device connected."))
        assertTrue(sharingLine(ShareStatus(Sharing.ON, "192.168.1.20"), true).endsWith("No devices connected."))
    }

    @Test
    fun whenItIsNotSharedItSaysWhy() {
        // The usual one: Windows has every network as Public until told otherwise.
        val public = sharingLine(ShareStatus(Sharing.NOT_PRIVATE), running = true)
        assertTrue(public, public.startsWith("Not sharing") && public.contains("Public") && public.contains("Network profile type"))
        assertTrue(sharingLine(ShareStatus(Sharing.NO_NETWORK), true).startsWith("Not sharing"))
        val port = sharingLine(ShareStatus(Sharing.PORT_IN_USE), true)
        assertTrue(port, port.startsWith("Not sharing") && port.contains("port 30005"))
    }

    @Test
    fun beforeTheEngineHasSaid() {
        assertEquals("Starting…", sharingLine(null, running = true))
        assertEquals("Sharing starts when the receiver is running.", sharingLine(null, running = false))
    }
}
