package com.offgrid.chat

import com.offgrid.chat.mesh.Envelope
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FileShareEnvelopeTest {
    private val fid = ByteArray(Envelope.FILE_ID_SIZE) { it.toByte() }

    @Test
    fun shareAndHaveRoundTrip() {
        val share = Envelope.decode(Envelope.encodeFileShare(fid))
        assertTrue(share is Envelope.FileShare)
        assertArrayEquals(fid, (share as Envelope.FileShare).fileId)
        val have = Envelope.decode(Envelope.encodeFileHave(fid))
        assertTrue(have is Envelope.FileHave)
        assertArrayEquals(fid, (have as Envelope.FileHave).fileId)
    }

    @Test
    fun aShortOneIsRejected() {
        assertNull(Envelope.decode(Envelope.encodeFileShare(fid).copyOf(3)))
    }
}
