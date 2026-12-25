package com.offgrid.chat

import com.offgrid.chat.mesh.ForwardStore
import com.offgrid.chat.mesh.Packet
import com.offgrid.chat.mesh.PacketType
import com.offgrid.chat.mesh.Router
import com.offgrid.chat.util.Hex
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.util.Random

class RouterTest {
    private class FakeHost : Router.Host {
        val peerList = mutableListOf<String>()
        val sent = mutableListOf<Pair<String, Packet>>()
        val tasks = ArrayDeque<() -> Unit>()
        val delivered = mutableListOf<Packet>()
        val sos = mutableListOf<Packet>()
        val acks = mutableListOf<String>()
        val intros = mutableListOf<Pair<String, Packet>>()
        var accept = true
        var proofOk = true

        override fun verifyAck(messageId: ByteArray, from: ByteArray, tag: ByteArray?): Boolean = proofOk

        override fun peers(): Collection<String> = peerList
        override fun sendTo(peer: String, data: ByteArray) {
            sent.add(peer to Packet.decode(data)!!)
        }
        override fun postDelayed(delayMs: Long, block: () -> Unit) {
            tasks.addLast(block)
        }
        override fun onDirectMessage(packet: Packet): Boolean {
            delivered.add(packet)
            return accept
        }
        override fun onSos(packet: Packet) {
            sos.add(packet)
        }
        override fun introPayload(): ByteArray = byteArrayOf(9, 9, 9)
        override fun onIntro(peer: String, packet: Packet) {
            intros.add(peer to packet)
        }
        override fun onAck(messageId: ByteArray) {
            acks.add(Hex.encode(messageId))
        }

        fun flush() {
            while (tasks.isNotEmpty()) tasks.removeFirst().invoke()
        }

        fun sentTo(peer: String, type: PacketType) = sent.filter { it.first == peer && it.second.type == type }
    }

    private val me = ByteArray(8) { 1 }
    private val alice = ByteArray(8) { 2 }
    private val bob = ByteArray(8) { 3 }
    private var now = 1_000_000L
    private var counter = 0L
    private val host = FakeHost()
    private val router = Router(me, host, ForwardStore({ now }), { now }, Random(1))

    private fun newId(): ByteArray = ByteBuffer.allocate(8).putLong(++counter).array()

    private fun packet(type: PacketType, ttl: Int, from: ByteArray, to: ByteArray, payload: ByteArray = ByteArray(4)) =
        Packet(type, ttl, newId(), from, to, now, payload)

    @Test
    fun deliversDirectMessageAndAcks() {
        host.peerList.addAll(listOf("p1", "p2"))
        val dm = packet(PacketType.DM, 7, alice, me)
        router.onReceive("p1", dm.encode())
        host.flush()
        assertEquals(1, host.delivered.size)
        // not relayed onward, but acknowledged to everyone we are linked to
        assertTrue(host.sent.none { it.second.type == PacketType.DM })
        val ack = host.sentTo("p1", PacketType.ACK).single().second
        assertEquals(Hex.encode(dm.id), Hex.encode(ack.payload))
        assertEquals(Hex.encode(alice), Hex.encode(ack.recipient))
    }

    @Test
    fun noAckWhenMessageCouldNotBeDecrypted() {
        host.accept = false
        host.peerList.add("p1")
        router.onReceive("p1", packet(PacketType.DM, 7, alice, me).encode())
        host.flush()
        assertTrue(host.sent.isEmpty())
    }

    @Test
    fun messageWeCouldNotReadCanBeAcceptedWhenResentLater() {
        host.accept = false
        host.peerList.add("p1")
        val dm = packet(PacketType.DM, 7, alice, me)
        router.onReceive("p1", dm.encode())
        assertEquals(1, host.delivered.size)
        // the sender becomes a contact, then the same packet arrives again
        host.accept = true
        router.onReceive("p1", dm.encode())
        host.flush()
        assertEquals(2, host.delivered.size)
        assertEquals(1, host.sentTo("p1", PacketType.ACK).size)
        // once accepted, further copies are duplicates
        router.onReceive("p1", dm.encode())
        assertEquals(2, host.delivered.size)
    }

