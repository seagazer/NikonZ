package com.seagazer.nikz.discovery

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SubnetMathTest {
    @Test
    fun ipParsing_andFormatting() {
        assertEquals(0xC0A82B0FL, SubnetMath.parseIp("192.168.43.15"))
        assertEquals("192.168.43.15", SubnetMath.ipToString(0xC0A82B0FL))
        assertNull(SubnetMath.parseIp("192.168.43"))
        assertNull(SubnetMath.parseIp("300.1.1.1"))
        assertNull(SubnetMath.parseIp("camera.local"))
        assertEquals("192.168.43.0", SubnetMath.networkBase("192.168.43.1", 24))
        assertEquals("10.0.2.0", SubnetMath.networkBase("10.0.2.15", 24))
    }

    @Test
    fun candidateHosts_slash24_excludesSelfNetworkAndBroadcast() {
        val hosts = SubnetMath.candidateHosts(LocalSubnet("ap0", "192.168.43.1", 24))
        assertEquals(253, hosts.size)
        assertEquals("192.168.43.2", hosts.first())
        assertEquals("192.168.43.254", hosts.last())
        // Camera Wi-Fi APs typically hand the phone 192.168.1.x/24 and live at 192.168.1.1: the first probe target.
        val cameraAp = SubnetMath.candidateHosts(LocalSubnet("wlan0", "192.168.1.23", 24))
        assertEquals("192.168.1.1", cameraAp.first())
        assertFalse("192.168.43.1" in hosts)
        assertFalse("192.168.43.0" in hosts)
        assertFalse("192.168.43.255" in hosts)
    }

    @Test
    fun candidateHosts_slash28_andWidePrefixCap() {
        val small = SubnetMath.candidateHosts(LocalSubnet("wlan1", "172.20.10.1", 28))
        assertEquals(13, small.size)
        assertEquals("172.20.10.2", small.first())
        assertEquals("172.20.10.14", small.last())
        val wide = SubnetMath.candidateHosts(LocalSubnet("wlan0", "10.0.2.15", 16))
        assertEquals(253, wide.size)
        assertTrue("10.0.2.2" in wide)
        assertFalse("10.0.2.15" in wide)
    }

    @Test
    fun localAddressForHost_prefersHotspotInterfaces() {
        val subnets = listOf(
            LocalSubnet("wlan0", "192.168.1.50", 24),
            LocalSubnet("ap0", "192.168.43.1", 24),
            LocalSubnet("rmnet0", "10.0.2.15", 24),
        )
        assertEquals("192.168.43.1", SubnetMath.localAddressForHost("192.168.43.17", subnets))
        assertEquals("192.168.1.50", SubnetMath.localAddressForHost("192.168.1.99", subnets))
        assertNull(SubnetMath.localAddressForHost("10.20.30.40", subnets))
        assertNull(SubnetMath.localAddressForHost("not-an-ip", subnets))
    }

    @Test
    fun interfacePriority_ordersHotspotThenWifiThenWired() {
        val sorted = listOf("eth0", "wlan0", "ap0", "swlan0", "usb0").sortedBy { SubnetMath.interfacePriority(it) }
        assertEquals(listOf("ap0", "swlan0", "wlan0", "eth0", "usb0"), sorted)
    }

    @Test
    fun cameraApGateway_prefersInSubnetGatewayElseNikonDefault() {
        assertEquals("192.168.1.1", SubnetMath.cameraApGateway("192.168.1.2", 24, "192.168.1.1"))
        assertEquals("192.168.1.1", SubnetMath.cameraApGateway("192.168.1.2", 24, null))
        assertEquals("192.168.10.1", SubnetMath.cameraApGateway("192.168.10.212", 24, "192.168.10.1"))
        // A gateway outside our subnet is ignored; non-192.168.1.x leases have no convention fallback.
        assertEquals("192.168.1.1", SubnetMath.cameraApGateway("192.168.1.50", 24, "10.0.0.1"))
        assertNull(SubnetMath.cameraApGateway("192.168.50.20", 24, null))
        assertNull(SubnetMath.cameraApGateway("192.168.50.20", 24, "192.168.50.20"))
        // Self-gateway on a 192.168.1.x lease still falls back to the Nikon convention.
        assertEquals("192.168.1.1", SubnetMath.cameraApGateway("192.168.1.2", 24, "192.168.1.2"))
    }

    @Test
    fun cameraApDetection_matchesNikonSsidOrUnvalidatedWifi() {
        assertTrue(SubnetMath.looksLikeCameraAp("NIKON_Z_6_2_95782", validated = true))
        assertTrue(SubnetMath.looksLikeCameraAp("nikon z 50", validated = true))
        assertTrue(SubnetMath.looksLikeCameraAp("SomeCameraAP", validated = false))
        assertFalse(SubnetMath.looksLikeCameraAp("HUAWEI-AP", validated = true))
        assertFalse(SubnetMath.looksLikeCameraAp(null, validated = true))
    }

    @Test
    fun inSameSubnet_respectsPrefix() {
        assertTrue(SubnetMath.inSameSubnet("192.168.10.59", "192.168.10.212", 24))
        assertFalse(SubnetMath.inSameSubnet("192.168.1.1", "192.168.10.212", 24))
        assertTrue(SubnetMath.inSameSubnet("10.0.2.15", "10.0.2.2", 16))
        assertFalse(SubnetMath.inSameSubnet("not-an-ip", "192.168.1.1", 24))
    }
}
