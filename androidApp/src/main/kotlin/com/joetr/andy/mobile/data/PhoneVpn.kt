package com.joetr.andy.mobile.data

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import java.net.InetAddress

/** The active VPN transport on the phone, if any. */
class PhoneVpn(val addresses: Set<InetAddress>) {
    /**
     * Tailscale assigns every node a ULA address in `fd7a:115c:a1e0::/48`.
     * IPv4 CGNAT (100.64/10) alone is shared with mobile carriers and other VPNs.
     */
    val isTailscale: Boolean = addresses.any { address ->
        val raw = address.address
        raw.size == 16 && raw.copyOf(6).contentEquals(TAILSCALE_PREFIX)
    }

    companion object {
        private val TAILSCALE_PREFIX = byteArrayOf(
            0xfd.toByte(),
            0x7a,
            0x11,
            0x5c,
            0xa1.toByte(),
            0xe0.toByte(),
        )

        fun current(context: Context): PhoneVpn? = runCatching {
            val connectivity = context.getSystemService(ConnectivityManager::class.java)
            val network = connectivity.activeNetwork ?: return null
            val caps = connectivity.getNetworkCapabilities(network) ?: return null
            if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return null
            val addrs = connectivity.getLinkProperties(network)?.linkAddresses.orEmpty()
                .map { it.address }
                .toSet()
            PhoneVpn(addrs)
        }.getOrNull()
    }
}
