package com.offgrid.chat.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Handler
import com.offgrid.chat.crypto.Crypto
import com.offgrid.chat.mesh.Envelope
import com.offgrid.chat.util.Hex
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.Executors

/** One story: a short text, or a photo or short video with an optional caption. It disappears 24 hours after it was made. */
data class Story(
    val id: String,
    /** Node id of who made it; [mine] stories carry this phone's id. */
    val authorId: String,
    val mine: Boolean,
    val ts: Long,
    val text: String,
    val photo: Boolean,
    val size: Long = 0,
    /** Photo stories: the one-time key (hex). */
    val key: String? = null,
    /** Photo stories: where the picture is, once it is on this phone. */
    val path: String? = null,
    /** Incoming: opened on this phone. */
    val seen: Boolean = false,
    /** Mine: contacts whose phone has it, and contacts who opened it. */
    val got: Set<String> = emptySet(),
    val views: Set<String> = emptySet(),
    /** Text stories: background colour, 0 for automatic. */
    val style: Int = 0,
    /** Mine: the emoji each contact reacted with. */
    val reactions: Map<String, String> = emptyMap(),
    /** Incoming: my reaction, empty for none. */
    val reaction: String = "",
    /** Incoming: reactions already written into the chat, so tapping again does not repeat them. */
    val told: Set<String> = emptySet(),
    /** A short video; [photo] is also true, as both are a file fetched from the author. */
    val video: Boolean = false,
) {
    /** The still picture of this story on this phone. */
    val thumb: String? get() = if (video) path?.removeSuffix(".mp4")?.plus(".jpg") else path

    fun expired(now: Long = System.currentTimeMillis()) = now - ts >= LIFE_MS

    companion object {
        const val LIFE_MS = 24 * 60 * 60_000L
    }
}

/**
 * Stories go only between saved contacts, and only straight from the author's phone to a phone in Bluetooth range:
 * they are never relayed. The words travel like a tiny message; a photo is encrypted once and fetched over Nearby
 * Connections. Everything except the public functions marked "any thread" runs on the engine thread.
 */