    @Test
    fun newLinkGetsOurIntro() {
        host.peerList.add("p1")
        router.onPeerConnected("p1")
        val intro = host.sentTo("p1", PacketType.INTRO).single().second
        assertEquals(listOf<Byte>(9, 9, 9), intro.payload.toList())
        assertEquals(Hex.encode(me), Hex.encode(intro.sender))
        assertEquals(1, intro.ttl)
    }

    @Test
    fun introFromNeighbourGoesToHostAndIsNeverRelayed() {
        host.peerList.addAll(listOf("p1", "p2"))
        val intro = packet(PacketType.INTRO, 1, alice, Packet.ZERO_ID, ByteArray(5))
        router.onReceive("p1", intro.encode())
        router.onReceive("p1", intro.encode()) // not deduplicated: a repeat refreshes the neighbour list
        host.flush()
        assertEquals(2, host.intros.size)
        assertEquals("p1", host.intros.first().first)
        assertTrue(host.sent.isEmpty())
        assertTrue(router.store.snapshot().isEmpty())
    }

    @Test
    fun resyncAllSendsHelloToEveryNeighbour() {
        host.peerList.addAll(listOf("p1", "p2"))
        router.resyncAll()
        assertEquals(1, host.sentTo("p1", PacketType.HELLO).size)
        assertEquals(1, host.sentTo("p2", PacketType.HELLO).size)
    }

    @Test
    fun busyNeighbourAndRepeatsDoNotGetRealMessagesDropped() {
        host.peerList.addAll(listOf("a", "b"))
        val first = packet(PacketType.DM, 7, alice, me).encode()
        router.onReceive("a", first)
        repeat(1_000) { router.onReceive("a", first) }
        repeat(250) { router.onReceive("a", packet(PacketType.DM, 7, alice, me).encode()) }
        assertEquals(251, host.delivered.size)
    }

    @Test
    fun aPhoneStillCarryingADeliveredMessageIsTold() {
        host.peerList.addAll(listOf("a", "b", "c"))
        val message = packet(PacketType.DM, 7, alice, bob)
        router.onReceive("a", message.encode())
        router.onReceive("b", packet(PacketType.ACK, 7, bob, alice, message.id).encode())
        host.flush()
        host.sent.clear()
        // "c" missed the confirmation and lists the message as one it carries
        router.onReceive("c", Packet(PacketType.HAVE, 1, newId(), alice, Packet.ZERO_ID, now, message.id).encode())
        assertEquals(1, host.sentTo("c", PacketType.ACK).size)
        // and if it sends the message itself, it is not taken on again
        host.sent.clear()
        now += Router.SYNC_RESEND_MS + 1
        router.onReceive("c", message.encode())
        host.flush()
        assertEquals(1, host.sentTo("c", PacketType.ACK).size)
        assertEquals(0, host.sent.count { it.second.type == PacketType.DM })
        assertTrue(!router.store.contains(message.idHex))
    }

    @Test
    fun duplicatesAreDropped() {
        host.peerList.add("p1")
        val raw = packet(PacketType.DM, 7, alice, me).encode()
        router.onReceive("p1", raw)
        router.onReceive("p1", raw)
        assertEquals(1, host.delivered.size)
    }

    @Test
    fun relaysWithLowerTtlAndSkipsTheSender() {
        host.peerList.addAll(listOf("p1", "p2", "p3"))
        val dm = packet(PacketType.DM, 5, alice, bob)
        router.onReceive("p1", dm.encode())
        router.onReceive("p3", dm.encode()) // p3 already has it
        host.flush()
        val relayed = host.sent.filter { it.second.type == PacketType.DM }
        assertEquals(listOf("p2"), relayed.map { it.first })
        assertEquals(4, relayed.single().second.ttl)
    }

    @Test
    fun doesNotRelayWhenTtlIsExhausted() {
        host.peerList.addAll(listOf("p1", "p2"))
        router.onReceive("p1", packet(PacketType.DM, 1, alice, bob).encode())
        host.flush()
        assertTrue(host.sent.isEmpty())
        assertTrue(router.store.snapshot().isEmpty())
    }

