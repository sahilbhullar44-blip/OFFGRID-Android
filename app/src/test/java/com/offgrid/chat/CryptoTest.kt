package com.offgrid.chat

import com.offgrid.chat.crypto.ContactCard
import com.offgrid.chat.crypto.Crypto
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class CryptoTest {
    private val alice = Crypto.generateKeyPair()
    private val bob = Crypto.generateKeyPair()
    private val alicePub = Crypto.publicToRaw(alice.public)
    private val bobPub = Crypto.publicToRaw(bob.public)

    @Test
    fun bothSidesDeriveTheSameKey() {
        val k1 = Crypto.deriveKey(alice.private, alicePub, bobPub)
        val k2 = Crypto.deriveKey(bob.private, bobPub, alicePub)
        assertEquals(32, k1.size)
        assertArrayEquals(k1, k2)
    }

    @Test
    fun sealAndOpen() {
        val key = Crypto.deriveKey(alice.private, alicePub, bobPub)
        val aad = byteArrayOf(1, 2, 3)
        val sealed = Crypto.seal(key, "namaste".toByteArray(), aad)
        assertEquals("namaste", String(Crypto.open(key, sealed, aad)!!))
    }

    @Test
    fun tamperingIsDetected() {
        val key = Crypto.deriveKey(alice.private, alicePub, bobPub)
        val aad = byteArrayOf(9)
        val sealed = Crypto.seal(key, "hello".toByteArray(), aad)
        val flipped = sealed.copyOf().also { it[it.size - 1] = (it[it.size - 1].toInt() xor 1).toByte() }
        assertNull(Crypto.open(key, flipped, aad))
        assertNull(Crypto.open(key, sealed, byteArrayOf(8))) // wrong aad
        assertNull(Crypto.open(ByteArray(32), sealed, aad)) // wrong key
        assertNull(Crypto.open(key, ByteArray(5), aad)) // too short
    }

    @Test
    fun thirdPartyCannotDecrypt() {
        val eve = Crypto.generateKeyPair()
        val evePub = Crypto.publicToRaw(eve.public)
        val key = Crypto.deriveKey(alice.private, alicePub, bobPub)
        val sealed = Crypto.seal(key, "secret".toByteArray(), ByteArray(0))
        val eveKey = Crypto.deriveKey(eve.private, evePub, alicePub)
        assertNull(Crypto.open(eveKey, sealed, ByteArray(0)))
    }

    @Test
    fun publicKeyRawRoundTrip() {
        val raw = Crypto.publicToRaw(Crypto.rawToPublic(alicePub))
        assertArrayEquals(alicePub, raw)
        assertEquals(8, Crypto.idOf(alicePub).size)
    }

    @Test
    fun contactCardRoundTrip() {
        val card = ContactCard.encode("Sahil", alicePub)
        val decoded = ContactCard.decode(card)
        assertNotNull(decoded)
        assertEquals("Sahil", decoded!!.first)
        assertArrayEquals(alicePub, decoded.second)
    }

    @Test
    fun invalidCardsAreRejected() {
        assertNull(ContactCard.decode("hello"))
        assertNull(ContactCard.decode("offgrid:1:AAAA:BBBB"))
        assertNull(ContactCard.decode("offgrid:2:x:y"))
    }
}
