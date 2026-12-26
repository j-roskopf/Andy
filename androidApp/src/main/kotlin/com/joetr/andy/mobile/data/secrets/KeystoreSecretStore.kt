package com.joetr.andy.mobile.data.secrets

import android.content.Context
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import android.security.keystore.StrongBoxUnavailableException
import android.util.Base64
import android.util.Log
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.joetr.andy.mobile.di.MobileScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import java.security.KeyStore
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

private val Context.secretDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "andy_mobile_secrets",
)

/**
 * Keystore-backed string store. Ciphertext lives in DataStore; AES-256-GCM keys never leave
 * AndroidKeyStore.
 *
 * Security upgrades:
 * - Prefers StrongBox hardware security module (with TEE fallback) and requires the device
 *   to be unlocked (`setUnlockedDeviceRequired(true)` on API 28+).
 * - Optional AES-GCM Additional Authenticated Data ([aad]) binds secrets (such as VNC
 *   passwords) to a specific host address + port so editing a host's address invalidates
 *   the stored password instead of sending it to a different machine.
 * - Optional per-use biometric / device-credential key ([LockMode.UserAuth]) for secrets
 *   the user wants gated behind fingerprint / face / screen lock.
 * - Transparently migrates legacy v1 / unbound secrets on read so existing saved hosts keep
 *   working seamlessly.
 *
 * Sync helpers always hop to [Dispatchers.IO] — DataStore + runBlocking on Main deadlocks.
 */
