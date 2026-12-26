package app.andy.desktop.service.webchat

import app.andy.desktop.service.computeruse.MacScreenHelperBridge
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import java.util.concurrent.TimeUnit

/**
 * Provides macOS Screen Sharing companion data over Andy's existing authenticated
 * Network Access server — eliminating the need for a separate Mac helper app or pairing flow.
 */
internal object MacScreenHelperService {
    private val json = Json { ignoreUnknownKeys = true }

    private val EXCLUDED_IFACE_PREFIXES = listOf(
        "lo", "awdl", "llw", "anpi", "bridge", "vmenet", "vmnet", "docker", "vboxnet", "ap1",
    )

    fun capabilitiesJson(): JsonObject {
        val isMac = MacScreenHelperBridge.isMacOs()
        val hostname = runCatching { InetAddress.getLocalHost().hostName }.getOrDefault("")
        val username = System.getProperty("user.name").orEmpty()
        val accessibilityTrusted = if (isMac) MacScreenHelperBridge.isAccessibilityTrusted() else false
        val screenSharingOpen = isLocalPortOpen(5900)
        val addresses = collectHostAddresses()
        val displays = if (isMac) {
            runCatching { json.parseToJsonElement(MacScreenHelperBridge.displayGeometryJson()).jsonArray }
                .getOrDefault(JsonArray(emptyList()))
        } else {
            JsonArray(emptyList())
        }
        val hotKeys = if (isMac) readSymbolicHotKeys() else null

        return buildJsonObject {
            put("supported", isMac)
            put("platform", System.getProperty("os.name").orEmpty())
            put("arch", System.getProperty("os.arch").orEmpty())
            put("hostname", hostname)
            put("username", username)
            put("accessibilityTrusted", accessibilityTrusted)
            put("screenSharingOpen", screenSharingOpen)
            put(
                "addresses",
                buildJsonArray {
                    addresses.forEach { addr ->
                        add(
                            buildJsonObject {
                                put("address", addr.address)
                                put("vpn", addr.vpn)
                                put("tailscale", addr.tailscale)
                            },
                        )
                    }
                },
            )
            put("displays", displays)
            if (hotKeys != null) {
                put("symbolicHotKeys", hotKeys)
            }
        }
    }

    fun focusJson(): JsonObject {
        val raw = MacScreenHelperBridge.focusedElementJson()
        return runCatching { json.parseToJsonElement(raw).jsonObject }
            .getOrElse { buildJsonObject { put("error", "unavailable") } }
    }

    fun diagnosticsJson(): JsonObject {
        val isMac = MacScreenHelperBridge.isMacOs()
        return buildJsonObject {
            put("supported", isMac)
            put("osName", System.getProperty("os.name").orEmpty())
            put("osVersion", System.getProperty("os.version").orEmpty())
            put("osArch", System.getProperty("os.arch").orEmpty())
            put("screenSharingOpen", isLocalPortOpen(5900))
            put("accessibilityTrusted", if (isMac) MacScreenHelperBridge.isAccessibilityTrusted() else false)
            put("addressCount", collectHostAddresses().size)
        }
    }

    internal data class HostAddressInfo(
        val address: String,
        val vpn: Boolean,
        val tailscale: Boolean,
    )

    internal fun collectHostAddresses(): List<HostAddressInfo> {
        val results = mutableListOf<HostAddressInfo>()
        val interfaces = runCatching { NetworkInterface.getNetworkInterfaces()?.toList().orEmpty() }
            .getOrDefault(emptyList())
        for (iface in interfaces) {
            if (!runCatching { iface.isUp && !iface.isLoopback }.getOrDefault(false)) continue
            val name = iface.name.lowercase()
            if (EXCLUDED_IFACE_PREFIXES.any { name.startsWith(it) }) continue
            val isTun = name.startsWith("utun") || name.startsWith("tun") || name.startsWith("wg") || name.startsWith("tailscale")
            for (addr in iface.inetAddresses.toList()) {
                if (addr.isLoopbackAddress || addr.isLinkLocalAddress || addr.isMulticastAddress) continue
                val raw = addr.hostAddress?.substringBefore('%') ?: continue
                val isTailscale = isTailscaleAddress(addr)
                val isVpn = isTailscale || isTun
                if (addr is Inet6Address && !isVpn) continue
                results += HostAddressInfo(address = raw, vpn = isVpn, tailscale = isTailscale)
            }
        }
        // Prefer Tailscale/VPN addresses first, then LAN IPv4.
        return results
            .distinctBy { it.address }
            .sortedWith(compareByDescending<HostAddressInfo> { it.tailscale }.thenByDescending { it.vpn })
            .take(16)
    }

    private fun isTailscaleAddress(addr: InetAddress): Boolean {
        val bytes = addr.address
        if (addr is Inet4Address && bytes.size == 4) {
            val b0 = bytes[0].toInt() and 0xFF
            val b1 = bytes[1].toInt() and 0xFF
            return b0 == 100 && b1 in 64..127
        }
        if (addr is Inet6Address && bytes.size == 16) {
            return bytes[0] == 0xfd.toByte() &&
                bytes[1] == 0x7a.toByte() &&
                bytes[2] == 0x11.toByte() &&
                bytes[3] == 0x5c.toByte() &&
                bytes[4] == 0xa1.toByte() &&
                bytes[5] == 0xe0.toByte()
        }
        return false
    }

    private fun isLocalPortOpen(port: Int): Boolean = runCatching {
        Socket().use { s ->
            s.connect(InetSocketAddress("127.0.0.1", port), 400)
            true
        }
    }.getOrDefault(false)

    private fun readSymbolicHotKeys(): JsonObject? = runCatching {
        val export = ProcessBuilder("defaults", "export", "com.apple.symbolichotkeys", "-")
            .redirectErrorStream(false)
            .start()
        val plutil = ProcessBuilder("plutil", "-convert", "json", "-o", "-", "-")
            .redirectErrorStream(false)
            .start()
        val exportBytes = export.inputStream.use { it.readBytes() }
        export.waitFor(2, TimeUnit.SECONDS)
        if (exportBytes.isEmpty()) {
            plutil.destroyForcibly()
            return null
        }
        plutil.outputStream.use { it.write(exportBytes) }
        val jsonText = plutil.inputStream.bufferedReader().use { it.readText() }
        plutil.waitFor(2, TimeUnit.SECONDS)
        if (jsonText.isBlank()) return null
        json.parseToJsonElement(jsonText).jsonObject
    }.getOrNull()
}
