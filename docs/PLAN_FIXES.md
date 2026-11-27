# Plan de implementación — fixes de la auditoría de SendUb

> **Documento histórico de la versión 1.1.** Sus instrucciones de no compilar/no ejecutar tests no gobiernan la remediación 2.0: el usuario autorizó expresamente subagentes paralelos y tests el 14 de octubre de 2026. El plan vigente es [remediación 2.0](E:/Webs%20Uber/SendUb/docs/superpowers/plans/2026-10-14-remediacion.md).

> **Para el agente que ejecuta este plan (Gemini Flash u otro).** Leé TODO este documento antes de tocar código.
> Auditoría de origen: `C:\Users\mmidd\.gemini\antigravity\brain\39eaac6c-16ff-4937-a67a-d73f281beca0\sendub_audit.md`

## Reglas obligatorias

1. **NO compilar, NO ejecutar Gradle, NO correr tests.** El usuario compila y prueba por su cuenta en Android Studio.
2. Ejecutá las tareas **en orden** (T0 → T7). Hay dependencias: T4 y T5 usan `SenderDispatcher`, que se crea en T3.
3. Cuando una tarea dice **"Reemplazar archivo completo"**, sobrescribí el archivo con el contenido exacto que se da.
4. Cuando dice **"Buscar / Reemplazar"**, el bloque *Buscar* tiene que coincidir **exactamente**, incluida la indentación. Si no coincide, **NO improvises**: detenete y reportá qué tarea y qué bloque fallaron.
5. No toques código fuera de lo indicado. No borres comentarios existentes que no estén dentro de un bloque reemplazado.
6. Un commit por tarea, con el mensaje exacto indicado (Conventional Commits). **Nunca** agregues `Co-Authored-By` ni ninguna atribución a IA.
7. Rutas relativas a la raíz del proyecto: `e:\Webs Uber\SendUb`.
8. Paquete Kotlin: `app/src/main/java/com/sendub/app/`.

---

## T0 — Inicializar el repositorio git

El proyecto todavía no es un repositorio git.

1. Crear `.gitignore` en la raíz con este contenido:

```gitignore
.gradle/
build/
app/build/
local.properties
*.jks
*.keystore
*.apk
.idea/
*.iml
```

2. Ejecutar:

```powershell
git init
git add -A
git commit -m "chore: initialize repository"
```

> `*.jks` y `local.properties` quedan **fuera** de git a propósito: tienen secretos. Los archivos **no se borran** del disco.

---

## T1 — Secretos de firma, dependencias de test y versión

### T1.1 — Mover las credenciales a `local.properties`

1. Abrir `app/build.gradle.kts` y **copiar** los valores actuales de `storePassword`, `keyAlias` y `keyPassword`.
2. Agregar al **final** de `local.properties` (raíz), con los valores copiados:

```properties
SENDUB_STORE_PASSWORD=<valor de storePassword>
SENDUB_KEY_ALIAS=<valor de keyAlias>
SENDUB_KEY_PASSWORD=<valor de keyPassword>
```

### T1.2 — `app/build.gradle.kts`: Reemplazar archivo completo

```kotlin
import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Signing secrets live in local.properties (git-ignored) or environment variables.
val localProps = Properties().apply {
    val file = rootProject.file("local.properties")
    if (file.exists()) file.inputStream().use { load(it) }
}

fun secret(name: String): String? = localProps.getProperty(name) ?: System.getenv(name)

android {
    namespace = "com.sendub.app"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.sendub.app"
        minSdk = 26
        targetSdk = 34
        versionCode = 2
        versionName = "1.1"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        vectorDrawables {
            useSupportLibrary = true
        }
    }

    signingConfigs {
        create("release") {
            storeFile = file("${rootDir}/sendub-release.jks")
            storePassword = secret("SENDUB_STORE_PASSWORD")
            keyAlias = secret("SENDUB_KEY_ALIAS") ?: "sendub"
            keyPassword = secret("SENDUB_KEY_PASSWORD")
            enableV1Signing = true
            enableV2Signing = true
        }
    }

    buildTypes {
        release {
            signingConfig = signingConfigs.getByName("release")
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    buildFeatures {
        compose = true
    }
    composeOptions {
        kotlinCompilerExtensionVersion = "1.5.8"
    }
    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.12.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.7.0")
    implementation("androidx.activity:activity-compose:1.8.2")

    implementation(platform("androidx.compose:compose-bom:2024.02.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")

    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.8.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.0")

    testImplementation("junit:junit:4.13.2")
    // Real org.json for JVM unit tests (android.jar only ships stubs)
    testImplementation("org.json:json:20231013")
}
```

Commit:

```powershell
git add -A
git commit -m "build: move signing secrets to local.properties and add unit test deps"
```

> Verificá que `git status` **no** muestre `local.properties` ni el `.jks` como archivos agregados.

---

## T2 — Parser: Plus Codes, orden de Yandex, destino de Google `/dir/` y extras seguros

Corrige los bugs #3, #4 y #5 y parte del #9 de la auditoría.

### T2.1 — `app/src/main/java/com/sendub/app/IntentParserHelper.kt`: Reemplazar archivo completo

```kotlin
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
```

