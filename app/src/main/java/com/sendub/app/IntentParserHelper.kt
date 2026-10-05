package com.sendub.app

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import org.json.JSONObject
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.util.regex.Pattern

/**
 * Data payload containing extracted navigation target information.
 */
data class NavigationPayload(
    val lat: Double? = null,
    val lng: Double? = null,
    val query: String? = null,
    val targetApp: String = TARGET_MAPS,
    val rawUri: String? = null
) {
    companion object {
        const val TARGET_MAPS = "maps"
        const val TARGET_WAZE = "waze"

        fun fromJson(jsonStr: String): NavigationPayload? {
            return try {
                val obj = JSONObject(jsonStr)
                NavigationPayload(
                    lat = if (obj.has("lat") && !obj.isNull("lat")) obj.getDouble("lat") else null,
                    lng = if (obj.has("lng") && !obj.isNull("lng")) obj.getDouble("lng") else null,
                    query = if (obj.has("query") && !obj.isNull("query")) obj.getString("query") else null,
                    targetApp = obj.optString("targetApp", TARGET_MAPS),
                    rawUri = if (obj.has("rawUri") && !obj.isNull("rawUri")) obj.getString("rawUri") else null
                )
            } catch (_: Exception) {
                null
            }
        }
    }

    fun isValid(): Boolean = (lat != null && lng != null) || !query.isNullOrBlank()

    fun toJson(): String {
        val obj = JSONObject()
        lat?.let { obj.put("lat", it) }
        lng?.let { obj.put("lng", it) }
        query?.let { obj.put("query", it) }
        obj.put("targetApp", targetApp)
        rawUri?.let { obj.put("rawUri", it) }
        return obj.toString()
    }
}

/**
 * Universal Parser to extract normalized GPS coordinates from:
 * - Uber Driver (geo:, google.navigation:)
 * - Yango Pro / Yandex Pro (yandexnavi:, yandexmaps:)
 * - 2GIS (dgis:)
 * - Waze (waze:)
 * - Petal Maps (petalmaps:)
 * - Web Maps URLs (Google, Yandex, 2GIS)
 */
object IntentParserHelper {

    // Standard coordinate pair regex: lat, lng
    private val COORD_REGEX = Pattern.compile("(-?\\d{1,3}\\.\\d+)[,\\s]+(-?\\d{1,3}\\.\\d+)")

    // Parameter coordinate regex: q=lat,lng or daddr=lat,lng or ll=lat,lng
    private val PARAM_COORD_REGEX = Pattern.compile("(?:[?&;]|q=|daddr=|destination=|ll=|query=)(-?\\d{1,3}\\.\\d+)[,\\s]+(-?\\d{1,3}\\.\\d+)")

    // geo:lat,lng
    private val GEO_DIRECT_REGEX = Pattern.compile("^geo:(-?\\d{1,3}\\.\\d+),(-?\\d{1,3}\\.\\d+)", Pattern.CASE_INSENSITIVE)

    // Yandex Navigator: lat_to & lon_to (or lat & lon)
    private val YANDEX_LAT_LON_REGEX = Pattern.compile("(?:lat_to|lat)=(-?\\d{1,3}\\.\\d+).*?(?:lon_to|lon)=(-?\\d{1,3}\\.\\d+)", Pattern.CASE_INSENSITIVE)
    private val YANDEX_LON_LAT_REGEX = Pattern.compile("(?:lon_to|lon)=(-?\\d{1,3}\\.\\d+).*?(?:lat_to|lat)=(-?\\d{1,3}\\.\\d+)", Pattern.CASE_INSENSITIVE)

    // 2GIS route search: to/lon,lat or to/lat,lng
    private val DGIS_TO_REGEX = Pattern.compile("(?:to\\/|to=)(-?\\d{1,3}\\.\\d+)[,\\s]+(-?\\d{1,3}\\.\\d+)", Pattern.CASE_INSENSITIVE)

    fun parse(intent: Intent?): NavigationPayload? {
        if (intent == null) return null

        // 1. Inspect Intent.data URI
        val dataUri: Uri? = intent.data
        if (dataUri != null) {
            val rawDataString = intent.dataString ?: dataUri.toString()
            val parsedFromUri = parseRawString(rawDataString)
            if (parsedFromUri != null && parsedFromUri.isValid()) {
                return parsedFromUri
            }
        }

        // 2. Inspect Intent.extras Bundle
        val extras: Bundle? = intent.extras
        if (extras != null) {
            val parsedFromExtras = parseExtras(extras)
            if (parsedFromExtras != null && parsedFromExtras.isValid()) {
                return parsedFromExtras
            }
        }

        // 3. Inspect Intent.clipData
        intent.clipData?.let { clip ->
            for (i in 0 until clip.itemCount) {
                val text = clip.getItemAt(i).text?.toString()
                if (!text.isNullOrBlank()) {
                    val parsed = parseRawString(text)
                    if (parsed != null && parsed.isValid()) return parsed
                }
            }
        }

        return null
    }

