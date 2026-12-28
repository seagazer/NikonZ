package com.seagazer.nikz.discovery

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import com.seagazer.nikz.connection.CameraEndpoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import java.util.Collections
import java.util.concurrent.ExecutorCompletionService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.SocketFactory

data class LocalSubnet(val iface: String, val localIp: String, val prefixLength: Int) {
    val cidr: String get() = "${SubnetMath.networkBase(localIp, prefixLength)}/$prefixLength"
}

/** Pure IPv4/subnet helpers; unit-testable on the JVM. */
object SubnetMath {
    private val EXCLUDED_IFACE = Regex("^(lo|rmnet|ccmni|pdp|clat|dummy|tun|ppp|sit|ip6tnl|v4-).*")

    fun parseIp(ip: String): Long? {
        val parts = ip.trim().split('.')
        if (parts.size != 4) return null
        var v = 0L
        for (p in parts) {
            val n = p.toIntOrNull() ?: return null
            if (n !in 0..255) return null
            v = (v shl 8) or n.toLong()
        }
        return v
    }

    fun ipToString(v: Long): String =
        "${(v ushr 24) and 0xFF}.${(v ushr 16) and 0xFF}.${(v ushr 8) and 0xFF}.${v and 0xFF}"

    private fun mask(prefix: Int): Long {
        val p = prefix.coerceIn(0, 32)
        return if (p == 0) 0L else (0xFFFFFFFFL shl (32 - p)) and 0xFFFFFFFFL
    }

    fun networkBase(ip: String, prefix: Int): String {
        val v = parseIp(ip) ?: return ip
        val p = prefix.coerceIn(24, 32).let { if (prefix < 24) 24 else it }
        return ipToString(v and mask(p))
    }

    fun candidateHosts(subnet: LocalSubnet): List<String> {
        val ip = parseIp(subnet.localIp) ?: return emptyList()
        val prefix = subnet.prefixLength.coerceIn(24, 30)
        val base = ip and mask(prefix)
        val broadcast = base or (mask(prefix).inv() and 0xFFFFFFFFL)
        val self = subnet.localIp
        val out = ArrayList<String>()
        var v = base + 1
        while (v < broadcast) {
            val s = ipToString(v)
            if (s != self) out.add(s)
            v++
        }
        return out
    }

    fun interfacePriority(iface: String): Int = when {
        iface.startsWith("ap") || iface.startsWith("softap") || iface.startsWith("swlan") -> 0
        iface.startsWith("wlan") || iface.startsWith("wifi") -> 1
        iface.startsWith("eth") || iface.startsWith("usb") || iface.startsWith("rndis") -> 2
        else -> 3
    }

    fun enumerateLocalSubnets(): List<LocalSubnet> {
        val result = ArrayList<LocalSubnet>()
        val interfaces = runCatching { Collections.list(NetworkInterface.getNetworkInterfaces()) }.getOrDefault(emptyList())
        for (nif in interfaces) {
            val name = nif.name ?: continue
            if (!nif.isUp || nif.isLoopback || EXCLUDED_IFACE.matches(name)) continue
            val addresses = runCatching { Collections.list(nif.inetAddresses) }.getOrDefault(emptyList())
            for (addr in addresses) {
                if (addr !is Inet4Address || addr.isLoopbackAddress || addr.isLinkLocalAddress) continue
                val host = addr.hostAddress ?: continue
                if (host.startsWith("169.254.")) continue
                val prefix = runCatching { nif.interfaceAddresses.firstOrNull { it.address == addr }?.networkPrefixLength?.toInt() }.getOrNull() ?: 24
                if (prefix !in 1..30) continue
                result.add(LocalSubnet(name, host, prefix))
            }
        }
        return result.sortedWith(compareBy<LocalSubnet> { interfacePriority(it.iface) }.thenBy { it.iface })
    }

