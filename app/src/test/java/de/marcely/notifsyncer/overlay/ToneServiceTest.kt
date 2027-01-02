package de.marcely.notifsyncer.overlay

import de.marcely.notifsyncer.overlay.ui.ToneService
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

class ToneServiceTest {
    private val android = "http://schemas.android.com/apk/res/android"

    /** The entry of FYT's ignore_audio_app.txt the tones rely on, searched anywhere in the name. */
    private val fytIgnores = Regex("""com\.fyt\..""")

    private val services: List<Element> by lazy {
        val factory = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
        val nodes = factory.newDocumentBuilder().parse(File("src/main/AndroidManifest.xml")).getElementsByTagName("service")
        (0 until nodes.length).map { nodes.item(it) as Element }
    }

    @Test
    fun runsInAProcessFytUnitsIgnore() {
        val service = services.single { it.getAttributeNS(android, "name") == ToneService::class.java.name }
        assertEquals(ToneService.PROCESS_SUFFIX, service.getAttributeNS(android, "process"))
        assertEquals("false", service.getAttributeNS(android, "exported"))
        assertTrue(fytIgnores.containsMatchIn("de.marcely.notifsyncer" + ToneService.PROCESS_SUFFIX))
        assertFalse(fytIgnores.containsMatchIn("de.marcely.notifsyncer"))
    }

    /** The app's setup is skipped in that process, so nothing else may run there. */
    @Test
    fun hasTheProcessForItself() {
        val manifest = File("src/main/AndroidManifest.xml").readText()
        assertEquals(1, Regex("android:process=").findAll(manifest).count())
    }
}
