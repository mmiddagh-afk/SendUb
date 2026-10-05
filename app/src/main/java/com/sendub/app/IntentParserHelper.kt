package com.sendub.app

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import org.json.JSONObject
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.util.regex.Matcher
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

    // Yandex Maps route: rtext=lat,lon~lat,lon (LAT first; destination is the LAST point)
    private val YANDEX_RTEXT_REGEX = Pattern.compile("rtext=([^&#]+)", Pattern.CASE_INSENSITIVE)

    // Yandex Maps point: pt=lon,lat (LON first)
    private val YANDEX_PT_REGEX = Pattern.compile("pt=(-?\\d{1,3}\\.\\d+)[,\\s]+(-?\\d{1,3}\\.\\d+)")

    // Yandex Maps center: ll=lon,lat (LON first) — must be handled before the generic PARAM_COORD_REGEX
    private val YANDEX_LL_REGEX = Pattern.compile("[?&]ll=(-?\\d{1,3}\\.\\d+)[,\\s]+(-?\\d{1,3}\\.\\d+)")

    // 2GIS route search: to/lon,lat or to/lat,lng
    private val DGIS_TO_REGEX = Pattern.compile("(?:to\\/|to=)(-?\\d{1,3}\\.\\d+)[,\\s]+(-?\\d{1,3}\\.\\d+)", Pattern.CASE_INSENSITIVE)

    // Google Maps @lat,lng in URL path (camera center, NOT the destination on /dir/ URLs)
    private val GOOGLE_AT_REGEX = Pattern.compile("@(-?\\d{1,3}\\.\\d+),(-?\\d{1,3}\\.\\d+)")

    // Google Maps directions path: /maps/dir/<origin>/<destination>/@...
    private const val GOOGLE_DIR_MARKER = "/maps/dir/"

    // Open Location Code (Plus Code), e.g. "87G8+2Q" or "6PH57VP3+PR"
    private val PLUS_CODE_REGEX = Pattern.compile("\\b([23456789CFGHJMPQRVWX]{4,8}\\+[23456789CFGHJMPQRVWX]{2,3})\\b", Pattern.CASE_INSENSITIVE)

    private val QUERY_EXTRACT_REGEX = Pattern.compile("(?:q|daddr|destination|query)=([^&]+)", Pattern.CASE_INSENSITIVE)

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
        // Third-party extras may contain unknown Parcelables -> BadParcelableException on access.
        val extras: Bundle? = try { intent.extras } catch (_: Exception) { null }
        if (extras != null) {
            val parsedFromExtras = try { parseExtras(extras) } catch (_: Exception) { null }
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
            // A1. Explicit lat_to / lon_to
            firstMatch(YANDEX_LAT_LON_REGEX, decoded)?.let { m ->
                payloadIfValid(lat = m.group(1)?.toDoubleOrNull(), lng = m.group(2)?.toDoubleOrNull(), rawInput = rawInput)?.let { return it }
            }
            firstMatch(YANDEX_LON_LAT_REGEX, decoded)?.let { m ->
                payloadIfValid(lat = m.group(2)?.toDoubleOrNull(), lng = m.group(1)?.toDoubleOrNull(), rawInput = rawInput)?.let { return it }
            }

            // A2. Route rtext=lat,lon~lat,lon -> destination is the LAST point
            firstMatch(YANDEX_RTEXT_REGEX, decoded)?.let { m ->
                val destination = m.group(1)?.split('~')?.lastOrNull { it.isNotBlank() }
                if (destination != null) {
                    firstMatch(COORD_REGEX, destination)?.let { c ->
                        payloadIfValid(lat = c.group(1)?.toDoubleOrNull(), lng = c.group(2)?.toDoubleOrNull(), rawInput = rawInput)?.let { return it }
                    }
                }
            }

            // A3. pt=lon,lat
            firstMatch(YANDEX_PT_REGEX, decoded)?.let { m ->
                val p1 = m.group(1)?.toDoubleOrNull()
                val p2 = m.group(2)?.toDoubleOrNull()
                if (p1 != null && p2 != null) {
                    val (lat, lng) = normalizeLatLon(p1, p2, isYandexOrder = true)
                    payloadIfValid(lat = lat, lng = lng, rawInput = rawInput)?.let { return it }
                }
            }

            // A4. ll=lon,lat (LON first — the generic PARAM regex would read it swapped)
            firstMatch(YANDEX_LL_REGEX, decoded)?.let { m ->
                payloadIfValid(lat = m.group(2)?.toDoubleOrNull(), lng = m.group(1)?.toDoubleOrNull(), rawInput = rawInput)?.let { return it }
            }
        }

        // B. 2GIS (dgis://)
        if (decoded.contains("dgis", ignoreCase = true) || decoded.contains("2gis", ignoreCase = true)) {
            firstMatch(DGIS_TO_REGEX, decoded)?.let { m ->
                val p1 = m.group(1)?.toDoubleOrNull()
                val p2 = m.group(2)?.toDoubleOrNull()
                if (p1 != null && p2 != null) {
                    val (lat, lng) = normalizeLatLon(p1, p2, isYandexOrder = true)
                    payloadIfValid(lat = lat, lng = lng, rawInput = rawInput)?.let { return it }
                }
            }
        }

        // C. Standard PARAM_COORD_REGEX (q=lat,lng, daddr=lat,lng, ll=lat,lng)
        firstMatch(PARAM_COORD_REGEX, decoded)?.let { m ->
            payloadIfValid(lat = m.group(1)?.toDoubleOrNull(), lng = m.group(2)?.toDoubleOrNull(), rawInput = rawInput)?.let { return it }
        }

        // D. Direct geo:lat,lng
        firstMatch(GEO_DIRECT_REGEX, decoded)?.let { m ->
            payloadIfValid(lat = m.group(1)?.toDoubleOrNull(), lng = m.group(2)?.toDoubleOrNull(), rawInput = rawInput, rejectZero = true)?.let { return it }
        }

        // E1. Google Maps directions path: destination is the LAST path segment before '@'
        val dirIndex = decoded.indexOf(GOOGLE_DIR_MARKER, ignoreCase = true)
        if (dirIndex >= 0) {
            val destination = decoded.substring(dirIndex + GOOGLE_DIR_MARKER.length)
                .substringBefore('@')
                .substringBefore('?')
                .split('/')
                .map { it.trim() }
                .lastOrNull { it.isNotEmpty() && !it.startsWith("data=") }
            if (destination != null) {
                firstMatch(COORD_REGEX, destination)?.let { c ->
                    payloadIfValid(lat = c.group(1)?.toDoubleOrNull(), lng = c.group(2)?.toDoubleOrNull(), rawInput = rawInput)?.let { return it }
                }
                return NavigationPayload(query = destination, rawUri = rawInput)
            }
        }

        // E2. Google Maps @lat,lng in URL path (place pages)
        firstMatch(GOOGLE_AT_REGEX, decoded)?.let { m ->
            payloadIfValid(lat = m.group(1)?.toDoubleOrNull(), lng = m.group(2)?.toDoubleOrNull(), rawInput = rawInput)?.let { return it }
        }

        // F. General coordinates in text (e.g. "Destination: -34.6037, -58.3815" or "-34.6037, -58.3815 (Aeroparque)")
        val generalMatcher = COORD_REGEX.matcher(decoded)
        while (generalMatcher.find()) {
            payloadIfValid(
                lat = generalMatcher.group(1)?.toDoubleOrNull(),
                lng = generalMatcher.group(2)?.toDoubleOrNull(),
                rawInput = rawInput,
                rejectZero = true
            )?.let { return it }
        }

        // G. Plus Codes (e.g. "87G8+2Q Buenos Aires" or "6PH57VP3+PR")
        // Must NOT use `decoded`: URLDecoder turns '+' into ' ' and breaks the code.
        val keepPlus = decodeKeepingPlus(rawInput)
        firstMatch(PLUS_CODE_REGEX, keepPlus)?.let { m ->
            val code = m.group(1)?.uppercase()
            if (!code.isNullOrBlank()) {
                val locality = keepPlus.substring(m.end())
                    .takeWhile { it != '&' && it != '?' && it != '#' }
                    .replace('+', ' ')
                    .trim(' ', ',')
                val query = if (locality.isNotEmpty()) "$code $locality" else code
                return NavigationPayload(query = query, rawUri = rawInput)
            }
        }

        // H. Fallback query string extraction (cleaning pluses and labels)
        firstMatch(QUERY_EXTRACT_REGEX, decoded)?.let { qMatcher ->
            var queryValue = qMatcher.group(1)?.trim()
            if (!queryValue.isNullOrBlank()) {
                // If query is coordinates followed by label in parentheses, e.g. "-34.6037,-58.3815(Aeroparque)"
                firstMatch(COORD_REGEX, queryValue)?.let { c ->
                    payloadIfValid(lat = c.group(1)?.toDoubleOrNull(), lng = c.group(2)?.toDoubleOrNull(), rawInput = rawInput)?.let { return it }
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

        for (key in extras.keySet().toList()) {
            // getString() returns null for non-String values instead of touching unknown Parcelables
            val value = extras.getString(key)
            if (!value.isNullOrBlank()) {
                val parsed = parseRawString(value)
                if (parsed != null && parsed.isValid()) {
                    return parsed
                }
            }
        }

        return null
    }

    private fun firstMatch(pattern: Pattern, text: String): Matcher? {
        val matcher = pattern.matcher(text)
        return if (matcher.find()) matcher else null
    }

    private fun payloadIfValid(
        lat: Double?,
        lng: Double?,
        rawInput: String,
        rejectZero: Boolean = false
    ): NavigationPayload? {
        if (lat == null || lng == null) return null
        if (!isValidCoord(lat, lng)) return null
        if (rejectZero && lat == 0.0 && lng == 0.0) return null
        return NavigationPayload(lat = lat, lng = lng, rawUri = rawInput)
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

    /** Decodes %XX escapes but keeps literal '+' (needed for Plus Codes). */
    private fun decodeKeepingPlus(input: String): String {
        return try {
            URLDecoder.decode(input.replace("+", "%2B"), StandardCharsets.UTF_8.name())
        } catch (_: Exception) {
            input
        }
    }
}