### T2.2 — Crear `app/src/test/java/com/sendub/app/IntentParserHelperTest.kt`

```kotlin
package com.sendub.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class IntentParserHelperTest {

    private val delta = 1e-6

    private fun assertCoords(input: String, expectedLat: Double, expectedLng: Double) {
        val payload = IntentParserHelper.parseRawString(input)
        assertNotNull("Sin resultado para: $input", payload)
        assertEquals("lat de $input", expectedLat, payload!!.lat!!, delta)
        assertEquals("lng de $input", expectedLng, payload.lng!!, delta)
    }

    private fun assertQuery(input: String, expectedQuery: String) {
        val payload = IntentParserHelper.parseRawString(input)
        assertNotNull("Sin resultado para: $input", payload)
        assertNull("No debería tener lat: $input", payload!!.lat)
        assertEquals(expectedQuery, payload.query)
    }

    // --- geo / google.navigation ---

    @Test
    fun geoDirect() {
        assertCoords("geo:-34.6037,-58.3815", -34.6037, -58.3815)
    }

    @Test
    fun geoZeroWithCoordinateQueryAndLabel() {
        assertCoords("geo:0,0?q=-34.6037,-58.3815(Aeroparque)", -34.6037, -58.3815)
    }

    @Test
    fun geoZeroAloneIsRejected() {
        assertNull(IntentParserHelper.parseRawString("geo:0,0"))
    }

    @Test
    fun googleNavigationCoordinates() {
        assertCoords("google.navigation:q=-34.6037,-58.3815&mode=d", -34.6037, -58.3815)
    }

    @Test
    fun googleNavigationTextQuery() {
        assertQuery("google.navigation:q=Obelisco+Buenos+Aires&mode=d", "Obelisco Buenos Aires")
    }

    @Test
    fun geoTextQueryIsNotMistakenForPlusCode() {
        assertQuery("geo:0,0?q=Calle+Falsa+123", "Calle Falsa 123")
    }

    // --- Yandex (bug #4) ---

    @Test
    fun yandexNaviLatToLonTo() {
        assertCoords("yandexnavi://build_route_on_map?lat_to=-34.6037&lon_to=-58.3815", -34.6037, -58.3815)
    }

    @Test
    fun yandexMapsLlIsLonLat() {
        assertCoords("yandexmaps://maps.yandex.ru/?ll=-58.3815,-34.6037&z=12", -34.6037, -58.3815)
    }

    @Test
    fun yandexMapsRtextUsesLastPointAsDestination() {
        assertCoords("https://yandex.ru/maps/?rtext=-34.6000,-58.3800~-34.5500,-58.4500&rtt=auto", -34.55, -58.45)
    }

    @Test
    fun yandexMapsPtIsLonLat() {
        assertCoords("https://yandex.ru/maps/?pt=-58.3815,-34.6037&z=17", -34.6037, -58.3815)
    }

    // --- 2GIS ---

    @Test
    fun dgisRouteToIsLonLat() {
        assertCoords("dgis://2gis.ru/routeSearch/rsType/car/to/-58.3815,-34.6037", -34.6037, -58.3815)
    }

    // --- Google web URLs (bug #5) ---

    @Test
    fun googleDirUsesDestinationNotCameraCenter() {
        assertCoords(
            "https://www.google.com/maps/dir/-34.1000,-58.1000/-34.6037,-58.3815/@-34.3000,-58.2000,12z",
            -34.6037, -58.3815
        )
    }

    @Test
    fun googleDirWithPlaceNamesReturnsDestinationQuery() {
        assertQuery(
            "https://www.google.com/maps/dir/Casa/Obelisco+Buenos+Aires/@-34.3000,-58.2000,12z",
            "Obelisco Buenos Aires"
        )
    }

    @Test
    fun googlePlaceAtCoordinates() {
        assertCoords("https://www.google.com/maps/place/Obelisco/@-34.6037,-58.3815,17z", -34.6037, -58.3815)
    }

    // --- Plus Codes (bug #3) ---

    @Test
    fun plusCodeInRawText() {
        assertQuery("87G8+2Q Buenos Aires", "87G8+2Q Buenos Aires")
    }

    @Test
    fun plusCodeInUrlEncodedQuery() {
        assertQuery("https://maps.google.com/?q=87G8%2B2Q+Buenos+Aires", "87G8+2Q Buenos Aires")
    }

    // --- General ---

    @Test
    fun coordinatesInFreeText() {
        assertCoords("Destino: -34.6037, -58.3815 (Aeroparque)", -34.6037, -58.3815)
    }

    @Test
    fun garbageReturnsNull() {
        assertNull(IntentParserHelper.parseRawString("hola mundo"))
    }

    @Test
    fun blankReturnsNull() {
        assertNull(IntentParserHelper.parseRawString("   "))
    }

    @Test
    fun payloadJsonRoundTrip() {
        val original = NavigationPayload(
            lat = -34.6,
            lng = -58.4,
            query = "Obelisco",
            targetApp = NavigationPayload.TARGET_WAZE,
            rawUri = "geo:-34.6,-58.4"
        )
        assertEquals(original, NavigationPayload.fromJson(original.toJson()))
    }
}
```

Commit:

