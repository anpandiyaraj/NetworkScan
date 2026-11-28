package com.example.networkscanner.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OuiLookupTest {

    @Test
    fun normalizeMac_handlesColonsDashesAndRejectsInvalid() {
        assertEquals("A4:83:E7:11:22:33", OuiLookup.normalizeMac("a4-83-e7-11-22-33"))
        assertEquals("00:14:22:AA:BB:CC", OuiLookup.normalizeMac(" 00:14:22:aa:bb:cc "))
        assertNull(OuiLookup.normalizeMac("00:00:00:00:00:00"))
        assertNull(OuiLookup.normalizeMac("ff:ff:ff:ff:ff:ff"))
        assertNull(OuiLookup.normalizeMac("not-a-mac"))
    }

    @Test
    fun isRandomizedMac_checksLocallyAdministeredBit() {
        // 0x02 bit set -> randomized
        assertTrue(OuiLookup.isRandomizedMac("DA:A1:19:00:11:22"))
        assertTrue(OuiLookup.isRandomizedMac("02:11:22:33:44:55"))
        // 0x02 bit clear -> hardware OUI
        assertFalse(OuiLookup.isRandomizedMac("A4:83:E7:11:22:33"))
    }

    @Test
    fun lookupVendor_returnsVendorForKnownOuiAndNullForRandomized() {
        assertEquals("Apple", OuiLookup.lookupVendor("A4:83:E7:11:22:33"))
        assertEquals("TP-Link", OuiLookup.lookupVendor("50:C7:BF:AA:BB:CC"))
        assertNull(OuiLookup.lookupVendor("DA:A1:19:00:11:22"))
    }
}