    fun parseRawString(rawInput: String): NavigationPayload? {
        if (rawInput.isBlank()) return null
        val decoded = decode(rawInput)

        // A. Yandex Navigator & Maps (Yango Pro)
        if (decoded.contains("yandexnavi", ignoreCase = true) || decoded.contains("yandexmaps", ignoreCase = true) || decoded.contains("yandex.ru", ignoreCase = true) || decoded.contains("yandex.com", ignoreCase = true)) {
            // Check explicit lat_to and lon_to
            val yandexMatcher1 = YANDEX_LAT_LON_REGEX.matcher(decoded)
            if (yandexMatcher1.find()) {
                val lat = yandexMatcher1.group(1)?.toDoubleOrNull()
                val lng = yandexMatcher1.group(2)?.toDoubleOrNull()
                if (lat != null && lng != null && isValidCoord(lat, lng)) {
                    return NavigationPayload(lat = lat, lng = lng, rawUri = rawInput)
                }
            }
            val yandexMatcher2 = YANDEX_LON_LAT_REGEX.matcher(decoded)
            if (yandexMatcher2.find()) {
                val lng = yandexMatcher2.group(1)?.toDoubleOrNull()
                val lat = yandexMatcher2.group(2)?.toDoubleOrNull()
                if (lat != null && lng != null && isValidCoord(lat, lng)) {
                    return NavigationPayload(lat = lat, lng = lng, rawUri = rawInput)
                }
            }

            // Check Yandex pt=lon,lat parameter
            val ptMatcher = Pattern.compile("pt=(-?\\d{1,3}\\.\\d+)[,\\s]+(-?\\d{1,3}\\.\\d+)").matcher(decoded)
            if (ptMatcher.find()) {
                val p1 = ptMatcher.group(1)?.toDoubleOrNull()
                val p2 = ptMatcher.group(2)?.toDoubleOrNull()
                if (p1 != null && p2 != null) {
                    val (lat, lng) = normalizeLatLon(p1, p2, isYandexOrder = true)
                    if (isValidCoord(lat, lng)) {
                        return NavigationPayload(lat = lat, lng = lng, rawUri = rawInput)
                    }
                }
            }
        }

        // B. 2GIS (dgis://)
        if (decoded.contains("dgis", ignoreCase = true) || decoded.contains("2gis", ignoreCase = true)) {
            val dgisMatcher = DGIS_TO_REGEX.matcher(decoded)
            if (dgisMatcher.find()) {
                val p1 = dgisMatcher.group(1)?.toDoubleOrNull()
                val p2 = dgisMatcher.group(2)?.toDoubleOrNull()
                if (p1 != null && p2 != null) {
                    val (lat, lng) = normalizeLatLon(p1, p2, isYandexOrder = true)
                    if (isValidCoord(lat, lng)) {
                        return NavigationPayload(lat = lat, lng = lng, rawUri = rawInput)
                    }
                }
            }
        }

        // C. Standard PARAM_COORD_REGEX (q=lat,lng, daddr=lat,lng, ll=lat,lng)
        val paramMatcher = PARAM_COORD_REGEX.matcher(decoded)
        if (paramMatcher.find()) {
            val lat = paramMatcher.group(1)?.toDoubleOrNull()
            val lng = paramMatcher.group(2)?.toDoubleOrNull()
            if (lat != null && lng != null && isValidCoord(lat, lng)) {
                return NavigationPayload(lat = lat, lng = lng, rawUri = rawInput)
            }
        }

        // D. Direct geo:lat,lng
        val geoMatcher = GEO_DIRECT_REGEX.matcher(decoded)
        if (geoMatcher.find()) {
            val lat = geoMatcher.group(1)?.toDoubleOrNull()
            val lng = geoMatcher.group(2)?.toDoubleOrNull()
            if (lat != null && lng != null && (lat != 0.0 || lng != 0.0) && isValidCoord(lat, lng)) {
                return NavigationPayload(lat = lat, lng = lng, rawUri = rawInput)
            }
        }

        // E. Google Maps @lat,lng in URL path
        val atMatcher = Pattern.compile("@(-?\\d{1,3}\\.\\d+),(-?\\d{1,3}\\.\\d+)").matcher(decoded)
        if (atMatcher.find()) {
            val lat = atMatcher.group(1)?.toDoubleOrNull()
            val lng = atMatcher.group(2)?.toDoubleOrNull()
            if (lat != null && lng != null && isValidCoord(lat, lng)) {
                return NavigationPayload(lat = lat, lng = lng, rawUri = rawInput)
            }
        }

        // F. General coordinates in text (e.g. "Destination: -34.6037, -58.3815" or "-34.6037, -58.3815 (Aeroparque)")
        val generalMatcher = COORD_REGEX.matcher(decoded)
        while (generalMatcher.find()) {
            val lat = generalMatcher.group(1)?.toDoubleOrNull()
            val lng = generalMatcher.group(2)?.toDoubleOrNull()
            if (lat != null && lng != null && (lat != 0.0 || lng != 0.0) && isValidCoord(lat, lng)) {
                return NavigationPayload(lat = lat, lng = lng, rawUri = rawInput)
            }
        }

        // G. Plus Codes extraction (e.g. "87G8+2Q Buenos Aires" or "6PH57VP3+PR")
        val plusCodePattern = Pattern.compile("([23456789CFGHJMPQRVWX]{4,8}\\+[23456789CFGHJMPQRVWX]{2,3}(?:[\\s,]+[^&?#]+)?)", Pattern.CASE_INSENSITIVE)
        val plusMatcher = plusCodePattern.matcher(decoded)
        if (plusMatcher.find()) {
            val plusCode = plusMatcher.group(1)?.trim()
            if (!plusCode.isNullOrBlank()) {
                return NavigationPayload(query = plusCode, rawUri = rawInput)
            }
        }

        // H. Fallback query string extraction (cleaning pluses and labels)
        val queryExtractRegex = Pattern.compile("(?:q|daddr|destination|query)=([^&]+)", Pattern.CASE_INSENSITIVE)
        val qMatcher = queryExtractRegex.matcher(decoded)
        if (qMatcher.find()) {
            var queryValue = qMatcher.group(1)?.trim()
            if (!queryValue.isNullOrBlank()) {
                // If query is coordinates followed by label in parentheses, e.g. "-34.6037,-58.3815(Aeroparque)"
                val parenCoordMatcher = COORD_REGEX.matcher(queryValue)
                if (parenCoordMatcher.find()) {
                    val lat = parenCoordMatcher.group(1)?.toDoubleOrNull()
                    val lng = parenCoordMatcher.group(2)?.toDoubleOrNull()
                    if (lat != null && lng != null && isValidCoord(lat, lng)) {
                        return NavigationPayload(lat = lat, lng = lng, rawUri = rawInput)
                    }
                }
                queryValue = queryValue.replace('+', ' ').trim()
                return NavigationPayload(query = queryValue, rawUri = rawInput)
            }
        }

        if (decoded.startsWith("google.navigation:q=", ignoreCase = true)) {
            val q = decoded.substringAfter("google.navigation:q=").substringBefore('&').replace('+', ' ').trim()
            if (q.isNotBlank()) return NavigationPayload(query = q, rawUri = rawInput)
        }

        return null
    }