```powershell
git add -A
git commit -m "fix(parser): plus codes, yandex ll/rtext order and google dir destination"
```

---

## T3 — `SenderDispatcher` en scope de proceso + Activity interceptora

Corrige el bug #8 (se perdía el segundo destino), el timeout inconsistente, el formateo con `Locale` y la duplicación de lógica.

### T3.1 — Crear `app/src/main/java/com/sendub/app/SenderDispatcher.kt`

```kotlin
package com.sendub.app

import android.content.Context
import android.widget.Toast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale

/**
 * Single entry point to send a [NavigationPayload] from Device A to Device B.
 *
 * Uses a process-wide scope so the send survives the caller (Activity / AccessibilityService)
 * being finished or destroyed right after dispatching.
 */
object SenderDispatcher {

    private const val PREFS_NAME = "sendub_prefs"
    private const val DEFAULT_PORT = 8888
    private const val FALLBACK_IP = "192.168.43.1"

    // 3 attempts x (1200 ms connect + 1200 ms read) + backoff (150 + 300) ≈ 7.65 s
    private const val TOTAL_TIMEOUT_MS = 8000L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    data class Target(val ip: String, val port: Int)

    fun resolveTarget(context: Context): Target {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val savedIp = prefs.getString("receiver_ip", "")?.trim().orEmpty()
        val ip = savedIp.ifBlank { NetworkUtils.getGatewayIp(context) ?: FALLBACK_IP }
        val port = prefs.getInt("receiver_port", DEFAULT_PORT).takeIf { it in 1..65535 } ?: DEFAULT_PORT
        return Target(ip, port)
    }

    /** Human readable destination, locale-independent (always '.' as decimal separator). */
    fun describe(payload: NavigationPayload): String {
        return if (payload.lat != null && payload.lng != null) {
            String.format(Locale.US, "%.4f, %.4f", payload.lat, payload.lng)
        } else {
            payload.query ?: "Destino"
        }
    }

    fun dispatch(
        context: Context,
        payload: NavigationPayload,
        onResult: (Result<String>) -> Unit = {}
    ) {
        val appContext = context.applicationContext
        val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val showToasts = prefs.getBoolean("show_toasts", true)
        val target = resolveTarget(appContext)

        scope.launch {
            val client = TcpClient(connectTimeoutMs = 1200, readTimeoutMs = 1200)
            val result = withTimeoutOrNull(TOTAL_TIMEOUT_MS) {
                client.sendPayloadWithRetry(target.ip, target.port, payload, maxRetries = 2)
            } ?: Result.failure(Exception("Timeout de conexión a ${target.ip}:${target.port}"))

            if (showToasts) {
                val message = if (result.isSuccess) {
                    "🚀 Destino enviado al Auto (${target.ip}): ${describe(payload)}"
                } else {
                    "❌ Error de envío a ${target.ip}: ${result.exceptionOrNull()?.message}"
                }
                Toast.makeText(
                    appContext,
                    message,
                    if (result.isSuccess) Toast.LENGTH_SHORT else Toast.LENGTH_LONG
                ).show()
            }

            onResult(result)
        }
    }
}
```

### T3.2 — `app/src/main/java/com/sendub/app/SenderInterceptorActivity.kt`: Reemplazar archivo completo

```kotlin
package com.sendub.app

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.util.Log
import android.widget.Toast

/**
 * Transparent Activity that intercepts navigation Intents from Uber Driver,
 * parses coordinates, hands them to [SenderDispatcher] (process-wide scope) and finishes immediately.
 */
class SenderInterceptorActivity : Activity() {

    companion object {
        private const val TAG = "SendUbInterceptor"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        processIntent(intent)
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        setIntent(intent)
        processIntent(intent)
    }

    private fun processIntent(incomingIntent: Intent?) {
        val rawData = describeRawIntent(incomingIntent)
        val action = incomingIntent?.action ?: "Sin acción"
        val logInfo = "Acción: $action | Data: $rawData"
        Log.d(TAG, logInfo)

        val prefs = getSharedPreferences("sendub_prefs", Context.MODE_PRIVATE)
        prefs.edit().putString("last_intercepted_intent", logInfo).apply()

        val payload = IntentParserHelper.parse(incomingIntent)

        if (payload == null || !payload.isValid()) {
            Log.w(TAG, "No se pudieron extraer coordenadas de: $logInfo")
            Toast.makeText(
                this,
                "SendUb: Intent recibido sin coordenadas válidas:\n$rawData",
                Toast.LENGTH_LONG
            ).show()
            finishAndRemoveTask()
            return
        }

        // The send runs in a process-wide scope: finishing this Activity no longer cancels it.
        SenderDispatcher.dispatch(this, payload)
        finishAndRemoveTask()
    }

    private fun describeRawIntent(intent: Intent?): String {
        if (intent == null) return "Sin datos"
        intent.dataString?.let { return it }
        // Extras from third-party apps may contain unknown Parcelables -> BadParcelableException
        return try {
            intent.getStringExtra(Intent.EXTRA_TEXT)
                ?: intent.extras?.let { bundle ->
                    bundle.keySet().joinToString(", ") { key -> "$key=${bundle.getString(key) ?: "?"}" }
                }
                ?: "Sin datos"
        } catch (e: Exception) {
            "Extras ilegibles: ${e.javaClass.simpleName}"
        }
    }
}
```

