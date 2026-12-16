package com.offgrid.chat.data

class Contact(val idHex: String, val name: String, val pub: ByteArray)

/** A phone within Bluetooth range that told us its name and key. The name is self-chosen, so check the code. */
class NearbyPeer(val idHex: String, val name: String, val pub: ByteArray) {
    /** Short code to tell people with the same name apart. */
    val code: String get() = idHex.take(8)
}

/** Someone who is not a contact but sent us a message. Waits for Accept or Block. */
class MessageRequest(val idHex: String, val name: String, val pub: ByteArray)

data class Msg(
    val id: String,
    val contactId: String,
    val text: String,
    val outgoing: Boolean,
    val ts: Long,
    val delivered: Boolean,
)

data class SosAlert(
    val id: String,
    val senderHex: String,
    val text: String,
    val lat: Double?,
    val lon: Double?,
    val ts: Long,
    val senderName: String? = null,
)
