package com.joetr.andy.mobile.data

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.net.Inet6Address
import java.util.concurrent.Executors
import kotlin.coroutines.resume

/** A Mac or VNC server advertising Screen Sharing via Bonjour (`_rfb._tcp`). */
data class DiscoveredHost(
    val name: String,
    internal val service: NsdServiceInfo,
)

/** Resolved address and port for a Bonjour-discovered host. */
data class ResolvedDiscoveredHost(
    val name: String,
    val host: String,
    val port: Int,
)

/**
 * Discovers Macs advertising Screen Sharing on the local network (`_rfb._tcp`).
 * Only service names are collected while browsing; IP resolution happens on demand when
 * the user picks a host so the list never caches stale addresses.
 */
class MacDiscovery(context: Context) {
    private val nsd = context.applicationContext.getSystemService(NsdManager::class.java)
    private val executor = Executors.newSingleThreadExecutor()

    fun discover(): Flow<List<DiscoveredHost>> = callbackFlow {
        if (nsd == null) {
            trySend(emptyList())
            close()
            return@callbackFlow
        }
        val services = linkedMapOf<String, NsdServiceInfo>()
        fun publish() = trySend(services.values.map { DiscoveredHost(it.serviceName, it) })

        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(serviceType: String) = Unit
            override fun onDiscoveryStopped(serviceType: String) = Unit
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                close()
            }
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) = Unit
            override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                services[serviceInfo.serviceName] = serviceInfo
                publish()
            }
            override fun onServiceLost(serviceInfo: NsdServiceInfo) {
                if (services.remove(serviceInfo.serviceName) != null) publish()
            }
        }
        publish()
        runCatching {
            nsd.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener)
        }.onFailure {
            close()
            return@callbackFlow
        }
        awaitClose { runCatching { nsd.stopServiceDiscovery(listener) } }
    }

    suspend fun resolve(host: DiscoveredHost): ResolvedDiscoveredHost? = withTimeoutOrNull(RESOLVE_TIMEOUT_MS) {
        if (nsd == null) return@withTimeoutOrNull null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            resolveWithCallback(host)
        } else {
            resolveLegacy(host)
        }
    }

    @Suppress("NewApi")
    private suspend fun resolveWithCallback(host: DiscoveredHost): ResolvedDiscoveredHost? =
        suspendCancellableCoroutine { continuation ->
            val callback = object : NsdManager.ServiceInfoCallback {
                override fun onServiceInfoCallbackRegistrationFailed(errorCode: Int) {
                    if (continuation.isActive) continuation.resume(null)
                }

                override fun onServiceUpdated(serviceInfo: NsdServiceInfo) {
                    // Prefer IPv4: link-local IPv6 addresses need an interface scope id.
                    val addr = serviceInfo.hostAddresses
                        .sortedBy { it is Inet6Address }
                        .firstOrNull() ?: return
                    runCatching { nsd?.unregisterServiceInfoCallback(this) }
                    val ip = addr.hostAddress ?: return
                    if (continuation.isActive) {
                        continuation.resume(ResolvedDiscoveredHost(host.name, ip, serviceInfo.port))
                    }
                }

                override fun onServiceLost() = Unit
                override fun onServiceInfoCallbackUnregistered() = Unit
            }
            nsd?.registerServiceInfoCallback(host.service, executor, callback)
            continuation.invokeOnCancellation {
                runCatching { nsd?.unregisterServiceInfoCallback(callback) }
            }
        }

    @Suppress("DEPRECATION")
    private suspend fun resolveLegacy(host: DiscoveredHost): ResolvedDiscoveredHost? =
        suspendCancellableCoroutine { continuation ->
            nsd?.resolveService(
                host.service,
                object : NsdManager.ResolveListener {
                    override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                        if (continuation.isActive) continuation.resume(null)
                    }

                    override fun onServiceResolved(serviceInfo: NsdServiceInfo) {
                        val ip = serviceInfo.host?.hostAddress
                        if (continuation.isActive) {
                            continuation.resume(
                                ip?.let { ResolvedDiscoveredHost(host.name, it, serviceInfo.port) },
                            )
                        }
                    }
                },
            )
        }

    private companion object {
        const val SERVICE_TYPE = "_rfb._tcp"
        const val RESOLVE_TIMEOUT_MS = 5_000L
    }
}
