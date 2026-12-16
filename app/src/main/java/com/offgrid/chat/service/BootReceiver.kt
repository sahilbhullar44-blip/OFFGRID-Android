package com.offgrid.chat.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.content.ContextCompat
import com.offgrid.chat.OffgridApp

/** Restarts the mesh after the phone boots or the app is updated, if the user has already set up OFFGRID. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action
        if (action != Intent.ACTION_BOOT_COMPLETED && action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        try {
            val app = context.applicationContext as OffgridApp
            if (app.repo.name.value.isBlank()) return // not set up yet
            ContextCompat.startForegroundService(context, Intent(context, MeshService::class.java))
        } catch (e: Exception) {
            // Some Android versions refuse to start this service type from the background.
            Log.w("BootReceiver", "could not start mesh after $action", e)
        }
    }
}
