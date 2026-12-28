package com.seagazer.nikz.discovery

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import com.seagazer.nikz.connection.CameraEndpoint
import java.net.Inet4Address
import javax.net.SocketFactory

data class WifiAddress(val ip: String, val prefixLength: Int)

data class WifiLink(
    val network: Network,
    val addresses: List<WifiAddress>,
    val gateway: String?,
    val ssid: String?,
    val validated: Boolean,
)

/**
 * ConnectivityManager view of the phone's Wi-Fi links. A camera AP usually has no internet, so Android may keep
 * cellular as the default network; sockets for camera traffic must come from the matching Wi-Fi [Network]'s
 * [SocketFactory] instead of the default route.
 */
object WifiNetworks {
    private fun manager(context: Context): ConnectivityManager? =
        context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager

    private data class ConnectedWifi(val ip: String?, val ssid: String?)

    @Suppress("DEPRECATION")
    private fun connectedWifi(context: Context): ConnectedWifi? {
        // SSID is redacted to "<unknown ssid>" on recent Android without location permission; it is only a hint.
        val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager ?: return null
        val info = runCatching { wifi.connectionInfo }.getOrNull() ?: return null
        val ip = info.ipAddress.takeIf { it != 0 }?.let {
            "${it and 0xFF}.${(it shr 8) and 0xFF}.${(it shr 16) and 0xFF}.${(it shr 24) and 0xFF}"
        }
        val ssid = runCatching { info.ssid }.getOrNull()?.trim('"')?.takeIf { it.isNotBlank() && !it.startsWith("<") }
        return ConnectedWifi(ip, ssid)
    }

    @Suppress("DEPRECATION")
    fun wifiLinks(context: Context): List<WifiLink> {
        val cm = manager(context) ?: return emptyList()
        val networks = runCatching { cm.allNetworks }.getOrDefault(emptyArray())
        val connected = connectedWifi(context)
        val out = ArrayList<WifiLink>()
        for (network in networks) {
            val caps = runCatching { cm.getNetworkCapabilities(network) }.getOrNull() ?: continue
            if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) continue
            val lp = runCatching { cm.getLinkProperties(network) }.getOrNull() ?: continue
            val addresses = lp.linkAddresses.mapNotNull { la ->
                val addr = la.address as? Inet4Address ?: return@mapNotNull null
                if (addr.isLoopbackAddress || addr.isLinkLocalAddress) return@mapNotNull null
                val host = addr.hostAddress ?: return@mapNotNull null
                WifiAddress(host, la.prefixLength)
            }
            if (addresses.isEmpty()) continue
            val gateway = lp.routes.asSequence()
                .filter { it.isDefaultRoute }
                .mapNotNull { (it.gateway as? Inet4Address)?.hostAddress }
                .firstOrNull()
            val ssid = connected?.ssid?.takeIf { connected.ip != null && addresses.any { a -> a.ip == connected.ip } }
            out.add(
                WifiLink(
                    network = network,
                    addresses = addresses,
                    gateway = gateway,
                    ssid = ssid,
                    validated = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED),
                )
            )
        }
        return out
    }

    /**
     * Camera AP primary path: the camera is the Wi-Fi gateway. Connecting with the real PTP/IP handshake right away
     * avoids a bare TCP probe against the body's single PTP/IP client slot (which can make it refuse the real session
     * and leave Wi-Fi mode).
     */
    fun cameraApEndpoint(context: Context, links: List<WifiLink> = wifiLinks(context)): CameraEndpoint? {
        for (link in links) {
            if (!SubnetMath.looksLikeCameraAp(link.ssid, link.validated)) continue
            for (addr in link.addresses) {
                val gateway = SubnetMath.cameraApGateway(addr.ip, addr.prefixLength, link.gateway) ?: continue
                return CameraEndpoint(host = gateway, port = 15740, localAddress = addr.ip, source = "ap-gateway")
            }
        }
        return null
    }

    /** SocketFactory bound to the Wi-Fi network owning [localAddress], else to the Wi-Fi subnet containing [host]. */
    fun socketFactoryForHost(context: Context, host: String, localAddress: String?): SocketFactory? {
        val links = wifiLinks(context)
        if (localAddress != null) {
            links.firstOrNull { link -> link.addresses.any { it.ip == localAddress } }
                ?.let { return it.network.socketFactory }
        }
        return links.firstOrNull { link ->
            link.addresses.any { addr -> SubnetMath.inSameSubnet(addr.ip, host, addr.prefixLength) }
        }?.network?.socketFactory
    }

    fun socketFactoryForLocalAddress(context: Context, localIp: String): SocketFactory? =
        wifiLinks(context).firstOrNull { link -> link.addresses.any { it.ip == localIp } }?.network?.socketFactory

    fun describe(context: Context): String = wifiLinks(context).joinToString("; ") { link ->
        val local = link.addresses.joinToString(",") { "${it.ip}/${it.prefixLength}" }
        "wifi local=$local gw=${link.gateway ?: "-"} validated=${link.validated}"
    }
}
