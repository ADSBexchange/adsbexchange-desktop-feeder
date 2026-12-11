package com.adsbexchange.feeder.service

import com.adsbexchange.feeder.data.Lan
import com.sun.jna.Library
import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.platform.win32.COM.COMUtils
import com.sun.jna.platform.win32.COM.Unknown
import com.sun.jna.platform.win32.Guid
import com.sun.jna.platform.win32.Ole32
import com.sun.jna.platform.win32.WTypes
import com.sun.jna.ptr.IntByReference
import com.sun.jna.ptr.PointerByReference

/**
 * What a laptop is running on, so the engine can pause: feeding on battery, stats uploads on a
 * metered connection (Settings > Feeding can keep either going), and sharing with the network
 * anywhere but on a private one. A stand-in in tests.
 */
interface PowerConditions {
    /** Running on its battery. False on a PC without one, and when Windows can't say. */
    fun onBattery(): Boolean

    /**
     * Windows treats the internet connection as metered: a phone hotspot, a capped plan, or a
     * connection the user set as metered. False when Windows can't say.
     */
    fun metered(): Boolean

    /**
     * Windows has the network this PC is on set to Private (a home or office network the user
     * trusts), not Public or a domain's. False when Windows can't say. See [isPrivate].
     */
    fun privateNetwork(): Boolean = false

    /** This PC's address on its home or office network; null if it has none. See [Lan.find]. */
    fun lan(): Lan? = null

    /** A network Windows is connected to: its category (netlistmgr.h), and whether it reaches the internet. */
    data class ConnectedNetwork(val category: Int, val internet: Boolean)

    companion object {
        const val CATEGORY_PUBLIC = 0
        const val CATEGORY_PRIVATE = 1
        const val CATEGORY_DOMAIN = 2

        /**
         * Whether the PC's network counts as private. The networks that reach the internet decide:
         * all of them must be Private. Virtual adapters (WSL's or Hyper-V's switch, a VPN's) show as
         * networks of their own without internet, often Public, and would otherwise always say no.
         * With no internet at all, every connected network must be Private.
         */
        fun isPrivate(networks: List<ConnectedNetwork>): Boolean {
            val deciding = networks.filter { it.internet }.ifEmpty { networks }
            return deciding.isNotEmpty() && deciding.all { it.category == CATEGORY_PRIVATE }
        }
    }

    /** The real PC, through Windows' power status and its Network List Manager. */
    object Windows : PowerConditions {
        @Suppress("FunctionName")
        private interface Kernel32 : Library {
            fun GetSystemPowerStatus(status: Pointer): Boolean
        }

        private val kernel32 by lazy { Native.load("kernel32", Kernel32::class.java) }

        override fun onBattery(): Boolean = runCatching {
            // SYSTEM_POWER_STATUS: ACLineStatus (0 offline, 1 online, 255 unknown), then BatteryFlag
            // (128 no system battery, 255 unknown).
            val status = Memory(12)
            if (!kernel32.GetSystemPowerStatus(status)) return@runCatching false
            val acLine = status.getByte(0).toInt() and 0xff
            val battery = status.getByte(1).toInt() and 0xff
            acLine == 0 && battery != 128 && battery != 255
        }.getOrDefault(false)

        // netlistmgr.h
        private val CLSID_NETWORK_LIST_MANAGER = Guid.CLSID("{DCB00C01-570F-4A9B-8D69-199FDBA5723B}")
        private val IID_INETWORK_COST_MANAGER = Guid.IID("{DCB00008-570F-4A9B-8D69-199FDBA5723B}")
        private val IID_INETWORK_LIST_MANAGER = Guid.IID("{DCB00000-570F-4A9B-8D69-199FDBA5723B}")
        private const val NLM_ENUM_NETWORK_CONNECTED = 1
        private const val NLM_CONNECTIVITY_IPV4_INTERNET = 0x40
        private const val NLM_CONNECTIVITY_IPV6_INTERNET = 0x400
        private const val COST_FIXED = 0x2
        private const val COST_VARIABLE = 0x4
        private const val COST_OVER_DATA_LIMIT = 0x10000
        private const val COST_ROAMING = 0x40000
        private const val METERED = COST_FIXED or COST_VARIABLE or COST_OVER_DATA_LIMIT or COST_ROAMING

        /** COM is set up once per calling thread, and left set up: the engine's thread lives as long as the app. */
        private val comReady = ThreadLocal.withInitial {
            runCatching { Ole32.INSTANCE.CoInitializeEx(null, Ole32.COINIT_MULTITHREADED) }.isSuccess
        }

