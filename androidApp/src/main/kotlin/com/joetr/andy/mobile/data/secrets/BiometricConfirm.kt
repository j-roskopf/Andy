package com.joetr.andy.mobile.data.secrets

import android.app.Activity
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.CancellationSignal
import android.util.Log
import javax.crypto.Cipher

/**
 * Prompts the user to confirm with strong biometric or device screen lock to unlock a
 * Keystore [Cipher] for one cryptographic operation.
 */
object BiometricConfirm {
    fun canAuthenticate(activity: Activity): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return false
        val manager = activity.getSystemService(BiometricManager::class.java) ?: return false
        val authenticators = BiometricManager.Authenticators.BIOMETRIC_STRONG or
            BiometricManager.Authenticators.DEVICE_CREDENTIAL
        return manager.canAuthenticate(authenticators) == BiometricManager.BIOMETRIC_SUCCESS
    }

    fun confirm(
        activity: Activity,
        title: String,
        subtitle: String? = null,
        cipher: Cipher,
        onResult: (Cipher?) -> Unit,
    ) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            onResult(null)
            return
        }
        val authenticators = BiometricManager.Authenticators.BIOMETRIC_STRONG or
            BiometricManager.Authenticators.DEVICE_CREDENTIAL
        val builder = BiometricPrompt.Builder(activity)
            .setTitle(title)
            .setAllowedAuthenticators(authenticators)
        if (!subtitle.isNullOrBlank()) {
            builder.setSubtitle(subtitle)
        }
        builder.build().authenticate(
            BiometricPrompt.CryptoObject(cipher),
            CancellationSignal(),
            activity.mainExecutor,
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    onResult(result.cryptoObject?.cipher)
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    Log.i("BiometricConfirm", "Authentication cancelled/failed: $errString ($errorCode)")
                    onResult(null)
                }
            },
        )
    }
}
