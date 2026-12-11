package com.adsbexchange.feeder.data

import com.adsbexchange.feeder.service.PowerConditions
import com.adsbexchange.feeder.service.PowerConditions.NetworkConnection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.Inet4Address
import java.net.InetAddress

/** Settings > Sharing: off as installed, and what decides who may read while it's on. */
class SharingTest {
    @get:Rule val tmp = TemporaryFolder()
    private val paths by lazy { FeederPaths(tmp.newFolder("app")) }

    private fun ip(text: String) = InetAddress.getByName(text)
    private fun lan(text: String, prefix: Int) = Lan(ip(text) as Inet4Address, prefix)

    @Test
    fun sharingIsOffAsInstalledAndTheSwitchIsSaved() {
        assertFalse(FeederSettings.load(paths).shareOnNetwork)
        FeederSettings.update(paths) { it.copy(shareOnNetwork = true) }
        assertTrue(FeederSettings.load(paths).shareOnNetwork)
        FeederSettings.update(paths) { it.copy(shareOnNetwork = false) }
        assertFalse(FeederSettings.load(paths).shareOnNetwork)
    }

    @Test
    fun readsbStaysOnLoopbackWithSharingOn() {
        // The app copies the data out itself (BeastRelay); readsb is never opened to the network.
        val args = FeederSettings.load(paths).copy(shareOnNetwork = true)
            .readsbArgs(FeederPaths(File("files")), gpsdPort = 1, feedTo = null)
        assertEquals(args.toString(), "127.0.0.1", args[args.indexOf("--net-bind-address") + 1])
        assertEquals(args.toString(), 1, args.count { it == "--net-bind-address" })
        assertFalse(args.toString(), args.any { it.contains("0.0.0.0") })
    }

    @Test
    fun aDeviceOnTheSameNetworkMayConnect() {
        val home = lan("192.168.0.199", 24)
        assertTrue(home.contains(ip("192.168.0.23")))
        assertTrue(home.contains(ip("192.168.0.199")))
        assertTrue(lan("10.1.2.3", 8).contains(ip("10.200.0.1")))
        assertTrue(lan("172.16.5.9", 20).contains(ip("172.16.15.254")))
    }

    @Test
    fun aDeviceFromAnywhereElseMayNot() {
        val home = lan("192.168.0.199", 24)
        assertFalse(home.contains(ip("192.168.1.23")))
        assertFalse(home.contains(ip("8.8.8.8")))
        assertFalse(home.contains(ip("127.0.0.1")))
        assertFalse(lan("172.16.5.9", 20).contains(ip("172.16.16.1")))
        // IPv6 isn't shared at all.
        assertFalse(home.contains(ip("fe80::1")))
        assertFalse(home.contains(ip("::1")))
        // One address only, and a prefix that makes no sense matches nothing.
        assertTrue(lan("192.168.0.199", 32).contains(ip("192.168.0.199")))
        assertFalse(lan("192.168.0.199", 32).contains(ip("192.168.0.198")))
        assertFalse(lan("192.168.0.199", 0).contains(ip("192.168.0.199")))
        assertFalse(lan("192.168.0.199", 33).contains(ip("192.168.0.199")))
    }

    private val publicNet = PowerConditions.CATEGORY_PUBLIC
    private val privateNet = PowerConditions.CATEGORY_PRIVATE
    private val domainNet = PowerConditions.CATEGORY_DOMAIN

    private val wifi = "{11111111-2222-3333-4444-555555555555}"
    private val vpn = "{AAAAAAAA-BBBB-CCCC-DDDD-EEEEEEEEEEEE}"

    @Test
    fun aPrivateNetworkIsOneWindowsHasSetToPrivate() {
        assertTrue(PowerConditions.isPrivate(listOf(NetworkConnection(wifi, privateNet)), wifi))
        // A new network is Public until the user says otherwise; a domain network is an employer's.
        assertFalse(PowerConditions.isPrivate(listOf(NetworkConnection(wifi, publicNet)), wifi))
        assertFalse(PowerConditions.isPrivate(listOf(NetworkConnection(wifi, domainNet)), wifi))
        // Windows couldn't say, or the PC is on no network.
        assertFalse(PowerConditions.isPrivate(emptyList(), wifi))
        // However the two write the adapter's ID.
        assertTrue(PowerConditions.isPrivate(listOf(NetworkConnection(vpn.lowercase(), privateNet)), vpn))
    }

    @Test
    fun theNetworkSharingListensOnDecides() {
        // The address is a VPN's (a full tunnel takes the default route), which Windows has as
        // Public, beside home Wi-Fi set to Private: sharing would listen on the VPN. Not private.
        val both = listOf(NetworkConnection(wifi, privateNet), NetworkConnection(vpn, publicNet))
        assertFalse(PowerConditions.isPrivate(both, vpn))
        // The same PC with the address on the Wi-Fi: private, whatever the VPN's network is.
        assertTrue(PowerConditions.isPrivate(both, wifi))
        // A virtual switch (WSL, Hyper-V) that Windows calls Public doesn't count against home Wi-Fi.
        assertTrue(PowerConditions.isPrivate(listOf(NetworkConnection(vpn, publicNet), NetworkConnection(wifi, privateNet)), wifi))
        // An adapter Windows lists no network for: can't say, so no.
        assertFalse(PowerConditions.isPrivate(listOf(NetworkConnection(wifi, privateNet)), vpn))
        // An adapter on two networks at once: both must be private.
        assertFalse(PowerConditions.isPrivate(listOf(NetworkConnection(wifi, privateNet), NetworkConnection(wifi, publicNet)), wifi))
    }

    @Test
    fun windowsAnswersAboutItsNetworksWithoutFailing() {
        // Whatever this PC is on: the calls into Windows' Network List Manager come back with
        // categories it defines, or with "can't say"; and the address found is a private-range one.
        val connections = PowerConditions.Windows.networkConnections()
        connections?.forEach { c ->
            assertTrue("category ${c.category}", c.category in listOf(publicNet, privateNet, domainNet))
            assertTrue("adapter ${c.adapter}", Regex("\\{[0-9A-Fa-f-]{36}\\}").matches(c.adapter))
        }
        Lan.find()?.let { found ->
            // The adapter with that address is one Windows lists a network connection for, and the
            // answer about it is that connection's.
            val adapter = PowerConditions.Windows.adapterOf(found.address)
            assertNotNull("adapter of the network address", adapter)
            if (connections != null) {
                assertTrue("$adapter among the connections", connections.any { it.adapter.equals(adapter, ignoreCase = true) })
                assertEquals(PowerConditions.isPrivate(connections, adapter!!), PowerConditions.Windows.privateNetwork(found))
            }
            assertTrue(found.toString(), found.address.isSiteLocalAddress)
            assertTrue(found.toString(), found.prefixLength in 8..32)
            assertTrue(found.toString(), found.contains(found.address))
        }
    }
}
