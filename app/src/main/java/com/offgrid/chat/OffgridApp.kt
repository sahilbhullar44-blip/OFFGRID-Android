package com.offgrid.chat

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.os.Build
import com.offgrid.chat.data.Repository

class OffgridApp : Application() {
    lateinit var repo: Repository
        private set

    override fun onCreate() {
        super.onCreate()
        createChannels()
        com.offgrid.chat.data.FileLog.init(this, try { packageManager.getPackageInfo(packageName, 0).versionName.orEmpty() } catch (_: Exception) { "?" })
        repo = Repository(this)
    }

    private fun createChannels() {
        if (Build.VERSION.SDK_INT < 26) return
        val nm = getSystemService(NotificationManager::class.java)
        nm.deleteNotificationChannel("mesh") // old low-importance channel: its icon was hidden
        nm.deleteNotificationChannel("messages") // old, quieter channel from earlier versions
        nm.createNotificationChannel(
            // Default importance (not low) so the status bar shows the app icon; no sound or vibration.
            NotificationChannel(CHANNEL_MESH, "Mesh status", NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = "Shown while OFFGRID is relaying messages"
                setSound(null, null)
                enableVibration(false)
                setShowBadge(false)
            },
        )
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_MESSAGES, "Messages", NotificationManager.IMPORTANCE_HIGH),
        )
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_SOS, "SOS alerts", NotificationManager.IMPORTANCE_HIGH),
        )
    }

    companion object {
        const val CHANNEL_MESH = "mesh2"
        const val CHANNEL_MESSAGES = "chat"
        const val CHANNEL_SOS = "sos"
    }
}
