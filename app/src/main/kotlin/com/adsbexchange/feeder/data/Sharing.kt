package com.adsbexchange.feeder.data

import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface

/**
 * Settings > Sharing's "Let other devices on my network read it too": whether the app is sharing
 * what the receiver hears with the network, or why not. With the setting off (as installed)
 * nothing listens on the network: readsb's Beast output only answers on 127.0.0.1.
 *
 * Beast has no password, so anyone who can connect can read. It's therefore shared only while
 * Windows has the network set to Private (not on a café's or an airport's Wi-Fi), only with
 * addresses on that network, and one way: see [com.adsbexchange.feeder.service.BeastRelay].
 */
enum class Sharing {
    /** Other devices can connect; see [ShareStatus.address]. */
    ON,
    /** Windows has the network set to Public (its choice for a new network), or it's a domain's. */
    NOT_PRIVATE,
    /** This PC has no address on a home or office network. */
    NO_NETWORK,
    /** Another program on this PC has the port. */
    PORT_IN_USE,
}

/** [FeederStatus.share]: the state, and while it's [Sharing.ON] where devices connect and how many are. */
data class ShareStatus(
    val state: Sharing,
    /** This PC's address on the network, for the user to type into the other device; null unless ON. */
    val address: String? = null,
    val port: Int = FeederSettings.SHARE_PORT,
    val clients: Int = 0,
)

/** This PC's address on its network, and how many leading bits of an address say "this network". */
data class Lan(val address: Inet4Address, val prefixLength: Int) {
    /** [peer] is on this network. */
    fun contains(peer: InetAddress): Boolean {
        if (peer !is Inet4Address || prefixLength !in 1..32) return false
        val mask = -1 shl (32 - prefixLength)
        return (bits(peer) and mask) == (bits(address) and mask)
    }

    companion object {
        private fun bits(a: Inet4Address): Int = a.address.fold(0) { acc, b -> (acc shl 8) or (b.toInt() and 0xff) }

        /**
         * The address Windows would send from to reach the internet, if that's a private-range one
         * (10.x, 172.16-31.x, 192.168.x: a home or office network behind a router); null otherwise,
         * so a PC with a public address, or on a VPN's or a carrier's range, never shares.
         *
         * Asked with a UDP socket "connected" to a documentation address (192.0.2.1, RFC 5737):
         * that picks the route and sends nothing.
         */
        fun find(): Lan? = runCatching {
            val local = DatagramSocket().use { s ->
                s.connect(InetAddress.getByAddress(byteArrayOf(192.toByte(), 0, 2, 1)), 9)
                s.localAddress as? Inet4Address
            } ?: return@runCatching null
            if (!local.isSiteLocalAddress) return@runCatching null
            val prefix = NetworkInterface.getByInetAddress(local)?.interfaceAddresses
                ?.firstOrNull { it.address == local }?.networkPrefixLength?.toInt() ?: return@runCatching null
            // A network larger than 10.0.0.0/8 isn't a home or office one.
            if (prefix in 8..32) Lan(local, prefix) else null
        }.getOrNull()
    }
}
