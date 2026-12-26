// SPDX-License-Identifier: Apache-2.0
// Adapted from Geppetto (https://github.com/rock3r/geppetto-android) Reconnect.kt.
package com.joetr.andy.mobile.data.screen

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

internal val RECONNECT_FOR: Duration = 2.minutes
internal val RECONNECT_WAIT_FOR_USER: Duration = 3.minutes

/**
 * Emits whenever Android switches default networks (e.g. Wi-Fi -> Cellular/VPN),
 * skipping the initial callback fired immediately upon registration.
 */
fun networkChanges(context: Context): Flow<Unit> = callbackFlow {
    val connectivity = context.applicationContext.getSystemService(ConnectivityManager::class.java)
    if (connectivity == null) {
        awaitClose {}
        return@callbackFlow
    }
    var lastNetwork: Network? = null
    val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            if (lastNetwork != network) {
                lastNetwork = network
                trySend(Unit)
            }
        }
    }
    runCatching { connectivity.registerDefaultNetworkCallback(callback) }
    awaitClose { runCatching { connectivity.unregisterNetworkCallback(callback) } }
}.drop(1)

/**
 * Retries a dropped session for up to [RECONNECT_FOR] while [visible] is true,
 * capping pauses at 2s when the Mac is actively answering (macOS briefly refuses new
 * connections after dropping a viewer) and retrying immediately on network switch.
 */
internal suspend fun <T> reconnectLoop(
    visible: StateFlow<Boolean>,
    shouldContinue: (T) -> Boolean,
    attempt: suspend () -> T,
    otherNetwork: suspend () -> Unit,
    macAnswers: () -> Boolean = { false },
    clock: TimeSource = TimeSource.Monotonic,
) {
    var spent = Duration.ZERO
    var pause = 1.seconds
    while (true) {
        withTimeoutOrNull(RECONNECT_WAIT_FOR_USER) { visible.first { it } } ?: return
        val started = clock.markNow()
        val result = attempt()
        if (!shouldContinue(result)) return
        if (spent + started.elapsedNow() >= RECONNECT_FOR) return
        val networkCame = withTimeoutOrNull(pause) { otherNetwork(); true } == true
        spent += started.elapsedNow()
        pause = if (networkCame) 1.seconds else minOf(pause * 2, if (macAnswers()) 2.seconds else 8.seconds)
    }
}

/**
 * Runs [attempt], cancelling it early if the phone switches networks while [isStuck] is true.
 */
internal suspend fun <T> attemptOnCurrentNetwork(
    isStuck: () -> Boolean,
    otherNetwork: suspend () -> Unit,
    onNetworkChanged: () -> T,
    attempt: suspend () -> T,
): T = coroutineScope {
    val trying = async { attempt() }
    val watching = async { otherNetwork() }
    val changed = select {
        trying.onAwait { false }
        watching.onAwait { isStuck() }
    }
    watching.cancel()
    if (!changed) return@coroutineScope trying.await()
    trying.cancelAndJoin()
    onNetworkChanged()
}
