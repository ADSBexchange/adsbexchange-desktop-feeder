package com.adsbexchange.feeder.service

import com.adsbexchange.feeder.data.FeederStatus.Reason

/**
 * Which RTL-SDR readsb opens when more than one is plugged in (issue #42).
 *
 * Told nothing, readsb opens "device 0": whichever stick Windows lists first, which changes with
 * what's plugged in. With a second stick for something else, the feeder could come up on that one,
 * its antenna hearing no aircraft. Sticks are told apart by their USB serial number, which stays
 * with the stick whatever port it's in; readsb takes one with --device.
 *
 * With one stick nothing changes: readsb is told nothing, and takes it. With several, the feeder
 * keeps to the one it used last while that's plugged in, or to the one chosen in Settings >
 * Receiver, which it then waits for rather than take another.
 */
object StickChoice {
    sealed interface Pick {
        /**
         * Start readsb. [device] is the serial to give it, or null to let it take the first stick.
         * [stick] is the one expected, for the status until readsb says which it opened.
         */
        data class Use(val stick: SdrStick?, val device: String?) : Pick

        /** Don't start readsb, because of [reason]; [stick] is the one it's about, if any. */
        data class Wait(val reason: Reason, val stick: SdrStick?) : Pick
    }

    /**
     * @param chosen the serial chosen in Settings, or null for automatic.
     * @param lastUsed the serial of the stick readsb opened last ([serialUsed]), or null.
     */
    fun pick(scan: SdrScan, chosen: String?, lastUsed: String?): Pick {
        val sticks = scan.sticks
        val usable = sticks.filter { it.winusb }
        if (chosen != null) {
            // Only that stick will do: another one plugged in is there for something else.
            val matches = sticks.filter { it.serial.equals(chosen, ignoreCase = true) }
            val stick = matches.firstOrNull { it.winusb } ?: matches.firstOrNull()
                ?: return Pick.Wait(Reason.CHOSEN_STICK_MISSING, null)
            if (!stick.winusb) return Pick.Wait(Reason.NEEDS_DRIVER, stick)
            return Pick.Use(stick, chosen.takeIf(::selectable))
        }
        if (sticks.isEmpty()) return Pick.Wait(Reason.NO_SDR, null)
        if (usable.isEmpty()) return Pick.Wait(Reason.NEEDS_DRIVER, sticks.first())
        // The usual case, one stick: plug and play, as ever.
        if (sticks.size == 1) return Pick.Use(usable.first(), null)
        // Several: the one used last if it's here, or else the first that has its driver. readsb is
        // told which, if it can be: its "device 0" could even be a stick without the driver, which
        // it can't open.
        val shared = sharedSerials(sticks)
        fun device(stick: SdrStick) = stick.serial?.takeIf { selectable(it) && it.lowercase() !in shared }
        val last = lastUsed?.let { l -> usable.firstOrNull { it.serial.equals(l, ignoreCase = true) && device(it) != null } }
        val stick = last ?: usable.first()
        return Pick.Use(stick, device(stick))
    }

    /**
     * Whether a stick with this serial can be picked by it.
     *
     * Not a short plain number: readsb reads "--device 1" as "the second stick", not as serial 1.
     * And only characters that need no quoting on a command line; the serial also goes to the
     * driver helper, which runs elevated.
     */
    fun selectable(serial: String?): Boolean =
        serial != null && SERIAL.matches(serial) && !DEVICE_NUMBER.matches(serial)

    /** Sticks that can't be told apart: the serials more than one of [sticks] has, lower-cased. */
    fun sharedSerials(sticks: List<SdrStick>): Set<String> =
        sticks.mapNotNull { it.serial?.lowercase() }.groupingBy { it }.eachCount().filterValues { it > 1 }.keys

    /**
     * The serial of the stick readsb opened, from what it has logged since it started
     * ("rtlsdr: using device #0: Generic RTL2832U (Realtek, RTL2832U, SN 00000001)"); null if it
     * hasn't said yet, or the stick has none.
     */
    fun serialUsed(log: String): String? =
        USING.findAll(log).lastOrNull()?.groupValues?.get(1)?.trim()?.takeIf { it.isNotEmpty() }

    private val SERIAL = Regex("""[A-Za-z0-9:._-]{1,64}""")
    private val DEVICE_NUMBER = Regex("""0|[1-9][0-9]?""")
    private val USING = Regex("""rtlsdr: using device #\d+: .*\bSN ([^)\r\n]*)\)""")
}
