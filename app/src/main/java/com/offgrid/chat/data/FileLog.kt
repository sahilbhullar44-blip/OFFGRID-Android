package com.offgrid.chat.data

import android.content.Context
import android.os.Build
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * A plain-text diary of everything file sharing does (1:1 and groups), so a failed or odd transfer can be understood
 * afterwards. It never holds file contents, names, keys or message text: only short file ids, sizes, states and errors.
 * Kept on this phone only; the person can copy it from Settings. Capped in size.
 */
object FileLog {
    private const val MAX_BYTES = 200_000L
    private var file: File? = null
    private var version = ""
    private val fmt = SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US)
    private val lock = Any()

    fun init(context: Context, versionName: String) {
        synchronized(lock) {
            file = File(context.filesDir, "filelog.txt")
            version = versionName
        }
    }

    fun short(fid: String) = fid.take(6)

    fun add(tag: String, fid: String?, msg: String) {
        val line = fmt.format(Date()) + " [" + tag + "] " + (if (fid != null) short(fid) + " " else "") + msg + "\n"
        synchronized(lock) {
            val f = file ?: return
            try {
                if (f.length() > MAX_BYTES) {
                    val keep = f.readText().takeLast((MAX_BYTES / 2).toInt())
                    f.writeText(keep.substringAfter('\n'))
                }
                f.appendText(line)
            } catch (_: Exception) {
            }
        }
    }

    fun text(): String = synchronized(lock) {
        val head = "OFFGRID file log. App $version, Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}), ${Build.MANUFACTURER} ${Build.MODEL}\n\n"
        head + (try { file?.takeIf { it.exists() }?.readText() } catch (_: Exception) { null } ?: "(empty)\n")
    }

    fun clear() = synchronized(lock) {
        try { file?.delete() } catch (_: Exception) {}
    }
}
