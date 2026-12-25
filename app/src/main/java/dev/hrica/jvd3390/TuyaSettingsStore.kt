package dev.hrica.jvd3390

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

const val MIN_REFRESH_MINUTES = 15L
const val MAX_REFRESH_MINUTES = 2_147_483_647L
const val DEFAULT_REFRESH_MINUTES = MIN_REFRESH_MINUTES

fun normalizeRefreshMinutes(minutes: Long): Long =
    minutes.coerceIn(MIN_REFRESH_MINUTES, MAX_REFRESH_MINUTES)

fun formatRefreshInterval(minutes: Long): String {
    val normalized = normalizeRefreshMinutes(minutes)
    return when {
        normalized < 60 -> "$normalized min"
        normalized % 60 == 0L -> "${normalized / 60} h"
        else -> "${normalized / 60} h ${normalized % 60} min"
    }
}

data class TuyaConfig(
    val clientId: String,
    val clientSecret: String,
    val endpoint: String,
    val deviceId: String,
    val refreshMinutes: Long = DEFAULT_REFRESH_MINUTES,
)

data class TuyaSnapshot(
    val values: Map<String, Any>,
    val savedAt: Long,
)

data class WidgetUiState(
    val configured: Boolean = false,
    val snapshotJson: String? = null,
    val isLoaded: Boolean = false,
)

private val Context.settingsDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "tuya_settings",
)

/**
 * Stores the Tuya credentials and cached access token with Android Keystore-backed
 * AES-GCM encryption, plus the last data snapshot. None of it is backed up.
 */
object TuyaSettingsStore {
    private const val KEYSTORE_ALIAS = "jvd3390_tuya_secret"
    private const val GCM_TAG_BITS = 128
    private const val GCM_IV_LENGTH = 12

    private val KEY_CLIENT_ID = stringPreferencesKey("client_id")
    private val KEY_CLIENT_SECRET = stringPreferencesKey("client_secret")
    private val KEY_ENDPOINT = stringPreferencesKey("endpoint")
    private val KEY_DEVICE_ID = stringPreferencesKey("device_id")
    private val KEY_TOKEN = stringPreferencesKey("token")
    private val KEY_TOKEN_SCOPE = stringPreferencesKey("token_scope")
    private val KEY_TOKEN_EXPIRY = longPreferencesKey("token_expiry")
    private val KEY_SNAPSHOT = stringPreferencesKey("snapshot")
    private val KEY_REFRESH_MINUTES = intPreferencesKey("refresh_minutes")

    suspend fun saveConfig(context: Context, config: TuyaConfig) {
        context.settingsDataStore.edit { prefs ->
            prefs[KEY_CLIENT_ID] = config.clientId
            prefs[KEY_CLIENT_SECRET] = encrypt(context, config.clientSecret)
            prefs[KEY_ENDPOINT] = config.endpoint.ifBlank { DEFAULT_ENDPOINT }
            prefs[KEY_DEVICE_ID] = config.deviceId
            prefs[KEY_REFRESH_MINUTES] = normalizeRefreshMinutes(config.refreshMinutes).toInt()
            // Invalidate any cached token when credentials change.
            prefs.remove(KEY_TOKEN)
            prefs.remove(KEY_TOKEN_SCOPE)
            prefs.remove(KEY_TOKEN_EXPIRY)
        }
    }

    suspend fun getConfig(context: Context): TuyaConfig? {
        val prefs = context.settingsDataStore.data.first()
        clearLegacyToken(context, prefs)
        return readConfig(context, prefs)
    }

    /** A single live stream for both settings and snapshots used by active widgets. */
    fun widgetStateFlow(context: Context): Flow<WidgetUiState> =
        context.settingsDataStore.data.map { prefs ->
            WidgetUiState(
                configured = readConfig(context, prefs) != null,
                snapshotJson = prefs[KEY_SNAPSHOT],
                isLoaded = true,
            )
        }

    suspend fun getToken(context: Context, config: TuyaConfig): String? {
        val now = System.currentTimeMillis()
        val prefs = context.settingsDataStore.data.first()
        clearLegacyToken(context, prefs)
        val cachedScope = prefs[KEY_TOKEN_SCOPE]?.let { decrypt(context, it) } ?: return null
        if (cachedScope != tokenScope(config)) return null
        val expiry = prefs[KEY_TOKEN_EXPIRY] ?: 0L
        if (expiry - now <= 60_000) return null
        val encrypted = prefs[KEY_TOKEN] ?: return null
        return decrypt(context, encrypted)
    }

