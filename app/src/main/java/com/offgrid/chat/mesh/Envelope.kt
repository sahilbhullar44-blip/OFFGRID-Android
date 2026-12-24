package com.offgrid.chat.mesh

/**
 * What is inside an encrypted DM. A plain chat message is just UTF-8 text. Group traffic starts with a marker byte
 * (1 or 2), which a text message never does. A group message is sent to every member as its own DM, so relaying,
 * store-and-forward and ACKs all work unchanged.
 *
 *   text        UTF-8 bytes
 *   group text  0x01 | group id (8) | message id (8) | UTF-8 bytes
 *   edit        0x09 | group id (8, zeros in a one-to-one chat) | message ref (8) | new UTF-8 text
 *   delete      0x0A | group id (8) | message ref (8)
 *   react       0x0B | group id (8) | message ref (8) | emoji UTF-8 (empty removes the reaction)
 *   seen        0x0C | group id (8) | count (1) | count x message ref (8)   (reader to author: I have read these)
 *   A message ref is the 8 byte id the author gave the message (in groups the message id above).
 *   update      0x03 | group id (8) | key count (0-5) | key count x public key (65)   (admin to members: the full member list without the receiver and without the admin)
 *   removed     0x04 | group id (8)   (admin to a member who was taken out)
 *   left        0x05 | group id (8)   (member to admin: I left; admin to nobody else)
 *   invite      0x02 | group id (8) | key count (1) | name length (1) | name | key count x public key (65)
 *
 * The keys in an invite are the other members of the group (never the receiver), so the receiver can encrypt to them.
 */
object Envelope {
    const val GROUP_TEXT: Byte = 1
    const val INVITE: Byte = 2
    const val UPDATE: Byte = 3
    const val REMOVED: Byte = 4
    const val LEFT: Byte = 5
    const val EDIT: Byte = 9
    const val DELETE: Byte = 10
    const val REACT: Byte = 11
    const val SEEN: Byte = 12
    const val TYPING: Byte = 13
    const val DECLINED: Byte = 14
    const val FILE_OFFER: Byte = 15
    const val FILE_REPLY: Byte = 16
    const val GROUP_FILE_OFFER: Byte = 17
    const val MEMBER_NAME: Byte = 18
    const val FORWARDED: Byte = 19
    const val NODE_ID_SIZE = 8
    const val FILE_SHARE: Byte = 21
    const val FILE_HAVE: Byte = 22
    const val REPLY: Byte = 20
    const val STORY: Byte = 23
    const val STORY_GOT: Byte = 24
    const val STORY_VIEW: Byte = 25
    const val STORY_WANT: Byte = 26
    const val STORY_DELETE: Byte = 27
    const val STORY_LIKE: Byte = 28
    const val STORY_UNLIKE: Byte = 29
    const val MAX_STORY_BYTES = 280
    const val MAX_EMOJI_BYTES = 16
    const val HEART = "\u2764\uFE0F"
    private const val VIDEO_MARK = 1L shl 32
    const val MAX_QUOTE_BYTES = 60
    const val MAX_PERSON_NAME_BYTES = 96
    const val FILE_KEY_SIZE = 32
    const val FILE_ID_SIZE = 8
    const val MAX_FILE_NAME_BYTES = 100
    const val MAX_SEEN_REFS = 30
    const val MESSAGE_ID_SIZE = 8
    const val MAX_EMOJI_BYTES = 16
    const val GROUP_ID_SIZE = 8
    const val KEY_SIZE = 65
    const val MAX_NAME_BYTES = 16
    const val MAX_KEYS = 5

    sealed interface Body
    class Text(val text: String) : Body
    class GroupText(val groupId: ByteArray, val messageId: ByteArray, val text: String) : Body

    /** Changes to an earlier message. [groupId] is all zeros for a one-to-one chat. */
    sealed interface Control : Body {
        val groupId: ByteArray
        val ref: ByteArray
    }

    class Seen(val groupId: ByteArray, val refs: List<ByteArray>) : Body

