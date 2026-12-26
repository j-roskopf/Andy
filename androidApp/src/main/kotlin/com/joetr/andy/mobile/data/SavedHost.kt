package com.joetr.andy.mobile.data

import app.andy.service.RemoteHostCapabilities
import kotlinx.serialization.Serializable
import java.util.UUID

@Serializable
data class SavedHost(
    val id: String = UUID.randomUUID().toString(),
    val displayName: String,
    /** MagicDNS name, Tailscale IP, or LAN hostname — used for VNC and as URL host fallback. */
    val address: String,
    val vncPort: Int = RemoteHostCapabilities.DefaultVncPort,
    /**
     * Network Access base URL (Tailscale Serve HTTPS or LAN HTTP), e.g.
     * `https://laptop.tailnet.ts.net` or `http://100.x.y.z:8565`.
     * When blank, derived as `http://$address:8565`.
     */
    val networkAccessBaseUrl: String = "",
    val notes: String = "",
    /**
     * macOS account short name (or full name) for SRP-6a / ARD authentication.
     * Required for Apple High Performance mode (HEVC + audio + encrypted session).
     * Leave blank for legacy VNC password-only servers (Linux x11vnc/wayvnc).
     */
    val vncUsername: String = "",
    /**
     * TOFU downgrade protection: once a Mac authenticates via SRP-6a + encrypted record layer,
     * refuse weaker unauthenticated/unencrypted logins before sending the password.
     * Automatically reset if the user edits [address] or [vncPort].
     */
    val macProvedItself: Boolean = false,
    /**
     * Alternate LAN / VPN addresses learned from `andyd` on this Mac, used as automatic failover
     * when the primary address does not answer.
     */
    val alternateAddresses: List<String> = emptyList(),
    /** When true, unlocking the saved Screen Sharing password requires biometric / screen lock. */
    val requireBiometric: Boolean = false,
) {
    fun resolvedNetworkAccessBaseUrl(): String {
        val trimmed = networkAccessBaseUrl.trim().trimEnd('/')
        if (trimmed.isNotEmpty()) return trimmed
        val host = address.trim()
        return if (host.startsWith("http://") || host.startsWith("https://")) {
            host.trimEnd('/')
        } else {
            "http://$host:8565"
        }
    }

    fun vncHost(): String {
        val trimmed = address.trim()
        return when {
            trimmed.startsWith("http://") || trimmed.startsWith("https://") ->
                trimmed.substringAfter("://").substringBefore('/').substringBefore(':')
            else -> trimmed.substringBefore(':')
        }
    }

    /** AES-GCM AAD binding string tying saved Screen Sharing credentials to this exact target. */
    fun vncCredentialAad(): ByteArray =
        "$id\n${vncHost().lowercase()}\n$vncPort".toByteArray(Charsets.UTF_8)
}

enum class HostReachability {
    Unknown,
    Checking,
    VncOpen,
    Unreachable,
}

data class HostStatus(
    val reachability: HostReachability = HostReachability.Unknown,
    val message: String? = null,
    val isAppleServer: Boolean = false,
)
