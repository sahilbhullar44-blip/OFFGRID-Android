package com.offgrid.chat

import com.offgrid.chat.mesh.Envelope
import com.offgrid.chat.mesh.Packet
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StoryEnvelopeTest {
    private val id = ByteArray(8) { it.toByte() }

    @Test
    fun textStoryRoundTrip() {
        val s = Envelope.decode(Envelope.encodeStory(id, 123L, 0, null, "hello नमस्ते")) as Envelope.Story
        assertArrayEquals(id, s.storyId)
        assertEquals(123L, s.ts)
        assertNull(s.key)
        assertEquals("hello नमस्ते", s.text)
    }

    @Test
    fun longestPhotoStoryFitsInOnePacket() {
        val key = ByteArray(32) { 7 }
        val plain = Envelope.encodeStory(id, 1L, 200_000, key, "a".repeat(500))
        assertTrue(plain.size + 40 <= Packet.MAX_PAYLOAD)
        val s = Envelope.decode(plain) as Envelope.Story
        assertArrayEquals(key, s.key)
        assertEquals(200_000L, s.size)
        assertEquals(Envelope.MAX_STORY_BYTES, s.text.length)
    }

    @Test
    fun colourTravelsWithTheStory() {
        val s = Envelope.decode(Envelope.encodeStory(id, 1L, 0, null, "hi", 18)) as Envelope.Story
        assertEquals(18, s.style)
        assertNull(s.key)
        assertEquals("hi", s.text)
    }

    @Test
    fun notesRoundTripAndShortInputIsRejected() {
        val n = Envelope.decode(Envelope.encodeStoryNote(Envelope.STORY_WANT, id)) as Envelope.StoryNote
        assertEquals(Envelope.STORY_WANT, n.kind)
        assertNull(Envelope.decode(byteArrayOf(Envelope.STORY, 1, 2)))
    }
}
