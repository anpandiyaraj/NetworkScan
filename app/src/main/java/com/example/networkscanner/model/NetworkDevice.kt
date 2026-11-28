package com.example.networkscanner.model

enum class DeviceType(val label: String) {
    ROUTER("Router"),
    MOBILE_TABLET("Mobile / Tablet"),
    PC_LAPTOP("PC / Laptop"),
    TV_MEDIA("TV / Media"),
    PRINTER("Printer"),
    IOT("IoT / Smart Home"),
    UNKNOWN("Unknown")
}

data class NetworkDevice(
    val ipAddress: String,
    val deviceName: String,
    val macAddress: String?,
    val isRandomizedMac: Boolean = false,
    val vendor: String? = null,
    val deviceType: DeviceType = DeviceType.UNKNOWN,
    val openPorts: List<Int> = emptyList(),
    val discoveryMethod: String = "",
    val ttl: Int? = null,
    val latencyMs: Int? = null,
    val isGateway: Boolean = false,
    val isLocalDevice: Boolean = false
) {
    val macDisplay: String
        get() = when {
            macAddress != null -> macAddress
            else -> "Unavailable (Android 10+)"
        }
}

data class NetworkInfo(
    val localIp: String,
    val prefixLength: Int,
    val gatewayIp: String?,
    val interfaceName: String,
    val ssid: String? = null,
    val bssid: String? = null
)
