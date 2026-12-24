package com.offgrid.chat.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import com.offgrid.chat.crypto.Backup
import java.util.Base64

/**
 * Keeps one encrypted backup file up to date in a folder the person chose. The passphrase is not stored: only the key
 * made from it (with its salt), so the file opens with the passphrase exactly like a backup made by hand.
 */
class AutoBackup(private val app: Context) {
    private val prefs = app.getSharedPreferences("autobackup", Context.MODE_PRIVATE)

    val enabled: Boolean get() = prefs.getString("folder", null) != null
    val lastAt: Long get() = prefs.getLong("last", 0L)
    val lastError: String? get() = prefs.getString("error", null)

    /** Slow (key stretching): call off the main thread. */
    fun enable(folder: Uri, passphrase: String) {
        app.contentResolver.takePersistableUriPermission(folder, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        val salt = Backup.newSalt()
        val key = Backup.deriveKey(passphrase, salt)
        // a backup already there (from before a reinstall) is kept under another name, never written over
        find(folder, NAME)?.let { rename(it, "offgrid-backup-old-${System.currentTimeMillis()}.txt") }
        prefs.edit().putString("folder", folder.toString())
            .putString("salt", Base64.getEncoder().encodeToString(salt))
            .putString("key", Base64.getEncoder().encodeToString(key))
            .remove("last").remove("error").apply()
    }

    fun disable() {
        prefs.edit().clear().apply()
    }

    /** Writes [data] as the new backup. The old file is removed only after the new one is complete. */
    @Synchronized
    fun write(data: ByteArray): Boolean {
        val folder = prefs.getString("folder", null)?.let { Uri.parse(it) } ?: return false
        return try {
            val salt = Base64.getDecoder().decode(prefs.getString("salt", "") ?: "")
            val key = Base64.getDecoder().decode(prefs.getString("key", "") ?: "")
            val text = Backup.sealWithKey(key, salt, data)
            find(folder, NEW_NAME)?.let { delete(it) }
            val parent = DocumentsContract.buildDocumentUriUsingTree(folder, DocumentsContract.getTreeDocumentId(folder))
            val fresh = DocumentsContract.createDocument(app.contentResolver, parent, "text/plain", NEW_NAME) ?: error("cannot create a file there")
            app.contentResolver.openOutputStream(fresh, "w")!!.use { it.write(text.toByteArray(Charsets.UTF_8)) }
            find(folder, NAME)?.let { delete(it) }
            rename(fresh, NAME)
            prefs.edit().putLong("last", System.currentTimeMillis()).remove("error").apply()
            true
        } catch (e: Exception) {
            FileLog.add("backup", null, "automatic backup failed: $e")
            prefs.edit().putString("error", "The last backup could not be written. Choose the folder again.").apply()
            false
        }
    }

    private fun find(folder: Uri, name: String): Uri? {
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(folder, DocumentsContract.getTreeDocumentId(folder))
        return try {
            app.contentResolver.query(
                children, arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null,
            )?.use { c ->
                var found: Uri? = null
                while (found == null && c.moveToNext()) {
                    if (c.getString(1) == name) found = DocumentsContract.buildDocumentUriUsingTree(folder, c.getString(0))
                }
                found
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun delete(uri: Uri) {
        try {
            DocumentsContract.deleteDocument(app.contentResolver, uri)
        } catch (_: Exception) {
        }
    }

    private fun rename(uri: Uri, name: String) {
        try {
            DocumentsContract.renameDocument(app.contentResolver, uri, name)
        } catch (_: Exception) {
        }
    }

    companion object {
        const val NAME = "offgrid-backup.txt"
        private const val NEW_NAME = "offgrid-backup-new.txt"
        const val MIN_PASSPHRASE = 8
    }
}
