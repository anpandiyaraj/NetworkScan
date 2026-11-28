package com.example.networkscanner.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SubnetUtilsTest {

    @Test
    fun getHostAddresses_returns254HostsForSlash24() {
        val hosts = SubnetUtils.getHostAddresses("192.168.1.42", 24)
        assertEquals(254, hosts.size)
        assertEquals("192.168.1.1", hosts.first())
        assertEquals("192.168.1.254", hosts.last())
    }

    @Test
    fun getHostAddresses_capsLargeSubnetToSlash24() {
        val hosts = SubnetUtils.getHostAddresses("10.0.5.12", 16)
        assertEquals(254, hosts.size)
        assertEquals("10.0.5.1", hosts.first())
        assertEquals("10.0.5.254", hosts.last())
    }

    @Test
    fun compareIps_sortsNumerically() {
        val sorted = listOf("192.168.1.100", "192.168.1.2", "192.168.1.10")
            .sortedWith(SubnetUtils::compareIps)
        assertEquals(listOf("192.168.1.2", "192.168.1.10", "192.168.1.100"), sorted)
        assertTrue(SubnetUtils.compareIps("192.168.1.2", "192.168.1.10") < 0)
    }
}
