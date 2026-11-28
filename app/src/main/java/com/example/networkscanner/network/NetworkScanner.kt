package com.example.networkscanner.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.os.Build
import com.example.networkscanner.model.DeviceType
import com.example.networkscanner.model.NetworkDevice
import com.example.networkscanner.model.NetworkInfo
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

data class ScanUpdate(
    val networkInfo: NetworkInfo?,
    val progress: Float,
    val phaseMessage: String,
    val devices: List<NetworkDevice>,
    val isScanning: Boolean,
    val errorMessage: String? = null
)

private data class HostProbeResult(
    val ip: String,
    val latencyMs: Int?,
    val ttl: Int?,
    val openPorts: List<Int>
)

class NetworkScanner(private val context: Context) {

    init {
        OuiLookup.initialize(context)
    }

    companion object {
        private val QUICK_TCP_FALLBACK_PORTS = intArrayOf(445, 139, 22, 80, 443, 8080, 5000, 3389, 62078, 8008, 5555)
        private val HEURISTIC_PORTS = listOf(80, 443, 22, 445, 139, 3389, 5555, 62078, 8008, 8009, 7000, 7100, 9100, 515, 631)
        private const val PING_TIMEOUT_MS = 900
        private const val PORT_TIMEOUT_MS = 220
        private const val MAX_CONCURRENCY = 50

        private val PING_RTT_REGEX = Regex("""time[=<]([\d.]+)\s*ms""")
        private val PING_TTL_REGEX = Regex("""ttl=(\d+)""", RegexOption.IGNORE_CASE)
    }

    fun getActiveNetworkInfo(): NetworkInfo? {
        val wifiManager = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        @Suppress("DEPRECATION")
        val wifiInfo = wifiManager?.connectionInfo
        @Suppress("DEPRECATION")
        val dhcpInfo = wifiManager?.dhcpInfo

        val rawSsid = wifiInfo?.ssid?.removeSurrounding("\"")
            ?.takeUnless { it == "<unknown ssid>" || it.isBlank() }
        val bssid = OuiLookup.normalizeMac(wifiInfo?.bssid)

        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        if (cm != null) {
            val activeNetwork = cm.activeNetwork
            val caps = cm.getNetworkCapabilities(activeNetwork)
            val linkProps = cm.getLinkProperties(activeNetwork)

            val isLocalNetwork = caps != null && (
                caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
                )

            if (isLocalNetwork && linkProps != null) {
                val ipv4Link = linkProps.linkAddresses.firstOrNull {
                    it.address is Inet4Address && !it.address.isLoopbackAddress
                }
                val localIp = ipv4Link?.address?.hostAddress
                if (localIp != null) {
                    val routeGateway = linkProps.routes
                        .firstOrNull { it.isDefaultRoute && it.gateway is Inet4Address }
                        ?.gateway?.hostAddress
                    val dhcpGateway = if (dhcpInfo != null && dhcpInfo.gateway != 0) {
                        intLittleEndianToIp(dhcpInfo.gateway)
                    } else {
                        null
                    }
                    return NetworkInfo(
                        localIp = localIp,
                        prefixLength = ipv4Link.prefixLength,
                        gatewayIp = routeGateway ?: dhcpGateway ?: guessDotOneGateway(localIp),
                        interfaceName = linkProps.interfaceName ?: "wlan0",
                        ssid = rawSsid,
                        bssid = bssid
                    )
                }
            }
        }

        return findFallbackNetworkInterface(rawSsid, bssid)
    }

    private fun intLittleEndianToIp(ip: Int): String =
        "${ip and 0xFF}.${(ip shr 8) and 0xFF}.${(ip shr 16) and 0xFF}.${(ip shr 24) and 0xFF}"

    private fun guessDotOneGateway(localIp: String): String? {
        val parts = localIp.split(".")
        return if (parts.size == 4) "${parts[0]}.${parts[1]}.${parts[2]}.1" else null
    }

