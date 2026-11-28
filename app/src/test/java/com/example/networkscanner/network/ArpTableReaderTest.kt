package com.example.networkscanner.network

import org.junit.Assert.assertEquals
import org.junit.Test

class ArpTableReaderTest {

    @Test
    fun parseArpLines_extractsValidEntriesAndSkipsIncomplete() {
        val sample = sequenceOf(
            "IP address       HW type     Flags       HW address            Mask     Device",
            "192.168.1.1      0x1         0x2         50:c7:bf:11:22:33     *        wlan0",
            "192.168.1.2      0x1         0x0         00:00:00:00:00:00     *        wlan0",
            "192.168.1.15     0x1         0x2         a4:83:e7:aa:bb:cc     *        wlan0"
        )
        val parsed = ArpTableReader.parseArpLines(sample)
        assertEquals(
            mapOf(
                "192.168.1.1" to "50:C7:BF:11:22:33",
                "192.168.1.15" to "A4:83:E7:AA:BB:CC"
            ),
            parsed
        )
    }

    @Test
    fun parseIpNeighLines_extractsLladdr() {
        val sample = sequenceOf(
            "192.168.1.1 dev wlan0 lladdr 50:c7:bf:11:22:33 REACHABLE",
            "192.168.1.5 dev wlan0 FAILED",
            "192.168.1.20 dev wlan0 lladdr dc:a6:32:01:02:03 STALE"
        )
        val parsed = ArpTableReader.parseIpNeighLines(sample)
        assertEquals(
            mapOf(
                "192.168.1.1" to "50:C7:BF:11:22:33",
                "192.168.1.20" to "DC:A6:32:01:02:03"
            ),
            parsed
        )
    }
}