    /** Picks the local source address whose subnet contains [host], preferring hotspot-like interfaces. */
    fun localAddressForHost(host: String, subnets: List<LocalSubnet>): String? {
        val h = parseIp(host) ?: return null
        val ordered = subnets.sortedBy { interfacePriority(it.iface) }
        for (s in ordered) {
            val ip = parseIp(s.localIp) ?: continue
            val prefix = s.prefixLength.coerceIn(24, 30).let { if (s.prefixLength < 24) 24 else it }
            if ((h and mask(prefix)) == (ip and mask(prefix))) return s.localIp
        }
        return null
    }

    fun inSameSubnet(a: String, b: String, prefixLength: Int): Boolean {
        val av = parseIp(a) ?: return false
        val bv = parseIp(b) ?: return false
        val p = prefixLength.coerceIn(1, 32)
        return (av and mask(p)) == (bv and mask(p))
    }

    /**
     * Where a camera Wi-Fi AP is expected to answer: its DHCP gateway when it sits in our subnet, otherwise the
     * Nikon AP convention 192.168.1.1 for phones that got a 192.168.1.x lease without a default route.
     */
    fun cameraApGateway(localIp: String, prefixLength: Int, gateway: String?): String? {
        if (gateway != null && parseIp(gateway) != null && gateway != localIp && inSameSubnet(localIp, gateway, prefixLength)) {
            return gateway
        }
        if (localIp.startsWith("192.168.1.")) return "192.168.1.1"
        return null
    }

    /**
     * Camera access points normally have no internet (not validated) and Nikon's SSID starts with "NIKON".
     * Only such links are tried directly at their gateway without a TCP probe.
     */
    fun looksLikeCameraAp(ssid: String?, validated: Boolean): Boolean =
        (ssid != null && ssid.startsWith("NIKON", ignoreCase = true)) || !validated
}

/**
 * Finds a Nikon camera on the current Wi-Fi network.
 * Primary path: bind TCP probes to each local IPv4 (so traffic leaves the connected Wi-Fi interface even when
 * Android keeps cellular as the default network for an internet-less camera AP) and scan port 15740.
 * Camera Wi-Fi APs usually sit at 192.168.1.1, which is the first host scanned in a 192.168.1.0/24 subnet.
 * mDNS `_ptp._tcp` / `_nikon._tcp` is an additional discovery path for routers / camera APs that advertise it.
 */
class CameraDiscovery(context: Context) {
    private val appContext = context.applicationContext
    private val nsdManager = runCatching { appContext.getSystemService(Context.NSD_SERVICE) as? NsdManager }.getOrNull()
    private val wifiManager = runCatching { appContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager }.getOrNull()

    fun localSubnets(): List<LocalSubnet> = SubnetMath.enumerateLocalSubnets()

    fun startMdns(onFound: (CameraEndpoint) -> Unit): Closeable {
        val nsd = nsdManager ?: return Closeable { }
        val lock = runCatching {
            wifiManager?.createMulticastLock("nikonst-mdns")?.apply {
                setReferenceCounted(false)
                acquire()
            }
        }.getOrNull()
        val listeners = ArrayList<NsdManager.DiscoveryListener>()
        val seen = HashSet<String>()
        val resolveLock = Any()
        val closed = AtomicBoolean(false)

        fun isSelf(host: String): Boolean = runCatching {
            Collections.list(NetworkInterface.getNetworkInterfaces()).any { nif ->
                Collections.list(nif.inetAddresses).any { it.hostAddress == host }
            }
        }.getOrDefault(false)

        for (serviceType in listOf("_ptp._tcp.", "_nikon._tcp.")) {
            val listener = object : NsdManager.DiscoveryListener {
                override fun onDiscoveryStarted(type: String) = Unit
                override fun onDiscoveryStopped(type: String) = Unit
                override fun onStartDiscoveryFailed(type: String, errorCode: Int) = Unit
                override fun onStopDiscoveryFailed(type: String, errorCode: Int) = Unit
                override fun onServiceLost(service: NsdServiceInfo) = Unit
                override fun onServiceFound(service: NsdServiceInfo) {
                    synchronized(resolveLock) {
                        if (closed.get()) return
                        runCatching {
                            nsd.resolveService(service, object : NsdManager.ResolveListener {
                                override fun onResolveFailed(serviceInfo: NsdServiceInfo?, errorCode: Int) = Unit
                                override fun onServiceResolved(serviceInfo: NsdServiceInfo) {
                                    if (closed.get()) return
                                    val host = serviceInfo.host?.hostAddress ?: return
                                    if (host.startsWith("169.254.") || host.startsWith("fe80", ignoreCase = true) || isSelf(host)) return
                                    val port = if (serviceInfo.port in 1..65535) serviceInfo.port else 15740
                                    val key = "$host:$port"
                                    synchronized(seen) { if (!seen.add(key)) return }
                                    onFound(
                                        CameraEndpoint(
                                            host = host,
                                            port = port,
                                            // Bind to the local Wi-Fi address too: an internet-less camera AP might not be Android's default route.
                                            localAddress = SubnetMath.localAddressForHost(host, SubnetMath.enumerateLocalSubnets()),
                                            displayName = serviceInfo.serviceName?.takeIf { it.isNotBlank() },
                                            source = "mdns",
                                        )
                                    )
                                }
                            })
                        }
                    }
                }
            }
            listeners.add(listener)
            runCatching { nsd.discoverServices(serviceType, NsdManager.PROTOCOL_DNS_SD, listener) }
        }
        return Closeable {
            if (!closed.compareAndSet(false, true)) return@Closeable
            listeners.forEach { runCatching { nsd.stopServiceDiscovery(it) } }
            runCatching { if (lock?.isHeld == true) lock.release() }
        }
    }

