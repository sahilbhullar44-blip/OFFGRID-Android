package com.offgrid.chat

import com.offgrid.chat.crypto.Backup
import com.offgrid.chat.mesh.Envelope
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EnvelopeTest {
    private val gid = ByteArray(8) { (it + 1).toByte() }
    private fun key(seed: Int) = ByteArray(65) { (it + seed).toByte() }

    @Test
    fun plainTextIsJustText() {
        val body = Envelope.decode(Envelope.encodeText("sat sri akal"))
        assertEquals("sat sri akal", (body as Envelope.Text).text)
    }

    @Test
    fun groupTextRoundTrip() {
        val body = Envelope.decode(Envelope.encodeGroupText(gid, "ਪੰਜਾਬ hello")) as Envelope.GroupText
        assertArrayEquals(gid, body.groupId)
        assertEquals("ਪੰਜਾਬ hello", body.text)
    }

    @Test
    fun inviteRoundTripAndFitsInOnePacket() {
        val keys = (1..Envelope.MAX_KEYS).map { key(it) }
        val encoded = Envelope.encodeInvite(gid, "Family group name that is too long", keys)
        // 28 bytes of encryption overhead must still leave room inside the 400 byte payload limit
        assertTrue(encoded.size + 28 <= 400)
        val body = Envelope.decode(encoded) as Envelope.Invite
        assertArrayEquals(gid, body.groupId)
        assertTrue(body.name.toByteArray().size <= Envelope.MAX_NAME_BYTES)
        assertEquals(keys.size, body.memberKeys.size)
        keys.indices.forEach { assertArrayEquals(keys[it], body.memberKeys[it]) }
    }

    @Test
    fun updateAndRemovedRoundTrip() {
        val keys = listOf(key(1), key(2))
        val u = Envelope.decode(Envelope.encodeUpdate(gid, keys)) as Envelope.Update
        assertArrayEquals(gid, u.groupId)
        assertEquals(2, u.memberKeys.size)
        assertArrayEquals(keys[1], u.memberKeys[1])
        assertEquals(0, (Envelope.decode(Envelope.encodeUpdate(gid, emptyList())) as Envelope.Update).memberKeys.size)
        assertArrayEquals(gid, (Envelope.decode(Envelope.encodeRemoved(gid)) as Envelope.Removed).groupId)
        assertArrayEquals(gid, (Envelope.decode(Envelope.encodeLeft(gid)) as Envelope.Left).groupId)
        assertNull(Envelope.decode(Envelope.encodeRemoved(gid) + byteArrayOf(0)))
        val bad = Envelope.encodeUpdate(gid, keys)
        assertNull(Envelope.decode(bad.copyOf(bad.size - 1)))
    }

    @Test
    fun damagedInviteIsRejected() {
        val encoded = Envelope.encodeInvite(gid, "x", listOf(key(1), key(2)))
        assertNull(Envelope.decode(encoded.copyOf(encoded.size - 1)))
        assertNull(Envelope.decode(byteArrayOf()))
    }

    @Test
    fun nameIsCutOnACharacterBoundary() {
        val cut = Envelope.fitUtf8("ਪੰਜਾਬੀ ਪੰਜਾਬੀ ਪੰਜਾਬੀ", 16)
        assertTrue(cut.toByteArray(Charsets.UTF_8).size <= 16)
        assertTrue(!cut.contains('\uFFFD'))
    }

    @Test
    fun backupRoundTrip() {
        val data = "private key and contacts".toByteArray()
        val text = Backup.seal("correct horse", data, iterations = 1000)
        assertTrue(text.startsWith(Backup.PREFIX))
        assertArrayEquals(data, Backup.open("correct horse", text, iterations = 1000))
    }

    @Test
    fun backupWithWrongPassphraseOrDamageFails() {
        val text = Backup.seal("correct horse", byteArrayOf(1, 2, 3), iterations = 1000)
        assertNull(Backup.open("wrong passphrase", text, iterations = 1000))
        assertNull(Backup.open("correct horse", text.dropLast(3) + "AAA", iterations = 1000))
        assertNull(Backup.open("correct horse", "hello", iterations = 1000))
        assertNotNull(Backup.open("correct horse", "  $text\n", iterations = 1000))
    }
}