    private fun findFallbackNetworkInterface(ssid: String?, bssid: String?): NetworkInfo? {
        return try {
            val interfaces = NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
            for (iface in interfaces) {
                if (!iface.isUp || iface.isLoopback || iface.isVirtual) continue
                val lowerName = iface.name.lowercase()
                if (lowerName.startsWith("rmnet") || lowerName.startsWith("ccmni")) continue
                for (addr in iface.interfaceAddresses) {
                    val inet = addr.address
                    if (inet is Inet4Address && !inet.isLoopbackAddress && inet.isSiteLocalAddress) {
                        val ip = inet.hostAddress ?: continue
                        return NetworkInfo(
                            localIp = ip,
                            prefixLength = addr.networkPrefixLength.toInt().coerceIn(8, 30),
                            gatewayIp = guessDotOneGateway(ip),
                            interfaceName = iface.name,
                            ssid = ssid,
                            bssid = bssid
                        )
                    }
                }
            }
            null
        } catch (_: Exception) {
            null
        }
    }

    fun scanNetwork(): Flow<ScanUpdate> = flow {
        val netInfo = getActiveNetworkInfo()
        if (netInfo == null) {
            emit(
                ScanUpdate(
                    networkInfo = null,
                    progress = 0f,
                    phaseMessage = "Disconnected",
                    devices = emptyList(),
                    isScanning = false,
                    errorMessage = "Not connected to a Wi-Fi or local Ethernet network."
                )
            )
            return@flow
        }

        val localMac = getLocalInterfaceMac(netInfo.interfaceName)
        val localVendor = OuiLookup.lookupVendor(localMac)
            ?: Build.MANUFACTURER.replaceFirstChar { it.uppercase() }

        val initialDevices = mutableMapOf<String, NetworkDevice>()
        initialDevices[netInfo.localIp] = NetworkDevice(
            ipAddress = netInfo.localIp,
            deviceName = "${Build.MANUFACTURER.replaceFirstChar { it.uppercase() }} ${Build.MODEL}".trim(),
            macAddress = localMac,
            isRandomizedMac = OuiLookup.isRandomizedMac(localMac),
            vendor = localVendor,
            deviceType = DeviceType.MOBILE_TABLET,
            discoveryMethod = "Local",
            isLocalDevice = true
        )

        netInfo.gatewayIp?.let { gw ->
            if (gw != netInfo.localIp) {
                val gwPing = pingOrTcpReachable(gw)
                val arpNow = ArpTableReader.readArpTable()
                val gwMac = arpNow[gw] ?: netInfo.bssid
                val gwVendor = OuiLookup.lookupVendor(gwMac)
                initialDevices[gw] = NetworkDevice(
                    ipAddress = gw,
                    deviceName = gwVendor?.let { "$it Router" } ?: "Gateway",
                    macAddress = gwMac,
                    isRandomizedMac = OuiLookup.isRandomizedMac(gwMac),
                    vendor = gwVendor,
                    deviceType = DeviceType.ROUTER,
                    latencyMs = gwPing?.latencyMs,
                    ttl = gwPing?.ttl,
                    discoveryMethod = "Gateway",
                    isGateway = true
                )
            }
        }

        emit(
            ScanUpdate(
                networkInfo = netInfo,
                progress = 0.08f,
                phaseMessage = "Starting radar sweep...",
                devices = sortDevices(initialDevices.values),
                isScanning = true
            )
        )

        val wifiManager = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        val multicastLock = wifiManager?.createMulticastLock("NetworkScannerMulticast")?.apply {
            setReferenceCounted(false)
            try {
                acquire()
            } catch (_: Exception) {
            }
        }

        try {
            val hostsToScan = SubnetUtils.getHostAddresses(netInfo.localIp, netInfo.prefixLength)
            val totalHosts = hostsToScan.size.coerceAtLeast(1)
            val sweptCount = AtomicInteger(0)

            // Phase 1 & 2: Run ping/TCP sweep in parallel with SSDP, NsdManager, and Ning-style LowLevelMdnsScanner
            val (ssdpMap, nsdMdnsMap, hostProbes) = coroutineScope {
                val ssdpDeferred = async { DeviceNameResolver.discoverSsdpDevices(1600L) }
                val mdnsDeferred = async { DeviceNameResolver.discoverMdnsNames(context, 1600L) }

                val semaphore = Semaphore(MAX_CONCURRENCY)
                val probeJobs = hostsToScan.map { ip ->
                    async(Dispatchers.IO) {
                        semaphore.withPermit {
                            val result = if (ip == netInfo.localIp) {
                                HostProbeResult(ip, 0, 64, emptyList())
                            } else {
                                pingOrTcpReachable(ip)
                            }
                            sweptCount.incrementAndGet()
                            result
                        }
                    }
                }

                emit(
                    ScanUpdate(
                        networkInfo = netInfo,
                        progress = 0.25f,
                        phaseMessage = "Sweeping ${hostsToScan.size} subnet addresses...",
                        devices = sortDevices(initialDevices.values),
                        isScanning = true
                    )
                )

                val reachable = probeJobs.awaitAll().filterNotNull().associateBy { it.ip }
                Triple(ssdpDeferred.await(), mdnsDeferred.await(), reachable)
            }

            // Phase 2.5: Run low-level multicast DNS (224.0.0.251:5353) with reverse PTR for live IPs
            val rawMdnsMap = LowLevelMdnsScanner.scanLanMdns(
                reverseLookupIps = hostProbes.keys.toList(),
                listenDurationMs = 1200L
            )

            // Phase 3: Read ARP & ip neigh table after sweep (with brief settle read like Ning)
            val arpFirst = ArpTableReader.readArpTable()
            kotlinx.coroutines.delay(200L)
            val arpTable = arpFirst + ArpTableReader.readArpTable()

            val mdnsIps = nsdMdnsMap.keys + rawMdnsMap.keys
            val candidateIps = (
                hostProbes.keys +
                    arpTable.keys +
                    ssdpMap.keys +
                    mdnsIps +
                    listOfNotNull(netInfo.localIp, netInfo.gatewayIp)
                )
                .filter { it in hostsToScan || it == netInfo.localIp || it == netInfo.gatewayIp }
                .distinct()
                .sortedWith(SubnetUtils::compareIps)

            fun combinedMdnsName(ip: String): String? {
                val low = rawMdnsMap[ip]
                return listOfNotNull(
                    low?.friendlyName?.takeIf { it.isNotBlank() },
                    low?.hostname?.takeIf { it.isNotBlank() },
                    nsdMdnsMap[ip]?.first?.takeIf { it.isNotBlank() }
                ).firstOrNull()
            }

            fun combinedMdnsServices(ip: String): List<String> {
                return (rawMdnsMap[ip]?.services.orEmpty() + nsdMdnsMap[ip]?.second.orEmpty()).distinct()
            }

            val previewDevices = candidateIps.map { ip ->
                initialDevices[ip] ?: run {
                    val probe = hostProbes[ip]
                    val mac = arpTable[ip]
                    val isRand = OuiLookup.isRandomizedMac(mac)
                    val vendor = OuiLookup.lookupVendor(mac)
                    val mdnsName = combinedMdnsName(ip)
                    val prelimType = DeviceClassifier.classify(
                        isGateway = false,
                        isLocalDevice = false,
                        macAddress = mac,
                        deviceName = mdnsName ?: ssdpMap[ip]?.friendlyName,
                        vendor = vendor,
                        mdnsServices = combinedMdnsServices(ip),
                        ssdpDeviceType = ssdpMap[ip]?.deviceType,
                        ssdpModel = rawMdnsMap[ip]?.modelHint,
                        isRandomizedMac = isRand,
                        ttl = probe?.ttl
                    )
                    NetworkDevice(
                        ipAddress = ip,
                        deviceName = mdnsName
                            ?: ssdpMap[ip]?.friendlyName?.takeIf { it.isNotBlank() }
                            ?: vendor?.let { "$it (${ip.substringAfterLast('.')})" }
                            ?: ip,
                        macAddress = mac,
                        isRandomizedMac = isRand,
                        vendor = vendor,
                        deviceType = prelimType,
                        ttl = probe?.ttl,
                        latencyMs = probe?.latencyMs
                    )
                }
            }

            emit(
                ScanUpdate(
                    networkInfo = netInfo,
                    progress = 0.62f,
                    phaseMessage = "Found ${candidateIps.size} active hosts · Fingerprinting devices...",
                    devices = sortDevices(previewDevices),
                    isScanning = true
                )
            )

            // Check if local gateway answers reverse DNS PTR queries
            val gatewayAnswersDns = netInfo.gatewayIp?.let { gw ->
                DnsLookup.queryPtr(gw, gw, timeoutMs = 600) != null
            } ?: false

            // Phase 4: Deepen host metadata (ports, NetBIOS, Gateway DNS PTR, Reverse DNS, Classification)
            val finalDevices = coroutineScope {
                val detailSemaphore = Semaphore(20)
                candidateIps.map { ip ->
                    async(Dispatchers.IO) {
                        detailSemaphore.withPermit {
                            val isLocal = ip == netInfo.localIp
                            val isGateway = ip == netInfo.gatewayIp
                            val probe = hostProbes[ip]

                            val openPorts = if (isLocal) {
                                emptyList()
                            } else {
                                probePorts(ip, HEURISTIC_PORTS)
                            }

                            val mac = when {
                                isLocal -> localMac ?: arpTable[ip]
                                isGateway -> arpTable[ip] ?: netInfo.bssid
                                else -> arpTable[ip]
                            }
                            val isRandomized = OuiLookup.isRandomizedMac(mac)
                            val ssdp = ssdpMap[ip]
                            val mdnsName = combinedMdnsName(ip)
                            val mdnsServices = combinedMdnsServices(ip)
                            val mdnsModel = rawMdnsMap[ip]?.modelHint

                            val vendor = OuiLookup.lookupVendor(mac)
                                ?: ssdp?.manufacturer?.let { OuiLookup.simplifyVendorName(it) }
                                ?: if (isLocal) localVendor else null
                            val rawVendorForClassify = OuiLookup.lookupRawVendor(mac) ?: vendor

                            val netBiosName = if (!isLocal) {
                                DeviceNameResolver.queryNetBiosName(ip, timeoutMs = 280)
                            } else {
                                null
                            }

                            val gatewayDnsName = if (!isLocal && gatewayAnswersDns && netInfo.gatewayIp != null) {
                                DnsLookup.queryPtr(netInfo.gatewayIp, ip, timeoutMs = 450)
                                    ?.takeIf { it.isNotBlank() && it != ip && DeviceNameResolver.isPlausibleHostname(it) }
                            } else {
                                null
                            }

                            val reverseDnsName = if (!isLocal && gatewayDnsName == null && mdnsName == null && ssdp?.friendlyName == null && netBiosName == null) {
                                DeviceNameResolver.resolveReverseDns(ip)
                            } else {
                                null
                            }

                            val resolvedHostname = listOfNotNull(
                                mdnsName,
                                ssdp?.friendlyName?.takeIf { it.isNotBlank() },
                                netBiosName?.takeIf { it.isNotBlank() },
                                gatewayDnsName?.takeIf { it.isNotBlank() },
                                reverseDnsName?.takeIf { it.isNotBlank() }
                            ).firstOrNull()

                            val modelAndServerHints = listOfNotNull(
                                mdnsModel,
                                ssdp?.modelName,
                                ssdp?.serverHint
                            ).joinToString(" ").takeIf { it.isNotBlank() }

                            val deviceType = DeviceClassifier.classify(
                                isGateway = isGateway,
                                isLocalDevice = isLocal,
                                macAddress = mac,
                                deviceName = resolvedHostname,
                                vendor = rawVendorForClassify,
                                openPorts = openPorts,
                                mdnsServices = mdnsServices,
                                ssdpDeviceType = ssdp?.deviceType,
                                ssdpModel = modelAndServerHints,
                                hasNetBios = netBiosName != null,
                                isRandomizedMac = isRandomized,
                                ttl = probe?.ttl
                            )

                            val displayName = resolvedHostname ?: when {
                                isLocal -> "${Build.MANUFACTURER.replaceFirstChar { it.uppercase() }} ${Build.MODEL}".trim()
                                isGateway -> vendor?.let { "$it Router" } ?: "Network Gateway"
                                vendor != null -> "$vendor (${ip.substringAfterLast('.')})"
                                deviceType == DeviceType.MOBILE_TABLET -> "Mobile Device (${ip.substringAfterLast('.')})"
                                else -> ip
                            }

                            val method = buildList {
                                if (isLocal) add("Local")
                                if (probe?.ttl != null) add("ICMP")
                                if (openPorts.isNotEmpty()) add("TCP")
                                if (mac != null) add("ARP")
                                if (mdnsName != null || mdnsServices.isNotEmpty()) add("mDNS")
                                if (ssdp != null) add("SSDP")
                                if (netBiosName != null) add("NetBIOS")
                                if (gatewayDnsName != null) add("DHCP-DNS")
                            }.ifEmpty { listOf("ARP") }.joinToString(" · ")

                            NetworkDevice(
                                ipAddress = ip,
                                deviceName = displayName,
                                macAddress = mac,
                                isRandomizedMac = isRandomized,
                                vendor = vendor,
                                deviceType = deviceType,
                                openPorts = openPorts,
                                discoveryMethod = method,
                                ttl = probe?.ttl,
                                latencyMs = probe?.latencyMs,
                                isGateway = isGateway,
                                isLocalDevice = isLocal
                            )
                        }
                    }
                }.awaitAll()
            }

            emit(
                ScanUpdate(
                    networkInfo = netInfo,
                    progress = 1f,
                    phaseMessage = "Scan complete · ${finalDevices.size} devices online",
                    devices = sortDevices(finalDevices),
                    isScanning = false
                )
            )
        } finally {
            try {
                if (multicastLock?.isHeld == true) {
                    multicastLock.release()
                }
            } catch (_: Exception) {
            }
        }
    }.flowOn(Dispatchers.IO)

