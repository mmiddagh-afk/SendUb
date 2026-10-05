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