Commit:

```powershell
git add -A
git commit -m "fix(sender): dispatch from process scope so sends survive activity finish"
```

---

## T4 — Servicio de accesibilidad: no secuestrar Maps e ignorar el texto de ayuda

Corrige los bugs #1, #2 y #15.

### T4.1 — `app/src/main/java/com/sendub/app/SendUbAccessibilityService.kt`: Reemplazar archivo completo

```kotlin
package com.sendub.app

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.provider.Settings
import android.text.TextUtils
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.regex.Pattern

/**
 * Accessibility Service to automatically intercept explicit navigation launches from Yango Pro & Uber.
 * When Yango launches Google Maps or Waze explicitly on Device A, this service captures the destination,
 * transmits it via TCP socket to Device B (Android Auto), and executes BACK to return immediately to Yango.
 *
 * It only acts when the map app appears shortly after a driver app (armed window), so manual
 * Maps usage on Device A is never hijacked. After one dispatch it disarms until the driver app is seen again.
 */
class SendUbAccessibilityService : AccessibilityService() {

    companion object {
        private const val TAG = "SendUbAccessibility"

        /** Max time between the last driver-app event and a map-app event to treat it as driver-launched. */
        private const val ARM_WINDOW_MS = 15_000L

        /** The same destination is not re-sent within this window. */
        private const val DUPLICATE_WINDOW_MS = 60_000L

        private val COORD_PATTERN = Pattern.compile("(-?\\d{1,3}\\.\\d{4,})[,\\s]+(-?\\d{1,3}\\.\\d{4,})")

        private val TARGET_PACKAGES = setOf(
            "com.google.android.apps.maps",
            "com.waze",
            "ru.yandex.yandexnavi",
            "ru.yandex.yandexmaps",
            "ru.dublgis.dgismobile",
            "com.huawei.maps.app"
        )

        /** Driver apps that launch navigation explicitly. Must also be listed in accessibility_service_config.xml. */
        private val DRIVER_PACKAGES = setOf(
            "com.ubercab.driver",
            "ru.yandex.taximeter",
            "com.yandex.taximeter",
            "sinet.startup.inDriver"
        )

        private val BLOCKED_WORDS = setOf(
            "iniciar", "start", "pasos", "steps", "buscar", "search", "guardar", "compartir", "share",
            "cancelar", "cerrar", "navegar", "buscar aquí", "buscar aqui", "search here",
            "tu ubicación", "tu ubicacion", "your location"
        )

        private val _isServiceActiveFlow = MutableStateFlow(false)
        val isServiceActiveFlow: StateFlow<Boolean> = _isServiceActiveFlow.asStateFlow()

        fun isAccessibilityEnabled(context: Context): Boolean {
            val expectedServiceName = "${context.packageName}/${SendUbAccessibilityService::class.java.canonicalName}"
            val expectedSimpleName = "${context.packageName}/${SendUbAccessibilityService::class.java.name}"
            val enabledServicesSetting = Settings.Secure.getString(
                context.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            ) ?: return false

            val colonSplitter = TextUtils.SimpleStringSplitter(':')
            colonSplitter.setString(enabledServicesSetting)

            while (colonSplitter.hasNext()) {
                val component = colonSplitter.next()
                if (component.equals(expectedServiceName, ignoreCase = true) ||
                    component.equals(expectedSimpleName, ignoreCase = true) ||
                    component.contains(SendUbAccessibilityService::class.java.simpleName)) {
                    return true
                }
            }
            return false
        }
    }

    private val serviceScope = CoroutineScope(Dispatchers.Main + SupervisorJob())

    /** elapsedRealtime of the last event from a driver app; 0 = disarmed. */
    private var lastDriverAppSeenAt = 0L
    private var lastSentDestination: String? = null
    private var lastSentAt = 0L

    override fun onServiceConnected() {
        super.onServiceConnected()
        _isServiceActiveFlow.value = true
        Log.d(TAG, "SendUbAccessibilityService conectado y activo")
    }

    override fun onUnbind(intent: Intent?): Boolean {
        _isServiceActiveFlow.value = false
        Log.d(TAG, "SendUbAccessibilityService desconectado")
        return super.onUnbind(intent)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        val packageName = event.packageName?.toString() ?: return
        val now = SystemClock.elapsedRealtime()

        // 1. Driver app activity arms the capture window
        if (packageName in DRIVER_PACKAGES) {
            lastDriverAppSeenAt = now
            return
        }

        if (packageName !in TARGET_PACKAGES) {
            return
        }

        // 2. Only act if the map app was opened right after a driver app (never hijack manual Maps usage)
        if (lastDriverAppSeenAt == 0L || now - lastDriverAppSeenAt > ARM_WINDOW_MS) {
            return
        }

        val rootNode = rootInActiveWindow ?: return
        val extractedDestination = findDestinationInHierarchy(rootNode)
        rootNode.recycle()

        if (extractedDestination.isNullOrBlank()) {
            return
        }

        // 3. De-duplicate the same destination
        if (extractedDestination == lastSentDestination && now - lastSentAt < DUPLICATE_WINDOW_MS) {
            return
        }

        // 4. Disarm until the driver app is seen again
        lastDriverAppSeenAt = 0L
        lastSentDestination = extractedDestination
        lastSentAt = now
        Log.d(TAG, "Destino capturado de $packageName: $extractedDestination")

        val payload = IntentParserHelper.parseRawString(extractedDestination)
            ?: NavigationPayload(query = extractedDestination)

        SenderDispatcher.dispatch(this, payload) { result ->
            if (result.isSuccess) {
                serviceScope.launch {
                    // Verify active window is still the navigation app before pressing back
                    delay(400)
                    val currentRoot = rootInActiveWindow
                    val currentPkg = currentRoot?.packageName?.toString()
                    currentRoot?.recycle()

                    if (currentPkg in TARGET_PACKAGES) {
                        performGlobalAction(GLOBAL_ACTION_BACK)
                    }
                }
            }
        }
    }

    private fun findDestinationInHierarchy(node: AccessibilityNodeInfo, depth: Int = 0): String? {
        if (depth > 14) return null

        // When an editable field is empty, node.text returns the HINT ("Buscar aquí") on API 26+
        val isHint = node.isShowingHintText
        val text = if (isHint) null else node.text?.toString()?.trim()
        val desc = node.contentDescription?.toString()?.trim()

        // 1. Check coordinates in text or description
        if (!text.isNullOrBlank()) {
            val matcher = COORD_PATTERN.matcher(text)
            if (matcher.find()) return text
        }
        if (!desc.isNullOrBlank()) {
            val matcher = COORD_PATTERN.matcher(desc)
            if (matcher.find()) return desc
        }

        // 2. Check search box / destination edit texts
        if (node.isEditable && !text.isNullOrBlank() && isValidCandidate(text)) {
            return text
        }

        // 3. Recurse children
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            val found = findDestinationInHierarchy(child, depth + 1)
            child.recycle()
            if (found != null) return found
        }

        return null
    }

    private fun isValidCandidate(s: String): Boolean {
        if (s.length < 3) return false
        if (s.lowercase().trim() in BLOCKED_WORDS) return false
        return true
    }

    override fun onInterrupt() { }

    override fun onDestroy() {
        super.onDestroy()
        _isServiceActiveFlow.value = false
        serviceScope.cancel()
    }
}
```

