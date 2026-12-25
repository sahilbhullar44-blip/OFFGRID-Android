package com.offgrid.chat.data

import com.offgrid.chat.mesh.Packet
import com.offgrid.chat.mesh.StoredPacket
import com.offgrid.chat.util.Hex
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Base64

/** Small JSON-file persistence. Volumes are tiny, so whole files are rewritten atomically. */
class Storage(private val dir: File) {
    init {
        dir.mkdirs()
    }

    private val chats = MessageDb(File(dir, "messages.db"))

    var name: String
        get() = read("name.txt").trim()
        set(value) = write("name.txt", value.trim())

    fun loadContacts(): List<Contact> = decodeContacts(read("contacts.json"))

    fun saveContacts(list: List<Contact>) = write("contacts.json", encodeContacts(list))

    fun encodeContacts(list: List<Contact>): String = JSONArray().also { arr ->
        list.forEach {
            arr.put(
                JSONObject()
                    .put("id", it.idHex)
                    .put("name", it.name)
                    .put("pub", Base64.getEncoder().encodeToString(it.pub)),
            )
        }
    }.toString()

    fun decodeContacts(text: String): List<Contact> = parseText(text) { o ->
        Contact(o.getString("id"), o.getString("name"), Base64.getDecoder().decode(o.getString("pub")))
    }

    fun loadRequests(): List<MessageRequest> = parse("requests.json") { o ->
        MessageRequest(o.getString("id"), o.getString("name"), Base64.getDecoder().decode(o.getString("pub")))
    }

    fun saveRequests(list: List<MessageRequest>) = write(
        "requests.json",
        JSONArray().also { arr ->
            list.forEach {
                arr.put(
                    JSONObject()
                        .put("id", it.idHex)
                        .put("name", it.name)
                        .put("pub", Base64.getEncoder().encodeToString(it.pub)),
                )
            }
        }.toString(),
    )

    fun loadGroups(): List<Group> = decodeGroups(read("groups.json"))

    fun saveGroups(list: List<Group>) = write("groups.json", encodeGroups(list))

    fun encodeGroups(list: List<Group>): String = JSONArray().also { arr ->
        list.forEach { g ->
            arr.put(
                JSONObject().put("id", g.idHex).put("name", g.name).put("a", g.adminId).put(
                    "m",
                    JSONArray().also { m ->
                        g.members.forEach {
                            m.put(JSONObject().put("id", it.idHex).put("pub", Base64.getEncoder().encodeToString(it.pub)))
                        }
                    },
                ),
            )
        }
    }.toString()

    fun decodeGroups(text: String): List<Group> = parseText(text) { o ->
        val members = o.getJSONArray("m")
        Group(
            o.getString("id"), o.getString("name"),
            (0 until members.length()).map {
                val m = members.getJSONObject(it)
                GroupMember(m.getString("id"), Base64.getDecoder().decode(m.getString("pub")))
            },
            adminId = o.optString("a", ""),
        )
    }

    /** When each conversation was last opened (millis). Messages newer than this count as unread. */
    fun readTimesExist(): Boolean = File(dir, "read.json").exists()

    fun loadReadTimes(): Map<String, Long> =
        parse("read.json") { o -> o.getString("c") to o.getLong("t") }.toMap()

    fun saveReadTimes(map: Map<String, Long>) = write(
        "read.json",
        JSONArray().also { arr -> map.forEach { (c, t) -> arr.put(JSONObject().put("c", c).put("t", t)) } }.toString(),
    )

    /** Deletes everything (used before a restore replaces this phone's identity). */
    @Synchronized
    fun wipe() {
        chats.close()
        dir.listFiles()?.forEach { it.delete() }
    }

    /** Blocked people: node id to the name they had when blocked (may be empty for older entries). */
    fun loadBlocked(): Map<String, String> =
        parse("blocked.json") { o -> o.getString("id") to o.optString("name", "") }.toMap()

    fun saveBlocked(map: Map<String, String>) = write(
        "blocked.json",
        JSONArray().also { arr -> map.forEach { (id, name) -> arr.put(JSONObject().put("id", id).put("name", name)) } }.toString(),
    )

    /** Chats (contact id or g_<gid>) whose notifications are silenced. */
    fun loadMuted(): Set<String> = parse("muted.json") { o -> o.getString("id") }.toSet()

    fun saveMuted(ids: Set<String>) = write(
        "muted.json",
        JSONArray().also { arr -> ids.forEach { arr.put(JSONObject().put("id", it)) } }.toString(),
    )

    /** Group files we are still offering: file id to (member id to status). */
    fun loadGroupFiles(): Map<String, Map<String, String>> = try {
        val o = JSONObject(read("groupfiles.json").ifBlank { "{}" })
        o.keys().asSequence().associateWith { fid ->
            val m = o.getJSONObject(fid)
            m.keys().asSequence().associateWith { m.getString(it) }
        }
    } catch (_: Exception) {
        emptyMap()
    }

