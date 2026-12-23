package com.offgrid.chat.crypto

import com.offgrid.chat.util.Hex
import java.math.BigInteger
import java.security.AlgorithmParameters
import java.security.GeneralSecurityException
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.PublicKey
import java.security.SecureRandom
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECParameterSpec
import java.security.spec.ECPoint
import java.security.spec.ECPublicKeySpec
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Pure JVM crypto helpers: P-256 ECDH, HKDF-SHA256, AES-256-GCM.
 * No Android dependencies so it can be unit-tested on a laptop.
 */
object Crypto {
    private const val CURVE = "secp256r1"
    private const val NONCE_SIZE = 12
    private const val TAG_BITS = 128
    private val rng = SecureRandom()

    fun randomBytes(n: Int): ByteArray = ByteArray(n).also { rng.nextBytes(it) }

    fun generateKeyPair(): KeyPair {
        val gen = KeyPairGenerator.getInstance("EC")
        gen.initialize(ECGenParameterSpec(CURVE), rng)
        return gen.generateKeyPair()
    }

    /** Uncompressed point: 0x04 || X(32) || Y(32). */
    fun publicToRaw(key: PublicKey): ByteArray {
        val w = (key as ECPublicKey).w
        return byteArrayOf(4) + fixed32(w.affineX) + fixed32(w.affineY)
    }

    private fun fixed32(v: BigInteger): ByteArray {
        val raw = v.toByteArray()
        val out = ByteArray(32)
        if (raw.size >= 32) {
            System.arraycopy(raw, raw.size - 32, out, 0, 32)
        } else {
            System.arraycopy(raw, 0, out, 32 - raw.size, raw.size)
        }
        return out
    }

    fun rawToPublic(raw: ByteArray): PublicKey {
        require(raw.size == 65 && raw[0] == 4.toByte()) { "bad public key" }
        val x = BigInteger(1, raw.copyOfRange(1, 33))
        val y = BigInteger(1, raw.copyOfRange(33, 65))
        val params = AlgorithmParameters.getInstance("EC").run {
            init(ECGenParameterSpec(CURVE))
            getParameterSpec(ECParameterSpec::class.java)
        }
        return KeyFactory.getInstance("EC").generatePublic(ECPublicKeySpec(ECPoint(x, y), params))
    }

    /** 8-byte node id: first 8 bytes of SHA-256(public key). */
    fun idOf(publicRaw: ByteArray): ByteArray =
        MessageDigest.getInstance("SHA-256").digest(publicRaw).copyOf(8)

    /** Static-static ECDH, then HKDF. Both sides derive the same 32-byte key. */
    fun deriveKey(myPrivate: PrivateKey, myPublicRaw: ByteArray, theirPublicRaw: ByteArray): ByteArray {
        val agreement = KeyAgreement.getInstance("ECDH")
        agreement.init(myPrivate)
        agreement.doPhase(rawToPublic(theirPublicRaw), true)
        val secret = agreement.generateSecret()
        val ordered = if (Hex.compareUnsigned(myPublicRaw, theirPublicRaw) <= 0) {
            myPublicRaw + theirPublicRaw
        } else {
            theirPublicRaw + myPublicRaw
        }
        return hkdf("offgrid-v1".toByteArray(Charsets.UTF_8), secret, ordered, 32)
    }

    fun hkdf(salt: ByteArray, ikm: ByteArray, info: ByteArray, length: Int): ByteArray {
        val prk = hmac(salt, ikm)
        val out = ByteArray(length)
        var block = ByteArray(0)
        var pos = 0
        var counter = 1
        while (pos < length) {
            block = hmac(prk, block + info + byteArrayOf(counter.toByte()))
            val n = minOf(block.size, length - pos)
            System.arraycopy(block, 0, out, pos, n)
            pos += n
            counter++
        }
        return out
    }

    /** Proof of delivery: only the two people who share [key] can make it. 8 bytes. */
    fun ackTag(key: ByteArray, messageId: ByteArray): ByteArray =
        hmac(key, "offgrid-ack".toByteArray(Charsets.UTF_8) + messageId).copyOf(8)

    private fun hmac(key: ByteArray, data: ByteArray): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        return mac.doFinal(data)
    }

    /** Bytes added by [seal]: nonce plus tag. */
    val SEAL_OVERHEAD: Int get() = NONCE_SIZE + TAG_BITS / 8

    /** Returns nonce(12) || ciphertext || tag(16). */
    fun seal(key: ByteArray, plaintext: ByteArray, aad: ByteArray): ByteArray {
        val nonce = randomBytes(NONCE_SIZE)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BITS, nonce))
        cipher.updateAAD(aad)
        return nonce + cipher.doFinal(plaintext)
    }

    /** Returns the plaintext, or null if the data was tampered with or the key is wrong. */
    fun open(key: ByteArray, sealed: ByteArray, aad: ByteArray): ByteArray? {
        if (sealed.size < NONCE_SIZE + TAG_BITS / 8) return null
        return try {
            val nonce = sealed.copyOfRange(0, NONCE_SIZE)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BITS, nonce))
            cipher.updateAAD(aad)
            cipher.doFinal(sealed, NONCE_SIZE, sealed.size - NONCE_SIZE)
        } catch (e: GeneralSecurityException) {
            null
        }
    }
}

/** What a contact QR code contains: "offgrid:1:<pubkey b64url>:<name b64url>". */
object ContactCard {
    private const val PREFIX = "offgrid:1:"
    private val enc = Base64.getUrlEncoder().withoutPadding()
    private val dec = Base64.getUrlDecoder()

    fun encode(name: String, publicRaw: ByteArray): String {
        val cleanName = name.trim().take(24)
        return PREFIX + enc.encodeToString(publicRaw) + ":" + enc.encodeToString(cleanName.toByteArray(Charsets.UTF_8))
    }

    /** Returns (name, publicKey) or null when the text is not a valid card. */
    fun decode(text: String): Pair<String, ByteArray>? {
        val t = text.trim()
        if (!t.startsWith(PREFIX)) return null
        val parts = t.removePrefix(PREFIX).split(":")
        if (parts.size != 2) return null
        return try {
            val pub = dec.decode(parts[0])
            val name = String(dec.decode(parts[1]), Charsets.UTF_8).trim().take(24)
            Crypto.rawToPublic(pub) // validates the point
            if (name.isEmpty()) null else name to pub
        } catch (e: Exception) {
            null
        }
    }
}
