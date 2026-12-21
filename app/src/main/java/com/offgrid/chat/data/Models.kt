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
    /** In a group chat: who wrote an incoming message (node id hex). Null in one-to-one chats. */
    val senderId: String? = null,
    /** In a group chat: the id the author gave the message, so edits, deletes and reactions can point at it. */
    val gmid: String? = null,
    val edited: Boolean = false,
    val deleted: Boolean = false,
    /** Who reacted with what: node id to emoji. */
    val reactions: Map<String, String> = emptyMap(),
    /** Outgoing: the other person has read it. Incoming: we have told the sender that we read it. */
    val seen: Boolean = false,
    /** A file in a one-to-one chat: its id (hex), name, size, state (see [FileState]) and where the received copy is kept. */
    val fid: String? = null,
    val fname: String? = null,
    val fsize: Long = 0,
    val fstate: String? = null,
    val fpath: String? = null,
    /** A line the app wrote into a group chat, such as "Amit left". Centered, never counted as unread. */
    val system: Boolean = false,
    /** A file offered to a group: the one-time key (hex) the receiver decrypts it with. */
    val fkey: String? = null,
    /** A text that was forwarded from another chat. */
    val fwd: Boolean = false,
    /** This message answers another one: who wrote that one (node id hex) and a short piece of its text. */
    val qa: String? = null,
    val qt: String? = null,
) {
    /** What other phones call this message in edits, deletes and reactions. */
    val ref: String get() = gmid ?: id
}

object FileState {
    const val OFFER = "offer" // incoming, waiting for our answer
    const val WAITING = "waiting" // outgoing, waiting for their answer
    const val SENDING = "sending"
    const val RECEIVING = "receiving"
    const val DONE = "done"
    const val FAILED = "failed"
    const val DECLINED = "declined"
    const val CANCELLED = "cancelled" // incoming, the sender cancelled it

    fun inFlight(s: String?) = s == WAITING || s == SENDING || s == RECEIVING
}

/** One other person in a group. Their key is all that is needed to encrypt to them. */
class GroupMember(val idHex: String, val pub: ByteArray)

/**
 * A group is only known to its members' phones: a group message is sent as one encrypted DM to every member.
 * [members] never contains this phone. The admin (whoever created the group) alone can add and remove people;
 * [adminId] is that person's node id, and it is a member here unless it is this phone. Its chat is stored under [chatId].
 */
class Group(val idHex: String, val name: String, val members: List<GroupMember>, val adminId: String = "") {
    val chatId: String get() = GROUP_PREFIX + idHex

    companion object {
        const val GROUP_PREFIX = "g_"
        const val MAX_OTHERS = 5
        const val MIN_OTHERS = 2
    }
}

data class SosAlert(
    val id: String,
    val senderHex: String,
    val text: String,
    val lat: Double?,
    val lon: Double?,
    val ts: Long,
    val senderName: String? = null,
)

/** A list of chats the person made, such as "Family" or "Work". */
class ChatList(val name: String, val ids: Set<String>)
