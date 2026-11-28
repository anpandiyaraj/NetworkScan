package com.example.networkscanner.network

import com.example.networkscanner.model.DeviceType

object DeviceClassifier {

    private val PRINTER_PORTS = setOf(9100, 515, 631)
    private val PC_PORTS = setOf(445, 139, 3389, 22, 5900)
    private val SERVER_OR_INFRA_PORTS = setOf(22, 53, 80, 139, 443, 445, 515, 631, 3389, 5900, 9100)

    private val ROUTER_KEYWORDS = listOf(
        "router", "gateway", "openwrt", "mikrotik", "routerboard", "ubiquiti", "unifi",
        "fritz", "avm", "compal", "arcadyan", "sagemcom", "technicolor", "sercomm",
        "fiberhome", "calix", "tp-link", "tplink", "netgear", "linksys", "d-link",
        "dlink", "cisco", "eero", "orbi", "arris", "zyxel", "tenda", "mercusys"
    )
    private val PRINTER_KEYWORDS = listOf(
        "printer", "epson", "canon", "brother", "laserjet", "deskjet", "officejet", "ipp", "xerox", "lexmark"
    )
    private val TV_KEYWORDS = listOf(
        "chromecast", "appletv", "apple tv", "airplay", "roku", "bravia", "azurewave",
        "tizen", "webos", "firetv", "fire tv", "smarttv", "smart tv", "androidtv",
        "television", "samsung tv", "lg tv", "sony tv", "shield"
    )
    private val MOBILE_KEYWORDS = listOf(
        "iphone", "ipad", "ipod", "android", "mobile", "smartphone", "phone", "tablet",
        "galaxy", "pixel", "redmi", "poco", "oneplus", "nord", "xiaomi communications",
        "xiaomi", "huawei", "honor", "samsung", "sm-", "gt-", "oppo", "cph", "reno",
        "vivo", "iqoo", "realme", "rmx", "narzo", "motorola", "moto", "razr", "fairphone",
        "nothing", "nokia", "hmd", "infinix", "tecno", "transsion", "itel", "meizu",
        "htc", "zte", "blackberry", "wingtech", "huaqin", "longcheer", "tinno",
        "lg mobile", "lg electronics (mobile", "sony mobile", "mi pad", "mi-pad",
        "galaxy tab", "galaxy-tab", "lenovo tab", "lenovo-tab", "fire hd", "fire-hd",
        "xperia", "zenfone"
    )
    private val PC_KEYWORDS = listOf(
        "macbook", "imac", "mac mini", "mac-mini", "macpro", "desktop", "laptop", "notebook",
        "thinkpad", "chromebook", "workstation", "windows", "ubuntu", "debian", "fedora",
        "dell", "lenovo", "lcfc", "micro-star", "msi", "acer", "asrock", "gigabyte", "giga-byte",
        "hewlett", "microsoft", "surface", "intel", "vmware", "virtualbox"
    )
    private val IOT_KEYWORDS = listOf(
        "xiaomi smart home", "xiaomi electronics", "esp_", "esp-", "espressif", "tuya",
        "shelly", "hue", "nest", "wyze", "ring", "echo", "alexa", "homepod", "sonos",
        "google home", "camera", "smartplug", "thermostat", "raspberry", "tasmota"
    )