    @Test
    fun sosIsShownAndRelayed() {
        host.peerList.addAll(listOf("p1", "p2"))
        router.onReceive("p1", packet(PacketType.SOS, 6, alice, Packet.ZERO_ID, byteArrayOf(0, 'S'.code.toByte())).encode())
        host.flush()
        assertEquals(1, host.sos.size)
        assertEquals(1, host.sentTo("p2", PacketType.SOS).size)
    }

    @Test
    fun newNeighbourGetsWhatItIsMissing() {
        host.peerList.add("p1")
        val dm = packet(PacketType.DM, 5, alice, bob)
        router.onReceive("p1", dm.encode())
        host.flush()
        host.sent.clear()

        // a new phone connects and says it carries nothing
        host.peerList.add("p9")
        router.onPeerConnected("p9")
        val ourHello = host.sentTo("p9", PacketType.HELLO).single().second
        assertEquals(8, ourHello.payload.size) // we advertise the one packet we carry
        router.onReceive("p9", packet(PacketType.HELLO, 1, bob, Packet.ZERO_ID, ByteArray(0)).encode())
        host.flush()
        val synced = host.sentTo("p9", PacketType.DM)
        assertEquals(1, synced.size)
        assertEquals(dm.idHex, synced.single().second.idHex)
    }

    @Test
    fun neighbourThatAlreadyHasItIsNotSentAgain() {
        host.peerList.add("p1")
        val dm = packet(PacketType.DM, 5, alice, bob)
        router.onReceive("p1", dm.encode())
        host.flush()
        host.sent.clear()
        host.peerList.add("p9")
        router.onReceive("p9", packet(PacketType.HELLO, 1, bob, Packet.ZERO_ID, dm.id).encode())
        host.flush()
        assertTrue(host.sentTo("p9", PacketType.DM).isEmpty())
    }

    @Test
    fun ackForUsReachesTheHostAndClearsTheStore() {
        host.peerList.add("p1")
        val mine = packet(PacketType.DM, 7, me, alice)
        router.sendOwn(mine)
        assertTrue(router.store.contains(mine.idHex))
        val ack = packet(PacketType.ACK, 7, alice, me, mine.id)
        router.onReceive("p1", ack.encode())
        assertEquals(listOf(mine.idHex), host.acks)
        assertFalse(router.store.contains(mine.idHex))
    }

    @Test
    fun ackForSomeoneElseClearsOurCopyAndIsRelayed() {
        host.peerList.addAll(listOf("p1", "p2"))
        val dm = packet(PacketType.DM, 5, alice, bob)
        router.onReceive("p1", dm.encode())
        host.flush()
        host.sent.clear()
        router.onReceive("p2", packet(PacketType.ACK, 5, bob, alice, dm.id).encode())
        host.flush()
        assertFalse(router.store.contains(dm.idHex))
        assertEquals(1, host.sentTo("p1", PacketType.ACK).size)
    }

    private fun hello(from: ByteArray, ids: List<ByteArray> = emptyList()): Packet {
        val payload = ByteArray(ids.size * Packet.ID_SIZE)
        ids.forEachIndexed { i, id -> System.arraycopy(id, 0, payload, i * Packet.ID_SIZE, Packet.ID_SIZE) }
        return packet(PacketType.HELLO, 1, from, Packet.ZERO_ID, payload)
    }

    @Test
    fun syncDoesNotSendBackWhatThePeerGaveUs() {
        host.peerList.addAll(listOf("p1", "p2"))
        val dm = packet(PacketType.DM, 5, alice, bob)
        router.onReceive("p1", dm.encode())
        host.flush()
        host.sent.clear()
        // p1 says hello with an empty list: it still must not get its own packet back
        router.onReceive("p1", hello(alice).encode())
        host.flush()
        assertTrue(host.sentTo("p1", PacketType.DM).isEmpty())
        // p2 has nothing yet, so it gets the pending message
        router.onReceive("p2", hello(bob).encode())
        host.flush()
        assertEquals(1, host.sentTo("p2", PacketType.DM).size)
    }

