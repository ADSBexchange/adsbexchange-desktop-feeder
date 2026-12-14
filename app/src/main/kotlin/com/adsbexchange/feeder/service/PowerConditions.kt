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
import com.sun.jna.ptr.LongByReference
import com.sun.jna.ptr.PointerByReference
import java.net.InetAddress
import java.net.NetworkInterface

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
     * Windows has the network that [lan]'s address is on set to Private (a home or office network
     * the user trusts), not Public or a domain's. False when Windows can't say. See [isPrivate].
     */
    fun privateNetwork(lan: Lan): Boolean = false

    /** This PC's address on its home or office network; null if it has none. See [Lan.find]. */
    fun lan(): Lan? = null

    /** A network adapter's connection to a network, as Windows has it: the adapter's ID and the network's category (netlistmgr.h). */
    data class NetworkConnection(val adapter: String, val category: Int)

    companion object {
        const val CATEGORY_PUBLIC = 0
        const val CATEGORY_PRIVATE = 1
        const val CATEGORY_DOMAIN = 2

        /**
         * Whether the network behind [adapter] counts as private: Windows has that adapter connected
         * to a network, and has it set to Private.
         *
         * The one adapter, and no other: sharing listens on that adapter's address and lets in that
         * network's devices, so that network is the one that has to be trusted. Asking about "the
         * PC's network" instead could answer for the home Wi-Fi while the address was a VPN's.
         */
        fun isPrivate(connections: List<NetworkConnection>, adapter: String): Boolean {
            val its = connections.filter { it.adapter.equals(adapter, ignoreCase = true) }
            return its.isNotEmpty() && its.all { it.category == CATEGORY_PRIVATE }
        }
    }

    /** The real PC, through Windows' power status and its Network List Manager. */
    object Windows : PowerConditions {
        @Suppress("FunctionName")
        private interface Kernel32 : Library {
            fun GetSystemPowerStatus(status: Pointer): Boolean
        }

        private val kernel32 by lazy { Native.load("kernel32", Kernel32::class.java) }

        @Suppress("FunctionName")
        private interface Iphlpapi : Library {
            fun ConvertInterfaceIndexToLuid(index: Int, luid: LongByReference): Int
            fun ConvertInterfaceLuidToGuid(luid: LongByReference, guid: Guid.GUID): Int
        }

        private val iphlpapi by lazy { Native.load("iphlpapi", Iphlpapi::class.java) }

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

        override fun privateNetwork(lan: Lan): Boolean {
            val adapter = adapterOf(lan.address) ?: return false
            return networkConnections()?.let { isPrivate(it, adapter) } ?: false
        }

        /**
         * The ID ("{GUID}") of the network adapter that has [address], which is what the Network
         * List Manager knows an adapter by; null if no adapter has it, or Windows can't say.
         */
        internal fun adapterOf(address: InetAddress): String? = runCatching {
            val index = NetworkInterface.getByInetAddress(address)?.index?.takeIf { it > 0 } ?: return@runCatching null
            val luid = LongByReference()
            if (iphlpapi.ConvertInterfaceIndexToLuid(index, luid) != 0) return@runCatching null
            val guid = Guid.GUID()
            if (iphlpapi.ConvertInterfaceLuidToGuid(luid, guid) != 0) return@runCatching null
            guid.toGuidString()
        }.getOrNull()

        override fun lan(): Lan? = Lan.find()

        // These four are IDispatch interfaces: their own methods start at slot 7, after IUnknown's
        // three and IDispatch's four.

        /** INetworkListManager: GetNetworkConnections(IEnumNetworkConnections **ppEnum) is slot 9. */
        private class NetworkListManager(p: Pointer) : Unknown(p) {
            fun connections(): ConnectionEnum? {
                val out = PointerByReference()
                val hr = _invokeNativeInt(9, arrayOf(pointer, out))
                return if (hr == 0 && out.value != null) ConnectionEnum(out.value) else null
            }
        }

        /** IEnumNetworkConnections: Next(ULONG celt, INetworkConnection **rgelt, ULONG *pceltFetched) is slot 8. */
        private class ConnectionEnum(p: Pointer) : Unknown(p) {
            fun next(): Connection? {
                val out = PointerByReference()
                val fetched = IntByReference()
                val hr = _invokeNativeInt(8, arrayOf(pointer, 1, out, fetched))
                return if (hr == 0 && fetched.value == 1 && out.value != null) Connection(out.value) else null
            }
        }

        /** INetworkConnection: GetNetwork(INetwork **) is slot 7, GetAdapterId(GUID *) slot 12. */
        private class Connection(p: Pointer) : Unknown(p) {
            fun network(): Network? {
                val out = PointerByReference()
                return if (_invokeNativeInt(7, arrayOf(pointer, out)) == 0 && out.value != null) Network(out.value) else null
            }

            fun adapter(): String? {
                val guid = Guid.GUID()
                if (_invokeNativeInt(12, arrayOf(pointer, guid)) != 0) return null
                guid.read()
                return guid.toGuidString()
            }
        }

        /** INetwork: GetCategory(NLM_NETWORK_CATEGORY *) is slot 18. */
        private class Network(p: Pointer) : Unknown(p) {
            fun category(): Int? {
                val out = IntByReference()
                return if (_invokeNativeInt(18, arrayOf(pointer, out)) == 0) out.value else null
            }
        }

        /**
         * Each adapter's connection to a network, from Windows' Network List Manager; null if it
         * can't say (about any one of them: half an answer could leave out the one that matters).
         */
        internal fun networkConnections(): List<NetworkConnection>? = runCatching {
            comReady.get()
            val ref = PointerByReference()
            val hr = Ole32.INSTANCE.CoCreateInstance(CLSID_NETWORK_LIST_MANAGER, null, WTypes.CLSCTX_ALL,
                IID_INETWORK_LIST_MANAGER, ref)
            if (COMUtils.FAILED(hr) || ref.value == null) return@runCatching null
            val manager = NetworkListManager(ref.value)
            try {
                val connections = manager.connections() ?: return@runCatching null
                try {
                    val found = ArrayList<NetworkConnection>()
                    while (found.size < MAX_NETWORKS) {
                        val connection = connections.next() ?: break
                        try {
                            val adapter = connection.adapter() ?: return@runCatching null
                            val network = connection.network() ?: return@runCatching null
                            try {
                                found += NetworkConnection(adapter, network.category() ?: return@runCatching null)
                            } finally {
                                network.Release()
                            }
                        } finally {
                            connection.Release()
                        }
                    }
                    found
                } finally {
                    connections.Release()
                }
            } finally {
                manager.Release()
            }
        }.getOrNull()

        /** More network connections than any PC has: a stop for the loop above, should Next misbehave. */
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
