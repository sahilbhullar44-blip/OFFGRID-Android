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

        /** Catching a neighbour up on old mail: it waits whenever something new needs the link. */
        fun sendBacklog(peer: String, data: ByteArray) = sendTo(peer, data)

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

        /** A short proof that we really read [original]: a MAC made with the key only we and its sender share. */
        fun ackProof(original: Packet): ByteArray? = null

        /** Is this ACK really from the person we sent the message to? Nobody else can make the proof. */
        fun verifyAck(messageId: ByteArray, from: ByteArray, tag: ByteArray?): Boolean = true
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
    // messages known to have arrived -> the confirmation, to show a phone that still carries one of them
    private val delivered = object : LinkedHashMap<String, ByteArray>(256, 0.75f, false) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ByteArray>?): Boolean = size > MAX_DELIVERED
    }
    // link -> who is on the other end (from its INTRO), so a message can be handed straight to its receiver
    private val peerIds = HashMap<String, ByteArray>()
    // link -> ids we already told that neighbour we hold
    private val announced = HashMap<String, MutableSet<String>>()
    private val buckets = HashMap<String, Bucket>()
    private val counts = LinkedHashMap<String, Int>()
    private var lastSummary = 0L
    private val lastDropLog = HashMap<String, Long>()
    private val syncSent = object : LinkedHashMap<String, Long>(256, 0.75f, false) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Long>?): Boolean = size > MAX_SEEN
    }

    /** Send a packet to the phones in range right now only: not kept, not resent later. For short-lived signals. */
    fun peerCount(): Int = host.peers().size

    @Synchronized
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
        // the receiver is in range: hand it straight to them. If no confirmation comes, the retry goes to everyone.
        val direct = if (packet.type == PacketType.DM) peersOf(packet.recipient) else emptyList()
        val targets = if (direct.isNotEmpty()) direct else host.peers().toList()
        com.offgrid.chat.data.FileLog.add("msg", packet.idHex, "sent ${packet.type} to ${targets.size} phone(s) now${if (direct.isNotEmpty()) " (the receiver is in range, sent straight to them)" else ""}, kept to resend when someone comes near (${store.snapshot().size} kept)")
        for (peer in targets) host.sendTo(peer, data)
    }

    private fun peersOf(id: ByteArray): List<String> = host.peers().filter { peerIds[it]?.contentEquals(id) == true }

    /** Raw frame from a neighbour. */
    @Synchronized
    fun onReceive(peer: String, raw: ByteArray) {
        val packet = Packet.decode(raw)
        if (packet == null) {
            com.offgrid.chat.data.FileLog.add("msg", null, "got an unreadable frame (${raw.size} bytes) from ${peer.takeLast(5)}")
            return
        }
        // A copy of something we already have costs almost nothing, so it does not use up the neighbour's allowance:
        // in a crowd most frames are such copies, and they used to push real messages over the limit.
        val copy = packet.type != PacketType.HELLO && packet.type != PacketType.INTRO && packet.type != PacketType.HAVE &&
            seen.containsKey(packet.idHex)
        if (!copy && !allow(peer, packet.type)) {
            val now = clock()
            if (now - (lastDropLog[peer] ?: 0L) > 10_000L) {
                lastDropLog[peer] = now
                com.offgrid.chat.data.FileLog.add("msg", packet.idHex, "DROPPED ${packet.type} from ${peer.takeLast(5)}: too many packets too fast (rate limit)")
            }
            return
        }
        if (packet.type == PacketType.HELLO) {
            handleHello(peer, packet)
            return
        }
        if (packet.type == PacketType.HAVE) {
            handleHave(peer, packet)
            return
        }
        if (packet.type == PacketType.INTRO) {
            if (!packet.sender.contentEquals(myId)) peerIds[peer] = packet.sender
            host.onIntro(peer, packet)
            pushForRecipient(peer)
            return
        }
        val key = packet.idHex
        // a late copy of something that already arrived: do not carry it again, tell that phone instead
        if (packet.type == PacketType.DM && !packet.recipient.contentEquals(myId) && delivered.containsKey(key)) {
            seen.getOrPut(key) { HashSet() }.add(peer)
            tellDelivered(peer, key)
            return
        }
        var heardFrom = seen[key]
        if (heardFrom == null && store.contains(key)) {
            // Kept from before an app restart: we already have it, so it is not new.
            heardFrom = HashSet()
            seen[key] = heardFrom
        }
        if (heardFrom != null) {
            heardFrom.add(peer)
            count("duplicates ignored")
            if (packet.type == PacketType.DM && packet.recipient.contentEquals(myId)) reAck(peer, packet)
            return
        }
        seen[key] = hashSetOf(peer)

        val forMe = packet.recipient.contentEquals(myId)
        when (packet.type) {
            PacketType.DM -> {
                if (forMe) {
                    val read = host.onDirectMessage(packet)
                    // ttl 1 is a passing note (typing, seen, story offer): nobody keeps it, so nothing to confirm
                    val kept = packet.ttl > 1
                    if (kept) com.offgrid.chat.data.FileLog.add("msg", key, "received a message for me from ${peer.takeLast(5)}, read=$read, ttl ${packet.ttl}")
                    if (read) {
                        if (kept) sendAck(packet)
                    } else {
                        // Could not read it yet (for example the sender is not a contact yet).
                        // Forget it, so a later resend can still be accepted.
                        seen.remove(key)
                    }
                } else {
                    count("messages relayed for others")
                    relay(packet)
                }
            }
            PacketType.SOS -> {
                host.onSos(packet)
                relay(packet)
            }
            PacketType.ACK -> {
                val size = packet.payload.size
                if (size == Packet.ID_SIZE || size == Packet.ID_SIZE + ACK_TAG_SIZE) {
                    val id = packet.payload.copyOfRange(0, Packet.ID_SIZE)
                    val idHex = Hex.encode(id)
                    if (forMe) {
                        val tag = if (size > Packet.ID_SIZE) packet.payload.copyOfRange(Packet.ID_SIZE, size) else null
                        if (host.verifyAck(id, packet.sender, tag)) {
                            store.remove(idHex)
                            delivered[idHex] = raw
                            com.offgrid.chat.data.FileLog.add("msg", idHex, "delivery confirmation (ack) for me")
                            host.onAck(id)
                        } else {
                            // Not proven by the receiver: it could be forged, so our copy stays and keeps being retried.
                            com.offgrid.chat.data.FileLog.add("msg", idHex, "ignored a delivery confirmation that could not be verified: from phone ${Hex.encode(packet.sender).take(6)}, ${if (tag == null) "it carries no proof" else "proof could not be checked"}, came through ${peer.takeLast(5)}")
                        }
                    } else {
                        // relays cannot check it (only the two people share the key); they drop their copy and pass it on
                        store.remove(idHex)
                        delivered[idHex] = raw
                        count("acks passed on")
                        relay(packet)
                    }
                }
            }
            PacketType.HELLO, PacketType.INTRO, PacketType.HAVE -> Unit
        }
    }

    /** A new link came up: tell the neighbour what we are carrying so it can send what we lack. */
    @Synchronized
    fun onPeerConnected(peer: String) {
        sendHave(peer)
        val ids = store.snapshot().takeLast(MAX_HELLO_IDS).map { it.packet.id }
        val payload = ByteArray(ids.size * Packet.ID_SIZE)
        ids.forEachIndexed { i, id -> System.arraycopy(id, 0, payload, i * Packet.ID_SIZE, Packet.ID_SIZE) }
        val hello = Packet(PacketType.HELLO, 1, randomId(), myId, Packet.ZERO_ID, clock(), payload)
        host.sendTo(peer, hello.encode())
        val intro = Packet(PacketType.INTRO, 1, randomId(), myId, Packet.ZERO_ID, clock(), host.introPayload())
        host.sendTo(peer, intro.encode())
    }

    /** Everything we hold that this neighbour has not been told about yet, in small packets. */
    private fun sendHave(peer: String) {
        val told = announced.getOrPut(peer) { HashSet() }
        val fresh = store.snapshot().filter { it.packet.idHex !in told }
        fresh.chunked(MAX_HELLO_IDS).forEach { part ->
            val payload = ByteArray(part.size * Packet.ID_SIZE)
            part.forEachIndexed { i, s -> System.arraycopy(s.packet.id, 0, payload, i * Packet.ID_SIZE, Packet.ID_SIZE) }
            host.sendTo(peer, Packet(PacketType.HAVE, 1, randomId(), myId, Packet.ZERO_ID, clock(), payload).encode())
            part.forEach { told.add(it.packet.idHex) }
        }
    }

    private fun handleHave(peer: String, have: Packet) {
        var offset = 0
        while (offset + Packet.ID_SIZE <= have.payload.size) {
            val id = Hex.encode(have.payload.copyOfRange(offset, offset + Packet.ID_SIZE))
            offset += Packet.ID_SIZE
            if (seen[id] != null || store.contains(id)) seen.getOrPut(id) { HashSet() }.add(peer)
        }
        tellDeliveredAmong(peer, have.payload)
    }

    /** The neighbour listed what it carries: answer for those that have already arrived. */
    private fun tellDeliveredAmong(peer: String, ids: ByteArray) {
        var offset = 0
        var told = 0
        while (offset + Packet.ID_SIZE <= ids.size && told < MAX_SYNC_SEND) {
            val id = Hex.encode(ids.copyOfRange(offset, offset + Packet.ID_SIZE))
            offset += Packet.ID_SIZE
            if (delivered.containsKey(id) && tellDelivered(peer, id)) told++
        }
    }

    private fun tellDelivered(peer: String, id: String): Boolean {
        val ack = delivered[id] ?: return false
        val now = clock()
        val k = "done|$peer|$id"
        val last = syncSent[k]
        if (last != null && now - last < SYNC_RESEND_MS) return false
        syncSent[k] = now
        host.sendBacklog(peer, ack)
        return true
    }

    /** Tell every current neighbour what we carry, so they send us anything we are missing. */
    @Synchronized
    fun resyncAll() {
        for (peer in host.peers().toList()) onPeerConnected(peer)
    }

    @Synchronized
    fun onPeerDisconnected(peer: String) {
        peerIds.remove(peer)
        buckets.remove("$peer#msg")
        buckets.remove("$peer#have")
        announced.remove(peer)
        buckets.remove("$peer#sos")
    }

    private fun handleHello(peer: String, hello: Packet) {
        com.offgrid.chat.data.FileLog.add("ble", null, "hello from ${peer.takeLast(5)}, they carry ${hello.payload.size / Packet.ID_SIZE} message(s), I carry ${store.snapshot().size}")
        val theirs = HashSet<String>()
        var offset = 0
        while (offset + Packet.ID_SIZE <= hello.payload.size) {
            theirs.add(Hex.encode(hello.payload.copyOfRange(offset, offset + Packet.ID_SIZE)))
            offset += Packet.ID_SIZE
        }
        // A hello only lists the newest few messages, so older ones always look "missing". What that phone listed,
        // or gave us itself, it already has: never send it back. Anything else is sent at most once per few minutes.
        theirs.forEach { seen[it]?.add(peer) }
        tellDeliveredAmong(peer, hello.payload)
        val now = clock()
        var skipped = 0
        var theyHave = 0
        // messages addressed to this very phone go first, always, whatever was sent before
        val first = pendingForRecipient(peer, now, theirs)
        val firstIds = first.map { it.packet.idHex }.toHashSet()
        val candidates = store.snapshot()
            .filter { it.packet.idHex !in firstIds }
            .filter {
                val has = it.packet.idHex in theirs || seen[it.packet.idHex]?.contains(peer) == true
                if (has) theyHave++
                !has
            }
            .filter {
                val last = syncSent[peer + "|" + it.packet.idHex]
                // our own undelivered messages are retried every minute, other people's every few minutes
                val wait = if (it.packet.sender.contentEquals(myId)) SYNC_RESEND_OWN_MS else SYNC_RESEND_MS
                val recent = last != null && now - last < wait
                if (recent) skipped++
                !recent
            }
        // newest pending messages first in line, SOS always on top
        val rest = (candidates.filter { it.packet.type != PacketType.SOS } + candidates.filter { it.packet.type == PacketType.SOS })
            .takeLast(MAX_SYNC_SEND)
            .sortedByDescending { it.packet.type == PacketType.SOS }
        rest.forEach { syncSent[peer + "|" + it.packet.idHex] = now }
        com.offgrid.chat.data.FileLog.add("ble", null, "sync with ${peer.takeLast(5)}: sending ${first.size + rest.size} (${first.size} for this phone itself), they already have $theyHave, skipped $skipped sent recently")
        // mail for this very phone keeps its place ahead of newer messages; other people's mail waits its turn
        (first + rest).forEachIndexed { i, stored ->
            host.postDelayed(i * SYNC_SPACING_MS) {
                if (i < first.size) host.sendTo(peer, stored.packet.encode()) else host.sendBacklog(peer, stored.packet.encode())
            }
        }
    }

    /** Waiting messages whose receiver is exactly this phone. They bypass the usual limits. */
    private fun pendingForRecipient(peer: String, now: Long, theirs: Set<String> = emptySet()): List<StoredPacket> {
        val peerId = peerIds[peer] ?: return emptyList()
        val list = store.snapshot()
            .filter { it.packet.type == PacketType.DM && it.packet.recipient.contentEquals(peerId) }
            .filter { it.packet.idHex !in theirs && seen[it.packet.idHex]?.contains(peer) != true }
            .filter {
                val last = syncSent["push|$peer|${it.packet.idHex}"]
                last == null || now - last >= PUSH_DEBOUNCE_MS
            }
            .take(MAX_PUSH)
        list.forEach { syncSent["push|$peer|${it.packet.idHex}"] = now }
        return list
    }

    /** A phone just told us who it is: if we carry mail for it, give it that right away. */
    private fun pushForRecipient(peer: String) {
        val list = pendingForRecipient(peer, clock())
        if (list.isEmpty()) return
        com.offgrid.chat.data.FileLog.add("msg", null, "${list.size} message(s) waiting for ${peer.takeLast(5)} itself, sending them first")
        list.forEachIndexed { i, stored ->
            host.postDelayed(i * SYNC_SPACING_MS) { host.sendTo(peer, stored.packet.encode()) }
        }
    }

    private fun relay(packet: Packet) {
        if (packet.ttl <= 1) return
        val next = packet.withTtl(packet.ttl - 1)
        // Delivery confirmations are passed on once, not kept: a kept ACK only clutters every later sync.
        if (packet.type != PacketType.ACK) store.put(next)
        // In a crowd wait longer and more randomly: copies from other phones arrive first, and whoever we heard it
        // from is then left out. This calms a flood without limiting how far or to how many a message goes.
        val delay = JITTER_MIN_MS + random.nextInt(JITTER_RANGE_MS + CROWD_JITTER_MS * host.peers().size)
        host.postDelayed(delay.toLong()) { forward(next) }
    }

    private fun forward(packet: Packet) {
        val data = packet.encode()
        val targets = synchronized(this) {
            if (packet.type != PacketType.ACK && !store.contains(packet.idHex)) {
                // confirmed as delivered while we were waiting to pass it on
                count("relays cancelled, already delivered")
                return
            }
            val heard = seen[packet.idHex] ?: emptySet<String>()
            var list = host.peers().filter { it !in heard }
            if (packet.type == PacketType.DM) {
                val direct = list.filter { peerIds[it]?.contentEquals(packet.recipient) == true }
                // the receiver is right here: give it to them only
                if (direct.isNotEmpty()) list = direct
            }
            list
        }
        for (peer in targets) host.sendTo(peer, data)
    }

    private fun ackPayload(original: Packet): ByteArray = host.ackProof(original)?.let { original.id + it } ?: original.id

    private fun sendAck(original: Packet) {
        val ack = Packet(
            PacketType.ACK, ACK_TTL, randomId(), myId, original.sender, clock(), ackPayload(original),
        )
        seen[ack.idHex] = HashSet()
        val data = ack.encode()
        for (peer in host.peers()) host.sendTo(peer, data)
    }

    /** The same message reached us again: its ACK may have been lost on the way, so confirm again to that phone. */
    private fun reAck(peer: String, original: Packet) {
        val now = clock()
        val k = "ack|$peer|${original.idHex}"
        val last = syncSent[k]
        if (last != null && now - last < ACK_RESEND_MS) return
        syncSent[k] = now
        val ack = Packet(PacketType.ACK, ACK_TTL, randomId(), myId, original.sender, now, ackPayload(original))
        seen[ack.idHex] = HashSet()
        host.sendBacklog(peer, ack.encode())
    }

    /** Busy traffic is logged as a short summary every few seconds instead of one line per packet. */
    private fun count(what: String) {
        val now = clock()
        if (lastSummary == 0L) lastSummary = now
        counts[what] = (counts[what] ?: 0) + 1
        if (now - lastSummary >= SUMMARY_MS) {
            com.offgrid.chat.data.FileLog.add("msg", null, "last ${(now - lastSummary) / 1000}s: " +
                counts.entries.joinToString(", ") { "${it.value} ${it.key}" })
            counts.clear()
            lastSummary = now
        }
    }

    private fun allow(peer: String, type: PacketType): Boolean {
        val sos = type == PacketType.SOS
        val have = type == PacketType.HAVE
        val key = peer + if (sos) "#sos" else if (have) "#have" else "#msg"
        val bucket = buckets.getOrPut(key) {
            if (sos) Bucket(10.0, 0.2 / 1000.0) else if (have) Bucket(80.0, 2.0 / 1000.0) else Bucket(MSG_BURST, MSG_PER_SECOND / 1000.0)
        }
        return bucket.take(clock())
    }

    private fun randomId(): ByteArray = ByteArray(Packet.ID_SIZE).also { random.nextBytes(it) }

    companion object {
        const val MAX_SEEN = 20_000 // long memory, so a message cannot go round in circles
        const val MAX_HELLO_IDS = 40
        const val MAX_SYNC_SEND = 25
        const val SYNC_RESEND_MS = 5 * 60_000L
        const val SYNC_RESEND_OWN_MS = 60_000L
        const val SYNC_SPACING_MS = 60L
        const val ACK_RESEND_MS = 30_000L
        const val SUMMARY_MS = 10_000L
        const val JITTER_MIN_MS = 20
        const val JITTER_RANGE_MS = 130
        const val ACK_TTL = 255
        const val ACK_TAG_SIZE = 8
        const val CROWD_JITTER_MS = 40
        const val MAX_PUSH = 25
        const val MAX_DELIVERED = 5_000
        const val PUSH_DEBOUNCE_MS = 10_000L
        // Only a guard against a phone gone wild: one neighbour can be passing on the mail of a whole crowd.
        const val MSG_BURST = 300.0
        const val MSG_PER_SECOND = 10.0
    }
}
