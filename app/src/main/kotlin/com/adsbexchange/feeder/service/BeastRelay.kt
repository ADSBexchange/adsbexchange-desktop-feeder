package com.adsbexchange.feeder.service

import com.adsbexchange.feeder.data.Lan
import com.adsbexchange.feeder.data.describeError
import java.io.Closeable
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/**
 * Sharing what the receiver hears with other devices on the network (Settings > Sharing; off as
 * installed): a one-way copy of readsb's Beast output.
 *
 * readsb itself stays on 127.0.0.1. This listens on the PC's own network address, and for each
 * device that connects it opens a connection of its own to readsb's Beast output and copies what
 * readsb sends to the device. Nothing a device sends reaches readsb (a Beast client can otherwise
 * ask readsb to change what it decodes), and readsb's network code never reads a byte from the
 * network: what devices send is read here and thrown away.
 *
 * Beast has no password, so who may connect is the whole protection:
 * - the engine only runs this while Windows has the network it listens on set to Private
 *   ([PowerConditions.privateNetwork]);
 * - it listens on that network's address alone, not on every address the PC has;
 * - a device with an address outside that network ([Lan.contains]) is turned away, whatever the
 *   firewall let through;
 * - the installer's firewall rule opens the port for Private networks and the local subnet only.
 *
 * A device that stays connected but stops reading would hold its place for good: a write to it
 * waits for as long as it likes. One that has kept a write waiting [stallMs] is dropped.
 *
 * @param port where devices connect; 0 picks a free one (tests).
 * @param upstreamPort readsb's Beast output on 127.0.0.1.
 * @param stallMs how long a device may keep a write waiting (shorter in tests).
 * @throws IOException if [port] can't be had (another program has it).
 */
class BeastRelay(
    private val lan: Lan,
    port: Int,
    private val upstreamPort: Int,
    private val log: (String) -> Unit,
    private val allowed: (InetAddress) -> Boolean = lan::contains,
    private val stallMs: Long = STALL_MS,
) : Closeable {
    // nosemgrep: kotlin.lang.security.unencrypted-socket.unencrypted-socket - Beast is a plain-text protocol; see above for who may connect
    private val server = ServerSocket(port, MAX_CLIENTS, lan.address)
    private val connections = ConcurrentHashMap.newKeySet<Connection>()
    /** Addresses already logged as turned away, so a device that keeps trying doesn't fill the log. */
    private val turnedAway = HashSet<String>()
    @Volatile private var closed = false

    val port: Int get() = server.localPort

    /** Devices connected now. */
    val clients: Int get() = connections.size

    fun start() {
        thread(isDaemon = true, name = "beast-share") {
            while (!closed) {
                // Throws once close() has closed the socket.
                val client = try { server.accept() } catch (_: IOException) { break }
                runCatching { admit(client) }.onFailure { runCatching { client.close() } }
            }
        }
        // A write to a device has no time limit of its own: this is it.
        thread(isDaemon = true, name = "beast-share-watch") {
            while (!closed) {
                try { Thread.sleep((stallMs / 4).coerceIn(10, 1_000)) } catch (_: InterruptedException) { break }
                val now = System.nanoTime()
                connections.toList().forEach { it.dropIfStalled(now) }
            }
        }
    }

    private fun admit(client: Socket) {
        val peer = client.inetAddress
        val why = when {
            !allowed(peer) -> "it isn't on this network"
            connections.size >= MAX_CLIENTS -> "$MAX_CLIENTS devices are connected already"
            else -> null
        }
        if (why != null) {
            client.close()
            if (turnedAway.size < MAX_TURNED_AWAY_LOGGED && turnedAway.add(peer.hostAddress)) {
                log("sharing: turned ${peer.hostAddress} away: $why")
            }
            return
        }
        client.keepAlive = true
        val connection = Connection(client)
        connections += connection
        // close() may have run between accept and here, and missed this one.
        if (closed) return connection.close()
        log("sharing: ${peer.hostAddress} connected (${connections.size} connected)")
        connection.start()
    }

    /** One device, and the connection to readsb opened for it. */
    private inner class Connection(private val client: Socket) {
        // nosemgrep: kotlin.lang.security.unencrypted-socket.unencrypted-socket - loopback, to our own readsb
        private val upstream = Socket()
        private val done = AtomicBoolean()
        /** When the write to the device that's under way began (System.nanoTime), or [NOT_WRITING]. */
        @Volatile private var writingSince = NOT_WRITING

        /** The device has kept a write waiting too long: it isn't reading. Closing the socket ends the write. */
        fun dropIfStalled(nowNs: Long) {
            val since = writingSince
            if (since == NOT_WRITING || nowNs - since < stallMs * 1_000_000) return
            if (!done.get()) log("sharing: dropped ${client.inetAddress.hostAddress}: it stopped reading")
            close()
        }

        fun start() {
            // readsb to the device.
            thread(isDaemon = true, name = "beast-share-out") {
                try {
                    // In its own thread: Windows takes a second or two to report a refused connection.
                    upstream.connect(InetSocketAddress(LOOPBACK, upstreamPort), CONNECT_TIMEOUT_MS)
                    val buffer = ByteArray(BUFFER)
                    val from = upstream.getInputStream()
                    val to = client.getOutputStream()
                    while (true) {
                        val n = from.read(buffer)
                        if (n < 0) break
                        writingSince = System.nanoTime()
                        to.write(buffer, 0, n)
                        writingSince = NOT_WRITING
                    }
                } catch (_: IOException) {
                    // Either end closed, or readsb isn't up yet: the device connects again.
                } finally {
                    close()
                }
            }
            // The device to nowhere: read, so that it closing is noticed, and thrown away.
            thread(isDaemon = true, name = "beast-share-in") {
                try {
                    val buffer = ByteArray(BUFFER)
                    val from = client.getInputStream()
                    var total = 0L
                    while (true) {
                        val n = from.read(buffer)
                        if (n < 0) break
                        total += n
                        // A Beast client sends a few bytes of options, if anything.
                        if (total > MAX_BYTES_FROM_CLIENT) {
                            log("sharing: dropped ${client.inetAddress.hostAddress}: it kept sending data, and this is read-only")
                            break
                        }
                    }
                } catch (_: IOException) {
                } finally {
                    close()
                }
            }
        }

        fun close() {
            if (!done.compareAndSet(false, true)) return
            runCatching { client.close() }
            runCatching { upstream.close() }
            if (connections.remove(this) && !closed) {
                log("sharing: ${client.inetAddress.hostAddress} disconnected (${connections.size} connected)")
            }
        }
    }

    /** Stops listening and drops every device. */
    override fun close() {
        closed = true
        runCatching { server.close() }.onFailure { log("sharing: closing failed: ${describeError(it)}") }
        connections.toList().forEach { it.close() }
    }

    companion object {
        /** A household's worth: a second PC, a tablet, a logging program or two. */
        const val MAX_CLIENTS = 8
        private const val MAX_TURNED_AWAY_LOGGED = 32
        private const val MAX_BYTES_FROM_CLIENT = 1L shl 20
        private const val BUFFER = 16 * 1024
        private const val CONNECT_TIMEOUT_MS = 5_000
        /** Longer than a busy device or a poor Wi-Fi link holds a write up; far shorter than for ever. */
        private const val STALL_MS = 30_000L
        private const val NOT_WRITING = Long.MIN_VALUE
        private val LOOPBACK: InetAddress = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))
    }
}