### T4.2 — `app/src/main/res/xml/accessibility_service_config.xml`: Reemplazar archivo completo

```xml
<?xml version="1.0" encoding="utf-8"?>
<accessibility-service xmlns:android="http://schemas.android.com/apk/res/android"
    android:accessibilityEventTypes="typeWindowStateChanged|typeWindowContentChanged|typeViewClicked"
    android:accessibilityFeedbackType="feedbackGeneric"
    android:accessibilityFlags="flagDefault|flagRetrieveInteractiveWindows"
    android:canRetrieveWindowContent="true"
    android:description="@string/accessibility_service_desc"
    android:notificationTimeout="300"
    android:packageNames="com.google.android.apps.maps,com.waze,ru.yandex.yandexnavi,ru.yandex.yandexmaps,ru.dublgis.dgismobile,com.huawei.maps.app,com.ubercab.driver,ru.yandex.taximeter,com.yandex.taximeter,sinet.startup.inDriver" />
```

Commit:

```powershell
git add -A
git commit -m "fix(accessibility): only capture after driver app and ignore hint text"
```

---

## T5 — Receptor: un solo camino de lanzamiento, requisitos de Android 14 y stop seguro

Corrige los bugs #6, #10, #11 y #14.

### T5.1 — `app/src/main/AndroidManifest.xml`: Buscar / Reemplazar

**Buscar:**

```xml
    <uses-permission android:name="android.permission.ACCESS_WIFI_STATE" />
```

**Reemplazar:**

```xml
    <uses-permission android:name="android.permission.ACCESS_WIFI_STATE" />
    <!-- Android 14: foregroundServiceType="connectedDevice" requires one of these -->
    <uses-permission android:name="android.permission.CHANGE_WIFI_STATE" />
    <uses-permission android:name="android.permission.CHANGE_NETWORK_STATE" />
```

### T5.2 — `app/src/main/java/com/sendub/app/ReceiverService.kt`: imports (Buscar / Reemplazar)

**Buscar:**

```kotlin
import android.content.SharedPreferences
```

**Reemplazar:**

```kotlin
import android.content.SharedPreferences
import android.content.pm.ServiceInfo
```

**Buscar:**

```kotlin
import androidx.core.app.NotificationCompat
```

**Reemplazar:**

```kotlin
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
```

### T5.3 — `ReceiverService.kt`: `stopService` (Buscar / Reemplazar)

**Buscar:**

```kotlin
        fun stopService(context: Context) {
            val intent = Intent(context, ReceiverService::class.java).apply {
                action = ACTION_STOP
            }
            context.startService(intent)
        }
```

**Reemplazar:**

```kotlin
        fun stopService(context: Context) {
            // stopService() never (re)creates the service. startService(ACTION_STOP) did,
            // and can throw IllegalStateException from background on Android 8+.
            context.stopService(Intent(context, ReceiverService::class.java))
        }
```