    private fun parseExtras(extras: Bundle): NavigationPayload? {
        val lat = extras.getDouble("latitude", Double.NaN).takeIf { !it.isNaN() }
            ?: extras.getDouble("lat", Double.NaN).takeIf { !it.isNaN() }
            ?: extras.getDouble("lat_to", Double.NaN).takeIf { !it.isNaN() }
        val lng = extras.getDouble("longitude", Double.NaN).takeIf { !it.isNaN() }
            ?: extras.getDouble("lng", Double.NaN).takeIf { !it.isNaN() }
            ?: extras.getDouble("lon", Double.NaN).takeIf { !it.isNaN() }
            ?: extras.getDouble("lon_to", Double.NaN).takeIf { !it.isNaN() }

        if (lat != null && lng != null && isValidCoord(lat, lng) && (lat != 0.0 || lng != 0.0)) {
            return NavigationPayload(lat = lat, lng = lng)
        }

        for (key in extras.keySet()) {
            val value = extras.get(key)
            if (value is String && value.isNotBlank()) {
                val parsed = parseRawString(value)
                if (parsed != null && parsed.isValid()) {
                    return parsed
                }
            }
        }

        return null
    }

    private fun normalizeLatLon(p1: Double, p2: Double, isYandexOrder: Boolean): Pair<Double, Double> {
        // In Yandex/2GIS, point format is often lon,lat.
        // If isYandexOrder is true and p2 is within lat range (-90..90) and p1 is within lon range:
        return if (isYandexOrder && Math.abs(p1) > 90.0 && Math.abs(p2) <= 90.0) {
            Pair(p2, p1) // p2 is lat, p1 is lon
        } else if (isYandexOrder && Math.abs(p2) <= 90.0 && Math.abs(p1) <= 180.0) {
            Pair(p2, p1)
        } else {
            Pair(p1, p2)
        }
    }

    private fun isValidCoord(lat: Double, lng: Double): Boolean {
        return lat in -90.0..90.0 && lng in -180.0..180.0
    }

    private fun decode(input: String): String {
        return try {
            URLDecoder.decode(input, StandardCharsets.UTF_8.name())
        } catch (_: Exception) {
            input
        }
    }
}
