package de.marcely.notifsyncer.overlay

import org.junit.Assert.assertEquals
import org.junit.Test

class ImageCaptionTest {

    @Test
    fun placeholdersAreHidden() {
        for (text in listOf("📷 Photo", "Photo", "📷 Sent a photo", "Sent a photo", "📷 Foto", "Hat ein Foto gesendet", "Sticker", "🖼️ Bild", "📷 Fotoğraf", "Çıkartma", "")) {
            assertEquals(text, "", imageCaptionOf(text))
        }
    }

    @Test
    fun captionsStayWithoutCameraEmoji() {
        assertEquals("Look at this!", imageCaptionOf("📷 Look at this!"))
        assertEquals("Schau mal", imageCaptionOf("📷 Schau mal"))
        assertEquals("😂 so funny", imageCaptionOf("😂 so funny"))
    }
}
