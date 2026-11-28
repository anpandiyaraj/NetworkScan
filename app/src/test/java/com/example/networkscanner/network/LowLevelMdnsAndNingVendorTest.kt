package com.example.networkscanner.network

import com.example.networkscanner.model.DeviceType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LowLevelMdnsAndNingVendorTest {

    @Test
    fun buildPtrQuery_encodesServiceLabelsCorrectly() {
        val query = LowLevelMdnsScanner.buildPtrQuery("_companion-link._tcp.local")
        // 12-byte header + length-prefixed labels + 0x00 + 4-byte footer
        assertTrue(query.size > 20)
        // QDCOUNT == 1
        assertEquals(0, query[4].toInt())
        assertEquals(1, query[5].toInt())
    }

    @Test
    fun ningVendorRules_distinguishOdmPcIoTAndMobileVendors() {
        // Lenovo ODM (LCFC) -> PC / Laptop
        assertEquals(
            DeviceType.PC_LAPTOP,
            DeviceClassifier.classify(
                isGateway = false,
                vendor = "LCFC(HeFei) Electronics Technology"
            )
        )
        // KVM virtual machine MAC -> PC / Laptop
        assertEquals(
            DeviceType.PC_LAPTOP,
            DeviceClassifier.classify(
                isGateway = false,
                macAddress = "52:54:00:12:34:56"
            )
        )
        // Xiaomi Electronics -> Smart Home / IoT, while Xiaomi Communications -> Mobile
        assertEquals(
            DeviceType.IOT,
            DeviceClassifier.classify(
                isGateway = false,
                vendor = "XIAOMI Electronics,CO.,LTD"
            )
        )
        assertEquals(
            DeviceType.MOBILE_TABLET,
            DeviceClassifier.classify(
                isGateway = false,
                vendor = "Xiaomi Communications Co Ltd"
            )
        )
        // Mobile ODM (Wingtech / Fairphone) -> Mobile / Tablet
        assertEquals(
            DeviceType.MOBILE_TABLET,
            DeviceClassifier.classify(
                isGateway = false,
                vendor = "Fairphone"
            )
        )
        // AVM FRITZ!Box -> Router
        assertEquals(
            DeviceType.ROUTER,
            DeviceClassifier.classify(
                isGateway = false,
                vendor = "AVM Audiovisuelles Marketing und Computersysteme GmbH"
            )
        )
    }
}