class StoryCenter(
    private val app: Context,
    private val handler: Handler,
    private val dir: File,
    private val host: Host,
) {
    interface Host {
        val myId: String
        fun contacts(): List<Contact>
        fun blocked(): Set<String>
        fun nearbyIds(): Set<String>
        /** Only to phones in range, not kept. */
        fun sendNow(contact: Contact, plain: ByteArray)
        /** Like a message: kept and relayed until it arrives. */
        fun sendKept(contact: Contact, plain: ByteArray)
        fun canTransfer(): Boolean
        fun serve(fileId: String, encrypted: File)
        fun stopServing(fileId: String)
        fun fetch(fileId: String, part: File, expected: Long)
        fun stopFetching(fileId: String)
        /** No file or photo is moving or waiting to. */
        fun transferIdle(): Boolean
        /** A file from a chat is on its way right now. */
        fun fileMoving(): Boolean
    }

    private val index = File(dir, "stories.json")
    private val media = File(dir, "stories").apply { mkdirs() }
    private val _stories = MutableStateFlow(load())
    val stories: StateFlow<List<Story>> = _stories.asStateFlow()

    private val fetching = HashMap<String, Runnable>() // story id -> give up
    private val wanting = HashMap<String, HashSet<String>>() // my story id -> contacts fetching the photo
    private val serving = HashMap<String, Runnable>() // my story id -> stop
    private val offered = HashMap<String, Long>() // "story|contact" -> when it was last offered
    private val opening = HashSet<String>() // stories being unlocked on another thread
    private val unlocker = Executors.newSingleThreadExecutor()

    init {
        handler.post(object : Runnable {
            override fun run() {
                tick()
                handler.postDelayed(this, TICK_MS)
            }
        })
    }

    private fun sealedFile(id: String) = File(media, "$id.enc")
    private fun pictureFile(id: String) = File(media, "$id.jpg")
    private fun partFile(id: String) = File(media, "$id.part")
    private fun videoFile(id: String) = File(media, "$id.mp4")

    /** Offers my stories to contacts in range that do not have them yet, and throws away old ones. */
    fun tick() {
        val now = System.currentTimeMillis()
        _stories.value.filter { it.expired(now) }.forEach { remove(it.id) }
        val near = host.nearbyIds()
        val blocked = host.blocked()
        val targets = host.contacts().filter { it.idHex in near && it.idHex !in blocked }
        // newest first, so what was just shared is not stuck behind older photos
        _stories.value.filter { it.mine }.sortedByDescending { it.ts }.forEach { s ->
            val plain = Envelope.encodeStory(Hex.decode(s.id), s.ts, s.size, s.key?.let { Hex.decode(it) }, s.text, s.style, s.video)
            // not every round: repeating it too often crowds out chat messages on the radio
            targets.filter { it.idHex !in s.got && now - (offered["${s.id}|${it.idHex}"] ?: 0L) >= OFFER_AGAIN_MS }.forEach {
                offered["${s.id}|${it.idHex}"] = now
                host.sendNow(it, plain)
            }
        }
    }

    // ---- my stories (any thread)

    fun postText(text: String, style: Int = 0): String? {
        val clean = text.trim()
        if (clean.isEmpty()) return "Write something first."
        if (clean.toByteArray(Charsets.UTF_8).size > Envelope.MAX_STORY_BYTES) return "That is too long for a story."
        handler.post {
            val id = Hex.encode(Crypto.randomBytes(Envelope.FILE_ID_SIZE))
            add(Story(id, host.myId, mine = true, ts = System.currentTimeMillis(), text = clean, photo = false, style = style))
        }
        return null
    }

    /** Slow (decodes a picture): call away from the main thread. */
    fun postPhoto(uri: Uri, caption: String): String? {
        val jpeg = shrink(uri) ?: return "Could not read that photo."
        val id = Crypto.randomBytes(Envelope.FILE_ID_SIZE)
        val idHex = Hex.encode(id)
        val key = Crypto.randomBytes(Envelope.FILE_KEY_SIZE)
        try {
            pictureFile(idHex).writeBytes(jpeg)
            sealedFile(idHex).writeBytes(Crypto.seal(key, jpeg, id + Hex.decode(host.myId)))
        } catch (_: Exception) {
            pictureFile(idHex).delete()
            sealedFile(idHex).delete()
            return "Not enough space on this phone."
        }
        handler.post {
            add(
                Story(
                    idHex, host.myId, mine = true, ts = System.currentTimeMillis(),
                    text = Envelope.fitUtf8(caption.trim(), Envelope.MAX_STORY_BYTES), photo = true,
                    size = jpeg.size.toLong(), key = Hex.encode(key), path = pictureFile(idHex).absolutePath,
                ),
            )
        }
        return null
    }

    /** [file] is the already shortened MP4. Slow: call away from the main thread. */
    fun postVideo(file: File, caption: String): String? {
        if (file.length() == 0L) return "Could not read that video."
        if (file.length() > MAX_VIDEO_BYTES) return "That video is too big for a story."
        val id = Crypto.randomBytes(Envelope.FILE_ID_SIZE)
        val idHex = Hex.encode(id)
        val key = Crypto.randomBytes(Envelope.FILE_KEY_SIZE)
        val size: Long
        try {
            val bytes = file.readBytes()
            size = bytes.size.toLong()
            videoFile(idHex).writeBytes(bytes)
            sealedFile(idHex).writeBytes(Crypto.seal(key, bytes, id + Hex.decode(host.myId)))
            makeThumb(idHex)
        } catch (_: Exception) {
            deleteFiles(idHex)
            return "Not enough space on this phone."
        }
        handler.post {
            add(
                Story(
                    idHex, host.myId, mine = true, ts = System.currentTimeMillis(),
                    text = Envelope.fitUtf8(caption.trim(), Envelope.MAX_STORY_BYTES), photo = true,
                    size = size, key = Hex.encode(key), path = videoFile(idHex).absolutePath, video = true,
                ),
            )
        }
        return null
    }

    /** A first frame for the round picture in the list. */
    private fun makeThumb(id: String) {
        val frame = frame { it.setDataSource(videoFile(id).absolutePath) } ?: return
        try {
            pictureFile(id).outputStream().use { frame.compress(Bitmap.CompressFormat.JPEG, 70, it) }
        } catch (_: Exception) {
        }
    }

    private fun frame(source: (MediaMetadataRetriever) -> Unit): Bitmap? {
        val r = MediaMetadataRetriever()
        return try {
            source(r)
            r.getFrameAtTime(0)
        } catch (_: Exception) {
            null
        } catch (_: OutOfMemoryError) {
            null
        } finally {
            r.release()
        }
    }

    fun delete(id: String) {
        handler.post {
            val s = find(id) ?: return@post
            if (s.mine) {
                val note = Envelope.encodeStoryNote(Envelope.STORY_DELETE, Hex.decode(id))
                host.contacts().filter { it.idHex in s.got }.forEach { host.sendKept(it, note) }
            }
            remove(id)
        }
    }

    fun markSeen(id: String) {
        handler.post {
            val s = find(id) ?: return@post
            if (s.mine || s.seen) return@post
            change(id) { it.copy(seen = true) }
            val author = host.contacts().firstOrNull { it.idHex == s.authorId } ?: return@post
            host.sendKept(author, Envelope.encodeStoryNote(Envelope.STORY_VIEW, Hex.decode(id)))
        }
    }

    /** React to a contact's story; an empty [emoji] takes the reaction back. */
    fun react(id: String, emoji: String) {
        handler.post {
            val s = find(id) ?: return@post
            if (s.mine || s.reaction == emoji) return@post
            val author = host.contacts().firstOrNull { it.idHex == s.authorId } ?: return@post
            change(id) { it.copy(reaction = emoji, told = if (emoji.isEmpty()) it.told else it.told + emoji) }
            val kind = if (emoji.isEmpty()) Envelope.STORY_UNLIKE else Envelope.STORY_LIKE
            host.sendKept(author, Envelope.encodeStoryNote(kind, Hex.decode(id), emoji))
        }
    }

    /** Someone was blocked or removed: their stories go away. */
    fun dropAuthor(authorId: String) {
        handler.post { _stories.value.filter { !it.mine && it.authorId == authorId }.forEach { remove(it.id) } }
    }

    // ---- from other phones (engine thread)

    fun onStory(from: Contact, body: Envelope.Story) {
        val id = Hex.encode(body.storyId)
        val now = System.currentTimeMillis()
        // a phone with a wrong clock cannot make a story live longer than a day here
        val ts = minOf(body.ts, now)
        if (now - ts >= Story.LIFE_MS || body.size > if (body.video) MAX_VIDEO_BYTES else MAX_PHOTO_BYTES) return
        var s = find(id)
        if (s == null) {
            s = Story(id, from.idHex, mine = false, ts = ts, text = body.text, photo = body.key != null, size = body.size, key = body.key?.let { Hex.encode(it) }, style = body.style, video = body.video)
            add(s)
            FileLog.add("story", id, "new story from ${from.idHex.take(6)}, photo=${s.photo}, can fetch now=${host.canTransfer()}")
        }
        if (s.mine || s.authorId != from.idHex || id in opening) return
        if (!s.photo || s.path != null) {
            host.sendNow(from, Envelope.encodeStoryNote(Envelope.STORY_GOT, body.storyId))
        // one photo at a time, and never ahead of a file the person is sending or receiving
        } else if (host.canTransfer() && (id in fetching || (fetching.isEmpty() && host.transferIdle()))) {
            host.sendNow(from, Envelope.encodeStoryNote(Envelope.STORY_WANT, body.storyId))
            if (id !in fetching) {
                giveUpLater(id)
                FileLog.add("story", id, "asking for the photo")
                host.fetch(id, partFile(id), s.size + Crypto.SEAL_OVERHEAD)
            }
        }
    }

    private fun giveUpLater(id: String) {
        fetching.remove(id)?.let { handler.removeCallbacks(it) }
        val giveUp = Runnable {
            fetching.remove(id)
            host.stopFetching(id)
        }
        fetching[id] = giveUp
        handler.postDelayed(giveUp, FETCH_MS)
    }

    /** Bytes of a story photo are arriving: do not give up on it. */
    fun onProgress(id: String) {
        if (id in fetching) giveUpLater(id)
    }

    fun onNote(from: Contact, kind: Byte, storyId: ByteArray, emoji: String = "") {
        val id = Hex.encode(storyId)
        val s = find(id) ?: return
        if (kind == Envelope.STORY_DELETE) {
            if (!s.mine && s.authorId == from.idHex) remove(id)
            return
        }
        if (!s.mine) return
        when (kind) {
            Envelope.STORY_GOT -> change(id) { it.copy(got = it.got + from.idHex) }
            Envelope.STORY_VIEW -> change(id) { it.copy(got = it.got + from.idHex, views = it.views + from.idHex) }
            Envelope.STORY_LIKE -> change(id) {
                it.copy(got = it.got + from.idHex, views = it.views + from.idHex, reactions = it.reactions + (from.idHex to emoji))
            }
            Envelope.STORY_UNLIKE -> change(id) { it.copy(reactions = it.reactions - from.idHex) }
            Envelope.STORY_WANT -> {
                // chat files go first: the story is offered again a little later
                if (!s.photo || !host.canTransfer() || host.fileMoving() || !sealedFile(id).exists()) return
                // A phone fetches one photo at a time, so asking for this one means it gave up on any other.
                wanting.keys.filter { it != id }.forEach { other ->
                    val who = wanting[other] ?: return@forEach
                    who.remove(from.idHex)
                    if (who.isEmpty()) stopServingNow(other)
                }
                if (wanting.keys.any { it != id }) return // someone else is still getting another photo
                val first = wanting[id] == null
                wanting.getOrPut(id) { HashSet() }.add(from.idHex)
                if (first) {
                    FileLog.add("story", id, "offering the photo to ${from.idHex.take(6)}")
                    host.serve(id, sealedFile(id))
                }
                stopServingAfter(id, SERVE_MS)
            }
        }
    }

    private fun stopServingNow(id: String) {
        serving.remove(id)?.let { handler.removeCallbacks(it) }
        wanting.remove(id)
        host.stopServing(id)
    }

    // ---- photo transfer (engine thread unless said)

    /** Any thread: does this transfer id belong to a story? */
    fun owns(fileId: String) = _stories.value.any { it.id == fileId }

    fun onMemberSent(id: String, memberId: String) {
        FileLog.add("story", id, "photo delivered to ${memberId.take(6)}")
        change(id) { it.copy(got = it.got + memberId) }
        // that phone is free now: the next round offers it the rest without waiting
        offered.keys.removeAll { it.endsWith("|$memberId") }
        val set = wanting[id] ?: return
        set.remove(memberId)
        if (set.isEmpty()) stopServingAfter(id, 2_000L)
    }

    private fun stopServingAfter(id: String, ms: Long) {
        serving.remove(id)?.let { handler.removeCallbacks(it) }
        val stop = Runnable {
            serving.remove(id)
            wanting.remove(id)
            host.stopServing(id)
            // offer the next photo straight away instead of waiting for the next round
            if (ms > 0) tick()
        }
        serving[id] = stop
        handler.postDelayed(stop, ms)
    }

    /** Unlocking a video takes a moment, so it happens aside: messages must not wait for it. */
    fun onReceived(id: String, encrypted: File) {
        fetching.remove(id)?.let { handler.removeCallbacks(it) }
        val s = find(id)
        val key = s?.key
        if (s == null || key == null) {
            encrypted.delete()
            return
        }
        opening.add(id)
        val target = if (s.video) videoFile(id) else pictureFile(id)
        unlocker.execute {
            val ok = try {
                val plain = Crypto.open(Hex.decode(key), encrypted.readBytes(), Hex.decode(id) + Hex.decode(s.authorId))
                if (plain != null) {
                    target.writeBytes(plain)
                    if (s.video) makeThumb(id)
                }
                plain != null
            } catch (_: Throwable) {
                false
            } finally {
                encrypted.delete()
            }
            handler.post {
                opening.remove(id)
                if (find(id) == null) {
                    deleteFiles(id) // deleted or expired meanwhile
                } else if (ok) {
                    change(id) { it.copy(path = target.absolutePath) }
                    FileLog.add("story", id, if (s.video) "video is here" else "photo is here")
                    host.contacts().firstOrNull { it.idHex == s.authorId }
                        ?.let { host.sendNow(it, Envelope.encodeStoryNote(Envelope.STORY_GOT, Hex.decode(id))) }
                } else {
                    target.delete()
                }
            }
        }
    }

    fun onFailed(id: String) {
        FileLog.add("story", id, "photo transfer failed, will ask again")
        fetching.remove(id)?.let { handler.removeCallbacks(it) }
    }

    // ---- storage

    private fun find(id: String) = _stories.value.firstOrNull { it.id == id }

    private fun add(s: Story) {
        var list = _stories.value + s
        // oldest of the same person goes when they have too many
        val theirs = list.filter { it.authorId == s.authorId }.sortedBy { it.ts }
        val extra = theirs.take((theirs.size - MAX_PER_PERSON).coerceAtLeast(0)).map { it.id }.toSet()
        extra.forEach { deleteFiles(it) }
        list = list.filter { it.id !in extra }
        _stories.value = list
        save()
        if (s.mine) tick()
    }

    private fun change(id: String, how: (Story) -> Story) {
        val old = find(id) ?: return
        val new = how(old)
        if (new == old) return
        _stories.value = _stories.value.map { if (it.id == id) new else it }
        save()
    }

    private fun remove(id: String) {
        fetching.remove(id)?.let {
            handler.removeCallbacks(it)
            host.stopFetching(id)
        }
        if (serving.containsKey(id)) stopServingAfter(id, 0L)
        deleteFiles(id)
        _stories.value = _stories.value.filter { it.id != id }
        save()
    }

    private fun deleteFiles(id: String) {
        sealedFile(id).delete()
        pictureFile(id).delete()
        partFile(id).delete()
        videoFile(id).delete()
    }

    private fun save() {
        val arr = JSONArray()
        _stories.value.forEach {
            arr.put(
                JSONObject().put("id", it.id).put("author", it.authorId).put("mine", it.mine).put("ts", it.ts)
                    .put("text", it.text).put("photo", it.photo).put("size", it.size).put("key", it.key ?: "")
                    .put("path", it.path ?: "").put("seen", it.seen).put("style", it.style).put("reaction", it.reaction)
                    .put("reactions", JSONObject(it.reactions)).put("told", JSONArray(it.told.toList())).put("video", it.video)
                    .put("got", JSONArray(it.got.toList())).put("views", JSONArray(it.views.toList())),
            )
        }
        try {
            val tmp = File(dir, "stories.json.tmp")
            tmp.writeText(arr.toString())
            if (!tmp.renameTo(index)) index.writeText(arr.toString())
        } catch (_: Exception) {
        }
    }

    private fun load(): List<Story> = try {
        if (!index.exists()) {
            emptyList()
        } else {
            val arr = JSONArray(index.readText())
            fun set(a: JSONArray) = (0 until a.length()).map { a.getString(it) }.toSet()
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                Story(
                    o.getString("id"), o.getString("author"), o.getBoolean("mine"), o.getLong("ts"), o.getString("text"),
                    o.getBoolean("photo"), o.getLong("size"), o.getString("key").ifEmpty { null },
                    o.getString("path").ifEmpty { null }, o.getBoolean("seen"),
                    set(o.getJSONArray("got")), set(o.getJSONArray("views")), o.optInt("style", 0),
                    // hearts saved by an earlier version count as reactions
                    o.optJSONObject("reactions")?.let { r -> r.keys().asSequence().associateWith { r.getString(it) } }
                        ?: o.optJSONArray("likes")?.let { set(it) }.orEmpty().associateWith { Envelope.HEART },
                    o.optString("reaction", if (o.optBoolean("liked")) Envelope.HEART else ""),
                    o.optJSONArray("told")?.let { set(it) }.orEmpty(), o.optBoolean("video"),
                )
            }.filter { !it.expired() }
        }
    } catch (_: Exception) {
        emptyList()
    }

    /** The picture, upright and at most [MAX_SIDE] pixels on its long side, as JPEG. */
    private fun shrink(uri: Uri): ByteArray? = preview(uri, MAX_SIDE)?.let {
        val out = ByteArrayOutputStream()
        it.compress(Bitmap.CompressFormat.JPEG, 80, out)
        out.toByteArray()
    }

    /** The photo turned the right way up, at most [side] pixels on its long side. Slow: not for the main thread. */
    fun preview(uri: Uri, side: Int): Bitmap? = if (isVideo(uri)) {
        frame { it.setDataSource(app, uri) }?.let {
            val scale = minOf(1f, side.toFloat() / maxOf(it.width, it.height))
            Bitmap.createScaledBitmap(it, (it.width * scale).toInt().coerceAtLeast(1), (it.height * scale).toInt().coerceAtLeast(1), true)
        }
    } else {
        picture(uri, side)
    }

    fun isVideo(uri: Uri) = app.contentResolver.getType(uri)?.startsWith("video/") == true

    private fun picture(uri: Uri, side: Int): Bitmap? = try {
        fun open() = app.contentResolver.openInputStream(uri)
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        open()?.use { BitmapFactory.decodeStream(it, null, bounds) }
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= side) sample *= 2
        val raw = open()?.use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample }) }
        if (raw == null) {
            null
        } else {
            val turn = when (open()?.use { ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1) }) {
                ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                else -> 0f
            }
            val scale = minOf(1f, side.toFloat() / maxOf(raw.width, raw.height))
            val m = Matrix().apply {
                postScale(scale, scale)
                postRotate(turn)
            }
            Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, m, true)
        }
    } catch (_: Exception) {
        null
    } catch (_: OutOfMemoryError) {
        null
    }

    companion object {
        const val MAX_SIDE = 1280
        const val MAX_PHOTO_BYTES = 3_000_000L
        const val MAX_VIDEO_BYTES = 10_000_000L
        const val VIDEO_MS = 30_000L
        const val MAX_PER_PERSON = 10
        const val TICK_MS = 10_000L
        const val FETCH_MS = 30_000L
        const val SERVE_MS = 45_000L
        const val OFFER_AGAIN_MS = 30_000L
    }
}
