package dev.hrica.jvd3390

import org.json.JSONArray
import org.json.JSONObject

data class Reading(val temperature: String?, val humidity: String?, val value: String? = null)

data class WeatherSnapshot(
    val indoor: Reading,
    val outdoor1: Reading,
    val outdoor2: Reading,
    val outdoor3: Reading,
    val updatedAt: Long,
) {
    companion object {
        fun parse(propsJson: JSONArray?, now: Long = System.currentTimeMillis()): WeatherSnapshot {
            val byCode = mutableMapOf<String, Any>()
            if (propsJson != null) {
                for (i in 0 until propsJson.length()) {
                    val prop = propsJson.optJSONObject(i) ?: continue
                    prop.optString("code")?.let { byCode[it] = prop.opt("value") }
                }
            }
            return WeatherSnapshot(
                // All value-type DPs arrive as tenths (213 -> 21.3); the `com` enum passes through.
                indoor = Reading(stringOrNull(byCode["intemp"]), stringOrNull(byCode["inhum"]), stringOrNull(byCode["com"])),
                outdoor1 = Reading(stringOrNull(byCode["ch1temp"]), stringOrNull(byCode["ch1hum"]), null),
                outdoor2 = Reading(stringOrNull(byCode["ch2temp"]), stringOrNull(byCode["ch2hum"]), null),
                outdoor3 = Reading(stringOrNull(byCode["ch3temp"]), stringOrNull(byCode["ch3hum"]), null),
                updatedAt = now,
            )
        }

        // Value-type DPs carry tenths (213 -> 21.3, 550 -> 55.0).
        private fun stringOrNull(value: Any?): String? = when (value) {
            is Number -> formatTenths(value.toDouble() / 10.0)
            is String -> value.toDoubleOrNull()?.let { formatTenths(it / 10.0) } ?: value.takeIf { it.isNotEmpty() }
            else -> null
        }

        private fun formatTenths(v: Double): String =
            String.format(java.util.Locale.US, "%.1f", v)
    }

    fun toJson(): String = JSONObject().apply {
        put("it", indoor.temperature)
        put("ih", indoor.humidity)
        put("ic", indoor.value)
        put("o1t", outdoor1.temperature)
        put("o1h", outdoor1.humidity)
        put("o2t", outdoor2.temperature)
        put("o2h", outdoor2.humidity)
        put("o3t", outdoor3.temperature)
        put("o3h", outdoor3.humidity)
        put("updatedAt", updatedAt)
    }.toString()
}

fun parseSnapshotJson(json: String): WeatherSnapshot = JSONObject(json).let { o ->
    fun r(t: String, h: String, v: String? = null) = Reading(o.optStringOrNull(t), o.optStringOrNull(h), v)
    WeatherSnapshot(
        indoor = Reading(o.optStringOrNull("it"), o.optStringOrNull("ih"), o.optStringOrNull("ic")),
        outdoor1 = r("o1t", "o1h"),
        outdoor2 = r("o2t", "o2h"),
        outdoor3 = r("o3t", "o3h"),
        updatedAt = o.optLong("updatedAt"),
    )
}

private fun JSONObject.optStringOrNull(key: String): String? =
    optString(key).takeIf { it.isNotEmpty() && it != "null" }