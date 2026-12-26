package com.joetr.andy.mobile.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.joetr.andy.mobile.data.secrets.KeystoreSecretStore
import com.joetr.andy.mobile.data.vnc.VncStreamQuality
import com.joetr.andy.mobile.navigation.MobileTab
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import com.joetr.andy.mobile.di.MobileScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import javax.crypto.Cipher

enum class ScreenPointerMode {
    Direct,
    Trackpad,
}

enum class ScreenDisplayMode {
    /**
     * Encrypted Apple RFB 3.889 Standard mode (SRP-6a + AES-128-CBC).
     * Mirrors the Mac's physical display(s) and keeps the Mac's screen ON.
     */
    Mirror,

    /**
     * Apple High Performance mode (SRP-6a + hardware HEVC 60fps + AAC-ELD audio).
     * Creates a virtual display; macOS turns off the Mac's physical screen while connected.
     */
    VirtualHevc,
}

/** Persisted appearance for the phone-only Andy workspace theme. */
enum class MobileThemeMode {
    Dark,
    Light,
}

@Serializable
data class ScreenSharingPreferences(
    val displayMode: ScreenDisplayMode = ScreenDisplayMode.Mirror,
    val playSound: Boolean = true,
    val clipboardSync: Boolean = true,
    val pointerMode: ScreenPointerMode = ScreenPointerMode.Direct,
    /** `"phone"` (match device shape) or `"<long>x<short>@<1|2>"`, e.g. `"1920x1080@2"`. */
    val displaySize: String = "phone",
    /** Constrained bitrate (0.33–6 Mbps) for cellular / slow VPN links; Full is 20–60 Mbps. */
    val constrainedBandwidth: Boolean = false,
    /** Auto-open phone keyboard when `andyd` reports a focused text field on the Mac. */
    val autoFocusKeyboard: Boolean = true,
) {
    val preferHighPerformance: Boolean
        get() = displayMode == ScreenDisplayMode.VirtualHevc
}

private val Context.hostMetaDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "andy_mobile_host_meta",
)

/**
 * Host metadata in DataStore; VNC / Network Access secrets in [KeystoreSecretStore].
 * Migrates once from legacy EncryptedSharedPreferences (`andy_mobile_hosts`).
 */
