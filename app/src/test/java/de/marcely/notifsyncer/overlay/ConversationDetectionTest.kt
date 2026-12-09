package de.marcely.notifsyncer.overlay

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ConversationDetectionTest {

    @Test
    fun messageCategoryAloneIsNoConversation() {
        // A banking app's ad declaring itself a message.
        assertFalse(isConversationWithoutMessagingStyle("msg", hasReplyAction = false, isMessenger = false))
    }

    @Test
    fun messageCategoryNeedsReplyActionOrMessenger() {
        assertTrue(isConversationWithoutMessagingStyle("msg", hasReplyAction = true, isMessenger = false))
        assertTrue(isConversationWithoutMessagingStyle("msg", hasReplyAction = false, isMessenger = true))
    }

    @Test
    fun withoutMessageCategoryItTakesReplyActionAndMessenger() {
        assertTrue(isConversationWithoutMessagingStyle(null, hasReplyAction = true, isMessenger = true))
        assertFalse(isConversationWithoutMessagingStyle(null, hasReplyAction = true, isMessenger = false))
        assertFalse(isConversationWithoutMessagingStyle("social", hasReplyAction = false, isMessenger = true))
    }
}