    @Test
    fun syncSkipsWhatThePeerListsInItsHello() {
        host.peerList.add("p1")
        val dm = packet(PacketType.DM, 5, alice, bob)
        router.store.put(dm)
        router.onReceive("p1", hello(bob, listOf(dm.id)).encode())
        host.flush()
        assertTrue(host.sentTo("p1", PacketType.DM).isEmpty())
    }

    @Test
    fun deliveryConfirmationsArePassedOnButNotKept() {
        host.peerList.addAll(listOf("p1", "p2"))
        val ack = packet(PacketType.ACK, 5, bob, alice, newId())
        router.onReceive("p1", ack.encode())
        host.flush()
        assertEquals(1, host.sentTo("p2", PacketType.ACK).size)
        assertFalse(router.store.contains(ack.idHex))
        assertFalse(router.store.contains(Hex.encode(ack.payload)))
    }

    @Test
    fun ackWeSendIsNotKept() {
        host.peerList.add("p1")
        router.onReceive("p1", packet(PacketType.DM, 7, alice, me).encode())
        assertEquals(1, host.sentTo("p1", PacketType.ACK).size)
        assertTrue(router.store.snapshot().isEmpty())
    }

    @Test
    fun sameMessageForUsAgainIsConfirmedAgain() {
        host.peerList.add("p1")
        val dm = packet(PacketType.DM, 7, alice, me)
        router.onReceive("p1", dm.encode())
        assertEquals(1, host.sentTo("p1", PacketType.ACK).size)
        // the ACK got lost, the sender tries again a bit later
        now += 40_000L
        router.onReceive("p1", dm.encode())
        assertEquals(2, host.sentTo("p1", PacketType.ACK).size)
        // but not shown to the user twice
        assertEquals(1, host.delivered.size)
        // and not again right away
        router.onReceive("p1", dm.encode())
        assertEquals(2, host.sentTo("p1", PacketType.ACK).size)
    }

    @Test
    fun ownUndeliveredMessageIsRetriedEveryMinuteUntilConfirmed() {
        val mine = packet(PacketType.DM, 7, me, alice)
        router.sendOwn(mine) // nobody around, it is only kept
        host.peerList.add("p1")
        router.onReceive("p1", hello(bob).encode())
        host.flush()
        assertEquals(1, host.sentTo("p1", PacketType.DM).size)
        now += 20_000L // too soon
        router.onReceive("p1", hello(bob).encode())
        host.flush()
        assertEquals(1, host.sentTo("p1", PacketType.DM).size)
        now += 50_000L // a minute has passed and no confirmation came
        router.onReceive("p1", hello(bob).encode())
        host.flush()
        assertEquals(2, host.sentTo("p1", PacketType.DM).size)
    }

    @Test
    fun fullStoreDropsOnlyTheOldestAndFavoursNobody() {
        val store = ForwardStore({ now }, maxEntries = 3)
        val first = packet(PacketType.DM, 5, bob, alice)
        store.put(first)
        val mine = packet(PacketType.DM, 5, me, alice)
        store.put(mine)
        repeat(3) { store.put(packet(PacketType.DM, 5, bob, alice)) }
        assertEquals(3, store.snapshot().size)
        assertFalse(store.contains(first.idHex))
        assertFalse(store.contains(mine.idHex))
    }

    @Test
    fun storeKeepsMessagesForThreeDays() {
        val store = ForwardStore({ now })
        val dm = packet(PacketType.DM, 5, bob, alice)
        store.put(dm)
        now += 2L * 24 * 60 * 60 * 1000
        assertTrue(store.contains(dm.idHex))
        now += 2L * 24 * 60 * 60 * 1000
        assertEquals(0, store.snapshot().size)
    }

    private fun intro(from: ByteArray) = packet(PacketType.INTRO, 1, from, Packet.ZERO_ID)

    @Test
    fun messageGoesStraightToTheReceiverWhenInRange() {
        host.peerList.addAll(listOf("p1", "p2"))
        router.onReceive("p2", intro(alice).encode())
        router.sendOwn(packet(PacketType.DM, 7, me, alice))
        assertEquals(1, host.sentTo("p2", PacketType.DM).size)
        assertTrue(host.sentTo("p1", PacketType.DM).isEmpty())
    }

