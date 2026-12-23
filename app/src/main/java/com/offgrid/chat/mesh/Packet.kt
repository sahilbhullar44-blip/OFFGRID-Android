package com.offgrid.chat.mesh

import com.offgrid.chat.util.Hex
import java.nio.ByteBuffer

enum class PacketType(val code: Int) {
    DM(1),
    SOS(2),
    ACK(3),
    HELLO(4),
    INTRO(5),
    /** Link-local: the ids of messages this phone already holds, so the neighbour does not send them again. */
    HAVE(6);

    companion object {
        fun from(code: Int): PacketType? = values().firstOrNull { it.code == code }
    }
}

/**
 * Wire format (big endian), 34-byte header followed by the payload:
 *
 *   0      version(4 bits) | type(4 bits)
 *   1      ttl
 *   2..9   message id (random)
 *   10..17 sender node id
 *   18..25 recipient node id (all zero = broadcast)
 *   26..33 timestamp, ms since epoch (sender's clock, informational only)
 *   34..   payload
 */
class Packet(
    val type: PacketType,
    val ttl: Int,
    val id: ByteArray,
    val sender: ByteArray,
    val recipient: ByteArray,
    val timestamp: Long,
    val payload: ByteArray,
) {
    val idHex: String get() = Hex.encode(id)
    val isBroadcast: Boolean get() = recipient.all { it == 0.toByte() }

    fun withTtl(newTtl: Int): Packet = Packet(type, newTtl, id, sender, recipient, timestamp, payload)

    /** Additional authenticated data for encrypted payloads: binds ciphertext to ids. */
    fun aad(): ByteArray = aad(id, sender, recipient)

    fun encode(): ByteArray {
        val buf = ByteBuffer.allocate(HEADER_SIZE + payload.size)
        buf.put(((VERSION shl 4) or type.code).toByte())
        buf.put(ttl.coerceIn(0, 255).toByte())
        buf.put(id)
        buf.put(sender)
        buf.put(recipient)
        buf.putLong(timestamp)
        buf.put(payload)
        return buf.array()
    }

    companion object {
        const val VERSION = 1
        const val ID_SIZE = 8
        const val HEADER_SIZE = 2 + ID_SIZE * 3 + 8
        const val MAX_PAYLOAD = 400
        val ZERO_ID = ByteArray(ID_SIZE)

        fun aad(id: ByteArray, sender: ByteArray, recipient: ByteArray): ByteArray = id + sender + recipient

        fun decode(raw: ByteArray): Packet? {
            if (raw.size < HEADER_SIZE || raw.size > HEADER_SIZE + MAX_PAYLOAD) return null
            val buf = ByteBuffer.wrap(raw)
            val first = buf.get().toInt() and 0xff
            if ((first ushr 4) != VERSION) return null
            val type = PacketType.from(first and 0x0f) ?: return null
            val ttl = buf.get().toInt() and 0xff
            val id = ByteArray(ID_SIZE)
            buf.get(id)
            val sender = ByteArray(ID_SIZE)
            buf.get(sender)
            val recipient = ByteArray(ID_SIZE)
            buf.get(recipient)
            val timestamp = buf.getLong()
            val payload = ByteArray(buf.remaining())
            buf.get(payload)
            return Packet(type, ttl, id, sender, recipient, timestamp, payload)
        }
    }
}