    /** "I am typing" in a chat. Not stored and not relayed: only meaningful right now, to people in range. */
    class Typing(val groupId: ByteArray) : Body

    fun encodeTyping(groupId: ByteArray): ByteArray {
        require(groupId.size == GROUP_ID_SIZE)
        return byteArrayOf(TYPING) + groupId
    }
    class Edit(override val groupId: ByteArray, override val ref: ByteArray, val text: String) : Control
    class Delete(override val groupId: ByteArray, override val ref: ByteArray) : Control
    class React(override val groupId: ByteArray, override val ref: ByteArray, val emoji: String) : Control
    class Update(val groupId: ByteArray, val memberKeys: List<ByteArray>) : Body
    class Removed(val groupId: ByteArray) : Body
    class Left(val groupId: ByteArray) : Body

    /** "I want to send you this file" (one-to-one chats only). The file itself goes over Nearby Connections. */
    class FileOffer(val fileId: ByteArray, val size: Long, val name: String) : Body

    /** A file offered to a group member. [key] is the one-time key the file is encrypted with, handed to each member inside their own encrypted DM. */
    class GroupFileOffer(val groupId: ByteArray, val fileId: ByteArray, val size: Long, val key: ByteArray, val name: String) : Body

    fun encodeGroupFileOffer(groupId: ByteArray, fileId: ByteArray, size: Long, key: ByteArray, name: String): ByteArray {
        require(groupId.size == GROUP_ID_SIZE && fileId.size == FILE_ID_SIZE && key.size == FILE_KEY_SIZE && size >= 0)
        val sizeBytes = ByteArray(8)
        for (i in 0 until 8) sizeBytes[i] = (size shr (56 - 8 * i)).toByte()
        return byteArrayOf(GROUP_FILE_OFFER) + groupId + fileId + sizeBytes + key + fitUtf8(name, MAX_FILE_NAME_BYTES).toByteArray(Charsets.UTF_8)
    }

    /** Answer to a [FileOffer]. */
    class FileReply(val fileId: ByteArray, val accept: Boolean) : Body

    fun encodeFileOffer(fileId: ByteArray, size: Long, name: String): ByteArray {
        require(fileId.size == FILE_ID_SIZE && size >= 0)
        var sizeBytes = ByteArray(8)
        for (i in 0 until 8) sizeBytes[i] = (size shr (56 - 8 * i)).toByte()
        return byteArrayOf(FILE_OFFER) + fileId + sizeBytes + fitUtf8(name, MAX_FILE_NAME_BYTES).toByteArray(Charsets.UTF_8)
    }

    fun encodeFileReply(fileId: ByteArray, accept: Boolean): ByteArray {
        require(fileId.size == FILE_ID_SIZE)
        return byteArrayOf(FILE_REPLY) + fileId + byteArrayOf(if (accept) 1 else 0)
    }

    /** A group member who received a file: "I have it too, fetch it from me". */
    class FileShare(val fileId: ByteArray) : Body

    /** "I already have this group file." */
    class FileHave(val fileId: ByteArray) : Body

    fun encodeFileShare(fileId: ByteArray): ByteArray {
        require(fileId.size == FILE_ID_SIZE)
        return byteArrayOf(FILE_SHARE) + fileId
    }

    fun encodeFileHave(fileId: ByteArray): ByteArray {
        require(fileId.size == FILE_ID_SIZE)
        return byteArrayOf(FILE_HAVE) + fileId
    }

    /**
     * A story, sent by its author straight to a saved contact in range. [key] is null for a text story; for a photo it is
     * the one-time key of the picture, and [size] its plain size.
     */
    class Story(val storyId: ByteArray, val ts: Long, val size: Long, val key: ByteArray?, val text: String, val style: Int = 0, val video: Boolean = false) : Body

    /** "I have your story", "I saw it", "send me the photo", "I removed it". */
    class StoryNote(val kind: Byte, val storyId: ByteArray, val emoji: String = "") : Body

