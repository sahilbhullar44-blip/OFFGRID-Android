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
        repo = Repository(this)
    }

    private fun createChannels() {
        if (Build.VERSION.SDK_INT < 26) return
        val nm = getSystemService(NotificationManager::class.java)
        nm.deleteNotificationChannel("messages") // old, quieter channel from earlier versions
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_MESH, "Mesh status", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Shown while OFFGRID is relaying messages"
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
        const val CHANNEL_MESH = "mesh"
        const val CHANNEL_MESSAGES = "chat"
        const val CHANNEL_SOS = "sos"
    }
}
