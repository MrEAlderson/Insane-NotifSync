package de.marcely.notifsyncer.network

/**
 * Decides which of two not-yet-verified sockets to the same peer survives. Both ends must pick
 * the same one, whatever order the sockets reach them in, or each keeps a socket the other has
 * closed and both wait for data until the liveness timeout, over and over.
 *
 * Each side puts a random [NetPacket.Handshake.socketTieBreak] into the handshake of every
 * socket. Both ends of a socket know both values, so `ours xor theirs` is the same number on
 * both: the socket with the larger key wins. That holds for any number of duplicates in either
 * direction (the connector's direct probes can reach one peer over several addresses at once).
 *
 * Peers of older versions send no value (0). Then the old rule applies, which only settles
 * duplicates in opposite directions: the socket the higher device ID opened wins.
 */
object DuplicateSocketPolicy {
    /** The key of one socket, the same on both of its ends; 0 if either side sent no value. */
    fun socketKey(ourTieBreak: Long, peerTieBreak: Long): Long =
        if (ourTieBreak == 0L || peerTieBreak == 0L) 0L else ourTieBreak xor peerTieBreak

    /**
     * Whether the newly arrived socket replaces the pending one.
     *
     * @param pendingKey [socketKey] of the socket currently held for the peer
     * @param newKey [socketKey] of the socket that just finished its handshake
     * @param newIsIncoming whether the new socket was accepted (rather than opened) by us
     */
    fun newSocketWins(
        ourDeviceId: String,
        peerDeviceId: String,
        pendingKey: Long,
        newKey: Long,
        newIsIncoming: Boolean
    ): Boolean {
        if (pendingKey != 0L && newKey != 0L && pendingKey != newKey) {
            return java.lang.Long.compareUnsigned(newKey, pendingKey) > 0
        }
        val winnerIsIncoming = peerDeviceId > ourDeviceId
        return newIsIncoming == winnerIsIncoming
    }
}