    fun encodeStory(storyId: ByteArray, ts: Long, size: Long, key: ByteArray?, text: String, style: Int = 0, video: Boolean = false): ByteArray {
        require(storyId.size == FILE_ID_SIZE && size >= 0 && (key == null || key.size == FILE_KEY_SIZE))
        // A video is marked inside the size. Apps without video stories see a size far too big and skip it quietly.
        val head = java.nio.ByteBuffer.allocate(16).putLong(ts).putLong(if (video) size or VIDEO_MARK else size).array()
        // lowest bit: a photo follows; the other bits: the background colour of a text story
        val flags = (style.coerceIn(0, 127) shl 1) or (if (key == null) 0 else 1)
        return byteArrayOf(STORY) + storyId + head + byteArrayOf(flags.toByte()) + (key ?: ByteArray(0)) +
            fitUtf8(text, MAX_STORY_BYTES).toByteArray(Charsets.UTF_8)
    }

    /**
     * A reaction other than the heart travels as a longer STORY_LIKE: apps that do not know reactions drop it quietly
     * (a new message type would show up in their chat as strange text).
     */
    fun encodeStoryNote(kind: Byte, storyId: ByteArray, emoji: String = ""): ByteArray {
        require(storyId.size == FILE_ID_SIZE)
        val extra = if (kind == STORY_LIKE && emoji != HEART) fitUtf8(emoji, MAX_EMOJI_BYTES) else ""
        return byteArrayOf(kind) + storyId + extra.toByteArray(Charsets.UTF_8)
    }

    /** Sent back to whoever tried to add us to a group when we blocked them. */
    class Declined(val groupId: ByteArray) : Body

    /** "My name is ...", sent to the people in a group so they see a name and not a code. */
    class MemberName(val name: String) : Body

    /** A text that was forwarded from another chat. [inner] is the ordinary text or group text. */
    class Forwarded(val inner: Body) : Body

    fun encodeForwarded(inner: ByteArray): ByteArray = byteArrayOf(FORWARDED) + inner

    /** A text that answers an earlier message: who wrote it ([authorId]) and a short piece of it ([quote]). */
    class Reply(val authorId: ByteArray, val quote: String, val inner: Body) : Body

    fun encodeReply(authorId: ByteArray, quote: String, inner: ByteArray): ByteArray {
        require(authorId.size == NODE_ID_SIZE)
        val q = fitUtf8(quote, MAX_QUOTE_BYTES).toByteArray(Charsets.UTF_8)
        return byteArrayOf(REPLY) + authorId + byteArrayOf(q.size.toByte()) + q + inner
    }

    fun encodeMemberName(name: String): ByteArray =
        byteArrayOf(MEMBER_NAME) + fitUtf8(name, MAX_PERSON_NAME_BYTES).toByteArray(Charsets.UTF_8)
    class Invite(val groupId: ByteArray, val name: String, val memberKeys: List<ByteArray>) : Body

    fun encodeText(text: String): ByteArray = text.toByteArray(Charsets.UTF_8)

    fun encodeGroupText(groupId: ByteArray, messageId: ByteArray, text: String): ByteArray {
        require(groupId.size == GROUP_ID_SIZE && messageId.size == MESSAGE_ID_SIZE)
        return byteArrayOf(GROUP_TEXT) + groupId + messageId + text.toByteArray(Charsets.UTF_8)
    }

    fun encodeEdit(groupId: ByteArray, ref: ByteArray, text: String): ByteArray {
        require(groupId.size == GROUP_ID_SIZE && ref.size == MESSAGE_ID_SIZE)
        return byteArrayOf(EDIT) + groupId + ref + text.toByteArray(Charsets.UTF_8)
    }

    fun encodeSeen(groupId: ByteArray, refs: List<ByteArray>): ByteArray {
        require(groupId.size == GROUP_ID_SIZE && refs.size in 1..MAX_SEEN_REFS && refs.all { it.size == MESSAGE_ID_SIZE })
        var out = byteArrayOf(SEEN) + groupId + byteArrayOf(refs.size.toByte())
        refs.forEach { out += it }
        return out
    }

