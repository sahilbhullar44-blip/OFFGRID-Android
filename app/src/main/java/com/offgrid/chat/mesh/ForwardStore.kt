package com.offgrid.chat.mesh

class StoredPacket(val packet: Packet, val receivedAt: Long)

/**
 * Packets this phone is carrying for the mesh (its own and other people's).
 * They are handed to every new neighbour so messages can travel with people
 * even when no end-to-end path exists. Entries expire after [ttlMs].
 */
class ForwardStore(
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val ttlMs: Long = 24L * 60 * 60 * 1000,
    private val maxEntries: Int = 500,
    private val ownTtlMs: Long = 3L * 24 * 60 * 60 * 1000,
) {
    /** Messages sent by this phone are kept longer and are the last to be dropped when the store is full. */
    @Volatile
    var ownId: ByteArray? = null

    private fun isOwn(p: Packet): Boolean = ownId?.let { p.sender.contentEquals(it) } == true

    private val map = LinkedHashMap<String, StoredPacket>()

    /** Called (outside the lock) after the contents changed, e.g. to persist them. */
    @Volatile
    var onChange: (() -> Unit)? = null

    fun put(packet: Packet) {
        val changed = synchronized(this) {
            purgeLocked()
            if (map.containsKey(packet.idHex)) {
                false
            } else {
                map[packet.idHex] = StoredPacket(packet, clock())
                while (map.size > maxEntries) {
                    // drop the oldest message of someone else first; our own pending messages stay
                    val others = map.entries.iterator()
                    var removed = false
                    while (others.hasNext()) {
                        if (!isOwn(others.next().value.packet)) {
                            others.remove()
                            removed = true
                            break
                        }
                    }
                    if (!removed) {
                        val it = map.entries.iterator()
                        it.next()
                        it.remove()
                    }
                }
                true
            }
        }
        if (changed) onChange?.invoke()
    }

    fun remove(idHex: String): Boolean {
        val removed = synchronized(this) { map.remove(idHex) != null }
        if (removed) onChange?.invoke()
        return removed
    }

    @Synchronized
    fun contains(idHex: String): Boolean = map.containsKey(idHex)

    @Synchronized
    fun snapshot(): List<StoredPacket> {
        purgeLocked()
        return map.values.toList()
    }

    @Synchronized
    fun load(entries: List<StoredPacket>) {
        map.clear()
        for (e in entries) map[e.packet.idHex] = e
        purgeLocked()
    }

    private fun purgeLocked() {
        val now = clock()
        val it = map.entries.iterator()
        while (it.hasNext()) {
            val e = it.next().value
            val limit = if (isOwn(e.packet)) ownTtlMs else ttlMs
            if (e.receivedAt < now - maxOf(limit, ttlMs)) it.remove()
        }
    }
}