    @Test
    fun waitingMessageIsPushedAsSoonAsTheReceiverIntroducesItself() {
        val mine = packet(PacketType.DM, 7, me, alice)
        router.sendOwn(mine) // nobody around
        host.peerList.add("p1")
        router.onReceive("p1", intro(alice).encode())
        host.flush()
        assertEquals(1, host.sentTo("p1", PacketType.DM).size)
    }

    @Test
    fun aConfirmationThatCannotBeVerifiedDoesNotCount() {
        host.peerList.add("p1")
        val mine = packet(PacketType.DM, 7, me, alice)
        router.sendOwn(mine)
        host.proofOk = false
        router.onReceive("p1", packet(PacketType.ACK, 7, alice, me, mine.id).encode())
        assertTrue(host.acks.isEmpty())
        assertTrue(router.store.contains(mine.idHex))
    }

    @Test
    fun aRelayDoesNotPassOnAMessageAlreadyConfirmed() {
        host.peerList.addAll(listOf("p1", "p2"))
        val dm = packet(PacketType.DM, 5, alice, bob)
        router.onReceive("p1", dm.encode())
        router.onReceive("p2", packet(PacketType.ACK, 5, bob, alice, dm.id).encode())
        host.flush()
        assertTrue(host.sentTo("p2", PacketType.DM).isEmpty())
    }

    @Test
    fun aRelayHandsAMessageToEveryPhoneItMeetsOnce() {
        val dm = packet(PacketType.DM, 5, alice, bob)
        router.store.put(dm)
        for (i in 1..20) {
            host.peerList.add("p$i")
            val h = hello(ByteArray(8) { (10 + i).toByte() })
            router.onReceive("p$i", h.encode())
            router.onReceive("p$i", hello(ByteArray(8) { (10 + i).toByte() }).encode())
        }
        host.flush()
        assertEquals(20, host.sent.count { it.second.type == PacketType.DM })
    }

    @Test
    fun whatANeighbourSaysItHasIsNotSentToIt() {
        host.peerList.add("p1")
        val dm = packet(PacketType.DM, 5, alice, bob)
        router.store.put(dm)
        router.onReceive("p1", packet(PacketType.HAVE, 1, bob, Packet.ZERO_ID, dm.id).encode())
        router.onReceive("p1", hello(bob).encode())
        host.flush()
        assertTrue(host.sentTo("p1", PacketType.DM).isEmpty())
    }

    @Test
    fun aNewNeighbourIsToldEverythingWeHoldOnce() {
        repeat(90) { router.store.put(packet(PacketType.DM, 5, alice, bob)) }
        router.onPeerConnected("p1")
        assertEquals(3, host.sentTo("p1", PacketType.HAVE).size)
        router.onPeerConnected("p1")
        assertEquals(3, host.sentTo("p1", PacketType.HAVE).size)
    }

    @Test
    fun sendOwnGoesToAllPeersAndIsKept() {
        host.peerList.addAll(listOf("p1", "p2"))
        val mine = packet(PacketType.DM, 7, me, alice)
        router.sendOwn(mine)
        assertEquals(2, host.sent.size)
        assertTrue(router.store.contains(mine.idHex))
        // an echo coming back is ignored
        router.onReceive("p1", mine.encode())
        host.flush()
        assertEquals(2, host.sent.size)
    }

    @Test
    fun floodingFromOnePeerIsRateLimited() {
        host.peerList.add("p1")
        for (i in 1..400) router.onReceive("spam", packet(PacketType.DM, 5, alice, bob).encode())
        host.flush()
        assertEquals(Router.MSG_BURST.toInt(), router.store.snapshot().size)
    }

    @Test
    fun oldPacketsExpire() {
        val store = ForwardStore({ now }, ttlMs = 1000)
        store.put(packet(PacketType.DM, 5, alice, bob))
        assertEquals(1, store.snapshot().size)
        now += 2000
        assertEquals(0, store.snapshot().size)
    }
}