    suspend fun cacheToken(context: Context, config: TuyaConfig, token: String, ttlSeconds: Long) {
        val encryptedToken = encrypt(context, token)
        val encryptedScope = encrypt(context, tokenScope(config))
        context.settingsDataStore.edit { prefs ->
            prefs[KEY_TOKEN] = encryptedToken
            prefs[KEY_TOKEN_SCOPE] = encryptedScope
            prefs[KEY_TOKEN_EXPIRY] = System.currentTimeMillis() + ttlSeconds * 1000
        }
    }

    suspend fun saveSnapshot(context: Context, snapshotJson: String) {
        context.settingsDataStore.edit { prefs ->
            prefs[KEY_SNAPSHOT] = snapshotJson
        }
    }

    suspend fun snapshotJson(context: Context): String? {
        return context.settingsDataStore.data.first()[KEY_SNAPSHOT]
    }

    const val DEFAULT_ENDPOINT = "https://openapi.tuyaeu.com"

    /** Remove pre-encryption token material without racing a fresh cache write. */
    private suspend fun clearLegacyToken(context: Context, prefs: Preferences) {
        if (prefs[KEY_TOKEN_SCOPE] != null ||
            (prefs[KEY_TOKEN] == null && prefs[KEY_TOKEN_EXPIRY] == null)
        ) {
            return
        }
        context.settingsDataStore.edit { current ->
            if (current[KEY_TOKEN_SCOPE] == null) {
                current.remove(KEY_TOKEN)
                current.remove(KEY_TOKEN_SCOPE)
                current.remove(KEY_TOKEN_EXPIRY)
            }
        }
    }

    private fun readConfig(context: Context, prefs: Preferences): TuyaConfig? {
        val clientId = prefs[KEY_CLIENT_ID] ?: return null
        val encrypted = prefs[KEY_CLIENT_SECRET] ?: return null
        val secret = decrypt(context, encrypted) ?: return null
        val deviceId = prefs[KEY_DEVICE_ID] ?: return null
        return TuyaConfig(
            clientId = clientId,
            clientSecret = secret,
            endpoint = prefs[KEY_ENDPOINT] ?: DEFAULT_ENDPOINT,
            deviceId = deviceId,
            refreshMinutes = prefs[KEY_REFRESH_MINUTES]
                ?.toLong()
                ?.let(::normalizeRefreshMinutes)
                ?: DEFAULT_REFRESH_MINUTES,
        )
    }

    /** The scope is encrypted at rest too, so no credential-derived value is stored in plaintext. */
    private fun tokenScope(config: TuyaConfig): String {
        val endpoint = config.endpoint.trim().trimEnd('/').ifBlank { DEFAULT_ENDPOINT }
        return listOf(endpoint, config.clientId, config.clientSecret)
            .joinToString("\n") { value -> "${value.length}:$value" }
    }

    // --- Android Keystore AES-GCM helpers ---

    private fun keystoreKey(): SecretKey {
        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (keyStore.getKey(KEYSTORE_ALIAS, null) as? SecretKey)?.let { return it }
        val spec = KeyGenParameterSpec.Builder(
            KEYSTORE_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
            .apply { init(spec) }
            .generateKey()
    }

    private fun encrypt(context: Context, plaintext: String): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, keystoreKey())
        val iv = cipher.iv
        val ciphertext = cipher.doFinal(plaintext.toByteArray())
        return android.util.Base64.encodeToString(iv + ciphertext, android.util.Base64.NO_WRAP)
    }

    private fun decrypt(context: Context, encoded: String): String? = runCatching {
        val raw = android.util.Base64.decode(encoded, android.util.Base64.NO_WRAP)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        val spec = GCMParameterSpec(GCM_TAG_BITS, raw, 0, GCM_IV_LENGTH)
        cipher.init(Cipher.DECRYPT_MODE, keystoreKey(), spec)
        String(cipher.doFinal(raw, GCM_IV_LENGTH, raw.size - GCM_IV_LENGTH))
    }.getOrNull()
}
