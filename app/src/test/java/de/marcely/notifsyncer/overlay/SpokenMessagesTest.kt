package de.marcely.notifsyncer.overlay

import org.junit.Assert.assertEquals
import org.junit.Test

class SpokenMessagesTest {

    private fun anna(text: String, image: String? = null) = SpokenMessage("Anna", text, image != null, image)

    private fun english(vararg messages: SpokenMessage) = SpokenMessages.speech(messages.toList(), "en")

    @Test
    fun mediaAloneIsSomethingShared() {
        assertEquals("Anna has shared a photo", english(anna("📷 Photo", "image/jpeg")))
        assertEquals("Anna has shared a photo", english(anna("📷 Photo")))
        assertEquals("Anna has shared a sticker", english(anna("Sticker", "image/webp")))
        assertEquals("Anna has shared a GIF", english(anna("📷 Photo", "image/gif")))
        assertEquals("Anna has shared a GIF", english(anna("GIF")))
        assertEquals("Anna has shared a video", english(anna("🎥 Video (0:12)")))
        assertEquals("Anna has shared a video", english(anna("🎥 Video", "image/jpeg")))
        assertEquals("Anna has shared a voice message", english(anna("🎤 Voice message (1:02)")))
        assertEquals("Anna has shared a photo", english(anna("📷")))
    }

    @Test
    fun captionsFollowAndRealTextStaysText() {
        assertEquals("Anna has shared a photo: Look at this", english(anna("📷 Look at this", "image/jpeg")))
        assertEquals("Anna says: I recorded a video yesterday", english(anna("I recorded a video yesterday")))
    }

    @Test
    fun severalMessages() {
        assertEquals(
            "Anna has shared 2 photos. Nice. Right?. And a video",
            english(anna("📷 Photo", "image/jpeg"), anna("Photo"), anna("Nice"), anna("Right?"), anna("Video")),
        )
        assertEquals(
            "Anna says: Hi. Ben has shared a photo. Anna says: Wow",
            english(anna("Hi"), SpokenMessage("Ben", "Photo"), anna("Wow")),
        )
        assertEquals(
            "Anna says: Hi. And a photo: Look. Bye. Ben says: Yo. See you",
            english(anna("Hi"), anna("📷 Look", "image/jpeg"), anna("Bye"), SpokenMessage("Ben", "Yo"), SpokenMessage("Ben", "See you")),
        )
    }

    @Test
    fun otherLanguages() {
        assertEquals("Anna hat ein Foto geteilt", SpokenMessages.speech(listOf(anna("📷 Foto")), "de"))
        assertEquals("Anna a partagé 2 messages vocaux", SpokenMessages.speech(listOf(anna("Audio"), anna("Audio")), "fr"))
    }

    @Test
    fun repeatedEmojisAreSaidOnce() {
        assertEquals("Ha 😂!", SpokenMessages.clean("Ha 😂😂 😂!", "en"))
        assertEquals("👍🏽 ok 👍🏽", SpokenMessages.clean("👍🏽👍🏽 ok 👍🏽", "en"))
        assertEquals("😂❤️👨‍👩‍👧", SpokenMessages.clean("😂❤️❤️👨‍👩‍👧👨‍👩‍👧", "en"))
        assertEquals("🇩🇪🇫🇷", SpokenMessages.clean("🇩🇪🇩🇪🇫🇷", "en"))
        assertEquals("👨👨‍👩", SpokenMessages.clean("👨👨‍👩", "en"))
        assertEquals("100 aaa !!", SpokenMessages.clean("100 aaa !!", "en"))
    }
}
