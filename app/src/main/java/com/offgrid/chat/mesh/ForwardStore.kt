package com.offgrid.chat.mesh

class StoredPacket(val packet: Packet, val receivedAt: Long)

/**
 * Packets this phone is carrying for the mesh (its own and other people's).
 * They are handed to every new neighbour so messages can travel with people
 * even when no end-to-end path exists. Entries expire after [ttlMs].
 */
class ForwardStore(
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val ttlMs: Long = 3L * 24 * 60 * 60 * 1000,
    private val maxEntries: Int = 2000,
) {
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
                    // only when the store is completely full: the oldest goes, nobody's message is favoured
                    val it = map.entries.iterator()
                    it.next()
                    it.remove()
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
        val cutoff = clock() - ttlMs
        val it = map.entries.iterator()
        while (it.hasNext()) {
            if (it.next().value.receivedAt < cutoff) it.remove()
        }
    }
}
