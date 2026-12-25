package dev.hrica.jvd3390

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.security.MessageDigest
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import java.util.concurrent.TimeUnit

/**
 * Minimal Tuya Cloud OpenAPI client for the JVD EM3390TY-A weather station.
 * Implements the v2.2 request signing scheme:
 *
 *   payload = clientId + accessToken + t + METHOD + "\n" + sha256(body) + "\n"
 *             + signedHeaders + "\n" + "/" + pathWithQuery
 *   sign    = uppercase hex HMAC-SHA256(payload, clientSecret)
 */
class TuyaClient(
    private val context: android.content.Context,
    private val config: TuyaConfig,
) {
    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()

    companion object {
        private const val EMPTY_BODY_SHA256 =
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"
    }

    /** Fetches the device shadow properties (source of truth). Returns raw Tuya JSON. */
    suspend fun fetchProperties(): Result<JSONObject> = fetchProperties(useTokenCache = true)

    private suspend fun fetchProperties(useTokenCache: Boolean): Result<JSONObject> = withContext(Dispatchers.IO) {
        val path = "v2.0/cloud/thing/${config.deviceId}/shadow/properties"
        runCatching {
            val token = resolveToken(useTokenCache = useTokenCache)
            val body = execute(
                Request.Builder()
                    .url(config.endpoint + "/" + path)
                    .headers(signHeaders("", "GET", path, token))
                    .get()
                    .build(),
            )
            val json = JSONObject(body)
            if (json.optBoolean("success", false)) {
                json
            } else {
                // tinytuya pattern: retry once on stale/invalid token.
                if (body.contains("token invalid", ignoreCase = true)) {
                    val fresh = resolveToken(force = true, useTokenCache = useTokenCache)
                    val retry = JSONObject(
                        execute(
                            Request.Builder()
                                .url(config.endpoint + "/" + path)
                                .headers(signHeaders("", "GET", path, fresh))
                                .get()
                                .build(),
                        ),
                    )
                    if (retry.optBoolean("success", false)) {
                        retry
                    } else {
                        error(tuyaErrorMessage(retry))
                    }
                } else {
                    error(tuyaErrorMessage(json))
                }
            }
        }
    }

    /** Verifies credentials without reading or writing the shared token cache. */
    suspend fun testConnection(): Result<JSONObject> = fetchProperties(useTokenCache = false)

    /** Returns a valid access token, fetching a new one if needed. */
    suspend fun resolveToken(force: Boolean = false, useTokenCache: Boolean = true): String {
        if (!force && useTokenCache) {
            TuyaSettingsStore.getToken(context, config)
                ?.let { return it }
        }
        val path = "v1.0/token?grant_type=1"
        val body = execute(
            Request.Builder()
                .url(config.endpoint + "/" + path)
                .headers(signHeaders("", "GET", path, ""))
                .get()
                .build(),
        )
        val json = JSONObject(body)
        if (!json.optBoolean("success", false)) {
            throw IllegalStateException(tuyaErrorMessage(json))
        }
        val result = json.getJSONObject("result")
        val token = result.getString("access_token")
        val ttlSeconds = result.optLong("expire_time", 3600)
        if (useTokenCache) {
            TuyaSettingsStore.cacheToken(context, config, token, ttlSeconds)
        }
        return token
    }

    private suspend fun execute(request: Request): String {
        http.newCall(request).execute().use { response ->
            val body = response.body?.string() ?: ""
            if (!response.isSuccessful && body.isEmpty()) {
                throw IllegalStateException("HTTP ${response.code}")
            }
            return body
        }
    }

    private fun signHeaders(body: String, method: String, pathWithQuery: String, token: String): okhttp3.Headers {
        val t = System.currentTimeMillis().toString()
        val payload = buildString {
            append(config.clientId)
            append(token)
            append(t)
            append(method)
            append("\n")
            append(sha256Hex(body))
            append("\n")
            append("\n") // no signed headers
            append("/")
            append(pathWithQuery)
        }
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(config.clientSecret.toByteArray(), "HmacSHA256"))
        val sign = mac.doFinal(payload.toByteArray())
            .joinToString("") { "%02X".format(it) }
        return okhttp3.Headers.Builder()
            .add("client_id", config.clientId)
            .add("sign", sign)
            .add("t", t)
            .add("sign_method", "HMAC-SHA256")
            .apply { if (token.isNotEmpty()) add("access_token", token) }
            .build()
    }

    private fun sha256Hex(s: String): String =
        MessageDigest.getInstance("SHA-256").digest(s.toByteArray())
            .joinToString("") { "%02x".format(it) }

    private fun tuyaErrorMessage(json: JSONObject): String {
        val code = json.optInt("code", json.optInt("error_code", -1))
        val msg = json.optString("msg", json.optString("error_msg", "unknown error"))
        return if (msg.isNotBlank() && code != 0) "Tuya error $code: $msg" else msg
    }
}