    fun encodeDelete(groupId: ByteArray, ref: ByteArray): ByteArray {
        require(groupId.size == GROUP_ID_SIZE && ref.size == MESSAGE_ID_SIZE)
        return byteArrayOf(DELETE) + groupId + ref
    }

    fun encodeReact(groupId: ByteArray, ref: ByteArray, emoji: String): ByteArray {
        require(groupId.size == GROUP_ID_SIZE && ref.size == MESSAGE_ID_SIZE)
        val e = emoji.toByteArray(Charsets.UTF_8)
        require(e.size <= MAX_EMOJI_BYTES)
        return byteArrayOf(REACT) + groupId + ref + e
    }

    fun encodeInvite(groupId: ByteArray, name: String, memberKeys: List<ByteArray>): ByteArray {
        require(groupId.size == GROUP_ID_SIZE)
        require(memberKeys.size in 1..MAX_KEYS && memberKeys.all { it.size == KEY_SIZE })
        val nameBytes = fitUtf8(name, MAX_NAME_BYTES).toByteArray(Charsets.UTF_8)
        var out = byteArrayOf(INVITE) + groupId + byteArrayOf(memberKeys.size.toByte(), nameBytes.size.toByte()) + nameBytes
        memberKeys.forEach { out += it }
        return out
    }

    fun encodeUpdate(groupId: ByteArray, memberKeys: List<ByteArray>): ByteArray {
        require(groupId.size == GROUP_ID_SIZE && memberKeys.size <= MAX_KEYS && memberKeys.all { it.size == KEY_SIZE })
        var out = byteArrayOf(UPDATE) + groupId + byteArrayOf(memberKeys.size.toByte())
        memberKeys.forEach { out += it }
        return out
    }

    fun encodeLeft(groupId: ByteArray): ByteArray {
        require(groupId.size == GROUP_ID_SIZE)
        return byteArrayOf(LEFT) + groupId
    }

    fun encodeDeclined(groupId: ByteArray): ByteArray {
        require(groupId.size == GROUP_ID_SIZE)
        return byteArrayOf(DECLINED) + groupId
    }

    fun encodeRemoved(groupId: ByteArray): ByteArray {
        require(groupId.size == GROUP_ID_SIZE)
        return byteArrayOf(REMOVED) + groupId
    }

