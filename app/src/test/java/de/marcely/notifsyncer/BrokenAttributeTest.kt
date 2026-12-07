package de.marcely.notifsyncer

import de.marcely.notifsyncer.network.NetPacket
import de.marcely.notifsyncer.network.encodeLeavingOutBroken
import de.marcely.notifsyncer.network.notification.AppBranding
import de.marcely.notifsyncer.network.notification.NotificationPropValue
import de.marcely.notifsyncer.network.notification.NotificationProperty
import de.marcely.notifsyncer.network.notification.SerializedBundle
import de.marcely.notifsyncer.network.serializers.PlainRemoteInput
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** One bad attribute must not keep a notification from getting through. */
@Suppress("UNCHECKED_CAST")
class BrokenAttributeTest {

    private val broken = object : CharSequence {
        override val length = 1
        override fun get(index: Int) = 'x'
        override fun subSequence(startIndex: Int, endIndex: Int) = this
        override fun toString(): String = throw NoSuchMethodError("missing")
    }

    @Test
    fun badBundleEntryLeavesTheOthers() {
        val bundle = SerializedBundle()
        bundle.set("title", "Hello")
        bundle.set("bad", broken)
        bundle.set("lines", listOf("a", broken, "b"))
        assertEquals(2, bundle.size())
    }

    @Test
    fun attributeThatCannotBeEncodedIsLeftOut() {
        val props = listOf(NotificationProperty.PRIORITY(1), NotificationProperty.VISIBILITY(0))
            as List<NotificationPropValue<Any>>
        val packet = NetPacket.NotificationAbsolute("com.test", 1, AppBranding("com.test", "Test", null), "default", props)
        var sent: NetPacket.NotificationAbsolute? = null

        encodeLeavingOutBroken(packet) { candidate ->
            candidate as NetPacket.NotificationAbsolute
            if (candidate.props.any { it.type == NotificationProperty.PRIORITY }) throw NoSuchMethodError("missing")
            sent = candidate
            ByteArray(1)
        }

        assertEquals(listOf(NotificationProperty.VISIBILITY.id), sent!!.props.map { it.type.id })
    }

    @Test(expected = IllegalStateException::class)
    fun otherPacketsStillFail() {
        encodeLeavingOutBroken(NetPacket.Ping) { error("broken") }
    }

    @Test
    fun replyFieldSurvivesItsPlainFormat() {
        val input = PlainRemoteInput("key", "Reply", listOf("Yes", "No"), allowFreeFormInput = false)
        val read = PlainRemoteInput.fromBytes(input.toBytes())!!
        assertEquals(input.resultKey, read.resultKey)
        assertEquals(input.label, read.label)
        assertEquals(input.choices, read.choices)
        assertEquals(input.allowFreeFormInput, read.allowFreeFormInput)
        // A marshalled Parcel (here: a key length of 3) isn't mistaken for it.
        assertNull(PlainRemoteInput.fromBytes(byteArrayOf(3, 0, 0, 0, 107, 0)))
    }
}
