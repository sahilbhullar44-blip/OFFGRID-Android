package com.offgrid.chat.mesh

import com.offgrid.chat.util.Hex
import java.util.Random

/**
 * The mesh brain: deduplication, TTL, jittered relaying, rate limiting and
 * store-and-forward. It knows nothing about Bluetooth; the transport is
 * hidden behind [Host], so all of this is unit-testable on a laptop.
 */
class Router(
    private val myId: ByteArray,
    private val host: Host,
    val store: ForwardStore,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val random: Random = Random(),
) {
    interface Host {
        /** Peers with a working link right now. */
        fun peers(): Collection<String>

        fun sendTo(peer: String, data: ByteArray)

        fun postDelayed(delayMs: Long, block: () -> Unit)

        /** A DM addressed to this phone. Return true if it was accepted (decrypted); an ACK is then sent. */
        fun onDirectMessage(packet: Packet): Boolean

        fun onSos(packet: Packet)

        /** What we tell a new neighbour about ourselves (public key + name). */
        fun introPayload(): ByteArray

        /** A neighbour told us who it is. Link-local: never relayed or stored. */
        fun onIntro(peer: String, packet: Packet)

        /** An ACK addressed to this phone for one of our messages. */
        fun onAck(messageId: ByteArray)
    }

    private class Bucket(val capacity: Double, val refillPerMs: Double) {
        var tokens = capacity
        var last = -1L

        fun take(now: Long): Boolean {
            if (last >= 0) tokens = minOf(capacity, tokens + (now - last) * refillPerMs)
            last = now
            if (tokens >= 1.0) {
                tokens -= 1.0
                return true
            }
            return false
        }
    }

    // message id -> peers we already heard it from (so we do not echo it back to them)
    private val seen = object : LinkedHashMap<String, MutableSet<String>>(256, 0.75f, false) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, MutableSet<String>>?): Boolean =
            size > MAX_SEEN
    }
    private val buckets = HashMap<String, Bucket>()

    /** Send a packet to the phones in range right now only: not kept, not resent later. For short-lived signals. */
    @Synchronized
    fun peerCount(): Int = host.peers().size

    fun sendEphemeral(packet: Packet) {
        seen[packet.idHex] = HashSet()
        val data = packet.encode()
        for (peer in host.peers()) host.sendTo(peer, data)
    }

    /** Send a packet created by this phone. It is also kept for store-and-forward. */
    @Synchronized
    fun sendOwn(packet: Packet) {
        seen[packet.idHex] = HashSet()
        store.put(packet)
        val data = packet.encode()
        for (peer in host.peers()) host.sendTo(peer, data)
    }

    /** Raw frame from a neighbour. */
    @Synchronized
    fun onReceive(peer: String, raw: ByteArray) {
        val packet = Packet.decode(raw) ?: return
        if (!allow(peer, packet.type)) return
        if (packet.type == PacketType.HELLO) {
            handleHello(peer, packet)
            return
        }
        if (packet.type == PacketType.INTRO) {
            host.onIntro(peer, packet)
            return
        }
        val key = packet.idHex
        val heardFrom = seen[key]
        if (heardFrom != null) {
            heardFrom.add(peer)
            return
        }
        seen[key] = hashSetOf(peer)

        val forMe = packet.recipient.contentEquals(myId)
        when (packet.type) {
            PacketType.DM -> {
                if (forMe) {
                    if (host.onDirectMessage(packet)) {
                        sendAck(packet)
                    } else {
                        // Could not read it yet (for example the sender is not a contact yet).
                        // Forget it, so a later resend can still be accepted.
                        seen.remove(key)
                    }
                } else {
                    relay(packet)
                }
            }
            PacketType.SOS -> {
                host.onSos(packet)
                relay(packet)
            }
            PacketType.ACK -> {
                if (packet.payload.size == Packet.ID_SIZE) {
                    store.remove(Hex.encode(packet.payload))
                    if (forMe) host.onAck(packet.payload) else relay(packet)
                }
            }
            PacketType.HELLO, PacketType.INTRO -> Unit
        }
    }

    /** A new link came up: tell the neighbour what we are carrying so it can send what we lack. */
    @Synchronized
    fun onPeerConnected(peer: String) {
        val ids = store.snapshot().takeLast(MAX_HELLO_IDS).map { it.packet.id }
        val payload = ByteArray(ids.size * Packet.ID_SIZE)
        ids.forEachIndexed { i, id -> System.arraycopy(id, 0, payload, i * Packet.ID_SIZE, Packet.ID_SIZE) }
        val hello = Packet(PacketType.HELLO, 1, randomId(), myId, Packet.ZERO_ID, clock(), payload)
        host.sendTo(peer, hello.encode())
        val intro = Packet(PacketType.INTRO, 1, randomId(), myId, Packet.ZERO_ID, clock(), host.introPayload())
        host.sendTo(peer, intro.encode())
    }

    /** Tell every current neighbour what we carry, so they send us anything we are missing. */
    @Synchronized
    fun resyncAll() {
        for (peer in host.peers().toList()) onPeerConnected(peer)
    }

    @Synchronized
    fun onPeerDisconnected(peer: String) {
        buckets.remove("$peer#msg")
        buckets.remove("$peer#sos")
    }

    private fun handleHello(peer: String, hello: Packet) {
        val theirs = HashSet<String>()
        var offset = 0
        while (offset + Packet.ID_SIZE <= hello.payload.size) {
            theirs.add(Hex.encode(hello.payload.copyOfRange(offset, offset + Packet.ID_SIZE)))
            offset += Packet.ID_SIZE
        }
        val missing = store.snapshot()
            .filter { it.packet.idHex !in theirs }
            .takeLast(MAX_SYNC_SEND)
        missing.forEachIndexed { i, stored ->
            host.postDelayed(i * SYNC_SPACING_MS) { host.sendTo(peer, stored.packet.encode()) }
        }
    }

    private fun relay(packet: Packet) {
        if (packet.ttl <= 1) return
        val next = packet.withTtl(packet.ttl - 1)
        store.put(next)
        val delay = JITTER_MIN_MS + random.nextInt(JITTER_RANGE_MS)
        host.postDelayed(delay.toLong()) { forward(next) }
    }

    private fun forward(packet: Packet) {
        val data = packet.encode()
        val targets = synchronized(this) {
            val heard = seen[packet.idHex] ?: emptySet<String>()
            host.peers().filter { it !in heard }
        }
        for (peer in targets) host.sendTo(peer, data)
    }

    private fun sendAck(original: Packet) {
        val ack = Packet(
            PacketType.ACK, ACK_TTL, randomId(), myId, original.sender, clock(), original.id,
        )
        seen[ack.idHex] = HashSet()
        store.put(ack)
        val data = ack.encode()
        for (peer in host.peers()) host.sendTo(peer, data)
    }

    private fun allow(peer: String, type: PacketType): Boolean {
        val sos = type == PacketType.SOS
        val key = peer + if (sos) "#sos" else "#msg"
        val bucket = buckets.getOrPut(key) {
            if (sos) Bucket(10.0, 0.2 / 1000.0) else Bucket(40.0, 0.5 / 1000.0)
        }
        return bucket.take(clock())
    }

    private fun randomId(): ByteArray = ByteArray(Packet.ID_SIZE).also { random.nextBytes(it) }

    companion object {
        const val MAX_SEEN = 4096
        const val MAX_HELLO_IDS = 40
        const val MAX_SYNC_SEND = 25
        const val SYNC_SPACING_MS = 60L
        const val JITTER_MIN_MS = 20
        const val JITTER_RANGE_MS = 130
        const val ACK_TTL = 7
    }
}
