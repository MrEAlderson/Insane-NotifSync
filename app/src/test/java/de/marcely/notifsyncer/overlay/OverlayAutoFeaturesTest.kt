package de.marcely.notifsyncer.overlay

import de.marcely.notifsyncer.overlay.ui.OverlayVoiceTranslations
import de.marcely.notifsyncer.overlay.ui.OverlayVoiceTranslations.Answer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OverlayAutoFeaturesTest {

    private fun convo(
        key: String,
        title: String,
        isRemote: Boolean = false,
        conversationTitle: String? = null,
        shortcutId: String? = null,
        messages: List<OverlayConversationMessage> = emptyList(),
        postTime: Long = 1_000L
    ) = OverlayNotificationItem(
        key = key,
        packageName = "com.whatsapp",
        notificationId = key.hashCode(),
        appName = "WhatsApp",
        title = title,
        text = "hi",
        postTime = postTime,
        isRemote = isRemote,
        isSocialMedia = true,
        isConversation = true,
        conversationTitle = conversationTitle,
        shortcutId = shortcutId,
        messages = messages
    )

    @Test
    fun spokenYesIsYes() {
        assertEquals(Answer.YES, OverlayVoiceTranslations.classifyAnswer("Yes"))
        assertEquals(Answer.YES, OverlayVoiceTranslations.classifyAnswer("ja, senden"))
        assertEquals(Answer.YES, OverlayVoiceTranslations.classifyAnswer("oui"))
        assertEquals(Answer.YES, OverlayVoiceTranslations.classifyAnswer("sí"))
    }

    @Test
    fun negationWinsOverSend() {
        assertEquals(Answer.NO, OverlayVoiceTranslations.classifyAnswer("don't send it"))
        assertEquals(Answer.NO, OverlayVoiceTranslations.classifyAnswer("Nein"))
    }

    @Test
    fun changeMeansRetry() {
        assertEquals(Answer.RETRY, OverlayVoiceTranslations.classifyAnswer("change it"))
        assertEquals(Answer.RETRY, OverlayVoiceTranslations.classifyAnswer("nochmal"))
    }

    @Test
    fun unrelatedSpeechIsUnknown() {
        assertEquals(Answer.UNKNOWN, OverlayVoiceTranslations.classifyAnswer("what's the weather"))
        assertEquals(Answer.UNKNOWN, OverlayVoiceTranslations.classifyAnswer(""))
    }

    @Test
    fun localAndRemoteCopiesShareConversationKey() {
        val local = convo("local_1", title = "Alice", shortcutId = "alice@s.whatsapp.net")
        val remote = convo("remote_com.whatsapp_7", title = "Alice", isRemote = true, shortcutId = "alice@s.whatsapp.net")
        assertEquals(local.getConversationKey(), remote.getConversationKey())
    }

    @Test
    fun conversationTitleIdentifiesGroup() {
        val a = convo("local_1", title = "Family: Mum", conversationTitle = "Family")
        val b = convo("local_2", title = "Family: Dad", conversationTitle = "Family")
        val other = convo("local_3", title = "Work: Bob", conversationTitle = "Work")
        assertEquals(a.getConversationKey(), b.getConversationKey())
        assertNotEquals(a.getConversationKey(), other.getConversationKey())
    }

    @Test
    fun latestIncomingTimeIgnoresOwnMessages() {
        val item = convo(
            "local_1", title = "Alice",
            messages = listOf(
                OverlayConversationMessage(sender = "Alice", text = "hi", timestamp = 100L),
                OverlayConversationMessage(sender = null, text = "hey", timestamp = 200L, isFromUser = true)
            )
        )
        assertEquals(100L, item.getLatestIncomingTime())
    }

    @Test
    fun regularNotificationsAreNotGroupedByTitle() {
        val a = OverlayNotificationItem(
            key = "local_a", packageName = "com.mail", notificationId = 1, appName = "Mail",
            title = "Newsletter", text = "x", isRemote = false, isSocialMedia = false
        )
        val b = a.copy(key = "local_b", notificationId = 2)
        assertTrue(a.getConversationKey() != b.getConversationKey())
    }

    @Test
    fun answersInEveryLanguageOfTheApp() {
        val yes = listOf("да", "так", "tak", "sì", "evet", "네", "có", "gửi đi", "Отправить", "wyślij", "보내 줘", "Gönder")
        val no = listOf(
            "нет", "не отправляй", "ні, дякую", "nie wysyłaj", "no, grazie", "hayır", "İptal", "iptal et",
            "아니요", "보내지 마", "không", "không gửi", "đừng gửi",
        )
        val retry = listOf("изменить", "ні, змінити", "zmień", "cambia", "değiştir", "수정", "sửa lại")
        yes.forEach { assertEquals(it, Answer.YES, OverlayVoiceTranslations.classifyAnswer(it)) }
        no.forEach { assertEquals(it, Answer.NO, OverlayVoiceTranslations.classifyAnswer(it)) }
        retry.forEach { assertEquals(it, Answer.RETRY, OverlayVoiceTranslations.classifyAnswer(it)) }
        listOf("Отмена.", "İptal", "취소", "hủy").forEach { assertTrue(it, OverlayVoiceTranslations.isCancelCommand(it)) }
    }
}
