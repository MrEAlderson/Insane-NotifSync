package de.marcely.notifsyncer.overlay

import org.junit.Assert.assertEquals
import org.junit.Test

class SpokenLinksTest {

    private fun english(text: String) = SpokenLinks.shorten(text, "en")

    @Test
    fun otherLinksAreNamedByTheirSite() {
        assertEquals("a link to abcasd.de", english("https://abcasd.de/asdnwia/asd"))
        assertEquals("Look at a link to example.com, then call.", english("Look at www.example.com/a?b=1, then call."))
        assertEquals("(a link to shop.example.com).", english("(https://user@shop.example.com:8080/x)."))
    }

    @Test
    fun mapLinksAreNamedByServiceAndPlace() {
        assertEquals(
            "a Google Maps link to Hamburg Hauptbahnhof",
            english("https://www.google.com/maps/place/Hamburg+Hauptbahnhof/@53.5528,10.0067,17z"),
        )
        assertEquals(
            "a Google Maps link to Brandenburger Tor!",
            english("https://www.google.com/maps/dir/?api=1&destination=Brandenburger+Tor,+Berlin!"),
        )
        assertEquals("Here: a Google Maps link", english("Here: https://goo.gl/app/maps/eMdFxtvGi2dBjfit7"))
        assertEquals("a Google Maps link", english("https://maps.google.com/?q=48.137154,11.576124"))
    }

    @Test
    fun geoAddressesAreLocations() {
        assertEquals("a location", english("geo:52.5163,13.3777"))
        assertEquals("a location: Office", english("geo:0,0?q=52.5,13.3(Office)"))
    }

    @Test
    fun theWordsFollowTheLanguageAndOtherTextStays() {
        assertEquals("ein Link zu abcasd.de", SpokenLinks.shorten("https://abcasd.de/x", "de"))
        assertEquals("ein Google Maps Link", SpokenLinks.shorten("https://maps.app.goo.gl/a", "de"))
        assertEquals("Meet at 5.30, e.g. at the station", english("Meet at 5.30, e.g. at the station"))
    }

    @Test
    fun theWordOrderFollowsTheLanguage() {
        val place = "https://www.google.com/maps/place/Ankara/@39.9,32.8,17z"
        assertEquals("Ankara için bir Google Maps bağlantısı", SpokenLinks.shorten(place, "tr"))
        assertEquals("ссылка Google Maps на Ankara", SpokenLinks.shorten(place, "ru"))
        assertEquals("abcasd.de 링크", SpokenLinks.shorten("https://abcasd.de/x", "ko"))
    }
}
