package de.marcely.notifsyncer.share.maps

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RouteFromHereTest {

    @Test
    fun routeWithAStartIsRewrittenWithoutIt() {
        val url = "https://www.google.com/maps/dir/Berlin/Hamburg/Kiel/"
        assertEquals(
            "https://www.google.com/maps/dir/?api=1&travelmode=driving&destination=Kiel&waypoints=Hamburg",
            MapsLinks.routeFromHere(url)
        )
    }

    @Test
    fun routeAlreadyStartingHereIsLeftAlone() {
        assertNull(MapsLinks.routeFromHere("https://www.google.com/maps/dir//Hamburg/Kiel/"))
    }

    @Test
    fun oldSpellingWithStartIsRewritten() {
        assertEquals(
            "https://www.google.com/maps/dir/?api=1&travelmode=driving&destination=Kiel",
            MapsLinks.routeFromHere("https://maps.google.com/maps?saddr=Berlin&daddr=Kiel")
        )
    }

    @Test
    fun rewrittenLinkReadsBackTheSame() {
        val rewritten = MapsLinks.routeFromHere("https://www.google.com/maps/dir/Berlin/Hamburg/Kiel/")!!
        val read = MapsLinks.describe(rewritten)!!
        assertEquals("Kiel", read.name)
        assertEquals(listOf("Hamburg"), read.via.map { it.name })
        assertNull(MapsLinks.routeFromHere(rewritten))
    }

    @Test
    fun startMarkedAsMyLocationIsLeftAlone() {
        // Maps writes the sender's own position as coordinates but flags it as "my location".
        val url = "https://www.google.com/maps/dir/52.827694,8.988942/Goor/Bremen/data=!4m18!4m17!1m1!4e1" +
            "!1m5!1m4!1s0x47b80a41ebbdc6d7:0x886608fbfe9b67bf!8m2!3d52.237020699999995!4d6.5872492" +
            "!1m5!1m4!1s0x47b128100ceee335:0xc2e8885cf937df51!8m2!3d53.079296199999995!4d8.8016936!2m1!11b1!3e0"
        assertNull(MapsLinks.routeFromHere(url))
    }

    @Test
    fun stopsKeepTheirNamesInsteadOfBecomingCoordinates() {
        val url = "https://www.google.com/maps/dir/Berlin/Goor/Bremen/data=!4m18!4m17!1m5!1m4!1s0x1:0x2!8m2!3d52.5!4d13.4" +
            "!1m5!1m4!1s0x3:0x4!8m2!3d52.237020699999995!4d6.5872492" +
            "!1m5!1m4!1s0x5:0x6!8m2!3d53.079296199999995!4d8.8016936!2m1!11b1!3e0"
        assertEquals(
            "https://www.google.com/maps/dir/?api=1&travelmode=driving&destination=Bremen&waypoints=Goor",
            MapsLinks.routeFromHere(url)
        )
    }

    @Test
    fun walkingRouteStaysWalking() {
        val url = "https://www.google.com/maps/dir/Berlin/Kiel/data=!4m2!4m1!3e2"
        assertEquals(
            "https://www.google.com/maps/dir/?api=1&travelmode=walking&destination=Kiel",
            MapsLinks.routeFromHere(url)
        )
    }
}