    fun classify(
        isGateway: Boolean,
        isLocalDevice: Boolean = false,
        macAddress: String? = null,
        deviceName: String? = null,
        vendor: String? = null,
        openPorts: List<Int> = emptyList(),
        mdnsServices: List<String> = emptyList(),
        ssdpDeviceType: String? = null,
        ssdpModel: String? = null,
        hasNetBios: Boolean = false,
        isRandomizedMac: Boolean = false,
        ttl: Int? = null
    ): DeviceType {
        if (isGateway) return DeviceType.ROUTER
        if (isLocalDevice) return DeviceType.MOBILE_TABLET
        if (macAddress?.startsWith("52:54:00") == true || macAddress?.startsWith("08:00:27") == true) {
            return DeviceType.PC_LAPTOP
        }

        // 1. Reliable mDNS service types
        for (rawService in mdnsServices) {
            val s = rawService.lowercase()
            when {
                "_companion-link" in s -> return DeviceType.MOBILE_TABLET
                "_printer" in s || "_ipp" in s || "_pdl" in s -> return DeviceType.PRINTER
                "_airplay" in s || "_androidtvremote2" in s -> return DeviceType.TV_MEDIA
                "_homekit" in s || "_matter" in s || "_raop" in s || "_spotify-connect" in s -> return DeviceType.IOT
                "_smb" in s || "_afpovertcp" in s || "_ssh" in s || "_workstation" in s -> return DeviceType.PC_LAPTOP
            }
        }

        // 2. Reliable SSDP UPnP deviceType URNs
        if (!ssdpDeviceType.isNullOrBlank()) {
            val st = ssdpDeviceType.lowercase()
            when {
                "internetgatewaydevice" in st || "wandevice" in st || "wanconnectiondevice" in st ->
                    return DeviceType.ROUTER
                "printer" in st -> return DeviceType.PRINTER
                "mediarenderer" in st -> return DeviceType.TV_MEDIA
            }
        }

        // 3. Strong TCP port heuristics (matches usamaiqb/network-scanner)
        val ports = openPorts.toSet()
        when {
            ports.any { it in PRINTER_PORTS } -> return DeviceType.PRINTER
            7000 in ports || 7100 in ports -> return DeviceType.TV_MEDIA
            8008 in ports && 8009 in ports -> return DeviceType.TV_MEDIA
            // Port 8008 WITHOUT 8009 = phone running Google Home (not a Chromecast/TV)
            8008 in ports && 8009 !in ports -> return DeviceType.MOBILE_TABLET
            5555 in ports || 62078 in ports -> return DeviceType.MOBILE_TABLET
            ports.any { it in PC_PORTS } -> return DeviceType.PC_LAPTOP
        }

        // 4. Keyword matching across deviceName + ssdpModel + vendor
        // Check deviceName + ssdpModel first so specific hostnames ("MacBook", "Samsung TV")
        // win over broad vendor names ("Apple", "Samsung").
        val nameAndModel = listOfNotNull(deviceName, ssdpModel).joinToString(" ").lowercase()
        if (nameAndModel.isNotBlank()) {
            matchKeywords(nameAndModel)?.let { return it }
        }

        val vendorLower = vendor?.lowercase().orEmpty()
        if (vendorLower.isNotBlank()) {
            matchKeywords(vendorLower)?.let { return it }
        }

        // 5. NetBIOS or Windows TTL (128) -> PC / Laptop
        if (hasNetBios || (ttl != null && ttl in 115..130)) {
            return DeviceType.PC_LAPTOP
        }

        // 6. Passive smartphone/tablet heuristics (from usamaiqb/network-scanner):
        // Modern Android 10+ and iOS 14+ devices use randomized MACs (or ARP is restricted by SELinux),
        // expose no server ports, no NetBIOS, no UPnP/SSDP, and respond to ping with Linux/iOS/Android TTL (~64).
        if (isRandomizedMac && !hasNetBios && (ttl == null || ttl <= 64) && ports.none { it in SERVER_OR_INFRA_PORTS }) {
            return DeviceType.MOBILE_TABLET
        }

        val hasNonMobileMdns = mdnsServices.any { s ->
            val lower = s.lowercase()
            "_googlecast" !in lower && "_companion-link" !in lower
        }
        if (ttl != null && ttl in 48..64 &&
            !hasNetBios &&
            ssdpDeviceType == null &&
            ssdpModel == null &&
            !hasNonMobileMdns &&
            ports.none { it in SERVER_OR_INFRA_PORTS } &&
            vendor == null
        ) {
            return DeviceType.MOBILE_TABLET
        }

        return DeviceType.UNKNOWN
    }

    private fun matchKeywords(text: String): DeviceType? {
        return when {
            PRINTER_KEYWORDS.any { it in text } -> DeviceType.PRINTER
            TV_KEYWORDS.any { it in text } -> DeviceType.TV_MEDIA
            // Xiaomi Electronics / Smart Home (from Ning) -> IoT before generic "xiaomi" mobile match
            text.contains("xiaomi electronics") || text.contains("xiaomi smart home") -> DeviceType.IOT
            // Explicit tablet names before PC brands like "Lenovo" / "Surface"
            text.contains("ipad") || text.contains("tablet") || text.contains("galaxy tab") ||
                text.contains("galaxy-tab") || text.contains("lenovo tab") || text.contains("lenovo-tab") ||
                text.contains("mi pad") || text.contains("mi-pad") || text.contains("fire hd") ||
                text.contains("fire-hd") -> DeviceType.MOBILE_TABLET
            PC_KEYWORDS.any { it in text } -> DeviceType.PC_LAPTOP
            MOBILE_KEYWORDS.any { it in text } -> DeviceType.MOBILE_TABLET
            ROUTER_KEYWORDS.any { it in text } -> DeviceType.ROUTER
            IOT_KEYWORDS.any { it in text } -> DeviceType.IOT
            else -> null
        }
    }
}