@SingleIn(MobileScope::class)
@Inject
class KeystoreSecretStore(
    context: Context,
) {
    enum class LockMode {
        Standard,
        UserAuth,
    }

    private val appContext = context.applicationContext
    private val dataStore = appContext.secretDataStore

    fun get(key: String, aad: ByteArray? = null): String? {
        val packed = runBlocking(Dispatchers.IO) {
            dataStore.data.first()[stringPreferencesKey(key)]
        } ?: return null
        val parsed = parseRecord(packed) ?: return null
        if (parsed.lockMode == LockMode.UserAuth) return null
        return try {
            val secretKey = when (parsed.keyVersion) {
                KEY_VERSION_V2 -> standardKeyV2()
                else -> legacyKeyV1() ?: return null
            }
            val plain = decryptBytes(secretKey, parsed.iv, parsed.ciphertext, if (parsed.boundAad) aad else null)
            // Transparently upgrade legacy v1 or unbound entries to v2 + AAD.
            if (parsed.keyVersion != KEY_VERSION_V2 || (aad != null && !parsed.boundAad)) {
                runCatching { put(key, plain, aad) }
            }
            plain
        } catch (e: AEADBadTagException) {
            Log.w(TAG, "Secret '$key' failed AAD/tag check (host changed?); removing", e)
            remove(key)
            null
        } catch (e: KeyPermanentlyInvalidatedException) {
            Log.w(TAG, "Keystore key invalidated for '$key'; rotating", e)
            dropKey(KEY_ALIAS_V2)
            null
        } catch (e: Exception) {
            Log.w(TAG, "Could not decrypt secret '$key'", e)
            null
        }
    }

    fun put(key: String, value: String?, aad: ByteArray? = null) {
        runBlocking(Dispatchers.IO) {
            dataStore.edit { prefs ->
                val prefKey = stringPreferencesKey(key)
                if (value.isNullOrEmpty()) {
                    prefs.remove(prefKey)
                } else {
                    prefs[prefKey] = encryptV2(value, aad)
                }
            }
        }
    }

    fun lockModeOf(key: String): LockMode? {
        val packed = runBlocking(Dispatchers.IO) {
            dataStore.data.first()[stringPreferencesKey(key)]
        } ?: return null
        return parseRecord(packed)?.lockMode
    }

    /** Creates a Cipher for BiometricPrompt to unlock before calling [putWithConfirmedCipher]. */
    fun cipherToSeal(): Cipher? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        return try {
            Cipher.getInstance(TRANSFORMATION).apply {
                init(Cipher.ENCRYPT_MODE, userAuthKey())
            }
        } catch (e: KeyPermanentlyInvalidatedException) {
            dropKey(KEY_ALIAS_USER)
            runCatching {
                Cipher.getInstance(TRANSFORMATION).apply { init(Cipher.ENCRYPT_MODE, userAuthKey()) }
            }.getOrNull()
        } catch (e: Exception) {
            Log.w(TAG, "User-auth Keystore key unavailable", e)
            null
        }
    }

    fun putWithConfirmedCipher(key: String, value: String, confirmed: Cipher, aad: ByteArray? = null): Boolean =
        try {
            if (aad != null) confirmed.updateAAD(aad)
            val iv = confirmed.iv
            val ciphertext = confirmed.doFinal(value.toByteArray(Charsets.UTF_8))
            val tag = if (aad != null) PREFIX_USER_BOUND else PREFIX_USER
            val packed = "$tag:${Base64.encodeToString(iv, Base64.NO_WRAP)}:${Base64.encodeToString(ciphertext, Base64.NO_WRAP)}"
            runBlocking(Dispatchers.IO) {
                dataStore.edit { it[stringPreferencesKey(key)] = packed }
            }
            true
        } catch (e: Exception) {
            Log.w(TAG, "Failed to save biometric-protected secret '$key'", e)
            false
        }

    /** Creates a Cipher for BiometricPrompt to unlock before calling [getWithConfirmedCipher]. */
    fun cipherToOpen(key: String): Cipher? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        val packed = runBlocking(Dispatchers.IO) {
            dataStore.data.first()[stringPreferencesKey(key)]
        } ?: return null
        val parsed = parseRecord(packed)?.takeIf { it.lockMode == LockMode.UserAuth } ?: return null
        return try {
            Cipher.getInstance(TRANSFORMATION).apply {
                init(Cipher.DECRYPT_MODE, userAuthKey(), GCMParameterSpec(TAG_BITS, parsed.iv))
            }
        } catch (e: KeyPermanentlyInvalidatedException) {
            Log.w(TAG, "Biometric key retired; dropping user-locked secrets", e)
            dropKey(KEY_ALIAS_USER)
            remove(key)
            null
        } catch (e: Exception) {
            Log.w(TAG, "Failed to prepare biometric decrypt cipher", e)
            null
        }
    }

    fun getWithConfirmedCipher(key: String, confirmed: Cipher, aad: ByteArray? = null): String? {
        val packed = runBlocking(Dispatchers.IO) {
            dataStore.data.first()[stringPreferencesKey(key)]
        } ?: return null
        val parsed = parseRecord(packed)?.takeIf { it.lockMode == LockMode.UserAuth } ?: return null
        return try {
            if (parsed.boundAad && aad != null) confirmed.updateAAD(aad)
            String(confirmed.doFinal(parsed.ciphertext), Charsets.UTF_8)
        } catch (e: AEADBadTagException) {
            Log.w(TAG, "User-locked secret '$key' does not match host AAD; forgetting", e)
            remove(key)
            null
        } catch (e: Exception) {
            Log.w(TAG, "Failed to open biometric-protected secret '$key'", e)
            null
        }
    }

    fun remove(key: String) = put(key, null)

    fun clearKeys(keys: Iterable<String>) {
        runBlocking(Dispatchers.IO) {
            dataStore.edit { prefs ->
                keys.forEach { prefs.remove(stringPreferencesKey(it)) }
            }
        }
    }

    private fun encryptV2(plain: String, aad: ByteArray?): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, standardKeyV2())
        if (aad != null) cipher.updateAAD(aad)
        val iv = cipher.iv
        val encrypted = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        val prefix = if (aad != null) PREFIX_V2_BOUND else PREFIX_V2
        return "$prefix:${Base64.encodeToString(iv, Base64.NO_WRAP)}:${Base64.encodeToString(encrypted, Base64.NO_WRAP)}"
    }

    private fun decryptBytes(
        key: SecretKey,
        iv: ByteArray,
        ciphertext: ByteArray,
        aad: ByteArray?,
    ): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, iv))
        if (aad != null) cipher.updateAAD(aad)
        return String(cipher.doFinal(ciphertext), Charsets.UTF_8)
    }

    private class ParsedRecord(
        val keyVersion: Int,
        val lockMode: LockMode,
        val boundAad: Boolean,
        val iv: ByteArray,
        val ciphertext: ByteArray,
    )

    private fun parseRecord(packed: String): ParsedRecord? {
        val parts = packed.split(':')
        return when {
            parts.size == 3 && parts[0] == PREFIX_V2_BOUND -> decode(KEY_VERSION_V2, LockMode.Standard, true, parts[1], parts[2])
            parts.size == 3 && parts[0] == PREFIX_V2 -> decode(KEY_VERSION_V2, LockMode.Standard, false, parts[1], parts[2])
            parts.size == 3 && parts[0] == PREFIX_USER_BOUND -> decode(KEY_VERSION_V2, LockMode.UserAuth, true, parts[1], parts[2])
            parts.size == 3 && parts[0] == PREFIX_USER -> decode(KEY_VERSION_V2, LockMode.UserAuth, false, parts[1], parts[2])
            // Legacy v1 format: "<base64 iv>:<base64 ciphertext>"
            parts.size == 2 -> decode(KEY_VERSION_V1, LockMode.Standard, false, parts[0], parts[1])
            else -> null
        }
    }

    private fun decode(
        keyVersion: Int,
        lockMode: LockMode,
        boundAad: Boolean,
        ivB64: String,
        ctB64: String,
    ): ParsedRecord? = runCatching {
        ParsedRecord(
            keyVersion = keyVersion,
            lockMode = lockMode,
            boundAad = boundAad,
            iv = Base64.decode(ivB64, Base64.NO_WRAP),
            ciphertext = Base64.decode(ctB64, Base64.NO_WRAP),
        )
    }.getOrNull()

    private fun legacyKeyV1(): SecretKey? {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        return keyStore.getKey(KEY_ALIAS_V1, null) as? SecretKey
    }

    private fun standardKeyV2(): SecretKey = getOrCreateKey(KEY_ALIAS_V2, requireUserAuth = false)

    private fun userAuthKey(): SecretKey = getOrCreateKey(KEY_ALIAS_USER, requireUserAuth = true)

    private fun getOrCreateKey(alias: String, requireUserAuth: Boolean): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        (keyStore.getKey(alias, null) as? SecretKey)?.let { return it }
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            try {
                generateKey(alias, strongBox = true, requireUserAuth = requireUserAuth)
            } catch (e: Exception) {
                if (e !is StrongBoxUnavailableException) {
                    Log.w(TAG, "StrongBox unavailable for $alias; falling back to TEE Keystore", e)
                }
                runCatching { keyStore.deleteEntry(alias) }
                generateKey(alias, strongBox = false, requireUserAuth = requireUserAuth)
            }
        } else {
            generateKey(alias, strongBox = false, requireUserAuth = requireUserAuth)
        }
    }

    private fun generateKey(alias: String, strongBox: Boolean, requireUserAuth: Boolean): SecretKey {
        val builder = KeyGenParameterSpec.Builder(
            alias,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            builder.setIsStrongBoxBacked(strongBox)
            builder.setUnlockedDeviceRequired(true)
        }
        if (requireUserAuth && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            builder.setUserAuthenticationRequired(true)
            builder.setUserAuthenticationParameters(
                0,
                KeyProperties.AUTH_BIOMETRIC_STRONG or KeyProperties.AUTH_DEVICE_CREDENTIAL,
            )
        }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        generator.init(builder.build())
        return generator.generateKey()
    }

    private fun dropKey(alias: String) {
        runCatching {
            val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            ks.deleteEntry(alias)
        }
    }

    companion object {
        private const val TAG = "KeystoreSecretStore"
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val KEY_ALIAS_V1 = "andy_mobile_secret_aes"
        private const val KEY_ALIAS_V2 = "andy_mobile_secret_aes_v2"
        private const val KEY_ALIAS_USER = "andy_mobile_secret_aes_user"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val TAG_BITS = 128
        private const val KEY_VERSION_V1 = 1
        private const val KEY_VERSION_V2 = 2
        private const val PREFIX_V2 = "v2"
        private const val PREFIX_V2_BOUND = "v2b"
        private const val PREFIX_USER = "u2"
        private const val PREFIX_USER_BOUND = "u2b"
    }
}