### T5.4 — `ReceiverService.kt`: `startForeground` con tipo explícito (Buscar / Reemplazar)

**Buscar:**

```kotlin
                startForeground(NOTIFICATION_ID, buildStatusNotification("Servidor TCP en escucha activa"))
```

**Reemplazar:**

```kotlin
                val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE or ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
                } else {
                    0
                }
                ServiceCompat.startForeground(
                    this,
                    NOTIFICATION_ID,
                    buildStatusNotification("Servidor TCP en escucha activa"),
                    fgsType
                )
```

### T5.5 — `ReceiverService.kt`: reemplazar `handleIncomingNavigation`

Reemplazar **la función completa** `handleIncomingNavigation`, desde la línea `private fun handleIncomingNavigation(payload: NavigationPayload) {` hasta su `}` de cierre, que está justo antes de `private fun dispatchHighPriorityNavNotification`. El reemplazo es este:

```kotlin
    private fun handleIncomingNavigation(payload: NavigationPayload) {
        val preferredMap = prefs.getString("preferred_map", "chooser") ?: "chooser"

        val mapIntent: Intent = when (preferredMap) {
            "waze" -> buildWazeIntent(payload)
            "maps" -> buildGoogleMapsIntent(payload)
            else -> buildChooserIntent(payload)
        }

        mapIntent.addFlags(
            Intent.FLAG_ACTIVITY_NEW_TASK or
            Intent.FLAG_ACTIVITY_CLEAR_TOP or
            Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED
        )

        val info = SenderDispatcher.describe(payload)
        val fallbackIntent = buildGeoFallbackIntent(payload)

        // Android 10+: a blocked background startActivity() does NOT throw, it is silently dropped.
        // With overlay permission (SYSTEM_ALERT_WINDOW) background launches are allowed -> launch directly.
        // Without it -> full-screen notification only. Never both (avoids double launch).
        val canLaunchDirectly = Settings.canDrawOverlays(this)
        val launched = canLaunchDirectly &&
            (tryStartActivity(mapIntent) || tryStartActivity(fallbackIntent))

        if (!launched) {
            // Use an intent that actually resolves (e.g. Waze may not be installed)
            val notificationIntent = if (mapIntent.resolveActivity(packageManager) != null) mapIntent else fallbackIntent
            dispatchHighPriorityNavNotification(notificationIntent, info)
        }

        updateStatusNotification("Destino recibido: $info")
    }

    private fun tryStartActivity(intent: Intent): Boolean {
        return try {
            startActivity(intent)
            Log.d(TAG, "startActivity exitoso: ${intent.data ?: intent.action}")
            true
        } catch (e: Exception) {
            Log.w(TAG, "startActivity falló: ${e.message}")
            false
        }
    }

    private fun buildGeoFallbackIntent(payload: NavigationPayload): Intent {
        val uri = if (payload.lat != null && payload.lng != null) {
            Uri.parse("geo:${payload.lat},${payload.lng}?q=${payload.lat},${payload.lng}")
        } else {
            Uri.parse("geo:0,0?q=${Uri.encode(payload.query ?: "")}")
        }
        return Intent(Intent.ACTION_VIEW, uri).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }
```

> El import `android.provider.Settings` ya existe en `ReceiverService.kt`; no hace falta agregarlo.

Commit:

```powershell
git add -A
git commit -m "fix(receiver): single launch path, android 14 fgs prerequisites, safe stop"
```

---

## T6 — Red: bind con `reuseAddress`, lecturas acotadas y sin busy-loop UDP

Corrige los bugs #12 y #13 y el `readLine` sin límite.

Archivo: `app/src/main/java/com/sendub/app/TcpNetworkBridge.kt`

### T6.1 — Import (Buscar / Reemplazar)

**Buscar:**

```kotlin
import java.io.BufferedReader
```

**Reemplazar:**

```kotlin
import java.io.BufferedReader
import java.io.IOException
```

### T6.2 — Reemplazar la clase `TcpServer` completa

Reemplazar desde la línea `class TcpServer(` hasta el `}` de cierre de la clase, que está justo antes del comentario `/**` que dice ` * TCP Client running on Sender`. El reemplazo es este:

```kotlin
class TcpServer(
    private val port: Int = 8888,
    private val maxBufferSize: Int = 4096
) {
    companion object {
        private const val TAG = "TcpServer"
    }

    private var serverSocket: ServerSocket? = null
    @Volatile private var isRunning = false
    private val serverScope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    private val _payloadFlow = MutableSharedFlow<NavigationPayload>(extraBufferCapacity = 10)
    val payloadFlow: SharedFlow<NavigationPayload> = _payloadFlow.asSharedFlow()

    private val _serverState = MutableStateFlow("Detenido")
    val serverState: StateFlow<String> = _serverState.asStateFlow()

    fun start() {
        if (isRunning) return
        isRunning = true

        serverScope.launch {
            try {
                serverSocket = ServerSocket().apply {
                    // reuseAddress only takes effect if set BEFORE bind()
                    reuseAddress = true
                    bind(InetSocketAddress(port))
                }
                _serverState.value = "En escucha en puerto $port"
                Log.d(TAG, "Servidor TCP iniciado en puerto $port")

                while (isActive && isRunning) {
                    try {
                        val clientSocket = serverSocket?.accept() ?: break
                        clientSocket.keepAlive = true
                        clientSocket.tcpNoDelay = true
                        launch { handleClient(clientSocket) }
                    } catch (e: Exception) {
                        if (isRunning) {
                            Log.e(TAG, "Error aceptando cliente TCP: ${e.message}")
                        }
                    }
                }
            } catch (e: Exception) {
                isRunning = false
                _serverState.value = "Error: ${e.message}"
                Log.e(TAG, "Error iniciando Servidor TCP: ${e.message}")
            }
        }
    }

    private suspend fun handleClient(socket: Socket) = withContext(Dispatchers.IO) {
        try {
            socket.soTimeout = 3000
            val reader = BufferedReader(InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8))
            val writer = PrintWriter(socket.getOutputStream(), true)

            val rawData = reader.readLineLimited(maxBufferSize)
            if (!rawData.isNullOrBlank()) {
                if (rawData.trim() == "PING") {
                    writer.println("PONG")
                    return@withContext
                }

                val payload = NavigationPayload.fromJson(rawData)
                if (payload != null && payload.isValid()) {
                    writer.println("ACK:OK")
                    _payloadFlow.emit(payload)
                } else {
                    writer.println("ERR:INVALID_PAYLOAD")
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Error procesando cliente: ${e.message}")
        } finally {
            try { socket.close() } catch (_: Exception) { }
        }
    }

    fun stop() {
        isRunning = false
        _serverState.value = "Detenido"
        try {
            serverSocket?.close()
        } catch (_: Exception) { }
        serverSocket = null
        serverScope.cancel()
    }
}

/**
 * Reads one line but aborts if it exceeds [maxChars] (protects against memory exhaustion
 * from a client that never sends a newline).
 */
private fun BufferedReader.readLineLimited(maxChars: Int): String? {
    val sb = StringBuilder()
    while (true) {
        val c = read()
        if (c == -1) return if (sb.isEmpty()) null else sb.toString()
        if (c == '\n'.code) return sb.toString()
        if (c != '\r'.code) {
            sb.append(c.toChar())
            if (sb.length > maxChars) throw IOException("Payload excede $maxChars caracteres")
        }
    }
}
```

### T6.3 — Reemplazar la clase `UdpDiscoveryBeacon` completa

Reemplazar desde la línea `class UdpDiscoveryBeacon(` hasta el `}` de cierre de la clase, que está justo antes del comentario `/**` que dice ` * Universal Discovery Engine`. El reemplazo es este:

```kotlin
class UdpDiscoveryBeacon(
    private val tcpPort: Int = 8888,
    private val udpPort: Int = 8889
) {
    private var socket: DatagramSocket? = null
    @Volatile private var isRunning = false
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    fun start(gatewayHint: String? = null) {
        if (isRunning) return

        socket = openSocket()
        if (socket == null) {
            // Without a socket the loops below would busy-spin; stay stopped instead.
            return
        }
        isRunning = true

        // 1. Listen for PROBE requests
        scope.launch {
            val buffer = ByteArray(512)
            while (isActive && isRunning) {
                val s = socket ?: break
                try {
                    val packet = DatagramPacket(buffer, buffer.size)
                    s.receive(packet)
                    val msg = String(packet.data, 0, packet.length, StandardCharsets.UTF_8).trim()

                    if (msg == "SENDUB_PROBE") {
                        val responseText = "SENDUB_RECEIVER:$tcpPort"
                        val respBytes = responseText.toByteArray(StandardCharsets.UTF_8)
                        val replyPacket = DatagramPacket(
                            respBytes,
                            respBytes.size,
                            packet.address,
                            packet.port
                        )
                        s.send(replyPacket)
                    }
                } catch (_: Exception) {
                    // Avoid a tight loop on repeated socket errors
                    if (isRunning) delay(200)
                }
            }
        }

        // 2. Announce directly to Gateway and Broadcast every 2s
        scope.launch {
            while (isActive && isRunning) {
                val s = socket ?: break
                try {
                    val broadcastMsg = "SENDUB_BEACON:$tcpPort"
                    val bytes = broadcastMsg.toByteArray(StandardCharsets.UTF_8)

                    // Target A: Global Broadcast
                    val broadcastPacket = DatagramPacket(
                        bytes,
                        bytes.size,
                        InetAddress.getByName("255.255.255.255"),
                        udpPort
                    )
                    s.send(broadcastPacket)

                    // Target B: Hotspot Host Unicast (192.168.43.1 / Gateway)
                    val gateway = gatewayHint ?: "192.168.43.1"
                    val gatewayPacket = DatagramPacket(
                        bytes,
                        bytes.size,
                        InetAddress.getByName(gateway),
                        udpPort
                    )
                    s.send(gatewayPacket)
                } catch (_: Exception) { }
                delay(2000)
            }
        }
    }

    /** Binds udpPort with reuseAddress set BEFORE bind; falls back to an ephemeral port. */
    private fun openSocket(): DatagramSocket? {
        try {
            val bound = DatagramSocket(null as SocketAddress?)
            try {
                bound.reuseAddress = true
                bound.broadcast = true
                bound.bind(InetSocketAddress(udpPort))
                return bound
            } catch (_: Exception) {
                bound.close()
            }
        } catch (_: Exception) { }

        return try {
            DatagramSocket().apply { broadcast = true }
        } catch (_: Exception) {
            null
        }
    }

    fun stop() {
        isRunning = false
        try { socket?.close() } catch (_: Exception) { }
        socket = null
        scope.cancel()
    }
}
```