        /** INetworkCostManager: after IUnknown's three methods, GetCost(DWORD *pCost, NLM_SOCKADDR *pDest). */
        private class CostManager(p: Pointer) : Unknown(p) {
            fun cost(): Int? {
                val out = IntByReference()
                val hr = _invokeNativeInt(3, arrayOf(pointer, out, null))
                return if (hr == 0) out.value else null
            }
        }

        override fun metered(): Boolean = (connectionCost() ?: 0) and METERED != 0

        override fun privateNetwork(): Boolean = connectedNetworks()?.let(PowerConditions::isPrivate) ?: false

        override fun lan(): Lan? = Lan.find()

        // These three are IDispatch interfaces: their own methods start at slot 7, after IUnknown's
        // three and IDispatch's four.

        /** INetworkListManager: GetNetworks(NLM_ENUM_NETWORK Flags, IEnumNetworks **ppEnumNetwork) is slot 7. */
        private class NetworkListManager(p: Pointer) : Unknown(p) {
            fun connected(): NetworkEnum? {
                val out = PointerByReference()
                val hr = _invokeNativeInt(7, arrayOf(pointer, NLM_ENUM_NETWORK_CONNECTED, out))
                return if (hr == 0 && out.value != null) NetworkEnum(out.value) else null
            }
        }

        /** IEnumNetworks: Next(ULONG celt, INetwork **rgelt, ULONG *pceltFetched) is slot 8. */
        private class NetworkEnum(p: Pointer) : Unknown(p) {
            fun next(): Network? {
                val out = PointerByReference()
                val fetched = IntByReference()
                val hr = _invokeNativeInt(8, arrayOf(pointer, 1, out, fetched))
                return if (hr == 0 && fetched.value == 1 && out.value != null) Network(out.value) else null
            }
        }

        /** INetwork: GetConnectivity(NLM_CONNECTIVITY *) is slot 17, GetCategory(NLM_NETWORK_CATEGORY *) slot 18. */
        private class Network(p: Pointer) : Unknown(p) {
            fun int(slot: Int): Int? {
                val out = IntByReference()
                return if (_invokeNativeInt(slot, arrayOf(pointer, out)) == 0) out.value else null
            }
        }

        /** The networks Windows is connected to, from its Network List Manager; null if it can't say. */
        internal fun connectedNetworks(): List<ConnectedNetwork>? = runCatching {
            comReady.get()
            val ref = PointerByReference()
            val hr = Ole32.INSTANCE.CoCreateInstance(CLSID_NETWORK_LIST_MANAGER, null, WTypes.CLSCTX_ALL,
                IID_INETWORK_LIST_MANAGER, ref)
            if (COMUtils.FAILED(hr) || ref.value == null) return@runCatching null
            val manager = NetworkListManager(ref.value)
            try {
                val networks = manager.connected() ?: return@runCatching null
                try {
                    val found = ArrayList<ConnectedNetwork>()
                    while (found.size < MAX_NETWORKS) {
                        val network = networks.next() ?: break
                        try {
                            val category = network.int(18) ?: return@runCatching null
                            val connectivity = network.int(17) ?: return@runCatching null
                            val internet = connectivity and (NLM_CONNECTIVITY_IPV4_INTERNET or NLM_CONNECTIVITY_IPV6_INTERNET) != 0
                            found += ConnectedNetwork(category, internet)
                        } finally {
                            network.Release()
                        }
                    }
                    found
                } finally {
                    networks.Release()
                }
            } finally {
                manager.Release()
            }
        }.getOrNull()

        /** More connected networks than any PC has: a stop for the loop above, should Next misbehave. */
        private const val MAX_NETWORKS = 64

        /** Windows' NLM_CONNECTION_COST flags for the internet connection (1: unrestricted); null if it can't say. */
        internal fun connectionCost(): Int? = runCatching {
            comReady.get()
            val ref = PointerByReference()
            val hr = Ole32.INSTANCE.CoCreateInstance(CLSID_NETWORK_LIST_MANAGER, null, WTypes.CLSCTX_ALL,
                IID_INETWORK_COST_MANAGER, ref)
            if (COMUtils.FAILED(hr) || ref.value == null) return@runCatching null
            val manager = CostManager(ref.value)
            try {
                manager.cost()
            } finally {
                manager.Release()
            }
        }.getOrNull()
    }
}
