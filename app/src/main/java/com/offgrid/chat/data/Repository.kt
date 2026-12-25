package com.offgrid.chat.data

import android.Manifest
import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.os.Build
import android.os.CancellationSignal
import android.os.Handler
import android.net.Uri
import android.os.HandlerThread
import android.os.Looper
import android.provider.OpenableColumns
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.offgrid.chat.MainActivity
import com.offgrid.chat.OffgridApp
import com.offgrid.chat.R
import com.offgrid.chat.crypto.Backup
import com.offgrid.chat.crypto.ContactCard
import com.offgrid.chat.crypto.Crypto
import com.offgrid.chat.crypto.Identity
import com.offgrid.chat.mesh.BleTransport
import com.offgrid.chat.mesh.Envelope
import com.offgrid.chat.mesh.ForwardStore
import com.offgrid.chat.mesh.Packet
import com.offgrid.chat.mesh.PacketType
import com.offgrid.chat.mesh.Router
import com.offgrid.chat.util.Hex
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.ByteBuffer
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * App-wide state and the glue between the UI, the [Router] and the BLE transport.
 * Everything that touches the router or the disk runs on one background thread.
 */
class Repository(private val app: Context) : Router.Host, BleTransport.Listener {
    val identity = Identity(app)
    private val storage = Storage(File(app.filesDir, "data"))
    private val thread = HandlerThread("offgrid-engine").apply { start() }
    private val handler = Handler(thread.looper)
    private val forwardStore = ForwardStore()
    // Up here on purpose: the engine thread can use these while the rest of this class is still being set up.
    private val pendingSaves = ConcurrentHashMap<Runnable, Runnable>()
    /** Links made for a file transfer, which carry messages while they last. */
    private val nearbyLinks: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val router = Router(identity.id, this, forwardStore)

    /** Every 30 s ask neighbours for anything we are missing (covers messages that arrived before we could read them). */
    private val resyncTask = object : Runnable {
        override fun run() {
            try {
                router.resyncAll()
            } finally {
                handler.postDelayed(this, RESYNC_MS)
            }
        }
    }
    init {
        handler.postDelayed(resyncTask, RESYNC_MS)
    }

    @Volatile
    var transport: BleTransport? = null

    private val _foreground = MutableStateFlow(false)
    /** True while the app is on screen. Chats that are open then count as read. */
    val foreground: StateFlow<Boolean> = _foreground.asStateFlow()

    var appInForeground: Boolean
        get() = _foreground.value
        set(value) {
            _foreground.value = value
            FileLog.add("app", null, if (value) "app opened (on screen)" else "app went to background")
            transport?.setFast(value && !fileBusy) // fast Bluetooth discovery only while the app is on screen
        }

    /** Set while a backup is being restored so nothing overwrites the restored files. */
    @Volatile
    private var restoring = false

    private val _name = MutableStateFlow(storage.name)
    val name: StateFlow<String> = _name.asStateFlow()

    private val _contacts = MutableStateFlow(storage.loadContacts())
    val contacts: StateFlow<List<Contact>> = _contacts.asStateFlow()

    private val _requests = MutableStateFlow(storage.loadRequests())
    /** Messages from people who are not contacts yet. The user accepts or blocks them. */
    val requests: StateFlow<List<MessageRequest>> = _requests.asStateFlow()

    private val _groups = MutableStateFlow(storage.loadGroups())
    val groups: StateFlow<List<Group>> = _groups.asStateFlow()

    private val _readAt = MutableStateFlow(initialReadTimes())
    /** When each conversation was last open. Incoming messages newer than this are unread. */
    val readAt: StateFlow<Map<String, Long>> = _readAt.asStateFlow()

    private fun initialReadTimes(): Map<String, Long> {
        if (storage.readTimesExist()) return storage.loadReadTimes()
        // First start of a version that counts unread: everything already stored counts as read.
        val now = System.currentTimeMillis()
        return (storage.loadMessages().map { it.contactId }.toSet()).associateWith { now }
    }