    /**
     * Scans every local subnet and returns the first host with TCP 15740 open.
     * @param isActive checked by workers so cancellation stops new probes promptly.
     */
    suspend fun scanFirstSubnet(
        subnets: List<LocalSubnet>,
        progress: (String) -> Unit,
        isActive: () -> Boolean,
    ): CameraEndpoint? = withContext(Dispatchers.IO) {
        if (subnets.isEmpty()) {
            progress("未检测到可用的 Wi-Fi 网络，请先在系统设置中连接相机 Wi-Fi，或改用 USB 数据线连接相机")
            return@withContext null
        }
        val pool = Executors.newFixedThreadPool(48) { r -> Thread(r, "nikonst-probe").apply { isDaemon = true } }
        try {
            val completion = ExecutorCompletionService<CameraEndpoint?>(pool)
            var submitted = 0
            var finished = 0
            for (subnet in subnets) {
                val hosts = SubnetMath.candidateHosts(subnet)
                progress("正在扫描 ${subnet.iface} · ${subnet.cidr}")
                val factory = runCatching { WifiNetworks.socketFactoryForLocalAddress(appContext, subnet.localIp) }.getOrNull()
                for (host in hosts) {
                    submitted++
                    completion.submit {
                        if (!isActive()) return@submit null
                        if (probe(host, 15740, subnet.localIp, factory)) {
                            CameraEndpoint(host = host, port = 15740, localAddress = subnet.localIp, source = "scan")
                        } else null
                    }
                }
            }
            val deadline = System.currentTimeMillis() + 8_000
            while (finished < submitted && System.currentTimeMillis() < deadline) {
                val f = completion.poll(120, TimeUnit.MILLISECONDS) ?: continue
                finished++
                val hit = runCatching { f.get() }.getOrNull()
                if (hit != null) return@withContext hit
            }
            null
        } finally {
            pool.shutdownNow()
        }
    }

    private fun probe(host: String, port: Int, localIp: String, socketFactory: SocketFactory?): Boolean {
        val socket = try {
            socketFactory?.createSocket() ?: Socket()
        } catch (_: Exception) {
            return false
        }
        return try {
            socket.tcpNoDelay = true
            // A network-bound socket already leaves through the camera Wi-Fi; only plain sockets need a source bind.
            if (socketFactory == null) socket.bind(InetSocketAddress(InetAddress.getByName(localIp), 0))
            socket.connect(InetSocketAddress(host, port), 250)
            true
        } catch (_: Exception) {
            false
        } finally {
            runCatching { socket.close() }
        }
    }
}
