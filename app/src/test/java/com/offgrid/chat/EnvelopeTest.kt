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
        val mid = ByteArray(8) { (it + 20).toByte() }
        val body = Envelope.decode(Envelope.encodeGroupText(gid, mid, "ਪੰਜਾਬ hello")) as Envelope.GroupText
        assertArrayEquals(gid, body.groupId)
        assertArrayEquals(mid, body.messageId)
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
    fun editDeleteReactRoundTrip() {
        val ref = ByteArray(8) { (it + 40).toByte() }
        val zero = ByteArray(8)
        val e = Envelope.decode(Envelope.encodeEdit(zero, ref, "fixed text")) as Envelope.Edit
        assertArrayEquals(zero, e.groupId)
        assertArrayEquals(ref, e.ref)
        assertEquals("fixed text", e.text)
        val d = Envelope.decode(Envelope.encodeDelete(gid, ref)) as Envelope.Delete
        assertArrayEquals(gid, d.groupId)
        assertArrayEquals(ref, d.ref)
        val r = Envelope.decode(Envelope.encodeReact(gid, ref, "❤️")) as Envelope.React
        assertEquals("❤️", r.emoji)
        assertEquals("", (Envelope.decode(Envelope.encodeReact(gid, ref, "")) as Envelope.React).emoji)
        assertNull(Envelope.decode(Envelope.encodeDelete(gid, ref) + byteArrayOf(1)))
        assertNull(Envelope.decode(Envelope.encodeEdit(gid, ref, "x").copyOf(17)))
        assertNull(Envelope.decode(Envelope.encodeReact(gid, ref, "x").copyOf(10)))
    }

    @Test
    fun seenRoundTrip() {
        val refs = (1..3).map { n -> ByteArray(8) { (it + n).toByte() } }
        val s = Envelope.decode(Envelope.encodeSeen(gid, refs)) as Envelope.Seen
        assertEquals(3, s.refs.size)
        assertArrayEquals(refs[2], s.refs[2])
        assertNull(Envelope.decode(Envelope.encodeSeen(gid, refs).copyOf(20)))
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

    @Test
    fun typingRoundTrip() {
        val gid = ByteArray(Envelope.GROUP_ID_SIZE) { (it + 1).toByte() }
        val body = Envelope.decode(Envelope.encodeTyping(gid))
        assertTrue(body is Envelope.Typing)
        assertArrayEquals(gid, (body as Envelope.Typing).groupId)
        assertNull(Envelope.decode(byteArrayOf(Envelope.TYPING, 1, 2)))
    }

    @Test
    fun fileOfferAndReplyRoundTrip() {
        val fid = ByteArray(Envelope.FILE_ID_SIZE) { (it + 3).toByte() }
        val offer = Envelope.decode(Envelope.encodeFileOffer(fid, 1_234_567L, "photo ਸ.jpg"))
        assertTrue(offer is Envelope.FileOffer)
        offer as Envelope.FileOffer
        assertArrayEquals(fid, offer.fileId)
        assertEquals(1_234_567L, offer.size)
        assertEquals("photo ਸ.jpg", offer.name)
        val reply = Envelope.decode(Envelope.encodeFileReply(fid, true)) as Envelope.FileReply
        assertTrue(reply.accept)
        assertTrue(!(Envelope.decode(Envelope.encodeFileReply(fid, false)) as Envelope.FileReply).accept)
        assertNull(Envelope.decode(byteArrayOf(Envelope.FILE_OFFER, 1, 2, 3)))
    }
}