    fun saveGroupFiles(map: Map<String, Map<String, String>>) = write(
        "groupfiles.json",
        JSONObject().also { o -> map.forEach { (fid, st) -> o.put(fid, JSONObject(st)) } }.toString(),
    )

    /** Small app settings (currently only the vibration switch). */
    fun loadHaptics(): Boolean = try {
        JSONObject(read("settings.json").ifBlank { "{}" }).optBoolean("haptics", true)
    } catch (_: Exception) {
        true
    }

    fun saveHaptics(on: Boolean) = write("settings.json", JSONObject().put("haptics", on).toString())

    private fun listsJson(): JSONObject = try {
        JSONObject(read("lists.json").ifBlank { "{}" })
    } catch (_: Exception) {
        JSONObject()
    }

    fun loadFavorites(): Set<String> {
        val a = listsJson().optJSONArray("fav") ?: return emptySet()
        return (0 until a.length()).map { a.getString(it) }.toSet()
    }

    fun loadPinned(): List<String> {
        val a = listsJson().optJSONArray("pin") ?: return emptyList()
        return (0 until a.length()).map { a.getString(it) }
    }

    fun loadLists(): List<ChatList> {
        val a = listsJson().optJSONArray("lists") ?: return emptyList()
        return (0 until a.length()).map {
            val o = a.getJSONObject(it)
            val ids = o.getJSONArray("ids")
            ChatList(o.getString("name"), (0 until ids.length()).map { i -> ids.getString(i) }.toSet())
        }
    }

    fun saveLists(favorites: Set<String>, lists: List<ChatList>, pinned: List<String>) = write(
        "lists.json",
        JSONObject()
            .put("fav", JSONArray(favorites.toList()))
            .put("pin", JSONArray(pinned))
            .put(
                "lists",
                JSONArray().also { arr -> lists.forEach { arr.put(JSONObject().put("name", it.name).put("ids", JSONArray(it.ids.toList()))) } },
            )
            .toString(),
    )

    /** Names that group members told us: id to name. */
    fun loadNames(): Map<String, String> = try {
        val o = JSONObject(read("names.json").ifBlank { "{}" })
        o.keys().asSequence().associateWith { o.getString(it) }
    } catch (_: Exception) {
        emptyMap()
    }

    fun saveNames(map: Map<String, String>) = write("names.json", JSONObject(map).toString())

    /**
     * Chats from the database. A file left by an earlier version is moved in first, and removed only once the database
     * gives every message back: a copy left lying around would keep chats the person later deletes.
     */
    fun loadMessages(): List<Msg> {
        val old = File(dir, "messages.json")
        if (old.exists()) {
            val list = parse("messages.json") { o -> msgOf(o) }
            try {
                chats.load { msgOf(it) }
                chats.save(list) { encodeMessage(it).toString() }
                val back = chats.load { msgOf(it) }.mapTo(HashSet()) { it.contactId to it.id }
                if (list.all { (it.contactId to it.id) in back } && (list.isNotEmpty() || old.length() < 3)) {
                    old.delete()
                } else {
                    // unreadable or incomplete: set it aside rather than lose anything
                    old.renameTo(File(dir, "messages.json.old"))
                }
            } catch (e: Exception) {
                FileLog.add("app", null, "could not move chats into the database yet: $e")
            }
            return list
        }
        return try {
            chats.load { msgOf(it) }
        } catch (e: Exception) {
            FileLog.add("app", null, "could not read the chat database: $e")
            emptyList()
        }
    }

    fun decodeMessages(array: JSONArray): List<Msg> = (0 until array.length()).mapNotNull {
        try {
            msgOf(array.getJSONObject(it))
        } catch (_: Exception) {
            null
        }
    }

    private fun msgOf(o: JSONObject): Msg =
        Msg(
            o.getString("id"), o.getString("c"), o.getString("t"),
            o.getBoolean("o"), o.getLong("ts"), o.getBoolean("d"),
            senderId = if (o.has("s")) o.getString("s") else null,
            gmid = if (o.has("g")) o.getString("g") else null,
            edited = o.optBoolean("e", false),
            deleted = o.optBoolean("x", false),
            seen = o.optBoolean("sn", false),
            fid = if (o.has("fi")) o.getString("fi") else null,
            fname = if (o.has("fn")) o.getString("fn") else null,
            fsize = o.optLong("fz", 0),
            // a transfer that was running when the app stopped is over
            // a transfer that was running is over, but a file we are still offering stays on offer and is picked up again
            fstate = if (o.has("fs")) o.getString("fs").let { if (FileState.inFlight(it)) (if (o.getBoolean("o")) FileState.WAITING else FileState.FAILED) else it } else null,
            fpath = if (o.has("fp")) o.getString("fp") else null,
            system = o.optBoolean("sy", false),
            fkey = if (o.has("fk")) o.getString("fk") else null,
            fwd = o.optBoolean("fw", false),
            qa = if (o.has("qa")) o.getString("qa") else null,
            qt = if (o.has("qt")) o.getString("qt") else null,
            reactions = o.optJSONObject("r")?.let { r -> r.keys().asSequence().associateWith { k -> r.getString(k) } } ?: emptyMap(),
        )

