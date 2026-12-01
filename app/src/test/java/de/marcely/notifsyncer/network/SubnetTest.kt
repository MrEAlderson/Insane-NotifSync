package de.marcely.notifsyncer.network

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SubnetTest {
    private fun ip(a: Int, b: Int, c: Int, d: Int) = (a shl 24) or (b shl 16) or (c shl 8) or d

    @Test
    fun hotspotClientSeesGatewayButNotTheHostsWifiAddress() {
        val client = ip(192, 168, 43, 57)
        assertTrue(NsdManagerHelper.isSameSubnet(client, ip(192, 168, 43, 1), 24))
        assertFalse(NsdManagerHelper.isSameSubnet(client, ip(192, 168, 178, 20), 24))
    }

    @Test
    fun respectsPrefixLength() {
        assertTrue(NsdManagerHelper.isSameSubnet(ip(10, 1, 2, 3), ip(10, 1, 200, 3), 16))
        assertFalse(NsdManagerHelper.isSameSubnet(ip(10, 1, 2, 3), ip(10, 1, 2, 4), 32))
        assertTrue(NsdManagerHelper.isSameSubnet(ip(10, 1, 2, 3), ip(10, 1, 2, 3), 32))
        assertFalse(NsdManagerHelper.isSameSubnet(ip(10, 1, 2, 3), ip(10, 1, 2, 3), 0))
    }
}
