package com.offgrid.chat.data

class Contact(val idHex: String, val name: String, val pub: ByteArray)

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
)
