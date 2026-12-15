package com.offgrid.chat

import com.offgrid.chat.mesh.Packet
import com.offgrid.chat.mesh.PacketType
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PacketTest {
    private fun sample(payload: ByteArray = byteArrayOf(1, 2, 3)) = Packet(
        PacketType.DM, 7,
        ByteArray(8) { 1 }, ByteArray(8) { 2 }, ByteArray(8) { 3 },
        1_700_000_000_000L, payload,
    )

    @Test
    fun roundTrip() {
        val p = sample()
        val raw = p.encode()
        assertEquals(Packet.HEADER_SIZE + 3, raw.size)
        val q = Packet.decode(raw)
        assertNotNull(q)
        assertEquals(PacketType.DM, q!!.type)
        assertEquals(7, q.ttl)
        assertArrayEquals(p.id, q.id)
        assertArrayEquals(p.sender, q.sender)
        assertArrayEquals(p.recipient, q.recipient)
        assertEquals(p.timestamp, q.timestamp)
        assertArrayEquals(p.payload, q.payload)
    }

    @Test
    fun rejectsGarbage() {
        assertNull(Packet.decode(ByteArray(5)))
        val raw = sample().encode()
        raw[0] = 0x21 // wrong version
        assertNull(Packet.decode(raw))
        val badType = sample().encode()
        badType[0] = ((Packet.VERSION shl 4) or 0x0f).toByte()
        assertNull(Packet.decode(badType))
        assertNull(Packet.decode(sample(ByteArray(Packet.MAX_PAYLOAD + 1)).encode()))
    }

    @Test
    fun broadcastDetection() {
        assertFalse(sample().isBroadcast)
        val b = Packet(PacketType.SOS, 5, ByteArray(8), ByteArray(8) { 2 }, Packet.ZERO_ID, 0, ByteArray(1))
        assertTrue(b.isBroadcast)
    }

    @Test
    fun withTtlKeepsEverythingElse() {
        val p = sample()
        val q = p.withTtl(3)
        assertEquals(3, q.ttl)
        assertEquals(p.idHex, q.idHex)
    }
}