    fun decode(plain: ByteArray): Body? {
        if (plain.isEmpty()) return null
        return when (plain[0]) {
            GROUP_TEXT -> {
                val head = 1 + GROUP_ID_SIZE + MESSAGE_ID_SIZE
                if (plain.size < head + 1) return null
                GroupText(
                    plain.copyOfRange(1, 1 + GROUP_ID_SIZE),
                    plain.copyOfRange(1 + GROUP_ID_SIZE, head),
                    String(plain, head, plain.size - head, Charsets.UTF_8),
                )
            }
            EDIT -> {
                val head = 1 + GROUP_ID_SIZE + MESSAGE_ID_SIZE
                if (plain.size < head + 1) return null
                Edit(
                    plain.copyOfRange(1, 1 + GROUP_ID_SIZE),
                    plain.copyOfRange(1 + GROUP_ID_SIZE, head),
                    String(plain, head, plain.size - head, Charsets.UTF_8),
                )
            }
            TYPING -> {
                if (plain.size != 1 + GROUP_ID_SIZE) return null
                Typing(plain.copyOfRange(1, 1 + GROUP_ID_SIZE))
            }
            SEEN -> {
                val head = 2 + GROUP_ID_SIZE
                if (plain.size < head) return null
                val count = plain[1 + GROUP_ID_SIZE].toInt() and 0xff
                if (count !in 1..MAX_SEEN_REFS || plain.size != head + count * MESSAGE_ID_SIZE) return null
                Seen(
                    plain.copyOfRange(1, 1 + GROUP_ID_SIZE),
                    (0 until count).map { plain.copyOfRange(head + it * MESSAGE_ID_SIZE, head + (it + 1) * MESSAGE_ID_SIZE) },
                )
            }
            DELETE -> {
                val head = 1 + GROUP_ID_SIZE + MESSAGE_ID_SIZE
                if (plain.size != head) return null
                Delete(plain.copyOfRange(1, 1 + GROUP_ID_SIZE), plain.copyOfRange(1 + GROUP_ID_SIZE, head))
            }
            REACT -> {
                val head = 1 + GROUP_ID_SIZE + MESSAGE_ID_SIZE
                if (plain.size < head || plain.size - head > MAX_EMOJI_BYTES) return null
                React(
                    plain.copyOfRange(1, 1 + GROUP_ID_SIZE),
                    plain.copyOfRange(1 + GROUP_ID_SIZE, head),
                    String(plain, head, plain.size - head, Charsets.UTF_8),
                )
            }
            UPDATE -> {
                if (plain.size < 2 + GROUP_ID_SIZE) return null
                val count = plain[1 + GROUP_ID_SIZE].toInt() and 0xff
                if (count > MAX_KEYS || plain.size != 2 + GROUP_ID_SIZE + count * KEY_SIZE) return null
                Update(
                    plain.copyOfRange(1, 1 + GROUP_ID_SIZE),
                    (0 until count).map {
                        val from = 2 + GROUP_ID_SIZE + it * KEY_SIZE
                        plain.copyOfRange(from, from + KEY_SIZE)
                    },
                )
            }
            LEFT -> if (plain.size != 1 + GROUP_ID_SIZE) null else Left(plain.copyOfRange(1, 1 + GROUP_ID_SIZE))
            FILE_OFFER -> {
                val head = 1 + FILE_ID_SIZE + 8
                if (plain.size <= head || plain.size > head + MAX_FILE_NAME_BYTES) return null
                var size = 0L
                for (i in 0 until 8) size = (size shl 8) or (plain[1 + FILE_ID_SIZE + i].toLong() and 0xff)
                if (size < 0) return null
                FileOffer(plain.copyOfRange(1, 1 + FILE_ID_SIZE), size, String(plain, head, plain.size - head, Charsets.UTF_8))
            }
            GROUP_FILE_OFFER -> {
                val head = 1 + GROUP_ID_SIZE + FILE_ID_SIZE + 8 + FILE_KEY_SIZE
                if (plain.size <= head || plain.size > head + MAX_FILE_NAME_BYTES) return null
                var size = 0L
                val sizeAt = 1 + GROUP_ID_SIZE + FILE_ID_SIZE
                for (i in 0 until 8) size = (size shl 8) or (plain[sizeAt + i].toLong() and 0xff)
                if (size < 0) return null
                GroupFileOffer(
                    plain.copyOfRange(1, 1 + GROUP_ID_SIZE),
                    plain.copyOfRange(1 + GROUP_ID_SIZE, sizeAt),
                    size,
                    plain.copyOfRange(sizeAt + 8, head),
                    String(plain, head, plain.size - head, Charsets.UTF_8),
                )
            }
            STORY -> {
                val fixed = 1 + FILE_ID_SIZE + 17
                if (plain.size < fixed) return null
                val nums = java.nio.ByteBuffer.wrap(plain, 1 + FILE_ID_SIZE, 16)
                val ts = nums.getLong()
                val size = nums.getLong()
                val flags = plain[fixed - 1].toInt() and 0xff
                val photo = flags and 1 == 1
                val start = fixed + if (photo) FILE_KEY_SIZE else 0
                if (size < 0 || plain.size < start || plain.size - start > MAX_STORY_BYTES) return null
                val video = photo && size and VIDEO_MARK != 0L
                Story(
                    plain.copyOfRange(1, 1 + FILE_ID_SIZE), ts, if (video) size and VIDEO_MARK.inv() else size,
                    if (photo) plain.copyOfRange(fixed, start) else null,
                    String(plain, start, plain.size - start, Charsets.UTF_8), flags ushr 1, video,
                )
            }
            STORY_LIKE -> if (plain.size !in 1 + FILE_ID_SIZE..1 + FILE_ID_SIZE + MAX_EMOJI_BYTES) null else {
                val at = 1 + FILE_ID_SIZE
                StoryNote(plain[0], plain.copyOfRange(1, at), if (plain.size == at) HEART else String(plain, at, plain.size - at, Charsets.UTF_8))
            }
            STORY_GOT, STORY_VIEW, STORY_WANT, STORY_DELETE, STORY_UNLIKE ->
                if (plain.size != 1 + FILE_ID_SIZE) null else StoryNote(plain[0], plain.copyOfRange(1, plain.size))
            FILE_SHARE -> if (plain.size != 1 + FILE_ID_SIZE) null else FileShare(plain.copyOfRange(1, plain.size))
            FILE_HAVE -> if (plain.size != 1 + FILE_ID_SIZE) null else FileHave(plain.copyOfRange(1, plain.size))
            FILE_REPLY -> {
                if (plain.size != 1 + FILE_ID_SIZE + 1) return null
                FileReply(plain.copyOfRange(1, 1 + FILE_ID_SIZE), plain[1 + FILE_ID_SIZE].toInt() == 1)
            }
            REPLY -> {
                if (plain.size < 1 + NODE_ID_SIZE + 2) return null
                val qLen = plain[1 + NODE_ID_SIZE].toInt() and 0xff
                val start = 2 + NODE_ID_SIZE + qLen
                if (qLen > MAX_QUOTE_BYTES || plain.size <= start) return null
                val inner = decode(plain.copyOfRange(start, plain.size))
                if (inner is Text || inner is GroupText) {
                    Reply(plain.copyOfRange(1, 1 + NODE_ID_SIZE), String(plain, 2 + NODE_ID_SIZE, qLen, Charsets.UTF_8), inner)
                } else {
                    null
                }
            }
            FORWARDED -> decode(plain.copyOfRange(1, plain.size)).let { if (it is Text || it is GroupText) Forwarded(it) else null }
            MEMBER_NAME -> if (plain.size < 2 || plain.size > 1 + MAX_PERSON_NAME_BYTES) null else MemberName(String(plain, 1, plain.size - 1, Charsets.UTF_8))
            DECLINED -> if (plain.size != 1 + GROUP_ID_SIZE) null else Declined(plain.copyOfRange(1, 1 + GROUP_ID_SIZE))
            REMOVED -> if (plain.size != 1 + GROUP_ID_SIZE) null else Removed(plain.copyOfRange(1, 1 + GROUP_ID_SIZE))
            INVITE -> {
                if (plain.size < 1 + GROUP_ID_SIZE + 2) return null
                val count = plain[1 + GROUP_ID_SIZE].toInt() and 0xff
                val nameLen = plain[2 + GROUP_ID_SIZE].toInt() and 0xff
                val nameStart = 3 + GROUP_ID_SIZE
                if (count !in 1..MAX_KEYS || nameLen > MAX_NAME_BYTES) return null
                if (plain.size != nameStart + nameLen + count * KEY_SIZE) return null
                val name = String(plain, nameStart, nameLen, Charsets.UTF_8)
                val keys = (0 until count).map {
                    val from = nameStart + nameLen + it * KEY_SIZE
                    plain.copyOfRange(from, from + KEY_SIZE)
                }
                Invite(plain.copyOfRange(1, 1 + GROUP_ID_SIZE), name, keys)
            }
            else -> Text(String(plain, Charsets.UTF_8))
        }
    }

    /** Cuts [text] so that its UTF-8 form is at most [maxBytes], never in the middle of a character. */
    fun fitUtf8(text: String, maxBytes: Int): String {
        var bytes = 0
        val out = StringBuilder()
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            val n = String(Character.toChars(cp)).toByteArray(Charsets.UTF_8).size
            if (bytes + n > maxBytes) break
            out.appendCodePoint(cp)
            bytes += n
            i += Character.charCount(cp)
        }
        return out.toString()
    }
}
