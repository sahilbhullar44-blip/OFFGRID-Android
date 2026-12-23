package com.offgrid.chat.service

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.bluetooth.BluetoothAdapter
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.offgrid.chat.MainActivity
import com.offgrid.chat.OffgridApp
import com.offgrid.chat.R
import com.offgrid.chat.data.Repository
import com.offgrid.chat.mesh.BleTransport
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/** Foreground service that keeps the Bluetooth mesh running while the app is in the background. */
class MeshService : Service() {
    private lateinit var repo: Repository
    private var transport: BleTransport? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private val bluetoothReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR)) {
                BluetoothAdapter.STATE_ON -> transport?.start()
                BluetoothAdapter.STATE_TURNING_OFF, BluetoothAdapter.STATE_OFF -> {
                    transport?.stop()
                    repo.resetPeerCount()
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        com.offgrid.chat.data.FileLog.add("app", null, "background service created")
        repo = (application as OffgridApp).repo
        try {
            ServiceCompat.startForeground(
                this, NOTIFICATION_ID, buildNotification(0),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE,
            )
        } catch (e: Exception) {
            repo.setMeshError("Background service could not start (${e.javaClass.simpleName}). Check battery and notification settings.")
            stopSelf()
            return
        }
        repo.setMeshError(null)
        val t = BleTransport(applicationContext, repo.identity.id, repo)
        transport = t
        repo.transport = t
        t.setFast(repo.appInForeground)
        ContextCompat.registerReceiver(
            this, bluetoothReceiver, IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        scope.launch {
            repo.peerCount.collect { count ->
                try {
                    NotificationManagerCompat.from(this@MeshService).notify(NOTIFICATION_ID, buildNotification(count))
                } catch (_: SecurityException) {
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        com.offgrid.chat.data.FileLog.add("app", null, "background service (re)started")
        transport?.start()
        com.offgrid.chat.ui.VideoJobs.resume(applicationContext, repo)
        return START_STICKY
    }

    override fun onDestroy() {
        com.offgrid.chat.data.FileLog.add("app", null, "background service stopped")
        try {
            unregisterReceiver(bluetoothReceiver)
        } catch (_: IllegalArgumentException) {
        }
        scope.cancel()
        repo.transport = null
        repo.resetPeerCount()
        transport?.shutdown()
        transport = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun buildNotification(peers: Int): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val text = if (peers == 0) "Looking for phones nearby" else "$peers nearby"
        return NotificationCompat.Builder(this, OffgridApp.CHANNEL_MESH)
            .setSmallIcon(R.drawable.ic_stat_mesh)
            .setContentTitle("OFFGRID is on")
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .build()
    }

    companion object {
        private const val NOTIFICATION_ID = 1
    }
}
