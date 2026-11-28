package com.example.networkscanner.network

import com.example.networkscanner.model.DeviceType
import org.junit.Assert.assertEquals
import org.junit.Test

class DeviceClassifierTest {

    @Test
    fun classify_gatewayIsAlwaysRouter_andLocalIsAlwaysMobile() {
        assertEquals(
            DeviceType.ROUTER,
            DeviceClassifier.classify(
                isGateway = true,
                deviceName = "192.168.1.1",
                vendor = null,
                openPorts = listOf(80, 443)
            )
        )
        assertEquals(
            DeviceType.MOBILE_TABLET,
            DeviceClassifier.classify(
                isGateway = false,
                isLocalDevice = true,
                deviceName = "Custom-OEM-Model"
            )
        )
    }

    @Test
    fun classify_detectsMobileByPortManufacturerModelOrFullOuiVendor() {
        // Apple lockdownd port
        assertEquals(
            DeviceType.MOBILE_TABLET,
            DeviceClassifier.classify(
                isGateway = false,
                deviceName = null,
                vendor = "Apple, Inc.",
                openPorts = listOf(62078)
            )
        )
        // Port 8008 WITHOUT 8009 = phone with Google Home (8008 + 8009 = Chromecast/TV)
        assertEquals(
            DeviceType.MOBILE_TABLET,
            DeviceClassifier.classify(
                isGateway = false,
                openPorts = listOf(8008)
            )
        )
        assertEquals(
            DeviceType.TV_MEDIA,
            DeviceClassifier.classify(
                isGateway = false,
                openPorts = listOf(8008, 8009)
            )
        )
        // Full IEEE OUI vendor strings
        assertEquals(
            DeviceType.MOBILE_TABLET,
            DeviceClassifier.classify(
                isGateway = false,
                vendor = "GUANGDONG OPPO MOBILE TELECOMMUNICATIONS CORP.,LTD"
            )
        )
        assertEquals(
            DeviceType.MOBILE_TABLET,
            DeviceClassifier.classify(
                isGateway = false,
                vendor = "Samsung Electronics Co.,Ltd"
            )
        )
        // Model prefix in DHCP/DNS hostname
        assertEquals(
            DeviceType.MOBILE_TABLET,
            DeviceClassifier.classify(
                isGateway = false,
                deviceName = "SM-S918B"
            )
        )
    }

    @Test
    fun classify_detectsMobileViaPassiveTtl64AndRandomizedMacHeuristics() {
        // Android 10+ / iOS 14+ phone when ARP is restricted by SELinux:
        // responds to ping with TTL=64, no NetBIOS, no SSDP, no server ports, no vendor
        assertEquals(
            DeviceType.MOBILE_TABLET,
            DeviceClassifier.classify(
                isGateway = false,
                deviceName = null,
                vendor = null,
                openPorts = emptyList(),
                hasNetBios = false,
                ttl = 64
            )
        )

        // Randomized MAC on Wi-Fi with no server ports and non-Windows TTL
        assertEquals(
            DeviceType.MOBILE_TABLET,
            DeviceClassifier.classify(
                isGateway = false,
                isRandomizedMac = true,
                hasNetBios = false,
                ttl = 64
            )
        )
    }

    @Test
    fun classify_detectsPcLaptopByPortsNetBiosOrWindowsTtl() {
        assertEquals(
            DeviceType.PC_LAPTOP,
            DeviceClassifier.classify(
                isGateway = false,
                deviceName = "DESKTOP-WORK",
                vendor = "Dell Inc.",
                openPorts = listOf(445, 3389)
            )
        )
        assertEquals(
            DeviceType.PC_LAPTOP,
            DeviceClassifier.classify(
                isGateway = false,
                deviceName = "MacBook-Pro",
                vendor = "Apple",
                openPorts = listOf(22)
            )
        )
        assertEquals(
            DeviceType.PC_LAPTOP,
            DeviceClassifier.classify(
                isGateway = false,
                ttl = 128
            )
        )
    }

    @Test
    fun classify_detectsPrinter() {
        assertEquals(
            DeviceType.PRINTER,
            DeviceClassifier.classify(
                isGateway = false,
                deviceName = "HP-OfficeJet",
                vendor = "HP",
                openPorts = listOf(9100, 631)
            )
        )
    }
}