@SingleIn(MobileScope::class)
@Inject
class HostRepository(
    context: Context,
    private val secrets: KeystoreSecretStore,
) {
    private val appContext = context.applicationContext
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val meta = appContext.hostMetaDataStore

    private val _hosts = MutableStateFlow<List<SavedHost>>(emptyList())
    val hosts: StateFlow<List<SavedHost>> = _hosts.asStateFlow()

    private val _selectedHostId = MutableStateFlow<String?>(null)
    val selectedHostId: StateFlow<String?> = _selectedHostId.asStateFlow()

    private val _selectedTab = MutableStateFlow(MobileTab.Hosts)
    val selectedTab: StateFlow<MobileTab> = _selectedTab.asStateFlow()

    private val _screenPrefs = MutableStateFlow(ScreenSharingPreferences())
    val screenPrefs: StateFlow<ScreenSharingPreferences> = _screenPrefs.asStateFlow()

    private val _themeMode = MutableStateFlow(MobileThemeMode.Dark)
    val themeMode: StateFlow<MobileThemeMode> = _themeMode.asStateFlow()

    val selectedHost: SavedHost?
        get() {
            val id = _selectedHostId.value
            return _hosts.value.firstOrNull { it.id == id } ?: _hosts.value.firstOrNull()
        }

    init {
        // DataStore must not be touched via runBlocking on Main — it deadlocks.
        runBlocking(Dispatchers.IO) {
            migrateFromEncryptedPrefsIfNeeded()
            _hosts.value = loadHosts()
            _selectedHostId.value = meta.data.first()[KEY_SELECTED]
            _selectedTab.value = MobileTab.entries
                .firstOrNull { it.name == meta.data.first()[KEY_SELECTED_TAB] }
                ?: MobileTab.Hosts
            _screenPrefs.value = loadScreenPrefs()
            _themeMode.value = MobileThemeMode.entries
                .firstOrNull { it.name == meta.data.first()[KEY_THEME_MODE] }
                ?: MobileThemeMode.Dark
        }
    }

    suspend fun updateThemeMode(mode: MobileThemeMode) {
        withContext(Dispatchers.IO) {
            _themeMode.value = mode
            meta.edit { prefs -> prefs[KEY_THEME_MODE] = mode.name }
        }
    }

    fun selectHost(id: String?) {
        _selectedHostId.value = id
        runBlocking(Dispatchers.IO) {
            meta.edit { prefs ->
                if (id == null) prefs.remove(KEY_SELECTED) else prefs[KEY_SELECTED] = id
            }
        }
    }

    fun selectTab(tab: MobileTab) {
        _selectedTab.value = tab
        runBlocking(Dispatchers.IO) {
            meta.edit { prefs -> prefs[KEY_SELECTED_TAB] = tab.name }
        }
    }

    suspend fun upsert(host: SavedHost) = withContext(Dispatchers.IO) {
        _hosts.update { current ->
            val previous = current.firstOrNull { it.id == host.id }
            val endpointChanged = previous != null && (
                !previous.vncHost().equals(host.vncHost(), ignoreCase = true) ||
                    previous.vncPort != host.vncPort
                )
            val normalized = if (endpointChanged) {
                // Endpoint changed: reset TOFU proof & learned alternate addresses so we never
                // carry trust or route across machines.
                host.copy(macProvedItself = false, alternateAddresses = emptyList())
            } else {
                host
            }
            val without = current.filterNot { it.id == normalized.id }
            (without + normalized).sortedBy { it.displayName.lowercase() }.also { persistHosts(it) }
        }
        if (_selectedHostId.value == null) selectHost(host.id)
    }

    suspend fun markMacProvedItself(hostId: String) = withContext(Dispatchers.IO) {
        _hosts.update { current ->
            val updated = current.map {
                if (it.id == hostId && !it.macProvedItself) it.copy(macProvedItself = true) else it
            }
            if (updated != current) persistHosts(updated)
            updated
        }
    }

    suspend fun updateAlternateAddresses(hostId: String, addresses: List<String>) = withContext(Dispatchers.IO) {
        val clean = addresses.map { it.trim() }.filter { it.isNotEmpty() }.distinct().take(12)
        _hosts.update { current ->
            val updated = current.map {
                if (it.id == hostId && it.alternateAddresses != clean) {
                    it.copy(alternateAddresses = clean)
                } else {
                    it
                }
            }
            if (updated != current) persistHosts(updated)
            updated
        }
    }

    suspend fun updateScreenPrefs(transform: (ScreenSharingPreferences) -> ScreenSharingPreferences) =
        withContext(Dispatchers.IO) {
            val next = transform(_screenPrefs.value)
            _screenPrefs.value = next
            meta.edit {
                it[KEY_SCREEN_PREFS] = json.encodeToString(ScreenSharingPreferences.serializer(), next)
            }
        }

    suspend fun delete(id: String) = withContext(Dispatchers.IO) {
        clearSecrets(id)
        _hosts.update { current ->
            current.filterNot { it.id == id }.also { persistHosts(it) }
        }
        if (_selectedHostId.value == id) {
            selectHost(_hosts.value.firstOrNull()?.id)
        }
    }

    fun networkAccessSession(hostId: String): String? =
        secrets.get(sessionKey(hostId))?.takeIf { it.isNotBlank() }

    /** Legacy master token storage — migrate once via login, then clear. */
    fun legacyNetworkAccessToken(hostId: String): String? =
        secrets.get(legacyTokenKey(hostId))?.takeIf { it.isNotBlank() }

    fun vncPassword(hostId: String): String? {
        val host = _hosts.value.firstOrNull { it.id == hostId }
        return secrets.get(vncKey(hostId), aad = host?.vncCredentialAad())?.takeIf { it.isNotBlank() }
    }

    fun vncPassword(host: SavedHost): String? =
        secrets.get(vncKey(host.id), aad = host.vncCredentialAad())?.takeIf { it.isNotBlank() }

    fun vncPasswordLockMode(hostId: String): KeystoreSecretStore.LockMode? =
        secrets.lockModeOf(vncKey(hostId))

    fun cipherToSealVncPassword(): Cipher? = secrets.cipherToSeal()

    fun saveVncPasswordWithCipher(host: SavedHost, password: String, confirmed: Cipher): Boolean =
        secrets.putWithConfirmedCipher(
            key = vncKey(host.id),
            value = password,
            confirmed = confirmed,
            aad = host.vncCredentialAad(),
        )

    fun cipherToOpenVncPassword(hostId: String): Cipher? = secrets.cipherToOpen(vncKey(hostId))

    fun vncPasswordWithCipher(host: SavedHost, confirmed: Cipher): String? =
        secrets.getWithConfirmedCipher(
            key = vncKey(host.id),
            confirmed = confirmed,
            aad = host.vncCredentialAad(),
        )?.takeIf { it.isNotBlank() }

    fun vncStreamQuality(): VncStreamQuality =
        VncStreamQuality.fromId(runBlocking(Dispatchers.IO) { meta.data.first()[KEY_VNC_QUALITY] })

    fun saveVncStreamQuality(quality: VncStreamQuality) {
        runBlocking(Dispatchers.IO) {
            meta.edit { it[KEY_VNC_QUALITY] = quality.name }
        }
    }

    fun vncKeyboardBufferMode(): Boolean =
        runBlocking(Dispatchers.IO) { meta.data.first()[KEY_VNC_BUFFER_MODE] ?: false }

    fun saveVncKeyboardBufferMode(enabled: Boolean) {
        runBlocking(Dispatchers.IO) {
            meta.edit { it[KEY_VNC_BUFFER_MODE] = enabled }
        }
    }

    fun saveNetworkAccessSession(hostId: String, sessionToken: String?) {
        secrets.put(sessionKey(hostId), sessionToken)
        // Always drop legacy master-token storage once we have a session path.
        secrets.remove(legacyTokenKey(hostId))
    }

    fun clearLegacyNetworkAccessToken(hostId: String) {
        secrets.remove(legacyTokenKey(hostId))
    }

    fun saveVncPassword(hostId: String, password: String?) {
        val host = _hosts.value.firstOrNull { it.id == hostId }
        secrets.put(vncKey(hostId), password, aad = host?.vncCredentialAad())
    }

    fun saveVncPassword(host: SavedHost, password: String?) {
        secrets.put(vncKey(host.id), password, aad = host.vncCredentialAad())
    }

    fun clearSecrets(hostId: String) {
        secrets.clearKeys(
            listOf(sessionKey(hostId), legacyTokenKey(hostId), vncKey(hostId)),
        )
    }

    private suspend fun loadHosts(): List<SavedHost> {
        val raw = meta.data.first()[KEY_HOSTS] ?: return emptyList()
        return runCatching {
            json.decodeFromString(ListSerializer(SavedHost.serializer()), raw)
        }.getOrDefault(emptyList())
    }

    private suspend fun loadScreenPrefs(): ScreenSharingPreferences {
        val raw = meta.data.first()[KEY_SCREEN_PREFS] ?: return ScreenSharingPreferences()
        return runCatching {
            json.decodeFromString(ScreenSharingPreferences.serializer(), raw)
        }.getOrDefault(ScreenSharingPreferences())
    }

    private suspend fun persistHosts(hosts: List<SavedHost>) {
        meta.edit {
            it[KEY_HOSTS] = json.encodeToString(ListSerializer(SavedHost.serializer()), hosts)
        }
    }

    private suspend fun migrateFromEncryptedPrefsIfNeeded() {
        val already = meta.data.first()[KEY_MIGRATED] == true
        if (already) return

        val legacy = runCatching {
            val masterKey = MasterKey.Builder(appContext)
                .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                .build()
            EncryptedSharedPreferences.create(
                appContext,
                LEGACY_PREFS,
                masterKey,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
            )
        }.getOrNull()

        if (legacy != null) {
            meta.edit { prefs ->
                legacy.getString(LEGACY_HOSTS, null)?.let { prefs[KEY_HOSTS] = it }
                legacy.getString(LEGACY_SELECTED, null)?.let { prefs[KEY_SELECTED] = it }
                legacy.getString(LEGACY_VNC_QUALITY, null)?.let { prefs[KEY_VNC_QUALITY] = it }
                if (legacy.contains(LEGACY_VNC_BUFFER)) {
                    prefs[KEY_VNC_BUFFER_MODE] = legacy.getBoolean(LEGACY_VNC_BUFFER, false)
                }
            }

            val hostsJson = legacy.getString(LEGACY_HOSTS, null)
            val hostIds = if (hostsJson != null) {
                runCatching {
                    json.decodeFromString(ListSerializer(SavedHost.serializer()), hostsJson)
                        .map { it.id }
                }.getOrDefault(emptyList())
            } else {
                emptyList()
            }

            hostIds.forEach { id ->
                legacy.getString(sessionKey(id), null)?.let { secrets.put(sessionKey(id), it) }
                legacy.getString(legacyTokenKey(id), null)?.let { secrets.put(legacyTokenKey(id), it) }
                legacy.getString(vncKey(id), null)?.let { secrets.put(vncKey(id), it) }
            }

            // Also migrate any leftover secret keys by scanning known prefixes.
            legacy.all.keys.forEach { key ->
                when {
                    key.startsWith("na_session_") ||
                        key.startsWith("na_token_") ||
                        key.startsWith("vnc_pass_") -> {
                        legacy.getString(key, null)?.let { secrets.put(key, it) }
                    }
                }
            }

            legacy.edit().clear().apply()
        }

        meta.edit { it[KEY_MIGRATED] = true }
    }

    private fun sessionKey(hostId: String) = "na_session_$hostId"
    private fun legacyTokenKey(hostId: String) = "na_token_$hostId"
    private fun vncKey(hostId: String) = "vnc_pass_$hostId"

    companion object {
        private const val LEGACY_PREFS = "andy_mobile_hosts"
        private const val LEGACY_HOSTS = "hosts_json"
        private const val LEGACY_SELECTED = "selected_host_id"
        private const val LEGACY_VNC_QUALITY = "vnc_stream_quality"
        private const val LEGACY_VNC_BUFFER = "vnc_keyboard_buffer_mode"

        private val KEY_HOSTS = stringPreferencesKey("hosts_json")
        private val KEY_SELECTED = stringPreferencesKey("selected_host_id")
        private val KEY_SELECTED_TAB = stringPreferencesKey("selected_tab")
        private val KEY_THEME_MODE = stringPreferencesKey("theme_mode")
        private val KEY_VNC_QUALITY = stringPreferencesKey("vnc_stream_quality")
        private val KEY_VNC_BUFFER_MODE = booleanPreferencesKey("vnc_keyboard_buffer_mode")
        private val KEY_SCREEN_PREFS = stringPreferencesKey("screen_sharing_prefs_json")
        private val KEY_MIGRATED = booleanPreferencesKey("migrated_from_encrypted_prefs")
    }
}
