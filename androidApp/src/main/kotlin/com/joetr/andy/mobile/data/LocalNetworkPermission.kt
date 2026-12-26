package com.joetr.andy.mobile.data

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat

/**
 * Android 17 (API 37) gates local-network traffic (NsdManager discovery, raw LAN sockets,
 * `.local` resolution) behind the runtime `ACCESS_LOCAL_NETWORK` permission for apps
 * targeting API 37+.
 */
object LocalNetworkPermission {
    const val NAME: String = Manifest.permission.ACCESS_LOCAL_NETWORK

    // Android 17 (API 37); Build.VERSION_CODES has no public constant for it yet.
    private const val ANDROID_17_SDK = 37
    private const val PREFS = "andy_mobile_permissions"
    private const val KEY_AUTO_REQUESTED = "local_network_permission_auto_requested"

    fun isRequired(): Boolean = Build.VERSION.SDK_INT >= ANDROID_17_SDK

    fun isGranted(context: Context): Boolean =
        !isRequired() ||
            ContextCompat.checkSelfPermission(context, NAME) == PackageManager.PERMISSION_GRANTED

    /** True only for the first automatic prompt; later prompts are user-initiated. */
    fun shouldAutoRequest(context: Context): Boolean =
        isRequired() && !isGranted(context) &&
            !context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_AUTO_REQUESTED, false)

    fun markAutoRequested(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_AUTO_REQUESTED, true)
            .apply()
    }
}
