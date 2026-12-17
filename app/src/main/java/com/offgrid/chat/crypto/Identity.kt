package com.offgrid.chat.crypto

import android.content.Context
import com.offgrid.chat.util.Hex
import java.security.KeyFactory
import java.security.PrivateKey
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap

/**
 * This phone's long-term identity: a P-256 key pair kept in app-private storage.
 * The node id is derived from the public key, so a contact card is all that is
 * needed to talk to someone.
 */
class Identity(context: Context) {
    private val prefs = context.getSharedPreferences("identity", Context.MODE_PRIVATE)

    val privateKey: PrivateKey
    val publicRaw: ByteArray
    val id: ByteArray
    val idHex: String

    private val keyCache = ConcurrentHashMap<String, ByteArray>()

    init {
        val priv = prefs.getString("priv", null)
        val pub = prefs.getString("pub", null)
        if (priv != null && pub != null) {
            privateKey = KeyFactory.getInstance("EC").generatePrivate(PKCS8EncodedKeySpec(Base64.getDecoder().decode(priv)))
            publicRaw = Base64.getDecoder().decode(pub)
        } else {
            val pair = Crypto.generateKeyPair()
            privateKey = pair.private
            publicRaw = Crypto.publicToRaw(pair.public)
            prefs.edit()
                .putString("priv", Base64.getEncoder().encodeToString(pair.private.encoded))
                .putString("pub", Base64.getEncoder().encodeToString(publicRaw))
                .commit()
        }
        id = Crypto.idOf(publicRaw)
        idHex = Hex.encode(id)
    }

    /** Private and public key as base64, for the password-protected backup. */
    fun exportKeys(): Pair<String, String> =
        Base64.getEncoder().encodeToString(privateKey.encoded) to Base64.getEncoder().encodeToString(publicRaw)

    /** Shared AES key for a conversation with [contactPublicRaw]. */
    fun sharedKey(contactPublicRaw: ByteArray): ByteArray =
        keyCache.getOrPut(Hex.encode(contactPublicRaw)) {
            Crypto.deriveKey(privateKey, publicRaw, contactPublicRaw)
        }

    companion object {
        /** True when [priv] and [pub] (base64) are a usable key pair. */
        fun isValid(priv: String, pub: String): Boolean = try {
            val key = KeyFactory.getInstance("EC").generatePrivate(PKCS8EncodedKeySpec(Base64.getDecoder().decode(priv)))
            val raw = Base64.getDecoder().decode(pub)
            Crypto.rawToPublic(raw)
            // the same key pair must agree with itself
            Crypto.deriveKey(key, raw, raw).isNotEmpty()
        } catch (e: Exception) {
            false
        }

        /** Replaces the stored identity. Takes effect when the app next starts. */
        fun write(context: Context, priv: String, pub: String) {
            context.getSharedPreferences("identity", Context.MODE_PRIVATE).edit()
                .putString("priv", priv).putString("pub", pub).commit()
        }
    }
}