    private fun sortDevices(devices: Collection<NetworkDevice>): List<NetworkDevice> {
        return devices.sortedWith(
            compareByDescending<NetworkDevice> { it.isLocalDevice }
                .thenByDescending { it.isGateway }
                .thenComparator { a, b -> SubnetUtils.compareIps(a.ipAddress, b.ipAddress) }
        )
    }

    /**
     * Uses Android's `/system/bin/ping` first to capture real ICMP reachability, RTT, and TTL
     * (e.g. TTL=64 for Android/iOS/Linux vs TTL=128 for Windows), then falls back to parallel
     * TCP probes for hosts that drop ICMP echo requests.
     */
    private suspend fun pingOrTcpReachable(ip: String): HostProbeResult? {
        val startMs = System.currentTimeMillis()
        var process: Process? = null
        try {
            process = Runtime.getRuntime().exec(arrayOf("/system/bin/ping", "-c", "1", "-W", "1", ip))
            val output = process.inputStream.bufferedReader().readText()
            val finishedOk = process.waitFor(PING_TIMEOUT_MS + 400L, TimeUnit.MILLISECONDS) &&
                process.exitValue() == 0
            if (finishedOk) {
                val rtt = PING_RTT_REGEX.find(output)?.groupValues?.getOrNull(1)?.toFloatOrNull()?.toInt()
                if (rtt != null) {
                    val ttl = PING_TTL_REGEX.find(output)?.groupValues?.getOrNull(1)?.toIntOrNull()
                    return HostProbeResult(ip = ip, latencyMs = rtt, ttl = ttl, openPorts = emptyList())
                }
            }
        } catch (_: Exception) {
            // Fall through to TCP probe
        } finally {
            process?.destroyForcibly()
        }

        return withContext(Dispatchers.IO) {
            val hit = CompletableDeferred<Int>()
            val jobs = QUICK_TCP_FALLBACK_PORTS.map { port ->
                async {
                    if (isPortOpen(ip, port, 180)) {
                        hit.complete(port)
                    }
                }
            }
            val firstPort = withTimeoutOrNull(550L) { hit.await() }
            jobs.forEach { it.cancel() }
            if (firstPort != null) {
                val elapsed = (System.currentTimeMillis() - startMs).toInt()
                HostProbeResult(ip = ip, latencyMs = elapsed, ttl = null, openPorts = listOf(firstPort))
            } else {
                null
            }
        }
    }

    private suspend fun probePorts(ip: String, ports: List<Int>): List<Int> = coroutineScope {
        ports.map { port ->
            async(Dispatchers.IO) {
                if (isPortOpen(ip, port, PORT_TIMEOUT_MS)) port else null
            }
        }.awaitAll().filterNotNull().sorted()
    }

    private fun isPortOpen(ip: String, port: Int, timeoutMs: Int): Boolean {
        return try {
            Socket().use { socket ->
                socket.connect(InetSocketAddress(ip, port), timeoutMs)
                true
            }
        } catch (_: Exception) {
            false
        }
    }

    private fun getLocalInterfaceMac(interfaceName: String): String? {
        return try {
            val iface = NetworkInterface.getByName(interfaceName) ?: return null
            val bytes = iface.hardwareAddress ?: return null
            val mac = bytes.joinToString(":") { "%02X".format(it) }
            OuiLookup.normalizeMac(mac)
        } catch (_: Exception) {
            null
        }
    }
}