    fun saveMessages(list: List<Msg>) {
        try {
            chats.save(list) { encodeMessage(it).toString() }
        } catch (e: Exception) {
            FileLog.add("app", null, "could not save chats in the database, keeping them in a file: $e")
            // picked up and moved into the database at the next start
            write("messages.json", encodeMessages(list).toString())
        }
    }

    fun encodeMessages(list: List<Msg>): JSONArray = JSONArray().also { arr -> list.forEach { arr.put(encodeMessage(it)) } }

    private fun encodeMessage(it: Msg): JSONObject =
        JSONObject()
            .put("id", it.id).put("c", it.contactId).put("t", it.text)
            .put("o", it.outgoing).put("ts", it.ts).put("d", it.delivered)
            .also { o ->
                if (it.senderId != null) o.put("s", it.senderId)
                if (it.gmid != null) o.put("g", it.gmid)
                if (it.edited) o.put("e", true)
                if (it.deleted) o.put("x", true)
                if (it.seen) o.put("sn", true)
                if (it.system) o.put("sy", true)
                if (it.fkey != null) o.put("fk", it.fkey)
                if (it.fwd) o.put("fw", true)
                if (it.qa != null && it.qt != null) {
                    o.put("qa", it.qa)
                    o.put("qt", it.qt)
                }
                if (it.fid != null) {
                    o.put("fi", it.fid).put("fz", it.fsize)
                    if (it.fname != null) o.put("fn", it.fname)
                    if (it.fstate != null) o.put("fs", it.fstate)
                    if (it.fpath != null) o.put("fp", it.fpath)
                }
                if (it.reactions.isNotEmpty()) o.put("r", JSONObject(it.reactions))
            }

    fun loadAlerts(): List<SosAlert> = parse("alerts.json") { o ->
        SosAlert(
            o.getString("id"), o.getString("s"), o.getString("t"),
            if (o.has("lat")) o.getDouble("lat") else null,
            if (o.has("lon")) o.getDouble("lon") else null,
            o.getLong("ts"),
            senderName = if (o.has("n")) o.getString("n") else null,
        )
    }

    fun saveAlerts(list: List<SosAlert>) = write(
        "alerts.json",
        JSONArray().also { arr ->
            list.forEach {
                val o = JSONObject().put("id", it.id).put("s", it.senderHex).put("t", it.text).put("ts", it.ts)
                if (it.lat != null && it.lon != null) o.put("lat", it.lat).put("lon", it.lon)
                if (it.senderName != null) o.put("n", it.senderName)
                arr.put(o)
            }
        }.toString(),
    )

    fun loadForward(): List<StoredPacket> = parse("forward.json") { o ->
        val packet = Packet.decode(Hex.decode(o.getString("p"))) ?: throw IllegalArgumentException("bad packet")
        StoredPacket(packet, o.getLong("at"))
    }

    fun saveForward(list: List<StoredPacket>) = write(
        "forward.json",
        JSONArray().also { arr ->
            list.forEach {
                arr.put(JSONObject().put("p", Hex.encode(it.packet.encode())).put("at", it.receivedAt))
            }
        }.toString(),
    )

    private fun <T> parse(file: String, build: (JSONObject) -> T): List<T> = parseText(read(file), build)

    private fun <T> parseText(text: String, build: (JSONObject) -> T): List<T> {
        if (text.isBlank()) return emptyList()
        return try {
            val arr = JSONArray(text)
            val out = ArrayList<T>(arr.length())
            for (i in 0 until arr.length()) {
                try {
                    out.add(build(arr.getJSONObject(i)))
                } catch (_: Exception) {
                    // skip a damaged entry, keep the rest
                }
            }
            out
        } catch (_: Exception) {
            emptyList()
        }
    }

    @Synchronized
    private fun read(file: String): String {
        val f = File(dir, file)
        return if (f.exists()) f.readText(Charsets.UTF_8) else ""
    }

    @Synchronized
    private fun write(file: String, text: String) {
        val target = File(dir, file)
        val tmp = File(dir, "$file.tmp")
        tmp.writeText(text, Charsets.UTF_8)
        if (!tmp.renameTo(target)) {
            target.writeText(text, Charsets.UTF_8)
            tmp.delete()
        }
    }
}