> `SocketAddress`, `InetSocketAddress`, `DatagramSocket` y el resto ya vienen por `import java.net.*`.

Commit:

```powershell
git add -A
git commit -m "fix(network): bind with reuseAddress, bounded reads, no udp busy loop"
```

---

## T7 — UI: debounce del heartbeat, validación de puerto y refresco del último intent

Corrige los bugs #16, #17 y #18.

Archivo: `app/src/main/java/com/sendub/app/MainActivity.kt`. Son 5 bloques de Buscar / Reemplazar.

### T7.1

**Buscar:**

```kotlin
    var targetPort by remember { mutableStateOf(prefs.getInt("receiver_port", 8888).toString()) }
```

**Reemplazar:**

```kotlin
    var targetPort by remember { mutableStateOf(prefs.getInt("receiver_port", 8888).toString()) }
    val isPortValid = targetPort.toIntOrNull()?.let { it in 1..65535 } == true
```

### T7.2

**Buscar:**

```kotlin
    fun refreshPermissions() {
        localIpAddress = NetworkUtils.getLocalIpAddress() ?: "192.168.43.1"
```

**Reemplazar:**

```kotlin
    fun refreshPermissions() {
        localIpAddress = NetworkUtils.getLocalIpAddress() ?: "192.168.43.1"
        lastIntercepted = prefs.getString("last_intercepted_intent", "Ningún intent recibido aún") ?: ""
```

### T7.3

**Buscar:**

```kotlin
            return@LaunchedEffect
        }
        while (true) {
            connectionStatus = "CHECKING"
            val port = targetPort.toIntOrNull() ?: 8888
```

**Reemplazar:**

```kotlin
            return@LaunchedEffect
        }
        // Debounce: this effect restarts on every keystroke in the IP / port fields
        kotlinx.coroutines.delay(800)
        while (true) {
            connectionStatus = "CHECKING"
            val port = targetPort.toIntOrNull()?.takeIf { it in 1..65535 } ?: 8888
```

### T7.4

**Buscar:**

```kotlin
            putInt("receiver_port", targetPort.toIntOrNull() ?: 8888)
```

**Reemplazar:**

```kotlin
            putInt("receiver_port", targetPort.toIntOrNull()?.takeIf { it in 1..65535 } ?: 8888)
```

### T7.5

**Buscar:**

```kotlin
                    OutlinedTextField(
                        value = targetPort,
                        onValueChange = { targetPort = it; saveConfig() },
                        label = { Text("Puerto TCP") },
                        modifier = Modifier.weight(1f),
                        singleLine = true
                    )
```

**Reemplazar:**

```kotlin
                    OutlinedTextField(
                        value = targetPort,
                        onValueChange = { targetPort = it; saveConfig() },
                        label = { Text("Puerto TCP") },
                        isError = !isPortValid,
                        supportingText = if (!isPortValid) {
                            { Text("Puerto inválido (1-65535)") }
                        } else null,
                        modifier = Modifier.weight(1f),
                        singleLine = true
                    )
```

Commit:

```powershell
git add -A
git commit -m "fix(ui): debounce heartbeat, validate port, refresh last intent"
```

---

## Cierre (agente)

1. Ejecutar `git log --oneline` y confirmar que hay **8 commits** (T0 a T7).
2. **NO compilar.** Reportar al usuario:
   - las tareas completadas;
   - los bloques que no coincidieron, si hubo alguno;
   - los checks manuales de abajo.

## Checks manuales (usuario, en Android Studio)

1. Correr los **unit tests** de `IntentParserHelperTest` (botón ▶ en la clase o `testDebugUnitTest`). Si alguno falla, el fix correspondiente no quedó bien.
2. Compilar el release y confirmar que la firma toma las credenciales de `local.properties`.
3. **[en dispositivo] Android 14:** activar el receptor y confirmar que no crashea (bug #6).
4. **[en dispositivo] Yango/Uber → Maps:** se captura el destino, se envía y vuelve a la app de conductor.
5. **[en dispositivo] Maps abierto a mano** en el teléfono A: **no** debe enviar nada ni cerrar Maps.
6. **[en dispositivo] Receptor sin permiso de superposición:** debe aparecer solo la notificación. Con el permiso: abre directo y sin notificación duplicada.

> [!NOTE]
> **Cambio de comportamiento:** con permiso de superposición y la pantalla bloqueada, el receptor ya no dispara además la notificación full-screen. Si en el auto se necesita que se abra sobre la pantalla de bloqueo, revisarlo en el paso 6.

## Fuera de alcance (para después)

- Separar `MainActivity` en ViewModel + componentes.
- Clase `SendUbPrefs` para las claves de SharedPreferences.
- Token de autenticación en el protocolo TCP (exige actualizar los dos teléfonos a la vez).
- Deduplicación por `id` del payload en el receptor.
- Paquetes por feature.
