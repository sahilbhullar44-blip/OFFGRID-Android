package com.offgrid.chat.crypto

import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * Password-protected backup of the identity (private key included). The text form is
 * `offgrid-backup:1:<base64url>`, where the bytes are salt(16) | nonce(12) | AES-256-GCM(data) with the key
 * derived from the passphrase by PBKDF2-HMAC-SHA256. Anyone who has the text AND the passphrase becomes you.
 */
object Backup {
    const val PREFIX = "offgrid-backup:1:"
    const val MIN_PASSPHRASE = 6
    private const val SALT = 16
    private const val NONCE = 12
    private const val ITERATIONS = 150_000
    private val rng = SecureRandom()

    fun seal(passphrase: String, data: ByteArray, iterations: Int = ITERATIONS): String {
        val salt = ByteArray(SALT).also { rng.nextBytes(it) }
        val nonce = ByteArray(NONCE).also { rng.nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key(passphrase, salt, iterations), GCMParameterSpec(128, nonce))
        val blob = salt + nonce + cipher.doFinal(data)
        return PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(blob)
    }

    fun newSalt(): ByteArray = ByteArray(SALT).also { rng.nextBytes(it) }

    fun deriveKey(passphrase: String, salt: ByteArray, iterations: Int = ITERATIONS): ByteArray = key(passphrase, salt, iterations).encoded

    /** The same text form as [seal], from an already derived key, so the passphrase need not be kept. */
    fun sealWithKey(key: ByteArray, salt: ByteArray, data: ByteArray): String {
        val nonce = ByteArray(NONCE).also { rng.nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
        val blob = salt + nonce + cipher.doFinal(data)
        return PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(blob)
    }

    /** Returns null for a wrong passphrase, a damaged text or text that is not an OFFGRID backup. */
    fun open(passphrase: String, text: String, iterations: Int = ITERATIONS): ByteArray? {
        val t = text.trim()
        if (!t.startsWith(PREFIX)) return null
        return try {
            val blob = Base64.getUrlDecoder().decode(t.removePrefix(PREFIX))
            if (blob.size < SALT + NONCE + 16) return null
            val salt = blob.copyOfRange(0, SALT)
            val nonce = blob.copyOfRange(SALT, SALT + NONCE)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key(passphrase, salt, iterations), GCMParameterSpec(128, nonce))
            cipher.doFinal(blob, SALT + NONCE, blob.size - SALT - NONCE)
        } catch (e: Exception) {
            null
        }
    }

    private fun key(passphrase: String, salt: ByteArray, iterations: Int): SecretKeySpec {
        val spec = PBEKeySpec(passphrase.toCharArray(), salt, iterations, 256)
        val raw = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        return SecretKeySpec(raw, "AES")
    }
}
