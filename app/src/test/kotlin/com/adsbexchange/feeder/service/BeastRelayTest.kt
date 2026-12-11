package com.adsbexchange.feeder.service

import com.adsbexchange.feeder.data.Lan
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.IOException
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread

/**
 * Sharing with the network ([BeastRelay]), with a stand-in for readsb's Beast output. All on
 * loopback: 127.0.0.2 plays the PC's network address, and 127.0.0.x the devices, so nothing here
 * listens on a real network.
 */
class BeastRelayTest {
    private val loopback = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))
    private fun local(last: Int) = InetAddress.getByAddress(byteArrayOf(127, 0, 0, last.toByte())) as Inet4Address
    /** "The network": 127.0.0.0 to 127.0.0.15, with the PC at 127.0.0.2. */
    private val lan = Lan(local(2), 28)

    /** What the stand-in readsb sends each client, over and over. */
    private val frame = byteArrayOf(0x1a, '3'.code.toByte(), 1, 2, 3, 4, 5, 6, 7, 8, 9, 10)
    private lateinit var readsb: ServerSocket
    private val readsbClients = CopyOnWriteArrayList<Socket>()
    private val readsbAccepted = AtomicInteger()
    /** The stand-in readsb sends as fast as it's read, not a frame at a time. */
    @Volatile private var flood = false
    /** Bytes the stand-in readsb was sent: must stay 0. */
    private val reachedReadsb = AtomicLong()
    private val log = CopyOnWriteArrayList<String>()
    private val relays = ArrayList<BeastRelay>()
    private val sockets = ArrayList<Socket>()

    @Before
    fun setUp() {
        readsb = ServerSocket(0, 16, loopback)
        thread(isDaemon = true) {
            while (true) {
                val s = try { readsb.accept() } catch (_: IOException) { break }
                readsbAccepted.incrementAndGet()
                readsbClients += s
                thread(isDaemon = true) {
                    runCatching {
                        val out = s.getOutputStream()
                        val many = ByteArray(64 * 1024) { frame[it % frame.size] }
                        while (true) {
                            if (flood) out.write(many) else { out.write(frame); out.flush(); Thread.sleep(20) }
                        }
                    }
                }
                thread(isDaemon = true) {
                    runCatching {
                        val buf = ByteArray(4096)
                        while (true) reachedReadsb.addAndGet(s.getInputStream().read(buf).takeIf { it >= 0 }?.toLong() ?: break)
                    }
                }
            }
        }
    }

    @After
    fun tearDown() {
        sockets.forEach { runCatching { it.close() } }
        relays.forEach { it.close() }
        readsbClients.forEach { runCatching { it.close() } }
        readsb.close()
    }

    private fun relay(allowed: ((InetAddress) -> Boolean)? = null, stallMs: Long = 30_000): BeastRelay {
        val r = if (allowed == null) BeastRelay(lan, 0, readsb.localPort, log::add, stallMs = stallMs)
            else BeastRelay(lan, 0, readsb.localPort, log::add, allowed, stallMs)
        relays += r
        r.start()
        return r
    }

    /** A device at 127.0.0.[from], connected to the relay. */
    private fun device(relay: BeastRelay, from: Int = 3): Socket {
        val s = Socket()
        sockets += s
        s.bind(InetSocketAddress(local(from), 0))
        s.connect(InetSocketAddress(lan.address, relay.port), 5_000)
        s.soTimeout = 5_000
        return s
    }

    private fun await(what: String, timeoutMs: Long = 5_000, test: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (test()) return
            Thread.sleep(25)
        }
        fail("timed out waiting for $what; log $log")
    }

    /**
     * The connection was closed from the other end. Whatever was already on its way may still
     * arrive first, but not for long: one that's still being sent data is open.
     */
    private fun assertClosed(s: Socket, withinMs: Long = 3_000) {
        val deadline = System.currentTimeMillis() + withinMs
        val buffer = ByteArray(4096)
        try {
            while (s.getInputStream().read(buffer) >= 0) {
                if (System.currentTimeMillis() > deadline) fail("still open, and still being sent data")
            }
        } catch (_: SocketTimeoutException) {
            fail("still open")
        } catch (_: IOException) {
            // Reset: closed too.
        }
    }

    @Test
    fun aDeviceGetsWhatReadsbSends() {
        val relay = relay()
        val got = device(relay).getInputStream().readNBytes(frame.size * 3)
        assertArrayEquals(frame + frame + frame, got)
        await("the device to be counted") { relay.clients == 1 }
        assertTrue(log.toString(), log.any { it.contains("127.0.0.3 connected") })
    }

    @Test
    fun nothingADeviceSendsReachesReadsb() {
        val relay = relay()
        val device = device(relay)
        device.getInputStream().readNBytes(frame.size)
        // Beast commands a client can send readsb to change what it decodes, and then some.
        device.getOutputStream().apply { write(byteArrayOf(0x1a, '1'.code.toByte(), 'J'.code.toByte())); write(ByteArray(50_000)); flush() }
        Thread.sleep(500)
        assertEquals(0, reachedReadsb.get())
        // And it's still being sent the data.
        assertEquals(frame.size, device.getInputStream().readNBytes(frame.size).size)
    }

    @Test
    fun aDeviceThatKeepsSendingIsDropped() {
        val relay = relay()
        val device = device(relay)
        runCatching {
            val out = device.getOutputStream()
            repeat(40) { out.write(ByteArray(64 * 1024)) }
        }
        assertClosed(device)
        await("it to be forgotten") { relay.clients == 0 }
        assertEquals(0, reachedReadsb.get())
    }

    /**
     * A device that stays connected but stops reading: the write to it would wait for ever, and it
     * would keep one of the places, and its connection to readsb. It's dropped once a write has
     * waited too long. A device that keeps reading the same flood isn't.
     */
    @Test
    fun aDeviceThatStopsReadingIsDropped() {
        flood = true
        val r = relay(stallMs = 2_000)
        val reading = device(r, from = 3)
        thread(isDaemon = true) {
            runCatching {
                val buffer = ByteArray(64 * 1024)
                val from = reading.getInputStream()
                while (from.read(buffer) >= 0) { /* read and thrown away */ }
            }
        }
        // Little room for what it doesn't read, so the relay's write is soon waiting.
        val stopped = Socket()
        sockets += stopped
        stopped.receiveBufferSize = 4096
        stopped.soTimeout = 5_000
        stopped.bind(InetSocketAddress(local(4), 0))
        stopped.connect(InetSocketAddress(lan.address, r.port), 5_000)
        await("both connected, each with its connection to readsb") { r.clients == 2 && readsbAccepted.get() == 2 }

        await("the device that stopped reading to be dropped", 15_000) { log.any { "dropped 127.0.0.4: it stopped reading" in it } }
        await("its place to be free") { r.clients == 1 }
        assertClosed(stopped)
        // The one that reads is still connected, and still being sent data.
        Thread.sleep(3_000)
        assertEquals(1, r.clients)
        assertFalse(log.toString(), log.any { "127.0.0.3" in it && ("dropped" in it || "disconnected" in it) })
        assertEquals("no new connection to readsb", 2, readsbAccepted.get())
        // And the place can be taken again.
        device(r, from = 5)
        await("another device connected") { r.clients == 2 }
    }

    @Test
    fun aDeviceOutsideTheNetworkIsTurnedAway() {
        val relay = relay()
        // 127.0.0.20 isn't in 127.0.0.0/28.
        val outsider = device(relay, from = 20)
        assertClosed(outsider)
        assertEquals(0, relay.clients)
        // readsb never heard of it.
        Thread.sleep(300)
        assertEquals(0, readsbAccepted.get())
        assertTrue(log.toString(), log.any { it.contains("turned 127.0.0.20 away") })
        // One on the network still gets in.
        assertEquals(frame.size, device(relay, from = 4).getInputStream().readNBytes(frame.size).size)
    }

    @Test
    fun aDeviceThatKeepsTryingIsLoggedOnce() {
        val relay = relay(allowed = { false })
        repeat(3) { assertClosed(device(relay)) }
        assertEquals(log.toString(), 1, log.count { it.contains("turned 127.0.0.3 away") })
    }

    @Test
    fun noMoreDevicesThanTheLimit() {
        val relay = relay()
        val devices = (1..BeastRelay.MAX_CLIENTS).map { device(relay, from = 3 + (it % 4)) }
        await("all to be connected") { relay.clients == BeastRelay.MAX_CLIENTS }
        assertClosed(device(relay))
        assertEquals(BeastRelay.MAX_CLIENTS, relay.clients)
        // One leaves, and there's room again.
        devices.first().close()
        await("the place to be freed") { relay.clients == BeastRelay.MAX_CLIENTS - 1 }
        assertEquals(frame.size, device(relay).getInputStream().readNBytes(frame.size).size)
    }

    @Test
    fun aDeviceIsDroppedWhenReadsbStops() {
        val relay = relay()
        val device = device(relay)
        device.getInputStream().readNBytes(frame.size)
        readsbClients.forEach { it.close() }
        assertClosed(device)
        await("it to be forgotten") { relay.clients == 0 }
    }

    @Test
    fun aDeviceIsDroppedWhenReadsbIsNotThere() {
        readsb.close()
        val relay = relay()
        assertClosed(device(relay).also { it.soTimeout = 15_000 }, withinMs = 15_000)
        await("it to be forgotten") { relay.clients == 0 }
    }

    @Test
    fun closingDropsEveryDeviceAndStopsListening() {
        val relay = relay()
        val port = relay.port
        val device = device(relay)
        device.getInputStream().readNBytes(frame.size)
        relay.close()
        assertClosed(device)
        assertEquals(0, relay.clients)
        // Nothing answers there any more, and the port is free for whoever wants it.
        val refused = runCatching { Socket().use { it.connect(InetSocketAddress(lan.address, port), 5_000) } }.isFailure
        assertTrue("still listening", refused)
        ServerSocket(port, 1, lan.address).close()
    }

    @Test
    fun aPortAnotherProgramHasIsAnError() {
        ServerSocket(0, 1, lan.address).use { taken ->
            val threw = runCatching { BeastRelay(lan, taken.localPort, readsb.localPort, log::add).also { relays += it } }
            assertTrue(threw.exceptionOrNull().toString(), threw.exceptionOrNull() is IOException)
        }
    }

    @Test
    fun itListensOnTheNetworkAddressAlone() {
        val relay = relay()
        // Not on 127.0.0.1, where readsb's own Beast output is, nor on any other address the PC has.
        val elsewhere = runCatching { Socket().use { it.connect(InetSocketAddress(loopback, relay.port), 5_000) } }.isFailure
        assertTrue("answers on another address", elsewhere)
        assertFalse(log.toString(), log.any { it.contains("connected") })
    }
}
