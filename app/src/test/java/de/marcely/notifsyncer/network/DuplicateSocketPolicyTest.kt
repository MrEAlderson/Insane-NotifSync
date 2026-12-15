package de.marcely.notifsyncer.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class DuplicateSocketPolicyTest {
    /** One socket between devices A and B, with the tie-break each side put into its handshake. */
    private data class Sock(val name: String, val openedByA: Boolean, val tieA: Long, val tieB: Long)

    /** Runs the pending-socket logic of one side over the sockets in the order they finished their handshake. */
    private fun survivor(ourId: String, peerId: String, weAreA: Boolean, arrivals: List<Sock>): Sock {
        var kept: Sock? = null
        for (s in arrivals) {
            val key = DuplicateSocketPolicy.socketKey(if (weAreA) s.tieA else s.tieB, if (weAreA) s.tieB else s.tieA)
            val current = kept
            if (current == null) {
                kept = s
                continue
            }
            val currentKey = DuplicateSocketPolicy.socketKey(
                if (weAreA) current.tieA else current.tieB, if (weAreA) current.tieB else current.tieA
            )
            val isIncoming = s.openedByA != weAreA
            if (DuplicateSocketPolicy.newSocketWins(ourId, peerId, currentKey, key, isIncoming)) kept = s
        }
        return kept!!
    }

    private fun <T> permutations(list: List<T>): List<List<T>> =
        if (list.size <= 1) listOf(list)
        else list.indices.flatMap { i -> permutations(list - list[i]).map { listOf(list[i]) + it } }

    private fun randomTie(r: Random) = generateSequence { r.nextLong() }.first { it != 0L }

    @Test
    fun keyIsTheSameOnBothEnds() {
        assertEquals(DuplicateSocketPolicy.socketKey(5, 9), DuplicateSocketPolicy.socketKey(9, 5))
        assertEquals(0L, DuplicateSocketPolicy.socketKey(0, 9))
        assertEquals(0L, DuplicateSocketPolicy.socketKey(5, 0))
    }

    @Test
    fun sameDirectionDuplicatesAgreeInAnyOrder() {
        val r = Random(42)
        repeat(200) {
            // A's direct probes reach B over three addresses at once (BlueStacks: 10.0.2.2/.3/.4).
            val socks = (1..3).map { Sock("s$it", openedByA = true, randomTie(r), randomTie(r)) }
            for (orderA in permutations(socks)) for (orderB in permutations(socks)) {
                assertEquals(survivor("aaa", "bbb", true, orderA), survivor("bbb", "aaa", false, orderB))
            }
        }
    }

    @Test
    fun mixedDirectionDuplicatesAgreeInAnyOrder() {
        val r = Random(7)
        repeat(100) {
            val socks = listOf(
                Sock("a1", true, randomTie(r), randomTie(r)),
                Sock("a2", true, randomTie(r), randomTie(r)),
                Sock("b1", false, randomTie(r), randomTie(r)),
                Sock("b2", false, randomTie(r), randomTie(r))
            )
            for (orderA in permutations(socks)) {
                val orderB = orderA.shuffled(r)
                assertEquals(survivor("zzz", "aaa", true, orderA), survivor("aaa", "zzz", false, orderB))
            }
        }
    }

    @Test
    fun olderPeerFallsBackToDeviceIdRule() {
        // B is older and sends no tie-break: opposite-direction duplicates still settle the old way.
        val fromA = Sock("fromA", true, 11, 0)
        val fromB = Sock("fromB", false, 22, 0)
        for (order in permutations(listOf(fromA, fromB))) {
            assertEquals(fromB, survivor("aaa", "bbb", true, order)) // higher ID "bbb" opened fromB
        }
        assertTrue(DuplicateSocketPolicy.newSocketWins("aaa", "bbb", 0, 0, newIsIncoming = true))
        assertFalse(DuplicateSocketPolicy.newSocketWins("aaa", "bbb", 0, 0, newIsIncoming = false))
    }

    @Test
    fun oldRuleAloneDisagreesOnSameDirectionDuplicates() {
        // The bug: the old rule keeps the first (or last) to arrive on both ends, so when the
        // sockets finish their handshakes in a different order on each end they disagree.
        val socks = (1..3).map { Sock("s$it", openedByA = true, 0, 0) }
        assertNotEquals(survivor("aaa", "bbb", true, socks), survivor("bbb", "aaa", false, socks.reversed()))
    }
}