    /** Group ids of messages sent to several members: any member's ACK marks the message delivered. */
    private val ackMap = object : LinkedHashMap<String, String>(64, 0.75f, false) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?): Boolean = size > 2000
    }

    private val _muted = MutableStateFlow(storage.loadMuted())
    /** Chats you muted: still delivered and counted as unread, but no notification. */
    val muted: StateFlow<Set<String>> = _muted.asStateFlow()

    fun toggleMute(chatId: String) {
        _muted.update { if (it.contains(chatId)) it - chatId else it + chatId }
        scheduleSave(saveMuted)
        if (_muted.value.contains(chatId)) cancelNotification(chatId)
    }

    private val _haptics = MutableStateFlow(storage.loadHaptics())
    /** Whether the app gives short vibrations on press and hold, swipe and similar. */
    val haptics: StateFlow<Boolean> = _haptics.asStateFlow()

    fun setHaptics(on: Boolean) {
        _haptics.value = on
        storage.saveHaptics(on)
    }

    private val _favorites = MutableStateFlow(storage.loadFavorites())
    /** Chats marked as favourite (contact id or group chat id). */
    val favorites: StateFlow<Set<String>> = _favorites.asStateFlow()

    private val _lists = MutableStateFlow(storage.loadLists())
    /** Lists the person made to sort their chats. */
    val lists: StateFlow<List<ChatList>> = _lists.asStateFlow()

    private val _pinned = MutableStateFlow(storage.loadPinned())
    /** Chats pinned to the top of the list, in the order they were pinned (at most [MAX_PINNED]). */
    val pinned: StateFlow<List<String>> = _pinned.asStateFlow()

    private val saveLists = Runnable { storage.saveLists(_favorites.value, _lists.value, _pinned.value) }

    /** Pins or unpins a chat. Returns an error text when 3 are already pinned, otherwise null. */
    fun togglePin(chatId: String): String? {
        // forget pins of chats that no longer exist, so they do not use up the limit
        val alive = _contacts.value.map { it.idHex }.toSet() + _groups.value.map { it.chatId }
        _pinned.update { list -> list.filter { it in alive } }
        if (chatId !in _pinned.value && _pinned.value.size >= MAX_PINNED) return "You can pin at most $MAX_PINNED chats."
        _pinned.update { if (chatId in it) it - chatId else it + chatId }
        scheduleSave(saveLists)
        return null
    }

    fun toggleFavorite(chatId: String) {
        _favorites.update { if (it.contains(chatId)) it - chatId else it + chatId }
        scheduleSave(saveLists)
    }

    /** Makes a new list. Returns an error text, or null when it worked. */
    fun createList(name: String): String? {
        val n = name.filter { !it.isISOControl() }.trim()
        if (n.isEmpty()) return "Give the list a name."
        if (n.length > 20) return "Use at most 20 letters."
        if (n.equals("All", true) || n.equals("Unread", true) || n.equals("Groups", true) || n.equals("Favorites", true) || n.equals("Favourites", true)) return "That name is already used."
        if (_lists.value.any { it.name.equals(n, true) }) return "You already have a list with that name."
        if (_lists.value.size >= 10) return "You can have up to 10 lists."
        _lists.update { it + ChatList(n, emptySet()) }
        scheduleSave(saveLists)
        return null
    }

    fun deleteList(name: String) {
        _lists.update { l -> l.filter { it.name != name } }
        scheduleSave(saveLists)
    }

    fun toggleInList(name: String, chatId: String) {
        _lists.update { l -> l.map { if (it.name == name) ChatList(name, if (chatId in it.ids) it.ids - chatId else it.ids + chatId) else it } }
        scheduleSave(saveLists)
    }

    private val _known = MutableStateFlow(storage.loadNames())
    /** Names group members told us about themselves. Shown instead of a code for people who are not contacts. */
    val knownNames: StateFlow<Map<String, String>> = _known.asStateFlow()

    private val _blocked = MutableStateFlow(storage.loadBlocked())
    /** People you blocked: id to name. */
    val blocked: StateFlow<Map<String, String>> = _blocked.asStateFlow()

    private val _nearby = MutableStateFlow<List<NearbyPeer>>(emptyList())
    /** Phones in Bluetooth range right now that have introduced themselves. */
    val nearby: StateFlow<List<NearbyPeer>> = _nearby.asStateFlow()

    // engine thread only
    private val linkPeers = HashMap<String, NearbyPeer>()
    private val introCache = object : LinkedHashMap<String, NearbyPeer>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, NearbyPeer>?): Boolean = size > 200
    }

    private val _messages = MutableStateFlow(storage.loadMessages().groupBy { it.contactId })
    val messages: StateFlow<Map<String, List<Msg>>> = _messages.asStateFlow()

    private val _alerts = MutableStateFlow(storage.loadAlerts())
    val alerts: StateFlow<List<SosAlert>> = _alerts.asStateFlow()

    private val _peers = MutableStateFlow(0)
    val peerCount: StateFlow<Int> = _peers.asStateFlow()

    private val _meshError = MutableStateFlow<String?>(null)
    /** Non-null when the background mesh service could not start. Shown as a banner. */
    val meshError: StateFlow<String?> = _meshError.asStateFlow()

    fun setMeshError(message: String?) {
        _meshError.value = message
    }

    private val _sosSentAt = MutableStateFlow(0L)
    val sosSentAt: StateFlow<Long> = _sosSentAt.asStateFlow()

    init {
        forwardStore.load(storage.loadForward())
        forwardStore.onChange = { scheduleSave(saveForward) }
    }

    // ------------------------------------------------------------ profile + contacts

    fun setName(value: String) {
        val clean = value.trim().take(24)
        if (clean.isEmpty()) return
        storage.name = clean
        _name.value = clean
    }

    fun myCard(): String = ContactCard.encode(_name.value.ifBlank { "anon" }, identity.publicRaw)

    /** Returns an error message, or null when the contact was added. */
    fun addContact(cardText: String): String? {
        val (name, pub) = ContactCard.decode(cardText) ?: return "That is not a valid OFFGRID contact code."
        val id = Hex.encode(Crypto.idOf(pub))
        if (id == identity.idHex) return "That is your own code."
        if (_contacts.value.any { it.idHex == id }) return "Already in your contacts."
        _contacts.update { it + Contact(id, name, pub) }
        scheduleSave(saveContacts)
        clearRequest(id)
        handler.post { router.resyncAll() } // ask neighbours for messages that arrived before this contact existed
        return null
    }

    /** Deletes the files and pictures that belong to messages about to be removed from this phone. */
    /** A transfer that is waiting or moving must not carry on for a message that is being removed. */
    private fun stopTransfer(m: Msg) {
        if (FileState.inFlight(m.fstate)) m.fid?.let { cancelFile(it) }
    }

    private fun dropFilesOf(chatId: String) {
        _messages.value[chatId]?.forEach { m ->
            stopTransfer(m)
            m.fpath?.let { File(it).delete() }
            m.fid?.let { thumbFile(it).delete() }
        }
    }

    fun removeContact(idHex: String) {
        stories.dropAuthor(idHex)
        dropFilesOf(idHex)
        _contacts.update { list -> list.filter { it.idHex != idHex } }
        _messages.update { it - idHex }
        scheduleSave(saveContacts)
        scheduleSave(saveMessages)
        cancelNotification(idHex)
    }

    // ------------------------------------------------------------ groups

    /** Returns an error message, or null when the group was created. The group is then in [groups]. */
    fun createGroup(rawName: String, memberIds: List<String>): String? {
        val name = Envelope.fitUtf8(rawName.filter { !it.isISOControl() }.trim(), Envelope.MAX_NAME_BYTES)
        if (name.isEmpty()) return "Give the group a name."
        val ids = memberIds.distinct()
        if (ids.size < Group.MIN_OTHERS) return "Pick at least ${Group.MIN_OTHERS} contacts."
        if (ids.size > Group.MAX_OTHERS) return "A group has at most ${Group.MAX_OTHERS + 1} people including you."
        if (_groups.value.size >= MAX_GROUPS) return "Too many groups. Delete one first."
        val members = ids.map { id ->
            val c = _contacts.value.firstOrNull { it.idHex == id } ?: return "A selected contact no longer exists."
            GroupMember(c.idHex, c.pub)
        }
        val group = Group(Hex.encode(Crypto.randomBytes(Envelope.GROUP_ID_SIZE)), name, members, adminId = identity.idHex)
        _groups.update { it + group }
        scheduleSave(saveGroups)
        handler.post {
            val gid = Hex.decode(group.idHex)
            for (member in group.members) {
                val keys = group.members.filter { it !== member }.map { it.pub }
                sendEncrypted(member, Envelope.encodeInvite(gid, group.name, keys))
            }
        }
        shareNameWithGroup(group)
        return null
    }

    // ------------------------------------------------------------ edit, delete, react, forward

    /** Engine thread. An edit, delete or reaction from [senderHex] for one of the messages in a chat. */
    private fun handleControl(body: Envelope.Control, senderHex: String, contact: Contact?): Boolean {
        val oneToOne = body.groupId.all { it == 0.toByte() }
        val chatId: String
        if (oneToOne) {
            if (contact == null && _requests.value.none { it.idHex == senderHex }) return false
            chatId = senderHex
        } else {
            val gid = Hex.encode(body.groupId)
            val group = _groups.value.firstOrNull { it.idHex == gid } ?: return false
            if (group.members.none { it.idHex == senderHex }) return true
            chatId = group.chatId
        }
        val ref = Hex.encode(body.ref)
        val msg = _messages.value[chatId].orEmpty().firstOrNull { it.ref == ref } ?: return false // original may still be on its way
        if (body is Envelope.React) {
            updateMessage(chatId, ref) { m ->
                m.copy(reactions = if (body.emoji.isEmpty()) m.reactions - senderHex else m.reactions + (senderHex to body.emoji))
            }
            return true
        }
        // Only the author can change or remove a message.
        val author = !msg.outgoing && (oneToOne || msg.senderId == senderHex)
        if (!author) return true
        if (body is Envelope.Edit) {
            if (!msg.deleted) updateMessage(chatId, ref) { it.copy(text = body.text, edited = true) }
        } else {
            updateMessage(chatId, ref) { it.copy(deleted = true, text = "", reactions = emptyMap()) }
        }
        return true
    }

    private fun updateMessage(chatId: String, ref: String, change: (Msg) -> Msg) {
        _messages.update { map ->
            val list = map[chatId] ?: return@update map
            val i = list.indexOfFirst { it.ref == ref }
            if (i < 0) map else map + (chatId to list.toMutableList().also { it[i] = change(list[i]) })
        }
        scheduleSave(saveMessages)
    }

    private fun findMessage(chatId: String, msgId: String): Msg? = _messages.value[chatId]?.firstOrNull { it.id == msgId }

    /** Sends a control message to the other person, or to every member of a group. */
    private fun sendControl(chatId: String, build: (groupId: ByteArray) -> ByteArray) {
        val group = _groups.value.firstOrNull { it.chatId == chatId }
        val contact = _contacts.value.firstOrNull { it.idHex == chatId }
        handler.post {
            if (group != null) {
                val plain = build(Hex.decode(group.idHex))
                group.members.forEach { sendEncrypted(it, plain) }
            } else if (contact != null) {
                sendEncrypted(GroupMember(contact.idHex, contact.pub), build(ByteArray(Envelope.GROUP_ID_SIZE)))
            }
        }
    }

    /** Edit is allowed for your own text for 15 minutes. */
    fun canEdit(msg: Msg): Boolean =
        msg.outgoing && !msg.deleted && msg.fid == null && System.currentTimeMillis() - msg.ts < EDIT_WINDOW_MS

    fun canChange(msg: Msg): Boolean =
        msg.outgoing && !msg.deleted && msg.fid == null && System.currentTimeMillis() - msg.ts < CHANGE_WINDOW_MS

    /** Puts (or, with the same emoji again, takes away) your reaction on a message. */
    fun react(chatId: String, msgId: String, emoji: String) {
        val msg = findMessage(chatId, msgId) ?: return
        if (msg.deleted) return
        val mine = identity.idHex
        val send = if (msg.reactions[mine] == emoji) "" else emoji
        updateMessage(chatId, msg.ref) { m -> m.copy(reactions = if (send.isEmpty()) m.reactions - mine else m.reactions + (mine to send)) }
        sendControl(chatId) { gid -> Envelope.encodeReact(gid, Hex.decode(msg.ref), send) }
    }

    /** Your own message, within a day of sending. Returns an error message or null. */
    fun editMessage(chatId: String, msgId: String, rawText: String): String? {
        val text = rawText.trim()
        val msg = findMessage(chatId, msgId) ?: return "Message not found."
        if (!canEdit(msg)) return "You can edit your own message only within 15 minutes."
        if (text.isEmpty()) return "A message cannot be empty."
        if (text.toByteArray(Charsets.UTF_8).size > MAX_TEXT_BYTES) return "Message is too long."
        if (text == msg.text) return null
        updateMessage(chatId, msg.ref) { it.copy(text = text, edited = true) }
        sendControl(chatId) { gid -> Envelope.encodeEdit(gid, Hex.decode(msg.ref), text) }
        return null
    }

    /** Removes your own message from the other phones too. Returns an error message or null. */
    fun deleteForEveryone(chatId: String, msgId: String): String? {
        val msg = findMessage(chatId, msgId) ?: return "Message not found."
        if (!canChange(msg)) return "Only your own messages from the last 24 hours can be deleted for everyone."
        stopTransfer(msg)
        // the kept copy of a file you sent goes too, so nothing of it is left on this phone
        msg.fpath?.let { File(it).delete() }
        msg.fid?.let { thumbFile(it).delete() }
        updateMessage(chatId, msg.ref) { it.copy(deleted = true, text = "", reactions = emptyMap(), fpath = null) }
        sendControl(chatId) { gid -> Envelope.encodeDelete(gid, Hex.decode(msg.ref)) }
        return null
    }

    /** Removes the message from this phone only. */
    fun deleteForMe(chatId: String, msgId: String) {
        findMessage(chatId, msgId)?.let { m ->
            stopTransfer(m)
            m.fpath?.let { File(it).delete() }
            m.fid?.let { thumbFile(it).delete() }
        }
        _messages.update { map ->
            val list = map[chatId] ?: return@update map
            map + (chatId to list.filter { it.id != msgId })
        }
        scheduleSave(saveMessages)
    }

    /** Sends the text of a message to another chat (a contact, or a group by its chat id). */
    /** What a reply to [m] quotes: who wrote it and a short, single-line piece of it. */
    class Quote(val authorHex: String, val text: String)

    fun quoteFor(m: Msg): Quote {
        val author = if (m.outgoing) identity.idHex else (m.senderId ?: m.contactId)
        val raw = (if (m.fid != null) (m.fname ?: m.text) else m.text).replace('\n', ' ').trim()
        return Quote(author, Envelope.fitUtf8(raw, Envelope.MAX_QUOTE_BYTES))
    }

    /** Sends a copy of a text to another chat, marked as forwarded. Returns an error text, or null when it was sent. */
    fun forwardMessage(toChatId: String, text: String): String? {
        if (text.toByteArray(Charsets.UTF_8).size > MAX_TEXT_BYTES) return "That message is too long to forward."
        if (toChatId.startsWith(Group.GROUP_PREFIX)) {
            val group = _groups.value.firstOrNull { it.chatId == toChatId } ?: return "Group not found."
            if (group.members.all { _blocked.value.containsKey(it.idHex) }) return "Nobody in ${group.name} can receive it."
            sendGroupMessage(toChatId, text, forwarded = true)
        } else {
            val contact = _contacts.value.firstOrNull { it.idHex == toChatId } ?: return "Contact not found."
            if (_blocked.value.containsKey(toChatId)) return "You blocked ${contact.name}."
            sendMessage(toChatId, text, forwarded = true)
        }
        return null
    }

    /** One forwarded file is prepared at a time. */
    private val forwarding = Executors.newSingleThreadExecutor()

    /**
     * Sends a file that is on this phone (one you received) on to another chat, as a new transfer. Returns an error text,
     * or null when it started.
     */
    fun forwardFile(toChatId: String, msg: Msg): String? {
        val path = msg.fpath ?: return "This file is not on this phone."
        val file = File(path)
        if (!file.exists()) return "This file is not on this phone."
        // Reading and locking a big file takes a while: never on the screen's thread, or the whole app stands still.
        forwarding.execute {
            val error = try {
                sendFile(toChatId, Uri.fromFile(file), nameOverride = msg.fname)
            } catch (e: Throwable) {
                FileLog.add("send", null, "could not forward a file: $e")
                "Could not send that file."
            }
            if (error != null) mainHandler.post { android.widget.Toast.makeText(app, error, android.widget.Toast.LENGTH_LONG).show() }
        }
        return null
    }

    /** This phone's node id (hex), the key of your own reactions. */
    val myId: String get() = identity.idHex

    fun isAdmin(group: Group): Boolean = group.adminId == identity.idHex

    /** Admin only. Adds one of your contacts to the group. Returns an error message, or null. */
    fun addGroupMember(chatId: String, contactId: String): String? {
        val group = _groups.value.firstOrNull { it.chatId == chatId } ?: return "Group not found."
        if (!isAdmin(group)) return "Only the admin can add people."
        if (group.members.size >= Group.MAX_OTHERS) return "A group has at most ${Group.MAX_OTHERS + 1} people."
        if (group.members.any { it.idHex == contactId }) return "Already in the group."
        val contact = _contacts.value.firstOrNull { it.idHex == contactId } ?: return "That contact no longer exists."
        val added = GroupMember(contact.idHex, contact.pub)
        val updated = Group(group.idHex, group.name, group.members + added, group.adminId)
        systemNote(chatId, "You added ${contact.name}")
        _groups.update { list -> list.map { if (it.idHex == group.idHex) updated else it } }
        scheduleSave(saveGroups)
        handler.post {
            sendEncrypted(added, Envelope.encodeInvite(Hex.decode(group.idHex), group.name, group.members.map { it.pub }))
            broadcastUpdate(updated, except = added.idHex)
        }
        shareNameWithGroup(updated)
        return null
    }

    /** Admin only. Takes a member out of the group. Returns an error message, or null. */
    fun removeGroupMember(chatId: String, memberId: String): String? {
        val group = _groups.value.firstOrNull { it.chatId == chatId } ?: return "Group not found."
        if (!isAdmin(group)) return "Only the admin can remove people."
        val removed = group.members.firstOrNull { it.idHex == memberId } ?: return "Not in the group."
        if (group.members.size <= 1) return "A group needs at least two people. Delete it instead."
        val updated = Group(group.idHex, group.name, group.members.filter { it.idHex != memberId }, group.adminId)
        systemNote(chatId, "You removed ${mention(memberId)}")
        _groups.update { list -> list.map { if (it.idHex == group.idHex) updated else it } }
        scheduleSave(saveGroups)
        handler.post {
            sendEncrypted(removed, Envelope.encodeRemoved(Hex.decode(group.idHex)))
            broadcastUpdate(updated, except = null)
        }
        return null
    }

    /** Writes a centered line into a group chat, such as "Amit left". */
    /** A person inside a grey note. Turned into their name when shown, so it fills in once their name arrives. */
    private fun mention(idHex: String) = "\u0001$idHex\u0002"

    /** Replaces the people markers in a grey note with names. */
    fun resolveMentions(text: String): String {
        if (!text.contains('\u0001')) return text
        return Regex("\u0001([0-9a-f]+)\u0002").replace(text) { nameOf(it.groupValues[1]) }
    }

    private fun systemNote(chatId: String, text: String) {
        addMessage(
            Msg("sys" + Hex.encode(Crypto.randomBytes(8)), chatId, text, outgoing = false, ts = System.currentTimeMillis(), delivered = true, system = true),
        )
    }

    /** Admin only: a member left or could not be added. Drops them from the group and tells the others. */
    private fun memberGone(gid: String, memberId: String, note: String? = null) {
        val group = _groups.value.firstOrNull { it.idHex == gid } ?: return
        if (!isAdmin(group) || group.members.none { it.idHex == memberId }) return
        if (note != null) systemNote(group.chatId, note.replace("%n", nameOf(memberId)))
        val updated = Group(gid, group.name, group.members.filter { it.idHex != memberId }, group.adminId)
        if (updated.members.isEmpty()) {
            removeGroup(group.chatId) // everyone else left
        } else {
            _groups.update { list -> list.map { if (it.idHex == gid) updated else it } }
            scheduleSave(saveGroups)
            broadcastUpdate(updated, except = null)
        }
    }

    private val _notice = kotlinx.coroutines.flow.MutableSharedFlow<String>(extraBufferCapacity = 8)
    /** Short messages for the user that should pop up once, such as "cannot be added". */
    val notice: kotlinx.coroutines.flow.SharedFlow<String> = _notice

    private fun broadcastUpdate(group: Group, except: String?) {
        val gid = Hex.decode(group.idHex)
        for (member in group.members) {
            if (member.idHex == except) continue
            sendEncrypted(member, Envelope.encodeUpdate(gid, group.members.filter { it !== member }.map { it.pub }))
        }
    }

    /**
     * Admin: ends the group for everyone. Member: tells the admin, who updates the others.
     * Either way the group and its messages are deleted from this phone.
     */
    fun leaveGroup(chatId: String) {
        val group = _groups.value.firstOrNull { it.chatId == chatId } ?: return
        val gid = Hex.decode(group.idHex)
        handler.post {
            if (isAdmin(group)) {
                group.members.forEach { sendEncrypted(it, Envelope.encodeRemoved(gid)) }
            } else {
                group.members.firstOrNull { it.idHex == group.adminId }?.let { sendEncrypted(it, Envelope.encodeLeft(gid)) }
            }
        }
        removeGroup(chatId)
    }

    fun removeGroup(chatId: String) {
        _groups.update { list -> list.filter { it.chatId != chatId } }
        dropFilesOf(chatId)
        _messages.update { it - chatId }
        scheduleSave(saveGroups)
        scheduleSave(saveMessages)
        cancelNotification(chatId)
    }

    fun sendGroupMessage(chatId: String, rawText: String, forwarded: Boolean = false, quote: Quote? = null) {
        val text = rawText.trim()
        if (text.isEmpty() || text.toByteArray(Charsets.UTF_8).size > MAX_TEXT_BYTES) return
        val group = _groups.value.firstOrNull { it.chatId == chatId } ?: return
        handler.post {
            val gmid = Crypto.randomBytes(Envelope.MESSAGE_ID_SIZE)
            val inner = Envelope.encodeGroupText(Hex.decode(group.idHex), gmid, text)
            val plain = when {
                quote != null -> Envelope.encodeReply(Hex.decode(quote.authorHex), quote.text, inner)
                forwarded -> Envelope.encodeForwarded(inner)
                else -> inner
            }
            val now = System.currentTimeMillis()
            val packets = group.members.map { buildDm(it, plain, now) }
            val msgId = packets.first().idHex
            packets.forEach { ackMap[it.idHex] = msgId }
            addMessage(Msg(msgId, chatId, text, outgoing = true, ts = now, delivered = false, gmid = Hex.encode(gmid), fwd = forwarded, qa = quote?.authorHex, qt = quote?.text))
            packets.forEach { router.sendOwn(it) }
        }
    }

    private fun buildDm(to: GroupMember, plain: ByteArray, now: Long, ttl: Int = TTL_DM): Packet {
        val id = Crypto.randomBytes(Packet.ID_SIZE)
        val recipient = Hex.decode(to.idHex)
        val sealed = Crypto.seal(identity.sharedKey(to.pub), plain, Packet.aad(id, identity.id, recipient))
        return Packet(PacketType.DM, ttl, id, identity.id, recipient, now, sealed)
    }

    /** Engine thread only. */
    private fun sendEncrypted(to: GroupMember, plain: ByteArray) {
        router.sendOwn(buildDm(to, plain, System.currentTimeMillis()))
    }

    // ------------------------------------------------------------ files

    private val mainHandler = Handler(Looper.getMainLooper())

    /** Stories: saved contacts only, straight from phone to phone. */
    val stories: StoryCenter by lazy {
        StoryCenter(
            app, handler, File(app.filesDir, "data"),
            object : StoryCenter.Host {
                override val myId: String get() = identity.idHex
                override fun contacts() = _contacts.value
                override fun blocked() = _blocked.value.keys
                override fun nearbyIds() = _nearby.value.map { it.idHex }.toSet()
                override fun sendNow(contact: Contact, plain: ByteArray) = sendEphemeralTo(contact, plain)
                override fun sendKept(contact: Contact, plain: ByteArray) = sendEncrypted(GroupMember(contact.idHex, contact.pub), plain)
                override fun canTransfer() = canReceiveFilesNow()
                override fun transferIdle() = fileTransfer.idle
                override fun fileMoving(): Boolean {
                    val moving = _fileProgress.value.keys
                    return _messages.value.values.any { list ->
                        list.any { it.fstate == FileState.SENDING || (it.fstate == FileState.RECEIVING && it.fid in moving) }
                    }
                }
                override fun serve(fileId: String, encrypted: File) {
                    mainHandler.post { fileTransfer.sendMulti(fileId, encrypted) }
                }
                override fun stopServing(fileId: String) {
                    mainHandler.post { fileTransfer.stopMulti(fileId) }
                }
                override fun fetch(fileId: String, part: File, expected: Long) {
                    mainHandler.post { fileTransfer.receive(fileId, identity.idHex, true, part, expected) }
                }
                override fun stopFetching(fileId: String) {
                    mainHandler.post { fileTransfer.cancel(fileId) }
                }
            },
        )
    }
    private val fileTransfer: FileTransfer = FileTransfer(app, object : FileTransfer.Listener {
        override fun onSent(fileId: String) {
            handler.post {
                clearProgress(fileId)
                setFileState(fileId, FileState.DONE)
                outFile(fileId).delete()
            }
        }

        override fun onBusy(busy: Boolean) {
            fileBusy = busy
            transport?.setFast(appInForeground && !busy)
        }

        override fun onLinkUp(endpointId: String) {
            val peer = NEARBY_LINK + endpointId
            nearbyLinks.add(peer)
            FileLog.add("net", null, "messages can use the file link too")
            onPeerUp(peer)
        }

        override fun onLinkDown(endpointId: String) {
            val peer = NEARBY_LINK + endpointId
            nearbyLinks.remove(peer)
            onPeerDown(peer)
        }

        override fun onFrame(endpointId: String, frame: ByteArray) = this@Repository.onFrame(NEARBY_LINK + endpointId, frame)

        override fun onReceived(fileId: String, encrypted: File) {
            handler.post { if (stories.owns(fileId)) stories.onReceived(fileId, encrypted) else finishReceive(fileId, encrypted) }
        }

        override fun onProgress(fileId: String, percent: Int) {
            handler.post { if (stories.owns(fileId)) stories.onProgress(fileId) }
            _fileProgress.update { it + (fileId to percent) }
        }

        override fun onLink(fileId: String, quality: Int) {
            _fileLink.update { it + (fileId to quality) }
        }

        override fun onMemberSent(fileId: String, memberId: String) {
            handler.post { if (stories.owns(fileId)) stories.onMemberSent(fileId, memberId) else groupFileMember(fileId, memberId, "done") }
        }

        override fun onMemberFailed(fileId: String, memberId: String) {
            handler.post { groupFileMember(fileId, memberId, "failed") }
        }

        override fun onMemberActive(fileId: String, memberId: String) {
            handler.post { groupFileMember(fileId, memberId, "active") }
        }

        override fun onFailed(fileId: String) {
            handler.post {
                clearProgress(fileId)
                if (stories.owns(fileId)) {
                    stories.onFailed(fileId)
                    return@post
                }
                val m = findFile(fileId)
                FileLog.add("state", fileId, "transfer failed (outgoing=${m?.outgoing}, state=${m?.fstate})")
                val contact = if (m != null && m.outgoing) _contacts.value.firstOrNull { it.idHex == m.contactId } else null
                if (m != null && contact != null && outFile(fileId).exists() && m.fstate == FileState.SENDING) {
                    // the other phone went away: keep the file on offer, it goes through when they are near again
                    setFileState(fileId, FileState.WAITING)
                    keepOffering(m, contact)
                } else {
                    setFileState(fileId, FileState.FAILED)
                    if (m == null || m.outgoing) outFile(fileId).delete()
                }
            }
        }
    })

    private val _fileProgress = MutableStateFlow<Map<String, Int>>(emptyMap())
    /** File id to percent done, for transfers that are moving right now. */
    val fileProgress: StateFlow<Map<String, Int>> = _fileProgress.asStateFlow()

    private fun clearProgress(fid: String) {
        _fileProgress.update { it - fid }
    }

    /** The encrypted copy of a file we are sending, kept until it is delivered or the offer ends. */
    private fun outFile(fid: String) = File(app.cacheDir, "out_$fid.enc")

    /** What has arrived so far of a file we are receiving. It stays after a break, so the next try carries on from there. */
    private fun partFile(fid: String) = File(app.cacheDir, "in_$fid.part")

    /** Size of the encrypted file for a plain size: every 64 KB chunk gets a fixed overhead. */
    private fun encryptedSize(plain: Long) = plain + (plain + FILE_CHUNK - 1) / FILE_CHUNK * Crypto.SEAL_OVERHEAD

    private fun findFile(fid: String): Msg? = _messages.value.values.firstNotNullOfOrNull { list -> list.firstOrNull { it.fid == fid } }

    private fun setFileState(fid: String, state: String, path: String? = null) {
        FileLog.add("state", fid, "-> $state")
        _messages.update { map ->
            map.mapValues { (_, list) ->
                list.map { if (it.fid == fid && it.fstate != state) it.copy(fstate = state, fpath = path ?: it.fpath) else it }
            }
        }
        scheduleSave(saveMessages)
    }

    private fun safeFileName(raw: String): String =
        raw.filter { !it.isISOControl() && it != '/' && it != '\\' }.trim().ifEmpty { "file" }

    private fun sendEphemeralTo(contact: Contact, plain: ByteArray) = sendEphemeralToMember(GroupMember(contact.idHex, contact.pub), plain)

    private fun sendEphemeralToMember(to: GroupMember, plain: ByteArray) {
        router.sendEphemeral(buildDm(to, plain, System.currentTimeMillis(), ttl = 1))
    }

    /** Small preview picture of a file (photo, video frame or first PDF page), kept next to the app data. */
    fun thumbFile(fid: String) = File(File(app.filesDir, "thumbs"), "$fid.jpg")

    private fun makeThumb(fid: String, name: String, uri: Uri?, file: File?) {
        try {
            val ext = name.substringAfterLast('.', "").lowercase()
            val bitmap: android.graphics.Bitmap? = when (ext) {
                "jpg", "jpeg", "png", "webp", "gif", "bmp", "heic", "heif" -> {
                    fun open() = if (uri != null) app.contentResolver.openInputStream(uri) else file?.inputStream()
                    val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    open()?.use { android.graphics.BitmapFactory.decodeStream(it, null, bounds) }
                    var sample = 1
                    while (bounds.outWidth / (sample * 2) >= THUMB_PX && bounds.outHeight / (sample * 2) >= THUMB_PX) sample *= 2
                    open()?.use { android.graphics.BitmapFactory.decodeStream(it, null, android.graphics.BitmapFactory.Options().apply { inSampleSize = sample }) }
                }
                "mp4", "3gp", "mkv", "webm", "mov" -> {
                    val r = android.media.MediaMetadataRetriever()
                    try {
                        if (uri != null) r.setDataSource(app, uri) else r.setDataSource(file!!.absolutePath)
                        r.getFrameAtTime(0)
                    } finally {
                        r.release()
                    }
                }
                "pdf" -> {
                    val pfd = if (uri != null) app.contentResolver.openFileDescriptor(uri, "r") else android.os.ParcelFileDescriptor.open(file, android.os.ParcelFileDescriptor.MODE_READ_ONLY)
                    pfd?.use { fd ->
                        android.graphics.pdf.PdfRenderer(fd).use { renderer ->
                            if (renderer.pageCount == 0) return
                            renderer.openPage(0).use { page ->
                                val w = THUMB_PX
                                val h = (page.height * w / page.width.toFloat()).toInt().coerceAtLeast(1)
                                val bmp = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888)
                                bmp.eraseColor(android.graphics.Color.WHITE)
                                page.render(bmp, null, null, android.graphics.pdf.PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                                bmp
                            }
                        }
                    }
                }
                else -> null
            }
            if (bitmap == null) return
            val scaled = if (maxOf(bitmap.width, bitmap.height) > THUMB_PX) {
                val k = THUMB_PX / maxOf(bitmap.width, bitmap.height).toFloat()
                android.graphics.Bitmap.createScaledBitmap(bitmap, (bitmap.width * k).toInt().coerceAtLeast(1), (bitmap.height * k).toInt().coerceAtLeast(1), true)
            } else {
                bitmap
            }
            val target = thumbFile(fid)
            target.parentFile?.mkdirs()
            target.outputStream().use { scaled.compress(android.graphics.Bitmap.CompressFormat.JPEG, 85, it) }
        } catch (_: Throwable) {
            // no preview: the bubble just shows the name
        }
    }

    /** Reads up to [n] bytes; returns null at the end of the stream. */
    private fun readChunk(input: java.io.InputStream, n: Int): ByteArray? {
        val buf = ByteArray(n)
        var got = 0
        while (got < n) {
            val r = input.read(buf, got, n - got)
            if (r < 0) break
            got += r
        }
        return when (got) {
            0 -> null
            n -> buf
            else -> buf.copyOf(got)
        }
    }

    /** Each chunk is bound to its position and to being the last one, so chunks cannot be reordered or cut off. */
    private fun chunkAad(base: ByteArray, index: Long, last: Boolean): ByteArray {
        val extra = ByteArray(9)
        for (i in 0 until 8) extra[i] = (index shr (56 - 8 * i)).toByte()
        extra[8] = if (last) 1 else 0
        return base + extra
    }

    /** Offers a file to a contact in a one-to-one chat. Returns an error message, or null when the offer went out. */
    fun sendFile(chatId: String, uri: Uri, nameOverride: String? = null): String? {
        val group = _groups.value.firstOrNull { it.chatId == chatId }
        FileLog.add("send", null, "user picked a file for ${if (group != null) "a group" else "a contact"}")
        val contactId = chatId
        val contact = if (group != null) null else _contacts.value.firstOrNull { it.idHex == chatId } ?: return "Contact not found."
        if (contact != null && _blocked.value.containsKey(contactId)) return "You blocked this person."
        if (group != null && group.members.all { _blocked.value.containsKey(it.idHex) }) return "Nobody in this group can receive files."
        var name = "file"
        var size = -1L
        try {
            app.contentResolver.query(uri, null, null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val ni = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val si = c.getColumnIndex(OpenableColumns.SIZE)
                    if (ni >= 0) c.getString(ni)?.let { name = it }
                    if (si >= 0 && !c.isNull(si)) size = c.getLong(si)
                }
            }
        } catch (_: Exception) {
        }
        if (nameOverride != null) name = nameOverride
        val shownName = safeFileName(name)
        val fid = Crypto.randomBytes(Envelope.FILE_ID_SIZE)
        val fidHex = Hex.encode(fid)
        if (size > 0 && app.cacheDir.usableSpace < size + size / 1000 * 2 + SPACE_MARGIN) return "Not enough free space on this phone."
        // One-to-one: the key two people share. Group: a one-time key, given to each member inside their own encrypted DM.
        val groupKey = if (group != null) Crypto.randomBytes(Envelope.FILE_KEY_SIZE) else null
        val key = groupKey ?: identity.sharedKey(contact!!.pub)
        val base = Packet.aad(fid, identity.id, if (group != null) Hex.decode(group.idHex) else Hex.decode(contactId))
        var total = 0L
        val sha = java.security.MessageDigest.getInstance("SHA-256")
        try {
            val input = app.contentResolver.openInputStream(uri) ?: return "Could not read that file."
            input.use { src ->
                java.io.BufferedOutputStream(java.io.FileOutputStream(outFile(fidHex))).use { out ->
                    var current = readChunk(src, FILE_CHUNK)
                    var index = 0L
                    while (current != null) {
                        val next = readChunk(src, FILE_CHUNK)
                        out.write(Crypto.seal(key, current, chunkAad(base, index, next == null)))
                        sha.update(current)
                        total += current.size
                        index++
                        current = next
                    }
                }
            }
        } catch (_: Exception) {
            outFile(fidHex).delete()
            return "Could not read that file, or not enough space."
        }
        if (total == 0L) {
            outFile(fidHex).delete()
            return "That file is empty."
        }
        val outLen = outFile(fidHex).length()
        if (outLen != encryptedSize(total)) {
            FileLog.add("send", fidHex, "encrypted size $outLen does not match expected ${encryptedSize(total)}, cancelled")
            outFile(fidHex).delete()
            return "Could not read that file completely. Try again."
        }
        val plainSize = total
        FileLog.add("send", fidHex, "prepared: ${if (group != null) "group" else "1:1"}, $plainSize bytes, encrypted $outLen, fingerprint ${Hex.encode(sha.digest()).take(12)}")
        makeThumb(fidHex, shownName, uri, null)
        // keep a plain copy of what we sent, so it can be opened, copied and forwarded later
        val keptCopy = try {
            val dir = File(app.filesDir, "sent").apply { mkdirs() }
            val copy = File(dir, fidHex.take(8) + "_" + shownName)
            app.contentResolver.openInputStream(uri)?.use { src -> copy.outputStream().use { src.copyTo(it) } }
            copy.takeIf { it.length() == plainSize }?.absolutePath ?: run { copy.delete(); null }
        } catch (_: Exception) {
            null
        }
        addMessage(
            Msg(
                fidHex, chatId, "\uD83D\uDCCE $shownName", outgoing = true, ts = System.currentTimeMillis(), delivered = false,
                fid = fidHex, fname = shownName, fsize = plainSize, fstate = FileState.WAITING, fpath = keptCopy,
                fkey = groupKey?.let { Hex.encode(it) },
            ),
        )
        if (group != null && groupKey != null) {
            handler.post { startGroupOffers(group, fid, fidHex, plainSize, groupKey, shownName) }
        } else if (contact != null) {
            keepOffering(findFile(fidHex) ?: return null, contact)
        }
        return null
    }

    /**
     * The offer only reaches phones in range right now, so keep offering (quietly, in the background) until they answer
     * or a day has passed. The file stays ready on this phone meanwhile.
     */
    private fun keepOffering(m: Msg, contact: Contact, keepMs: Long = FILE_KEEP_MS) {
        val fidHex = m.fid ?: return
        val offer = Envelope.encodeFileOffer(Hex.decode(fidHex), m.fsize, m.fname ?: "file")
        FileLog.add("offer", fidHex, "offering to ${m.contactId.take(6)} for ${keepMs / 60000} min, re-sent every few seconds while they are near")
        handler.post { sendEphemeralTo(contact, offer) }
        var round = 0
        repeatWhile(RESEND_MS, keepMs, { findFile(fidHex)?.fstate == FileState.WAITING }) {
            round++
            val near = _nearby.value.any { it.idHex == contact.idHex }
            if (round % 10 == 1) FileLog.add("offer", fidHex, "offer round $round: contact nearby=$near, ${router.peerCount()} phone(s) connected over Bluetooth LE")
            if (near) sendEphemeralTo(contact, offer)
        }
        handler.postDelayed({
            if (findFile(fidHex)?.fstate == FileState.WAITING) {
                setFileState(fidHex, FileState.FAILED)
                outFile(fidHex).delete()
            }
        }, keepMs)
    }

    /** After a restart: files we were still offering go back on offer, so swiping the app away does not lose them. */
    private fun resumeFiles() {
        val savedShares = storage.loadGroupFiles()
        _messages.value.values.flatten()
            .filter { !it.outgoing && it.fkey != null && it.fstate == FileState.DONE && it.fid != null && outFile(it.fid).exists() }
            .forEach { startSeeding(it, savedShares[it.fid]) }
        app.cacheDir.listFiles()?.forEach {
            if (it.name.startsWith("in_") && it.name.endsWith(".part") && System.currentTimeMillis() - it.lastModified() > 2 * 24 * 60 * 60_000L) it.delete()
        }
        val saved = storage.loadGroupFiles()
        val now = System.currentTimeMillis()
        _messages.value.values.flatten().filter { it.outgoing && it.fid != null && it.fstate == FileState.WAITING }.forEach { m ->
            val fid = m.fid ?: return@forEach
            val left = FILE_KEEP_MS - (now - m.ts)
            val group = _groups.value.firstOrNull { it.chatId == m.contactId }
            val contact = _contacts.value.firstOrNull { it.idHex == m.contactId }
            FileLog.add("resume", fid, "after restart: ${((left) / 60000)} min left, encrypted file ${if (outFile(fid).exists()) outFile(fid).length() else -1} of ${encryptedSize(m.fsize)} bytes")
            if (left <= 0 || !outFile(fid).exists() || outFile(fid).length() != encryptedSize(m.fsize) || (group == null && contact == null)) {
                setFileState(fid, FileState.FAILED)
                outFile(fid).delete()
            } else if (group != null && m.fkey != null) {
                startGroupOffers(group, Hex.decode(fid), fid, m.fsize, Hex.decode(m.fkey), m.fname ?: "file", saved[fid], left)
            } else if (contact != null) {
                keepOffering(m, contact, left)
            }
        }
    }

    // ---- group files: one encrypted copy, offered to every member, sent to each member that accepts

    /** [seeding]: the file is someone else's; we received it and now pass it on to the other members. */
    private class GroupFile(val chatId: String, val status: HashMap<String, String>, val seeding: Boolean = false) {
        var advertising = false
        val lastSeen = HashMap<String, Long>() // member id -> last time they asked for or received bytes
    }

    private val groupFiles = HashMap<String, GroupFile>()
    private val fileSource = java.util.concurrent.ConcurrentHashMap<String, String>() // file id -> member who last offered it

    private val settings by lazy { app.getSharedPreferences("settings", Context.MODE_PRIVATE) }
    private val _shareFiles by lazy { MutableStateFlow(settings.getBoolean("share_group_files", true)) }
    val shareFiles: StateFlow<Boolean> get() = _shareFiles.asStateFlow()

    fun setShareFiles(on: Boolean) {
        settings.edit().putBoolean("share_group_files", on).apply()
        _shareFiles.value = on
        if (!on) handler.post { groupFiles.filterValues { it.seeding }.keys.toList().forEach { finishGroupFile(it) } }
    }
    private val _fileInfo = MutableStateFlow<Map<String, String>>(emptyMap())
    private val _fileLink = MutableStateFlow<Map<String, Int>>(emptyMap())
    /** Per file: which radio the transfer runs on (0 Bluetooth low energy, 1 Bluetooth, 2 Wi-Fi). */
    val fileLink: StateFlow<Map<String, Int>> = _fileLink.asStateFlow()
    /** File id to a short status for group files we are sending, such as "2 of 3 received". */
    val fileInfo: StateFlow<Map<String, String>> = _fileInfo.asStateFlow()

    private fun groupFileInfo(fid: String, gf: GroupFile) {
        if (gf.seeding) {
            scheduleSave(saveGroupFiles)
            return
        }
        val done = gf.status.values.count { it == "done" }
        val declined = gf.status.values.count { it == "declined" }
        val text = "$done of ${gf.status.size} received" + if (declined > 0) ", $declined declined" else ""
        _fileInfo.update { it + (fid to text) }
        scheduleSave(saveGroupFiles)
    }

    /** What is missing for file transfer (permission or switch), or null when everything is in place. */
    private fun missingForFiles(): String? {
        val needed = ArrayList<String>()
        needed += Manifest.permission.ACCESS_FINE_LOCATION
        if (Build.VERSION.SDK_INT >= 31) {
            needed += Manifest.permission.BLUETOOTH_SCAN
            needed += Manifest.permission.BLUETOOTH_ADVERTISE
            needed += Manifest.permission.BLUETOOTH_CONNECT
        }
        if (Build.VERSION.SDK_INT >= 33) needed += Manifest.permission.NEARBY_WIFI_DEVICES
        val denied = needed.filter { ContextCompat.checkSelfPermission(app, it) != PackageManager.PERMISSION_GRANTED }
        if (denied.isNotEmpty()) return "permission missing: " + denied.joinToString { it.substringAfterLast('.') }
        val wifi = app.getSystemService(Context.WIFI_SERVICE) as? android.net.wifi.WifiManager
        if (wifi != null && !wifi.isWifiEnabled) return "Wi-Fi is off"
        val bt = (app.getSystemService(Context.BLUETOOTH_SERVICE) as? android.bluetooth.BluetoothManager)?.adapter
        if (bt != null && !bt.isEnabled) return "Bluetooth is off"
        if (Build.VERSION.SDK_INT < 33) {
            val loc = app.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
            if (loc != null && !androidx.core.location.LocationManagerCompat.isLocationEnabled(loc)) return "Location is off"
        }
        return null
    }

    private fun canReceiveFilesNow(): Boolean = missingForFiles() == null

    /**
     * Engine thread. The file stays on offer for a day. Members who are in range get it now; the rest get the offer the
     * moment their phone comes near, and each one fetches it on their own, so nobody has to be together.
     */
    private fun startGroupOffers(
        group: Group, fid: ByteArray, fidHex: String, size: Long, key: ByteArray, name: String,
        restored: Map<String, String>? = null, keepMs: Long = FILE_KEEP_MS, author: String? = null,
    ) {
        val seeding = author != null
        val members = group.members.filter { !_blocked.value.containsKey(it.idHex) && it.idHex != author }
        val gf = GroupFile(group.chatId, HashMap(members.associate { it.idHex to (restored?.get(it.idHex)?.takeIf { s -> s == "done" || s == "declined" } ?: "pending") }), seeding)
        groupFiles[fidHex] = gf
        if (gf.status.values.none { it == "pending" }) {
            finishGroupFile(fidHex)
            return
        }
        groupFileInfo(fidHex, gf)
        val gid = Hex.decode(group.idHex)
        val offer = if (seeding) Envelope.encodeFileShare(fid) else Envelope.encodeGroupFileOffer(gid, fid, size, key, name)
        // The details of a new file also travel like a message (relayed and kept), so members who are away now know
        // about it and can later take it from anyone who already has it.
        if (!seeding && restored == null) members.forEach { sendEncrypted(it, offer) }
        var round = 0
        fun tick() {
            val now = System.currentTimeMillis()
            // said yes but never connected (walked away): back to waiting, offered again when near
            gf.status.keys.toList().forEach { id ->
                if (gf.status[id] == "accepted" && now - (gf.lastSeen[id] ?: 0L) > ACCEPT_STALE_MS) gf.status[id] = "pending"
            }
            val inGroup = _groups.value.firstOrNull { it.chatId == gf.chatId }?.members?.map { it.idHex }?.toSet().orEmpty()
            if (gf.seeding && (inGroup.isEmpty() || findFile(fidHex) == null)) {
                finishGroupFile(fidHex) // left the group, or the message was deleted
                return
            }
            val pendingNow = members.filter { gf.status[it.idHex] == "pending" && it.idHex in inGroup }
            // Offers go only to members whose phone is connected right now. Sending one for every absent member too
            // would flood the Bluetooth link and the receiver's rate limit would drop the one that matters.
            val nearbyIds = _nearby.value.map { it.idHex }.toSet()
            val reachable = pendingNow.filter { it.idHex in nearbyIds }
            round++
            if (round == 1 || round % 10 == 0) {
                FileLog.add("offer", fidHex, "offer round $round: ${pendingNow.size} member(s) pending, ${reachable.size} of them nearby, ${router.peerCount()} phone(s) connected over Bluetooth LE" +
                    if (reachable.isEmpty()) " (nobody to send to now, the offer waits)" else "")
            }
            reachable.forEach { sendEphemeralToMember(it, offer) }
            syncGroupAdvertising(fidHex, gf)
        }
        tick()
        repeatWhile(GROUP_RESEND_MS, keepMs, { groupFiles[fidHex] === gf && gf.status.values.any { it == "pending" || it == "accepted" } }) { tick() }
        handler.postDelayed({ if (groupFiles[fidHex] === gf) finishGroupFile(fidHex) }, keepMs)
    }

    /** Advertise only while somebody is on the way to fetch it. */
    private fun syncGroupAdvertising(fid: String, gf: GroupFile) {
        val anyAccepted = gf.status.values.any { it == "accepted" }
        if (anyAccepted && !gf.advertising) {
            gf.advertising = true
            if (!gf.seeding) setFileState(fid, FileState.SENDING)
            mainHandler.post { fileTransfer.sendMulti(fid, outFile(fid)) }
        } else if (!anyAccepted && gf.advertising) {
            gf.advertising = false
            mainHandler.post { fileTransfer.stopMulti(fid) }
            if (!gf.seeding && findFile(fid)?.fstate == FileState.SENDING) setFileState(fid, FileState.WAITING)
        }
    }

    /** Engine thread. A member answered, is receiving, finished or failed. */
    private fun groupFileMember(fid: String, memberId: String, status: String) {
        val gf = groupFiles[fid] ?: return
        val current = gf.status[memberId] ?: return
        if (current == "done") return
        if (status != "active") FileLog.add("group", fid, "member ${memberId.take(6)}: $current -> ${if (status == "failed") "pending (transfer broke, will retry when near)" else status}")
        val now = System.currentTimeMillis()
        when (status) {
            "active" -> {
                if (current != "accepted") return
                gf.lastSeen[memberId] = now
                return
            }
            "accepted" -> gf.lastSeen[memberId] = now
        }
        // a broken transfer is not final: they get it when they are near again
        gf.status[memberId] = if (status == "failed") "pending" else status
        groupFileInfo(fid, gf)
        syncGroupAdvertising(fid, gf)
        if (gf.status.values.none { it == "pending" || it == "accepted" }) finishGroupFile(fid)
    }

    private fun finishGroupFile(fid: String) {
        val gf = groupFiles.remove(fid) ?: return
        scheduleSave(saveGroupFiles)
        if (gf.advertising) mainHandler.post { fileTransfer.stopMulti(fid) }
        if (gf.seeding) {
            outFile(fid).delete()
            return
        }
        val anyDone = gf.status.values.any { it == "done" }
        val allDeclined = gf.status.values.all { it == "declined" }
        setFileState(fid, if (anyDone) FileState.DONE else if (allDeclined) FileState.DECLINED else FileState.FAILED)
        outFile(fid).delete()
        // leave the final "2 of 3 received" in place; drop it only if nothing was sent
        if (!anyDone) _fileInfo.update { it - fid }
    }

    /** Who a file message came from or goes to, for replies: a contact, or the author inside a group. */
    private fun peerFor(m: Msg): GroupMember? {
        val group = _groups.value.firstOrNull { it.chatId == m.contactId }
        return if (group != null) {
            val from = m.fid?.let { fileSource[it] } ?: m.senderId
            group.members.firstOrNull { it.idHex == from }
        } else {
            _contacts.value.firstOrNull { it.idHex == m.contactId }?.let { GroupMember(it.idHex, it.pub) }
        }
    }

    /** Runs [action] every [everyMs] while [cond] holds, for at most [forMs]. Engine thread. */
    private fun repeatWhile(everyMs: Long, forMs: Long, cond: () -> Boolean, action: () -> Unit) {
        val end = System.currentTimeMillis() + forMs
        val step = object : Runnable {
            override fun run() {
                if (cond() && System.currentTimeMillis() < end) {
                    action()
                    handler.postDelayed(this, everyMs)
                }
            }
        }
        handler.postDelayed(step, everyMs)
    }

    /** Receiver: accept or decline an offered file. */
    fun answerFile(fid: String, accept: Boolean): String? {
        val m = findFile(fid) ?: return null
        FileLog.add("answer", fid, "answerFile accept=$accept state=${m.fstate}")
        if (m.outgoing || (m.fstate != FileState.OFFER && m.fstate != FileState.FAILED && m.fstate != FileState.DECLINED)) return null
        val peer = peerFor(m) ?: return null
        val inGroup = m.fkey != null
        // the encrypted copy and the final file are both on the phone for a moment
        if (accept && app.filesDir.usableSpace < m.fsize * 2 + SPACE_MARGIN) {
            FileLog.add("answer", fid, "refused: not enough free space")
            return "Not enough free space for this file."
        }
        FileLog.add("answer", fid, "${if (accept) "accepting" else "declining"} (group=$inGroup, size ${m.fsize})")
        setFileState(fid, if (accept) FileState.RECEIVING else FileState.DECLINED)
        val reply = Envelope.encodeFileReply(Hex.decode(fid), accept)
        handler.post { sendEphemeralToMember(peer, reply) }
        if (accept) {
            repeatWhile(RESEND_MS, OFFER_WAIT_MS, { findFile(fid)?.fstate == FileState.RECEIVING && !_fileProgress.value.containsKey(fid) }) {
                sendEphemeralToMember(peer, reply)
            }
        } else {
            handler.postDelayed({ sendEphemeralToMember(peer, reply) }, 1500)
        }
        // in a group the sender serves several members, so each connects under its own node id
        if (accept) {
            val part = partFile(fid)
            val expected = encryptedSize(m.fsize)
            mainHandler.post { fileTransfer.receive(fid, if (inGroup) identity.idHex else _name.value, inGroup, part, expected) }
        } else {
            partFile(fid).delete()
        }
        return null
    }

    /** Stops a file that is waiting or moving. */
    fun cancelFile(fid: String) {
        val m = findFile(fid) ?: return
        if (!FileState.inFlight(m.fstate)) return
        FileLog.add("cancel", fid, "cancelled by the user")
        setFileState(fid, FileState.FAILED)
        outFile(fid).delete()
        partFile(fid).delete()
        clearProgress(fid)
        mainHandler.post { fileTransfer.cancel(fid) }
        // tell the other phone(s), so they stop waiting too (a "no" reply means cancelled)
        val no = Envelope.encodeFileReply(Hex.decode(fid), false)
        val group = _groups.value.firstOrNull { it.chatId == m.contactId }
        if (group != null && m.outgoing) {
            handler.post {
                val gf = groupFiles[fid]
                val waiting = group.members.filter { gf == null || gf.status[it.idHex].let { s -> s == "pending" || s == "accepted" } }
                waiting.forEach { sendEncrypted(it, no) }
                // members who already have it are told too, so they stop passing it on
                group.members.filter { it !in waiting }.forEach { sendEncrypted(it, no) }
                finishGroupFile(fid)
                setFileState(fid, FileState.FAILED)
            }
        } else {
            peerFor(m)?.let { peer ->
                handler.post { sendEphemeralToMember(peer, no) }
                handler.postDelayed({ sendEphemeralToMember(peer, no) }, 1500)
            }
        }
    }

    /** Decrypts the received file into its final place. Runs on its own thread: big files take a while. */
    fun fileLogText(): String = FileLog.text()
    fun clearFileLog() = FileLog.clear()

    @Volatile private var fileBusy = false

    private val decrypting = java.util.Collections.synchronizedSet(HashSet<String>())

    private fun finishReceive(fid: String, encrypted: File) {
        // one decrypt per file: a second one would overwrite the same output and could mix the two
        if (findFile(fid)?.fstate == FileState.DONE || !decrypting.add(fid)) {
            FileLog.add("decrypt", fid, "skipped: already done or already decrypting")
            return
        }
        FileLog.add("decrypt", fid, "started, ${encrypted.length()} encrypted bytes")
        Thread {
            val ok = try {
                decryptReceived(fid, encrypted)
            } catch (_: Exception) {
                false
            } finally {
                decrypting.remove(fid)
            }
            // a group file that checked out is kept a while longer, to pass on to members who do not have it yet
            val keep = ok && findFile(fid)?.fkey != null && _shareFiles.value && encrypted.renameTo(outFile(fid))
            if (!keep) encrypted.delete()
            FileLog.add("decrypt", fid, if (ok) "decrypted and checked, file saved" else "decrypt FAILED (wrong key, damaged bytes or wrong size), file marked failed")
            handler.post {
                if (!ok) {
                    setFileState(fid, FileState.FAILED)
                } else {
                    val m = findFile(fid)
                    if (m?.fkey != null) {
                        // tell the person who sent it, through the mesh if they are no longer near
                        val group = _groups.value.firstOrNull { it.chatId == m.contactId }
                        group?.members?.firstOrNull { it.idHex == m.senderId }?.let { sendEncrypted(it, Envelope.encodeFileHave(Hex.decode(fid))) }
                        if (keep) startSeeding(m)
                    }
                }
            }
        }.start()
    }

    /** Pass a received group file on to the other members, for what is left of its day. Engine thread. */
    private fun startSeeding(m: Msg, restored: Map<String, String>? = null) {
        val fid = m.fid ?: return
        val group = _groups.value.firstOrNull { it.chatId == m.contactId } ?: return
        val left = FILE_KEEP_MS - (System.currentTimeMillis() - m.ts)
        if (!_shareFiles.value || left <= 0 || outFile(fid).length() != encryptedSize(m.fsize)) {
            outFile(fid).delete()
            return
        }
        FileLog.add("share", fid, "passing this file on to other group members for ${left / 60000} min")
        startGroupOffers(group, Hex.decode(fid), fid, m.fsize, Hex.decode(m.fkey ?: return), m.fname ?: "file", restored, left, author = m.senderId)
    }

    /** A group member (the sender, or someone who already has it) says the file can be fetched from them. */
    private fun onGroupFileAvailable(fid: String, from: String) {
        val m = findFile(fid) ?: return
        val group = _groups.value.firstOrNull { it.chatId == m.contactId } ?: return
        val member = group.members.firstOrNull { it.idHex == from } ?: return
        if (m.outgoing || m.fkey == null) return
        if (m.fstate == FileState.DONE) {
            sendEphemeralToMember(member, Envelope.encodeFileHave(Hex.decode(fid)))
            return
        }
        // an offer that travelled through the mesh from far away just waits until that phone is near
        if (_nearby.value.none { it.idHex == from }) return
        val receiving = m.fstate == FileState.RECEIVING
        if (receiving && _fileProgress.value.containsKey(fid)) return
        fileSource[fid] = from
        if (receiving) {
            sendEphemeralToMember(member, Envelope.encodeFileReply(Hex.decode(fid), true))
        } else if (m.fstate == FileState.OFFER || m.fstate == FileState.FAILED) {
            if (canReceiveFilesNow()) {
                FileLog.add("offer", fid, "auto-accepting group file from ${from.take(6)} (state ${m.fstate})")
                handler.post { answerFile(fid, true) }
            } else {
                FileLog.add("offer", fid, "cannot auto-accept: ${missingForFiles()}")
            }
        }
    }

    private fun decryptReceived(fid: String, encrypted: File): Boolean {
        val m = findFile(fid) ?: return false
        val key: ByteArray
        val base: ByteArray
        if (m.fkey != null) {
            // group file: the one-time key from the offer; bound to the author and the group
            key = Hex.decode(m.fkey)
            base = Packet.aad(Hex.decode(fid), Hex.decode(m.senderId ?: return false), Hex.decode(m.contactId.removePrefix(Group.GROUP_PREFIX)))
        } else {
            val contact = _contacts.value.firstOrNull { it.idHex == m.contactId } ?: return false
            key = identity.sharedKey(contact.pub)
            base = Packet.aad(Hex.decode(fid), Hex.decode(m.contactId), identity.id)
        }
        val dir = File(app.filesDir, "received").apply { mkdirs() }
        val target = File(dir, fid + "_" + (m.fname ?: "file"))
        val work = File(dir, fid + ".tmp")
        var total = 0L
        val sha = java.security.MessageDigest.getInstance("SHA-256")
        var good = false
        try {
            encrypted.inputStream().buffered().use { src ->
                java.io.BufferedOutputStream(java.io.FileOutputStream(work)).use { out ->
                    var current = readChunk(src, FILE_CHUNK + Crypto.SEAL_OVERHEAD)
                    var index = 0L
                    good = current != null
                    while (current != null) {
                        val next = readChunk(src, FILE_CHUNK + Crypto.SEAL_OVERHEAD)
                        val plain = Crypto.open(key, current, chunkAad(base, index, next == null))
                        if (plain == null) {
                            good = false
                            break
                        }
                        out.write(plain)
                        sha.update(plain)
                        total += plain.size
                        index++
                        current = next
                    }
                }
            }
        } catch (_: Exception) {
            good = false
        }
        if (!good || total != m.fsize || work.length() != m.fsize) {
            work.delete()
            return false
        }
        target.delete()
        if (!work.renameTo(target)) {
            work.delete()
            return false
        }
        FileLog.add("decrypt", fid, "received file fingerprint ${Hex.encode(sha.digest()).take(12)} (must equal the sender's fingerprint)")
        makeThumb(fid, m.fname ?: "file", null, target)
        handler.post {
            setFileState(fid, FileState.DONE, target.absolutePath)
            clearProgress(fid)
        }
        return true
    }

    // ------------------------------------------------------------ typing

    private val _typing = MutableStateFlow<Map<String, Map<String, Long>>>(emptyMap())
    /** Chat id to who is typing there (sender id to when it stops counting). */
    val typing: StateFlow<Map<String, Map<String, Long>>> = _typing.asStateFlow()
    private val lastTypingSent = HashMap<String, Long>()

    /** Call as the user types. Tells the other people in range at most once every few seconds. */
    fun typing(chatId: String) {
        val now = System.currentTimeMillis()
        if (now - (lastTypingSent[chatId] ?: 0L) < TYPING_SEND_MS) return
        lastTypingSent[chatId] = now
        val group = _groups.value.firstOrNull { it.chatId == chatId }
        val contact = _contacts.value.firstOrNull { it.idHex == chatId }
        handler.post {
            val targets = when {
                group != null -> group.members.map { it to Hex.decode(group.idHex) }
                contact != null -> listOf(GroupMember(contact.idHex, contact.pub) to ByteArray(Envelope.GROUP_ID_SIZE))
                else -> emptyList()
            }
            targets.filter { !_blocked.value.contains(it.first.idHex) }.forEach { (to, gid) ->
                router.sendEphemeral(buildDm(to, Envelope.encodeTyping(gid), System.currentTimeMillis(), ttl = 1))
            }
        }
    }

    private fun setTyping(chatId: String, senderHex: String) {
        val until = System.currentTimeMillis() + TYPING_SHOW_MS
        _typing.update { it + (chatId to ((it[chatId] ?: emptyMap()) + (senderHex to until))) }
        handler.postDelayed({ pruneTyping() }, TYPING_SHOW_MS + 100)
    }

    private fun clearTyping(chatId: String, senderHex: String) {
        _typing.update { map ->
            val inner = map[chatId] ?: return@update map
            if (!inner.containsKey(senderHex)) map else map + (chatId to (inner - senderHex))
        }
    }

    private fun pruneTyping() {
        val now = System.currentTimeMillis()
        _typing.update { map -> map.mapValues { (_, inner) -> inner.filterValues { it > now } }.filterValues { it.isNotEmpty() } }
    }

    /** Tells everyone in [group] our name, so they see a name and not a code. Safe to call often. */
    private fun shareNameWithGroup(group: Group) {
        val plain = Envelope.encodeMemberName(_name.value.ifBlank { "anon" })
        handler.post {
            group.members.filter { !_blocked.value.containsKey(it.idHex) }.forEach { sendEncrypted(it, plain) }
        }
    }

    /** Adds a group member to your contacts, using the name they told the group. Returns an error or null. */
    fun addMemberAsContact(memberId: String): String? {
        if (_contacts.value.any { it.idHex == memberId }) return "Already in your contacts."
        val m = _groups.value.firstNotNullOfOrNull { g -> g.members.firstOrNull { it.idHex == memberId } } ?: return "Member not found."
        _contacts.update { it + Contact(m.idHex, nameOf(m.idHex).take(24), m.pub) }
        scheduleSave(saveContacts)
        clearRequest(m.idHex)
        handler.post { router.resyncAll() }
        return null
    }

    /** Name for a person in a group: a contact, someone nearby, or a short code. */
    fun nameOf(idHex: String?): String {
        if (idHex == null) return "Someone"
        _contacts.value.firstOrNull { it.idHex == idHex }?.let { return it.name }
        _requests.value.firstOrNull { it.idHex == idHex }?.let { return it.name }
        _nearby.value.firstOrNull { it.idHex == idHex }?.let { return it.name }
        _known.value[idHex]?.let { return it }
        return "Member " + idHex.take(4)
    }

    // ------------------------------------------------------------ unread

    /** Call while a conversation is open on screen. Clears its unread count and its notification. */
    fun markRead(chatId: String) {
        if (!appInForeground) return
        tellSenderWeRead(chatId)
        _readAt.update { it + (chatId to System.currentTimeMillis()) }
        scheduleSave(saveRead)
        cancelNotification(chatId)
    }

    /** Sends "seen" for messages that arrived since the chat was last open, to whoever wrote them. */
    private fun tellSenderWeRead(chatId: String, force: Boolean = false) {
        val unseen = _messages.value[chatId].orEmpty().filter { !it.outgoing && (force || !it.seen) && !it.deleted && !it.system }
        if (unseen.isEmpty()) return
        // Receipts only for recent messages: old ones (from before this feature, or long ago) are marked silently.
        val recent = System.currentTimeMillis() - CHANGE_WINDOW_MS
        val fresh = unseen.filter { it.ts > recent }
        val refs = unseen.map { it.ref }.toSet()
        _messages.update { map ->
            val list = map[chatId] ?: return@update map
            map + (chatId to list.map { if (it.ref in refs && !it.outgoing) it.copy(seen = true) else it })
        }
        scheduleSave(saveMessages)
        val group = _groups.value.firstOrNull { it.chatId == chatId }
        val contact = _contacts.value.firstOrNull { it.idHex == chatId }
        if (fresh.isEmpty()) return
        handler.post {
            if (group != null) {
                val gid = Hex.decode(group.idHex)
                fresh.groupBy { it.senderId }.forEach { (author, msgs) ->
                    val member = group.members.firstOrNull { it.idHex == author } ?: return@forEach
                    msgs.chunked(Envelope.MAX_SEEN_REFS).forEach { part ->
                        sendEncrypted(member, Envelope.encodeSeen(gid, part.map { Hex.decode(it.ref) }))
                    }
                }
            } else if (contact != null) {
                val to = GroupMember(contact.idHex, contact.pub)
                fresh.chunked(Envelope.MAX_SEEN_REFS).forEach { part ->
                    sendEncrypted(to, Envelope.encodeSeen(ByteArray(Envelope.GROUP_ID_SIZE), part.map { Hex.decode(it.ref) }))
                }
            }
        }
    }

    private fun cancelNotification(chatId: String) {
        try {
            NotificationManagerCompat.from(app).cancel(chatId.hashCode())
        } catch (_: Exception) {
        }
    }

    // ------------------------------------------------------------ backup

    /** Everything needed to become this identity again, encrypted with [passphrase]. Slow (key stretching): call off the main thread. */
    fun createBackup(passphrase: String): String = Backup.seal(passphrase, backupData(withChats = false))

    /** Chats go only into the backup file: they are far too big for a code that is copied and shared. */
    private fun backupData(withChats: Boolean): ByteArray {
        val (priv, pub) = identity.exportKeys()
        val json = JSONObject()
            .put("v", 1)
            .put("name", _name.value)
            .put("priv", priv)
            .put("pub", pub)
            .put("contacts", JSONArray(storage.encodeContacts(_contacts.value)))
            .put("groups", JSONArray(storage.encodeGroups(_groups.value)))
        if (withChats) json.put("messages", storage.encodeMessages(_messages.value.values.flatten()))
        return json.toString().toByteArray(Charsets.UTF_8)
    }

    // ---- automatic backup

    val autoBackup = AutoBackup(app)
    private var backupQueued = false
    private val backupNow = Runnable {
        backupQueued = false
        writeBackup()
    }

    private fun writeBackup() {
        if (restoring || !autoBackup.enabled) return
        val data = backupData(withChats = true)
        Thread { autoBackup.write(data) }.start()
    }

    /** Something worth keeping changed. Writes a little later, so a busy chat does not write all the time. */
    private fun backupSoon() {
        if (restoring || backupQueued || !autoBackup.enabled) return
        backupQueued = true
        handler.postDelayed(backupNow, BACKUP_AFTER_MS)
    }

    fun backUpNow() {
        handler.post { writeBackup() }
    }

    /** Returns an error message, or null. Slow: call off the main thread. */
    fun enableAutoBackup(folder: android.net.Uri, passphrase: String): String? = try {
        autoBackup.enable(folder, passphrase)
        backUpNow()
        null
    } catch (e: Exception) {
        "That folder cannot be used. Pick another one."
    }

    /**
     * Replaces this phone's identity, name, contacts, groups and chats with the backup. Files are not in a backup.
     * Returns an error message, or null on success. The app must be closed and opened again afterwards.
     * Slow (key stretching): call off the main thread.
     */
    fun restoreBackup(passphrase: String, text: String): String? {
        val data = Backup.open(passphrase, text) ?: return "Wrong passphrase, or this is not a complete OFFGRID backup."
        val name: String
        val priv: String
        val pub: String
        val contacts: List<Contact>
        val groups: List<Group>
        val messages: List<Msg>
        try {
            val json = JSONObject(String(data, Charsets.UTF_8))
            if (json.getInt("v") != 1) return "This backup is from a newer version of OFFGRID."
            name = json.getString("name").trim().take(24)
            priv = json.getString("priv")
            pub = json.getString("pub")
            contacts = storage.decodeContacts(json.getJSONArray("contacts").toString())
            groups = storage.decodeGroups(json.getJSONArray("groups").toString())
            // the files themselves are not in a backup, so nothing may point at one
            messages = storage.decodeMessages(json.optJSONArray("messages") ?: JSONArray()).map {
                if (it.fid == null) it else it.copy(fpath = null, fkey = null, fstate = if (FileState.inFlight(it.fstate)) FileState.FAILED else it.fstate)
            }
        } catch (e: Exception) {
            return "The backup is damaged."
        }
        if (name.isEmpty() || !Identity.isValid(priv, pub)) return "The backup is damaged."
        restoring = true
        handler.removeCallbacksAndMessages(null)
        pendingSaves.clear()
        var error: String? = null
        val done = CountDownLatch(1)
        handler.post {
            try {
                storage.wipe()
                storage.name = name
                storage.saveContacts(contacts)
                storage.saveGroups(groups)
                storage.saveMessages(messages)
                Identity.write(app, priv, pub)
            } catch (e: Exception) {
                error = "Could not write the restored data."
                restoring = false
            } finally {
                done.countDown()
            }
        }
        if (!done.await(10, TimeUnit.SECONDS)) {
            restoring = false
            return "Restore took too long. Try again."
        }
        return error
    }

    private fun clearRequest(idHex: String) {
        if (_requests.value.any { it.idHex == idHex }) {
            _requests.update { list -> list.filter { it.idHex != idHex } }
            scheduleSave(saveRequests)
        }
    }

    /** Start a chat with a phone from the Nearby list. Returns an error message, or null on success. */
    fun addNearby(idHex: String): String? {
        val peer = _nearby.value.firstOrNull { it.idHex == idHex } ?: return "That phone is no longer nearby."
        if (_contacts.value.none { it.idHex == idHex }) {
            if (_blocked.value.contains(idHex)) {
                _blocked.update { it - idHex }
                scheduleSave(saveBlocked)
            }
            _contacts.update { it + Contact(peer.idHex, peer.name, peer.pub) }
            scheduleSave(saveContacts)
            clearRequest(idHex)
        }
        return null
    }

    /**
     * The same person came back with a new key (for example after reinstalling the app).
     * Moves the old chat to the new code and removes the old contact. The user confirms this in the UI.
     */
    fun replaceContact(oldId: String, newId: String) {
        if (oldId == newId) return
        val nearby = _nearby.value.firstOrNull { it.idHex == newId }
        val request = _requests.value.firstOrNull { it.idHex == newId }
        val existing = _contacts.value.firstOrNull { it.idHex == newId }
        val name = existing?.name ?: nearby?.name ?: request?.name ?: return
        val pub = existing?.pub ?: nearby?.pub ?: request?.pub ?: return
        _contacts.update { list ->
            val kept = list.filter { it.idHex != oldId && it.idHex != newId }
            kept + Contact(newId, name, pub)
        }
        // Messages that never reached the old key are encrypted for a key nobody holds any more: send them again.
        val resend = _messages.value[oldId].orEmpty().filter { it.outgoing && !it.delivered }.map { it.text }
        _messages.update { map ->
            val moved = map[oldId].orEmpty().filterNot { it.outgoing && !it.delivered }.map { it.copy(contactId = newId) }
            val merged = (map[newId].orEmpty() + moved).sortedBy { it.ts }.takeLast(MAX_MESSAGES_PER_CONTACT)
            (map - oldId) + (newId to merged)
        }
        clearRequest(newId)
        if (_blocked.value.contains(newId)) {
            _blocked.update { it - newId }
            scheduleSave(saveBlocked)
        }
        scheduleSave(saveContacts)
        scheduleSave(saveMessages)
        resend.forEach { sendMessage(newId, it) }
    }

    fun acceptRequest(idHex: String) {
        val request = _requests.value.firstOrNull { it.idHex == idHex } ?: return
        if (_contacts.value.none { it.idHex == idHex }) {
            _contacts.update { it + Contact(request.idHex, request.name, request.pub) }
            scheduleSave(saveContacts)
        }
        clearRequest(idHex)
        // Their first messages were read while they were still a request, when no receipt was sent. Send them now.
        tellSenderWeRead(idHex, force = true)
    }

    /** Lets a blocked person write to you again (they arrive as a new message request). */
    fun unblock(idHex: String) {
        _blocked.update { it - idHex }
        scheduleSave(saveBlocked)
    }

    /** Blocks a contact. The contact and the chat stay; their new messages are dropped until you unblock. */
    fun blockContact(idHex: String) {
        stories.dropAuthor(idHex)
        val name = _contacts.value.firstOrNull { it.idHex == idHex }?.name.orEmpty()
        _blocked.update { it + (idHex to name) }
        scheduleSave(saveBlocked)
    }

    fun blockRequest(idHex: String) {
        stories.dropAuthor(idHex)
        val name = _requests.value.firstOrNull { it.idHex == idHex }?.name.orEmpty()
        _blocked.update { it + (idHex to name) }
        _messages.update { it - idHex }
        clearRequest(idHex)
        scheduleSave(saveBlocked)
        scheduleSave(saveMessages)
    }

    // ------------------------------------------------------------ sending

    fun sendMessage(contactId: String, rawText: String, forwarded: Boolean = false, quote: Quote? = null) {
        val text = rawText.trim()
        if (text.isEmpty() || text.toByteArray(Charsets.UTF_8).size > MAX_TEXT_BYTES) return
        val contact = _contacts.value.firstOrNull { it.idHex == contactId } ?: return
        handler.post {
            val id = Crypto.randomBytes(Packet.ID_SIZE)
            val recipient = Hex.decode(contactId)
            val aad = Packet.aad(id, identity.id, recipient)
            val bytes = text.toByteArray(Charsets.UTF_8)
            val wire = when {
                quote != null -> Envelope.encodeReply(Hex.decode(quote.authorHex), quote.text, bytes)
                forwarded -> Envelope.encodeForwarded(bytes)
                else -> bytes
            }
            val sealed = Crypto.seal(identity.sharedKey(contact.pub), wire, aad)
            val now = System.currentTimeMillis()
            val packet = Packet(PacketType.DM, TTL_DM, id, identity.id, recipient, now, sealed)
            addMessage(Msg(Hex.encode(id), contactId, text, outgoing = true, ts = now, delivered = false, fwd = forwarded, qa = quote?.authorHex, qt = quote?.text))
            router.sendOwn(packet)
        }
    }

    fun sendSos(text: String = "SOS") {
        val body = text.trim().ifEmpty { "SOS" }.toByteArray(Charsets.UTF_8).let {
            if (it.size > MAX_SOS_TEXT_BYTES) it.copyOf(MAX_SOS_TEXT_BYTES) else it
        }
        val last = lastKnownLocation()
        if (last != null || Build.VERSION.SDK_INT < 30 || !hasLocationPermission()) {
            transmitSos(body, last)
        } else {
            // No recent location on the phone: ask the GPS for a fresh fix (works offline), wait at most 8 s.
            freshLocation { fix -> transmitSos(body, fix) }
        }
    }

    private fun transmitSos(body: ByteArray, location: Location?) {
        handler.post {
            val buf = ByteBuffer.allocate(1 + (if (location != null) 8 else 0) + body.size)
            if (location != null) {
                buf.put(1)
                buf.putFloat(location.latitude.toFloat())
                buf.putFloat(location.longitude.toFloat())
            } else {
                buf.put(0)
            }
            buf.put(body)
            val packet = Packet(
                PacketType.SOS, TTL_SOS, Crypto.randomBytes(Packet.ID_SIZE), identity.id,
                Packet.ZERO_ID, System.currentTimeMillis(), buf.array(),
            )
            router.sendOwn(packet)
            _sosSentAt.value = System.currentTimeMillis()
        }
    }

    fun dismissAlert(id: String) {
        _alerts.update { list -> list.filter { it.id != id } }
        scheduleSave(saveAlerts)
    }

    fun clearAlerts() {
        _alerts.value = emptyList()
        scheduleSave(saveAlerts)
    }

    private fun hasLocationPermission(): Boolean =
        ContextCompat.checkSelfPermission(app, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(app, Manifest.permission.ACCESS_COARSE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED

    /** One fresh GPS fix, or null after 8 s. [done] is called exactly once. */
    @SuppressLint("MissingPermission")
    private fun freshLocation(done: (Location?) -> Unit) {
        if (Build.VERSION.SDK_INT < 30) {
            done(null)
            return
        }
        val finished = AtomicBoolean(false)
        fun finish(loc: Location?) {
            if (finished.compareAndSet(false, true)) done(loc)
        }
        try {
            val lm = app.getSystemService(Context.LOCATION_SERVICE) as LocationManager
            val provider = if (lm.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
                LocationManager.GPS_PROVIDER
            } else {
                LocationManager.NETWORK_PROVIDER
            }
            val cancel = CancellationSignal()
            lm.getCurrentLocation(provider, cancel, { r -> handler.post(r) }) { loc -> finish(loc) }
            handler.postDelayed({
                cancel.cancel()
                finish(null)
            }, 8_000L)
        } catch (e: Exception) {
            finish(null)
        }
    }

    @SuppressLint("MissingPermission")
    private fun lastKnownLocation(): Location? {
        if (!hasLocationPermission()) return null
        val lm = app.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        return listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER, LocationManager.PASSIVE_PROVIDER)
            .mapNotNull { provider ->
                try {
                    lm.getLastKnownLocation(provider)
                } catch (e: Exception) {
                    null
                }
            }
            .maxByOrNull { it.time }
    }

    // ------------------------------------------------------------ Router.Host

    override fun peers(): Collection<String> = (transport?.peers() ?: emptyList<String>()) + nearbyLinks

    override fun sendTo(peer: String, data: ByteArray) {
        if (peer.startsWith(NEARBY_LINK)) {
            mainHandler.post { fileTransfer.sendFrame(peer.removePrefix(NEARBY_LINK), data) }
        } else {
            transport?.send(peer, data)
        }
    }

    override fun sendBacklog(peer: String, data: ByteArray) {
        // the file link has room for old mail and new alike
        if (peer.startsWith(NEARBY_LINK)) sendTo(peer, data) else transport?.send(peer, data, backlog = true)
    }

    override fun postDelayed(delayMs: Long, block: () -> Unit) {
        handler.postDelayed(block, delayMs)
    }

    override fun onDirectMessage(packet: Packet): Boolean {
        val senderHex = Hex.encode(packet.sender)
        if (_blocked.value.contains(senderHex)) {
            // Dropped silently and acknowledged so the sender stops retrying. The one exception: if they try to add
            // us to a group, tell them it cannot be done (like WhatsApp), so they are not left wondering.
            val blockedPub = _contacts.value.firstOrNull { it.idHex == senderHex }?.pub
            if (blockedPub != null) {
                val plainBlocked = Crypto.open(identity.sharedKey(blockedPub), packet.payload, packet.aad())
                val invite = plainBlocked?.let { Envelope.decode(it) } as? Envelope.Invite
                if (invite != null) {
                    sendEncrypted(GroupMember(senderHex, blockedPub), Envelope.encodeDeclined(invite.groupId))
                }
            }
            return true
        }
        val contact = _contacts.value.firstOrNull { it.idHex == senderHex }
        val intro = introCache[senderHex]
        val memberPub = _groups.value.firstNotNullOfOrNull { g -> g.members.firstOrNull { it.idHex == senderHex } }?.pub
        // We can only read it if we know the sender's key: a contact, a group member, or a phone that introduced itself.
        val pub = contact?.pub ?: memberPub ?: intro?.pub ?: return false
        val plain = Crypto.open(identity.sharedKey(pub), packet.payload, packet.aad()) ?: return false
        val decoded = Envelope.decode(plain) ?: return true // unreadable content: drop it and stop retries
        val fwd = decoded is Envelope.Forwarded
        val reply = decoded as? Envelope.Reply
        val qa = reply?.let { Hex.encode(it.authorId) }
        val qt = reply?.quote
        val body = when (decoded) {
            is Envelope.Forwarded -> decoded.inner
            is Envelope.Reply -> decoded.inner
            else -> decoded
        }
        val now = System.currentTimeMillis()
        return when (body) {
            is Envelope.Forwarded, is Envelope.Reply -> true // already unwrapped above
            is Envelope.Text -> {
                if (contact != null) {
                    addMessage(Msg(packet.idHex, senderHex, body.text, outgoing = false, ts = now, delivered = true, fwd = fwd, qa = qa, qt = qt))
                    notifyConversation(senderHex, contact.name)
                    true
                } else if (intro == null) {
                    false // a group member who is not a contact and has not introduced themselves yet
                } else {
                    val existing = _requests.value.any { it.idHex == senderHex }
                    if (!existing && _requests.value.size >= MAX_REQUESTS) return false
                    if (existing && _messages.value[senderHex].orEmpty().size >= MAX_REQUEST_MESSAGES) return true
                    if (!existing) {
                        _requests.update { it + MessageRequest(intro.idHex, intro.name, intro.pub) }
                        scheduleSave(saveRequests)
                    }
                    addMessage(Msg(packet.idHex, senderHex, body.text, outgoing = false, ts = now, delivered = true, fwd = fwd, qa = qa, qt = qt))
                    notifyConversation(senderHex, intro.name, request = true)
                    true
                }
            }
            is Envelope.GroupText -> {
                val gid = Hex.encode(body.groupId)
                val group = _groups.value.firstOrNull { it.idHex == gid }
                    ?: return false // the invite may still be on its way
                if (group.members.none { it.idHex == senderHex }) return true // not a member: ignore
                addMessage(Msg(packet.idHex, group.chatId, body.text, outgoing = false, ts = now, delivered = true, senderId = senderHex, gmid = Hex.encode(body.messageId), fwd = fwd, qa = qa, qt = qt))
                notifyConversation(group.chatId, group.name, group = true)
                true
            }
            is Envelope.Update -> {
                val gid = Hex.encode(body.groupId)
                val group = _groups.value.firstOrNull { it.idHex == gid } ?: return false
                if (group.adminId != senderHex) return true // only the admin changes a group
                val members = ArrayList<GroupMember>()
                members.add(GroupMember(senderHex, pub))
                for (key in body.memberKeys) {
                    val id = Hex.encode(Crypto.idOf(key))
                    if (id == identity.idHex || members.any { it.idHex == id }) continue
                    try {
                        Crypto.rawToPublic(key)
                    } catch (_: Exception) {
                        return true
                    }
                    members.add(GroupMember(id, key))
                }
                for (gone in group.members.filter { old -> members.none { it.idHex == old.idHex } }) {
                    systemNote(group.chatId, "${mention(gone.idHex)} is no longer in the group")
                }
                for (new in members.filter { m -> group.members.none { it.idHex == m.idHex } }) {
                    systemNote(group.chatId, "${mention(new.idHex)} was added")
                }
                val changed = Group(gid, group.name, members, group.adminId)
                _groups.update { list -> list.map { if (it.idHex == gid) changed else it } }
                scheduleSave(saveGroups)
                shareNameWithGroup(changed)
                true
            }
            is Envelope.MemberName -> {
                if (contact == null && _groups.value.any { g -> g.members.any { it.idHex == senderHex } }) {
                    val clean = body.name.filter { !it.isISOControl() }.trim().take(24)
                    if (clean.isNotEmpty() && _known.value[senderHex] != clean) {
                        _known.update { it + (senderHex to clean) }
                        scheduleSave(saveNames)
                    }
                }
                true
            }
            is Envelope.FileOffer -> {
                if (contact == null || body.size <= 0) return true // files only from contacts
                val fidHex = Hex.encode(body.fileId)
                val shown = safeFileName(body.name)
                FileLog.add("offer", fidHex, "file offered by a contact, ${body.size} bytes (waiting for Accept)")
                addMessage(
                    Msg(
                        fidHex, senderHex, "\uD83D\uDCCE $shown", outgoing = false, ts = now, delivered = true,
                        fid = fidHex, fname = shown, fsize = body.size, fstate = FileState.OFFER,
                    ),
                )
                notifyConversation(senderHex, contact.name)
                true
            }
            is Envelope.GroupFileOffer -> {
                val gid = Hex.encode(body.groupId)
                val group = _groups.value.firstOrNull { it.idHex == gid && it.members.any { m -> m.idHex == senderHex } } ?: return true
                if (body.size <= 0) return true
                val fidHex = Hex.encode(body.fileId)
                val shown = safeFileName(body.name)
                val existing = findFile(fidHex)
                if (existing == null) {
                    addMessage(
                        Msg(
                            fidHex, group.chatId, "\uD83D\uDCCE $shown", outgoing = false, ts = now, delivered = true, senderId = senderHex,
                            fid = fidHex, fname = shown, fsize = body.size, fstate = FileState.OFFER, fkey = Hex.encode(body.key),
                        ),
                    )
                    notifyConversation(group.chatId, group.name, group = true)
                }
                // The sender already chose to share it with the whole group: take it without asking, if this phone is ready.
                // The offer keeps coming while the sender waits for us, so a file that did not finish is tried again here.
                if (existing == null) FileLog.add("offer", fidHex, "group file offered, size ${body.size}")
                handler.post { onGroupFileAvailable(fidHex, senderHex) }
                true
            }
            is Envelope.Story -> {
                if (contact != null) handler.post { stories.onStory(contact, body) }
                true
            }
            is Envelope.StoryNote -> {
                if (contact != null) handler.post { stories.onNote(contact, body.kind, body.storyId, body.emoji) }
                true
            }
            is Envelope.FileShare -> {
                val fidHex = Hex.encode(body.fileId)
                handler.post { onGroupFileAvailable(fidHex, senderHex) }
                true
            }
            is Envelope.FileHave -> {
                val fidHex = Hex.encode(body.fileId)
                handler.post { groupFileMember(fidHex, senderHex, "done") }
                true
            }
            is Envelope.FileReply -> {
                val fidHex = Hex.encode(body.fileId)
                val m = findFile(fidHex)
                if (m != null && m.outgoing && body.accept && (m.fstate == FileState.FAILED || m.fstate == FileState.DECLINED)) {
                    // they say yes to a file we cancelled or gave up on: tell them again so they stop waiting
                    FileLog.add("offer", fidHex, "accept from ${senderHex.take(6)} for a cancelled file, telling them it is cancelled")
                    val gm = _groups.value.firstOrNull { it.chatId == m.contactId }?.members?.firstOrNull { it.idHex == senderHex }
                        ?: _contacts.value.firstOrNull { it.idHex == senderHex }?.let { GroupMember(it.idHex, it.pub) }
                    if (gm != null) {
                        val no = Envelope.encodeFileReply(body.fileId, false)
                        handler.post { sendEphemeralToMember(gm, no) }
                    }
                    return true
                }
                // a member answering a file we are passing on
                if (m != null && !m.outgoing && senderHex != m.senderId && groupFiles[fidHex]?.seeding == true) {
                    groupFileMember(fidHex, senderHex, if (body.accept) "accepted" else "declined")
                    return true
                }
                // the sender cancelled a file we already have: stop passing it on
                if (m != null && !m.outgoing && senderHex == m.senderId && !body.accept && groupFiles[fidHex]?.seeding == true) {
                    finishGroupFile(fidHex)
                    return true
                }
                if (m != null && m.outgoing && m.contactId.startsWith(Group.GROUP_PREFIX)) {
                    // a group member answering our offer
                    groupFileMember(fidHex, senderHex, if (body.accept) "accepted" else "declined")
                    return true
                }
                if (m != null && !m.outgoing && m.fkey != null && m.senderId == senderHex && !body.accept &&
                    (m.fstate == FileState.OFFER || m.fstate == FileState.RECEIVING)
                ) {
                    FileLog.add("cancel", fidHex, "the sender cancelled this file")
                    setFileState(fidHex, FileState.CANCELLED)
                    partFile(fidHex).delete()
                    clearProgress(fidHex)
                    mainHandler.post { fileTransfer.cancel(fidHex) }
                    return true
                }
                if (m != null && !m.outgoing && m.contactId == senderHex && !body.accept &&
                    (m.fstate == FileState.OFFER || m.fstate == FileState.RECEIVING)
                ) {
                    // the sender cancelled
                    FileLog.add("cancel", fidHex, "the sender cancelled this file")
                    setFileState(fidHex, FileState.CANCELLED)
                    partFile(fidHex).delete()
                    clearProgress(fidHex)
                    mainHandler.post { fileTransfer.cancel(fidHex) }
                } else if (m != null && m.outgoing && m.contactId == senderHex && m.fstate == FileState.SENDING && !body.accept) {
                    // the receiver cancelled while we were sending
                    setFileState(fidHex, FileState.DECLINED)
                    outFile(fidHex).delete()
                    clearProgress(fidHex)
                    mainHandler.post { fileTransfer.cancel(fidHex) }
                } else if (m != null && m.outgoing && m.contactId == senderHex && m.fstate == FileState.WAITING) {
                    if (body.accept) {
                        setFileState(fidHex, FileState.SENDING)
                        mainHandler.post { fileTransfer.send(fidHex, outFile(fidHex)) }
                    } else {
                        setFileState(fidHex, FileState.DECLINED)
                        outFile(fidHex).delete()
                    }
                }
                true
            }
            is Envelope.Typing -> {
                val oneToOne = body.groupId.all { it == 0.toByte() }
                val chatId = if (oneToOne) {
                    if (contact != null) senderHex else null
                } else {
                    val gid = Hex.encode(body.groupId)
                    _groups.value.firstOrNull { it.idHex == gid && it.members.any { m -> m.idHex == senderHex } }?.chatId
                }
                if (chatId != null) setTyping(chatId, senderHex)
                true
            }
            is Envelope.Control -> handleControl(body, senderHex, contact)
            is Envelope.Seen -> {
                val oneToOne = body.groupId.all { it == 0.toByte() }
                val chatId = if (oneToOne) {
                    senderHex
                } else {
                    val gid = Hex.encode(body.groupId)
                    _groups.value.firstOrNull { it.idHex == gid && it.members.any { m -> m.idHex == senderHex } }?.chatId
                }
                if (chatId != null) {
                    val refs = body.refs.map { Hex.encode(it) }.toSet()
                    _messages.update { map ->
                        val list = map[chatId] ?: return@update map
                        map + (chatId to list.map { if (it.outgoing && !it.seen && it.ref in refs) it.copy(seen = true) else it })
                    }
                    scheduleSave(saveMessages)
                }
                true
            }
            is Envelope.Left -> {
                memberGone(Hex.encode(body.groupId), senderHex, note = "%n left")
                true
            }
            is Envelope.Declined -> {
                val gid = Hex.encode(body.groupId)
                val group = _groups.value.firstOrNull { it.idHex == gid }
                if (group != null && isAdmin(group) && group.members.any { it.idHex == senderHex }) {
                    memberGone(gid, senderHex)
                    _notice.tryEmit("${nameOf(senderHex)} cannot be added to ${group.name}.")
                }
                true
            }
            is Envelope.Removed -> {
                val gid = Hex.encode(body.groupId)
                val group = _groups.value.firstOrNull { it.idHex == gid } ?: return true
                if (group.adminId != senderHex) return true
                removeGroup(group.chatId)
                notifyRemovedFromGroup(group.name, nameOf(senderHex))
                true
            }
            is Envelope.Invite -> {
                if (contact == null) return false // only people you accepted can add you to a group
                val gid = Hex.encode(body.groupId)
                if (_groups.value.any { it.idHex == gid }) return true
                if (_groups.value.size >= MAX_GROUPS) return true
                val members = ArrayList<GroupMember>()
                members.add(GroupMember(senderHex, contact.pub))
                for (key in body.memberKeys) {
                    val id = Hex.encode(Crypto.idOf(key))
                    if (id == identity.idHex || members.any { it.idHex == id }) continue
                    try {
                        Crypto.rawToPublic(key)
                    } catch (_: Exception) {
                        return true
                    }
                    members.add(GroupMember(id, key))
                }
                if (members.size < 2) return true
                val name = body.name.filter { !it.isISOControl() }.trim().take(16).ifEmpty { "Group" }
                val joined = Group(gid, name, members, adminId = senderHex)
                _groups.update { it + joined }
                scheduleSave(saveGroups)
                shareNameWithGroup(joined)
                notifyAddedToGroup(gid, name, contact.name)
                true
            }
        }
    }

    override fun introPayload(): ByteArray =
        identity.publicRaw + _name.value.ifBlank { "anon" }.toByteArray(Charsets.UTF_8).let {
            if (it.size > 96) it.copyOf(96) else it
        }

    override fun onIntro(peer: String, packet: Packet) {
        val p = packet.payload
        if (p.size < PUBLIC_KEY_SIZE || packet.sender.contentEquals(identity.id)) return
        val pub = p.copyOfRange(0, PUBLIC_KEY_SIZE)
        // The id must belong to the key, and the key must be a real P-256 point.
        if (!Crypto.idOf(pub).contentEquals(packet.sender)) return
        try {
            Crypto.rawToPublic(pub)
        } catch (_: Exception) {
            return
        }
        val name = String(p, PUBLIC_KEY_SIZE, p.size - PUBLIC_KEY_SIZE, Charsets.UTF_8)
            .filter { !it.isISOControl() }.trim().take(24).ifEmpty { "Unknown" }
        val nearby = NearbyPeer(Hex.encode(packet.sender), name, pub)
        linkPeers[peer] = nearby
        introCache[nearby.idHex] = nearby
        publishNearby()
        stories.tick()
    }

    private fun publishNearby() {
        _nearby.value = linkPeers.values.distinctBy { it.idHex }.sortedBy { it.name.lowercase() }
        refreshPeopleCount()
    }

    /** People, not links: one phone with two links counts once; links that have not introduced themselves yet count one each. */
    private fun refreshPeopleCount() {
        val links = peers().size
        val introduced = linkPeers.size
        _peers.value = linkPeers.values.map { it.idHex }.toSet().size + (links - introduced).coerceAtLeast(0)
    }

    override fun onSos(packet: Packet) {
        if (packet.sender.contentEquals(identity.id)) return
        val p = packet.payload
        if (p.isEmpty()) return
        var lat: Double? = null
        var lon: Double? = null
        var offset = 1
        if ((p[0].toInt() and 1) != 0 && p.size >= 9) {
            val buf = ByteBuffer.wrap(p, 1, 8)
            lat = buf.getFloat().toDouble()
            lon = buf.getFloat().toDouble()
            offset = 9
        }
        val text = String(p, offset, p.size - offset, Charsets.UTF_8)
        val senderHex = Hex.encode(packet.sender)
        val senderName = _contacts.value.firstOrNull { it.idHex == senderHex }?.name ?: introCache[senderHex]?.name
        val alert = SosAlert(packet.idHex, senderHex, text, lat, lon, System.currentTimeMillis(), senderName)
        _alerts.update { list -> (listOf(alert) + list.filter { it.id != alert.id }).take(MAX_ALERTS) }
        scheduleSave(saveAlerts)
        notifySos(alert)
    }

    /** The key shared with the person [id], if we know their public key. */
    private fun keyWith(id: ByteArray): ByteArray? {
        val hex = Hex.encode(id)
        val pub = _contacts.value.firstOrNull { it.idHex == hex }?.pub
            ?: _groups.value.firstNotNullOfOrNull { g -> g.members.firstOrNull { it.idHex == hex } }?.pub
            ?: introCache[hex]?.pub
            ?: return null
        return identity.sharedKey(pub)
    }

    override fun ackProof(original: Packet): ByteArray? = keyWith(original.sender)?.let { Crypto.ackTag(it, original.id) }

    override fun verifyAck(messageId: ByteArray, from: ByteArray, tag: ByteArray?): Boolean {
        if (tag == null) return false
        val key = keyWith(from)
        if (key == null) {
            FileLog.add("msg", Hex.encode(messageId), "cannot check the confirmation: phone ${Hex.encode(from).take(6)} is not a contact or group member here")
            return false
        }
        return java.security.MessageDigest.isEqual(Crypto.ackTag(key, messageId), tag)
    }

    override fun onAck(messageId: ByteArray) {
        val acked = Hex.encode(messageId)
        val id = ackMap[acked] ?: acked
        FileLog.add("msg", acked, "marked delivered (second tick)")
        var changed = false
        _messages.update { map ->
            map.mapValues { (_, list) ->
                list.map {
                    if (it.id == id && it.outgoing && !it.delivered) {
                        changed = true
                        it.copy(delivered = true)
                    } else {
                        it
                    }
                }
            }
        }
        if (changed) scheduleSave(saveMessages)
    }

    // ------------------------------------------------------------ BleTransport.Listener

    override fun onPeerUp(peer: String) {
        handler.post {
            router.onPeerConnected(peer)
            refreshPeopleCount()
        }
    }

    override fun onPeerDown(peer: String) {
        handler.post {
            router.onPeerDisconnected(peer)
            linkPeers.remove(peer)
            publishNearby()
        }
    }

    override fun onFrame(peer: String, frame: ByteArray) {
        handler.post { router.onReceive(peer, frame) }
    }

    fun resetPeerCount() {
        _peers.value = 0
        handler.post {
            linkPeers.clear()
            publishNearby()
        }
    }

    // ------------------------------------------------------------ messages + persistence

    private fun addMessage(msg: Msg) {
        if (!msg.outgoing) clearTyping(msg.contactId, msg.senderId ?: msg.contactId)
        _messages.update { map ->
            val current = map[msg.contactId].orEmpty()
            if (current.any { it.id == msg.id }) {
                map
            } else {
                map + (msg.contactId to (current + msg).takeLast(MAX_MESSAGES_PER_CONTACT))
            }
        }
        scheduleSave(saveMessages)
    }

    private val saveContacts = Runnable { storage.saveContacts(_contacts.value) }
    private val saveMessages = Runnable { storage.saveMessages(_messages.value.values.flatten()) }
    private val saveRequests = Runnable { storage.saveRequests(_requests.value) }
    private val saveGroupFiles = Runnable {
        storage.saveGroupFiles(groupFiles.mapValues { (_, g) -> HashMap(g.status) })
    }
    private val saveNames = Runnable { storage.saveNames(_known.value) }
    private val saveMuted = Runnable { storage.saveMuted(_muted.value) }
    private val saveBlocked = Runnable { storage.saveBlocked(_blocked.value) }
    private val saveAlerts = Runnable { storage.saveAlerts(_alerts.value) }
    private val saveGroups = Runnable { storage.saveGroups(_groups.value) }
    private val saveRead = Runnable { storage.saveReadTimes(_readAt.value) }
    private val saveForward = Runnable { storage.saveForward(forwardStore.snapshot()) }

    private fun scheduleSave(task: Runnable) {
        if (restoring) return
        // One save per burst. Restarting the wait on every change meant that steady traffic could put a save off for
        // good, and every short gap rewrote the whole file again.
        pendingSaves.computeIfAbsent(task) {
            Runnable {
                pendingSaves.remove(task)
                task.run()
            }.also { handler.postDelayed(it, if (task === saveForward) SAVE_STORE_MS else SAVE_MS) }
        }
        if (task === saveMessages || task === saveContacts || task === saveGroups) backupSoon()
    }

    // ------------------------------------------------------------ notifications

    private fun openAppIntent(): PendingIntent = PendingIntent.getActivity(
        app, 0, Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    /**
     * One notification per conversation, updated in place: the title carries the unread count and the body lists
     * the latest unread messages.
     */
    @SuppressLint("MissingPermission")
    private fun notifyConversation(key: String, title: String, group: Boolean = false, request: Boolean = false) {
        if (appInForeground || _muted.value.contains(key)) return
        val readAt = _readAt.value[key] ?: 0L
        val unread = _messages.value[key].orEmpty().filter { !it.outgoing && !it.system && it.ts > readAt }
        if (unread.isEmpty()) return
        fun line(m: Msg) = if (group) nameOf(m.senderId) + ": " + m.text else m.text
        val style = NotificationCompat.InboxStyle()
        unread.takeLast(5).forEach { style.addLine(line(it)) }
        if (unread.size > 1) style.setSummaryText("${unread.size} new messages")
        val heading = (if (request) "Message request from " else "") + title
        val n = NotificationCompat.Builder(app, OffgridApp.CHANNEL_MESSAGES)
            .setSmallIcon(R.drawable.ic_stat_mesh)
            .setContentTitle(if (unread.size > 1) "$heading (${unread.size})" else heading)
            .setContentText(line(unread.last()))
            .setStyle(style)
            .setNumber(unread.size)
            .setAutoCancel(true)
            .setContentIntent(openAppIntent())
            .build()
        notifySafely(key.hashCode(), n)
    }

    @SuppressLint("MissingPermission")
    private fun notifyRemovedFromGroup(name: String, by: String) {
        if (appInForeground) return
        val n = NotificationCompat.Builder(app, OffgridApp.CHANNEL_MESSAGES)
            .setSmallIcon(R.drawable.ic_stat_mesh)
            .setContentTitle("Removed from $name")
            .setContentText("$by removed you from the group")
            .setAutoCancel(true)
            .setContentIntent(openAppIntent())
            .build()
        notifySafely(("removed-" + name).hashCode(), n)
    }

    @SuppressLint("MissingPermission")
    private fun notifyAddedToGroup(gid: String, name: String, by: String) {
        if (appInForeground) return
        val n = NotificationCompat.Builder(app, OffgridApp.CHANNEL_MESSAGES)
            .setSmallIcon(R.drawable.ic_stat_mesh)
            .setContentTitle("New group: $name")
            .setContentText("$by added you")
            .setAutoCancel(true)
            .setContentIntent(openAppIntent())
            .build()
        notifySafely((Group.GROUP_PREFIX + gid).hashCode(), n)
    }

    @SuppressLint("MissingPermission")
    private fun notifySos(alert: SosAlert) {
        val where = if (alert.lat != null && alert.lon != null) " (%.4f, %.4f)".format(alert.lat, alert.lon) else ""
        val n = NotificationCompat.Builder(app, OffgridApp.CHANNEL_SOS)
            .setSmallIcon(R.drawable.ic_stat_mesh)
            .setContentTitle("SOS nearby")
            .setContentText(alert.text + where)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setAutoCancel(true)
            .setContentIntent(openAppIntent())
            .build()
        notifySafely(alert.id.hashCode(), n)
    }

    @SuppressLint("MissingPermission")
    private fun notifySafely(id: Int, notification: android.app.Notification) {
        try {
            val nm = NotificationManagerCompat.from(app)
            if (nm.areNotificationsEnabled()) nm.notify(id, notification)
        } catch (_: SecurityException) {
        }
    }

    init {
        handler.post { resumeFiles() }
    }

    companion object {
        private const val BACKUP_AFTER_MS = 10 * 60_000L
        const val RESYNC_MS = 30_000L
        const val PUBLIC_KEY_SIZE = 65
        const val MAX_REQUESTS = 50
        const val MAX_REQUEST_MESSAGES = 20
        const val MAX_PINNED = 3
        const val MAX_TEXT_BYTES = 160
        const val MAX_SOS_TEXT_BYTES = 120
        const val TTL_DM = 255 // the largest the one-byte field holds: no practical hop limit
        const val TTL_SOS = 255
        const val MAX_ALERTS = 30
        const val MAX_GROUPS = 30
        const val CHANGE_WINDOW_MS = 24L * 60 * 60 * 1000
        const val EDIT_WINDOW_MS = 15L * 60 * 1000
        const val FILE_CHUNK = 64 * 1024
        const val THUMB_PX = 960
        const val SPACE_MARGIN = 50L * 1024 * 1024
        const val OFFER_WAIT_MS = 10 * 60_000L
        const val RESEND_MS = 4_000L
        const val FILE_KEEP_MS = 24 * 60 * 60_000L // a file we sent stays on offer this long
        const val GROUP_RESEND_MS = 6_000L
        const val ACCEPT_STALE_MS = 2 * 60_000L // a member that said yes but never showed up goes back to waiting
        const val TYPING_SEND_MS = 3_000L
        const val TYPING_SHOW_MS = 5_000L
        const val MAX_MESSAGES_PER_CONTACT = 500
        const val SAVE_MS = 600L
        private const val NEARBY_LINK = "nb:"
        /** The mail carried for others is the biggest file and changes the most in a crowd. */
        const val SAVE_STORE_MS = 3_000L
    }
}
