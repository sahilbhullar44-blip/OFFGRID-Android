package com.offgrid.chat.data

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import org.json.JSONObject
import java.io.File

/**
 * Chats in SQLite, which is part of Android and needs no internet. One row per message, and only the rows that changed
 * are written. The whole list used to be rewritten into one file for every new message, tick or reaction.
 */
internal class MessageDb(private val file: File) {
    private var db: SQLiteDatabase? = null
    /** What is in the database now, so a save can tell what changed. */
    private val stored = HashMap<String, Msg>()

    private fun key(chat: String, id: String) = chat + "\u0000" + id

    private fun open(): SQLiteDatabase = db ?: SQLiteDatabase.openOrCreateDatabase(file, null).also {
        it.execSQL("CREATE TABLE IF NOT EXISTS messages (chat TEXT NOT NULL, id TEXT NOT NULL, body TEXT NOT NULL, PRIMARY KEY (chat, id))")
        db = it
    }

    /** In the order they were first saved. A damaged row is skipped, the rest are kept. */
    @Synchronized
    fun load(decode: (JSONObject) -> Msg): List<Msg> {
        val out = ArrayList<Msg>()
        open().rawQuery("SELECT body FROM messages ORDER BY rowid", null).use { c ->
            while (c.moveToNext()) {
                try {
                    out.add(decode(JSONObject(c.getString(0))))
                } catch (_: Exception) {
                }
            }
        }
        stored.clear()
        out.forEach { stored[key(it.contactId, it.id)] = it }
        return out
    }

    /** Makes the database hold exactly [list]. All of it happens, or none of it. */
    @Synchronized
    fun save(list: List<Msg>, encode: (Msg) -> String) {
        val now = LinkedHashMap<String, Msg>(list.size * 2)
        list.forEach { now[key(it.contactId, it.id)] = it }
        val changed = now.filter { (k, m) -> stored[k] != m }
        val gone = stored.filterKeys { it !in now }
        if (changed.isEmpty() && gone.isEmpty()) return
        val d = open()
        d.beginTransaction()
        try {
            gone.values.forEach { d.delete("messages", "chat = ? AND id = ?", arrayOf(it.contactId, it.id)) }
            changed.values.forEach { m ->
                val row = ContentValues().apply {
                    put("chat", m.contactId)
                    put("id", m.id)
                    put("body", encode(m))
                }
                // updated in place, so the message keeps its place in the order
                if (d.update("messages", row, "chat = ? AND id = ?", arrayOf(m.contactId, m.id)) == 0) d.insertOrThrow("messages", null, row)
            }
            d.setTransactionSuccessful()
        } finally {
            d.endTransaction()
        }
        gone.keys.forEach { stored.remove(it) }
        changed.forEach { (k, m) -> stored[k] = m }
    }

    @Synchronized
    fun close() {
        db?.close()
        db = null
        stored.clear()
    }
}
