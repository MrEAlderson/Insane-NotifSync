package de.marcely.notifsyncer.share.maps

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MapsLinksTest {

    @Test
    fun oldShortLinkBecomesTheCurrentOne() {
        assertEquals(
            "https://maps.app.goo.gl/eMdFxtvGi2dBjfit7",
            MapsLinks.normalize("https://goo.gl/app/maps/eMdFxtvGi2dBjfit7"),
        )
        assertEquals("https://goo.gl/maps/abc", MapsLinks.normalize("https://goo.gl/maps/abc"))
    }

    @Test
    fun placeLinkGivesItsPinRatherThanTheViewport() {
        val url = "https://www.google.com/maps/place/92400+Courbevoie,+Frankreich/@48.8976144,2.2367802,5252m/" +
            "data=!3m2!1e3!4b1!4m6!3m5!1s0x47e6650ab02fc7bd:0x40b82c3688b3e10!8m2!3d48.900552!4d2.25929?entry=tts"
        assertEquals(
            "geo:48.900552,2.25929?q=48.900552,2.25929(92400%20Courbevoie%2C%20Frankreich)",
            MapsLinks.pointOf(url),
        )
    }

    @Test
    fun routeNeverTakesTheMiddleOfTheMap() {
        val url = "https://www.google.com/maps/dir/Berlin/Hamburg+Hbf/@53.0,11.7,8z"
        assertNull(MapsLinks.pointOf(url))
        assertEquals("geo:0,0?q=Hamburg%20Hbf", MapsLinks.destinationOf(url))
    }

    @Test
    fun routeTakesItsLastStop() {
        val url = "https://www.google.com/maps/dir/Berlin/Hamburg/@53.0,11.7,8z/data=!4m14!4m13!1m5!1m1!1s0x1:0x2" +
            "!2m2!1d13.404954!2d52.520007!1m5!1m1!1s0x3:0x4!2m2!1d9.993682!2d53.551086!3e0"
        assertEquals("geo:53.551086,9.993682?q=53.551086,9.993682(Hamburg)", MapsLinks.pointOf(url))
        assertEquals(
            "geo:48.1,11.5?q=48.1,11.5",
            MapsLinks.pointOf("https://www.google.com/maps/dir//48.1,+11.5/@50.0,10.0,6z"),
        )
    }

    @Test
    fun routeFromHereTakesThePinOfItsTarget() {
        // The first stop has no pin, and the target's is written as a place's.
        val url = "https://www.google.com/maps/dir/48.1,11.5/Some+Cafe/data=!4m10!4m9!1m1!4e1" +
            "!1m5!1m4!1s0x1:0x2!8m2!3d53.551086!4d9.993682!3e0?utm_source=x"
        assertEquals("geo:53.551086,9.993682?q=53.551086,9.993682(Some%20Cafe)", MapsLinks.pointOf(url))
    }

    @Test
    fun routeKeepsTheStopsOnItsWay() {
        // From here, past a place with a pin and a dragged point, to a place.
        val url = "https://www.google.com/maps/dir/48.1,11.5/Bakery/50.5,10.5/Some+Cafe/data=!4m16!4m15!1m1!4e1" +
            "!1m5!1m4!1s0x1:0x2!8m2!3d49.5!4d11.25!1m0!1m5!1m1!1s0x3:0x4!2m2!1d9.993682!2d53.551086!3e0"
        // The link says more than one point, so it is left as it is for apps that take it.
        assertNull(MapsLinks.pointOf(url))
        assertEquals(
            "google.navigation:q=53.551086,9.993682&waypoints=49.5,11.25%7C50.5,10.5",
            MapsLinks.destinationOf(url),
        )
    }

    @Test
    fun routeParametersWithStops() {
        assertEquals(
            "google.navigation:q=Hamburg&waypoints=Kassel%7C52.4,9.7",
            MapsLinks.destinationOf(
                "https://www.google.com/maps/dir/?api=1&destination=Hamburg&waypoints=Kassel%7C52.4,9.7",
            ),
        )
        assertEquals(
            "google.navigation:q=Hamburg&waypoints=Kassel",
            MapsLinks.destinationOf("https://maps.google.com/?saddr=Berlin&daddr=Kassel+to:Hamburg"),
        )
    }

    @Test
    fun routeParameters() {
        assertEquals(
            "geo:0,0?q=Main%20Street%201%2C%20Town",
            MapsLinks.destinationOf("https://www.google.com/maps/dir/?api=1&destination=Main+Street+1%2C+Town"),
        )
        assertEquals(
            "geo:0,0?q=Hamburg",
            MapsLinks.destinationOf("https://maps.google.com/?saddr=Berlin&daddr=Hamburg"),
        )
    }

    @Test
    fun searches() {
        assertEquals(
            "geo:0,0?q=Caf%C3%A9%20%26%20Bar",
            MapsLinks.destinationOf("https://www.google.com/maps/search/?api=1&query=Caf%C3%A9%20%26%20Bar"),
        )
        assertEquals("geo:0,0?q=pizza", MapsLinks.destinationOf("https://maps.google.de/?q=pizza"))
        assertEquals("geo:1.5,2.5", MapsLinks.destinationOf("geo:1.5,2.5"))
    }

    @Test
    fun otherLinksAreNoDestination() {
        assertNull(MapsLinks.destinationOf("https://example.com/search?q=pizza"))
        assertNull(MapsLinks.destinationOf("https://maps.app.goo.gl/abc"))
        assertNull(MapsLinks.destinationOf("https://www.google.com/maps"))
    }

    @Test
    fun findsMapLinksInMessages() {
        assertEquals(
            listOf("https://maps.app.goo.gl/abc", "geo:48.1,11.5?q=48.1,11.5(Home)", "https://www.google.com/maps/place/X"),
            MapsLinks.findIn(
                "Meet at https://goo.gl/app/maps/abc, or geo:48.1,11.5?q=48.1,11.5(Home). " +
                    "(https://www.google.com/maps/place/X) see https://example.com/maps and https://maps.app.goo.gl/abc!",
            ),
        )
        assertEquals(emptyList<String>(), MapsLinks.findIn("geo: none, https://www.google.com/search?q=x, hi"))
    }

    @Test
    fun describesAGeoAddress() {
        assertEquals(MapDestination(GeoPoint("48.1", "11.5"), "Home"), MapsLinks.describe("geo:0,0?q=48.1,11.5(Home)"))
        assertEquals(MapDestination(name = "Main Street 1"), MapsLinks.describe("geo:0,0?q=Main%20Street%201"))
    }

    @Test
    fun previewsInWords() {
        val place = MapsLinks.describe("https://www.google.com/maps/place/92400+Courbevoie,+Frankreich/@48.8,2.2,5m")
        assertEquals(LinkPreview("92400 Courbevoie", "Frankreich"), LinkPreview.of("Google Maps", place))
        val pin = MapsLinks.describe("https://maps.google.com/?q=48.900552,2.25929")
        assertEquals(LinkPreview("Pinned location", "48.90055, 2.25929"), LinkPreview.of("Google Maps", pin))
        assertEquals(LinkPreview("Rue A 1", "Paris"), LinkPreview.of("Google Maps", pin, "Rue A 1, Paris"))
        assertEquals("Google Maps link", LinkPreview.of("Google Maps", null).title)
    }
}
