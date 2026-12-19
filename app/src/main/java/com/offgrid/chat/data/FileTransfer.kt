package com.offgrid.chat.data

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.google.android.gms.nearby.Nearby
import com.google.android.gms.nearby.connection.AdvertisingOptions
import com.google.android.gms.nearby.connection.ConnectionInfo
import com.google.android.gms.nearby.connection.ConnectionLifecycleCallback
import com.google.android.gms.nearby.connection.ConnectionResolution
import com.google.android.gms.nearby.connection.ConnectionsClient
import com.google.android.gms.nearby.connection.DiscoveredEndpointInfo
import com.google.android.gms.nearby.connection.DiscoveryOptions
import com.google.android.gms.nearby.connection.EndpointDiscoveryCallback
import com.google.android.gms.nearby.connection.Payload
import com.google.android.gms.nearby.connection.PayloadCallback
import com.google.android.gms.nearby.connection.PayloadTransferUpdate
import com.google.android.gms.nearby.connection.Strategy
import java.io.File

/**
 * Moves one already-encrypted file between two phones that are close to each other, using Google Nearby Connections
 * (Bluetooth to find each other, then Wi-Fi Direct for speed). No internet is used.
 *
 * The sender advertises under the file id, the receiver looks for that name and connects. Both sides accept the
 * connection automatically: the file is end-to-end encrypted and authenticated by the chat key, so a stranger who
 * connects can neither read it nor change it. All calls and callbacks run on the main thread.
 */
class FileTransfer(private val app: Context, private val listener: Listener) {
    interface Listener {
        /** The sender's file was fully delivered. */
        fun onSent(fileId: String)

        /** The receiver got all the bytes; [encrypted] is a temporary file the caller must delete. */
        fun onReceived(fileId: String, encrypted: File)

        /** 0..100 while bytes are moving. */
        fun onProgress(fileId: String, percent: Int)

        /** Group file, sender side: one member has the whole file / their transfer broke. */
        fun onMemberSent(fileId: String, memberId: String)

        fun onMemberFailed(fileId: String, memberId: String)

        /** Group file, sender side: this member is connected or bytes are still moving to them. */
        fun onMemberActive(fileId: String, memberId: String)

        fun onFailed(fileId: String)
    }

    private val client: ConnectionsClient get() = Nearby.getConnectionsClient(app)
    private val main = Handler(Looper.getMainLooper())
    private val active = HashMap<String, Runnable>() // file id -> timeout

    private fun arm(fileId: String, ms: Long = TIMEOUT_MS) {
        val timeout = Runnable { fail(fileId) }
        active[fileId] = timeout
        main.postDelayed(timeout, ms)
    }

    /** The other phone was found: from now on only a long quiet stretch counts as failure. */
    private fun connected(fileId: String) {
        if (!active.containsKey(fileId)) return
        active.remove(fileId)?.let { main.removeCallbacks(it) }
        arm(fileId)
    }

    /** Bytes are still moving: start the quiet-time clock again. */
    private fun touch(fileId: String, update: PayloadTransferUpdate) {
        if (!active.containsKey(fileId)) return
        active.remove(fileId)?.let { main.removeCallbacks(it) }
        arm(fileId)
        if (update.totalBytes > 0) {
            val percent = (update.bytesTransferred * 100 / update.totalBytes).toInt().coerceIn(0, 100)
            if (percent != lastPercent[fileId]) {
                lastPercent[fileId] = percent
                listener.onProgress(fileId, percent)
            }
        }
    }

    private val lastPercent = HashMap<String, Int>()

    private fun finish(fileId: String): Boolean {
        lastPercent.remove(fileId)
        val t = active.remove(fileId) ?: return false
        main.removeCallbacks(t)
        return true
    }

    private fun fail(fileId: String) {
        if (finish(fileId)) {
            stopAll()
            listener.onFailed(fileId)
        }
    }

    private fun stopAll() {
        try {
            client.stopAdvertising()
            client.stopDiscovery()
            client.stopAllEndpoints()
        } catch (_: Exception) {
        }
    }

    /** Sender: wait for the receiver and send [encrypted]. */
    fun send(fileId: String, encrypted: File) {
        arm(fileId, SEARCH_MS)
        val callbacks = object : ConnectionLifecycleCallback() {
            override fun onConnectionInitiated(endpointId: String, info: ConnectionInfo) {
                connected(fileId)
                client.acceptConnection(endpointId, object : PayloadCallback() {
                    override fun onPayloadReceived(endpointId: String, payload: Payload) {}

                    override fun onPayloadTransferUpdate(endpointId: String, update: PayloadTransferUpdate) {
                        when (update.status) {
                            PayloadTransferUpdate.Status.SUCCESS -> if (finish(fileId)) {
                                stopAll()
                                listener.onSent(fileId)
                            }
                            PayloadTransferUpdate.Status.FAILURE, PayloadTransferUpdate.Status.CANCELED -> fail(fileId)
                            PayloadTransferUpdate.Status.IN_PROGRESS -> touch(fileId, update)
                            else -> Unit
                        }
                    }
                })
            }

            override fun onConnectionResult(endpointId: String, result: ConnectionResolution) {
                if (result.status.isSuccess) {
                    client.stopAdvertising()
                    client.sendPayload(endpointId, Payload.fromFile(encrypted))
                } else {
                    fail(fileId)
                }
            }

            override fun onDisconnected(endpointId: String) {}
        }
        val options = AdvertisingOptions.Builder().setStrategy(Strategy.P2P_POINT_TO_POINT).build()
        client.startAdvertising(fileId, SERVICE_ID, callbacks, options).addOnFailureListener { fail(fileId) }
    }

    /** Receiver: find the sender and take the file. */
    fun receive(fileId: String, myName: String, multi: Boolean = false) {
        arm(fileId, SEARCH_MS)
        var payloadId = -1L
        var payload: Payload? = null
        val connection = object : ConnectionLifecycleCallback() {
            override fun onConnectionInitiated(endpointId: String, info: ConnectionInfo) {
                connected(fileId)
                client.acceptConnection(endpointId, object : PayloadCallback() {
                    override fun onPayloadReceived(endpointId: String, p: Payload) {
                        if (p.type == Payload.Type.FILE) {
                            payload = p
                            payloadId = p.id
                        }
                    }

                    override fun onPayloadTransferUpdate(endpointId: String, update: PayloadTransferUpdate) {
                        if (update.payloadId != payloadId) return
                        when (update.status) {
                            PayloadTransferUpdate.Status.SUCCESS -> {
                                val received = payload
                                if (finish(fileId)) {
                                    stopAll()
                                    copyReceived(fileId, received)
                                }
                            }
                            PayloadTransferUpdate.Status.IN_PROGRESS -> touch(fileId, update)
                            PayloadTransferUpdate.Status.FAILURE, PayloadTransferUpdate.Status.CANCELED -> fail(fileId)
                            else -> Unit
                        }
                    }
                })
            }

            override fun onConnectionResult(endpointId: String, result: ConnectionResolution) {
                if (!result.status.isSuccess) fail(fileId)
            }

            override fun onDisconnected(endpointId: String) {}
        }
        val discovery = object : EndpointDiscoveryCallback() {
            override fun onEndpointFound(endpointId: String, info: DiscoveredEndpointInfo) {
                if (info.endpointName != fileId) return
                client.stopDiscovery()
                client.requestConnection(myName, endpointId, connection).addOnFailureListener { fail(fileId) }
            }

            override fun onEndpointLost(endpointId: String) {}
        }
        val options = DiscoveryOptions.Builder().setStrategy(if (multi) Strategy.P2P_STAR else Strategy.P2P_POINT_TO_POINT).build()
        client.startDiscovery(SERVICE_ID, discovery, options).addOnFailureListener { fail(fileId) }
    }

    /** Copies what Nearby saved into our own temporary file, off the main thread, and tells the listener. */
    private fun copyReceived(fileId: String, payload: Payload?) {
        Thread {
            val target = File(app.cacheDir, "in_$fileId.enc")
            var ok = false
            try {
                val uri = payload?.asFile()?.asUri()
                if (uri != null) {
                    app.contentResolver.openInputStream(uri)?.use { input ->
                        target.outputStream().use { out -> input.copyTo(out, 64 * 1024) }
                        ok = true
                    }
                    try {
                        payload.asFile()?.asJavaFile()?.delete()
                        app.contentResolver.delete(uri, null, null)
                    } catch (_: Exception) {
                    }
                }
            } catch (_: Exception) {
                ok = false
            }
            main.post {
                if (ok) listener.onReceived(fileId, target) else {
                    target.delete()
                    listener.onFailed(fileId)
                }
            }
        }.start()
    }

    /**
     * Group file, sender side: stay visible and send the same (already encrypted) file to every member that connects,
     * one connection each. Members are told apart by the name they connect with, which is their node id. Runs until
     * [stopMulti]; the caller owns the timeout.
     */
    fun sendMulti(fileId: String, encrypted: File) {
        val memberOfEndpoint = HashMap<String, String>()
        val memberOfPayload = HashMap<Long, String>()
        val payloadCallback = object : PayloadCallback() {
            override fun onPayloadReceived(endpointId: String, payload: Payload) {}

            override fun onPayloadTransferUpdate(endpointId: String, update: PayloadTransferUpdate) {
                val member = memberOfPayload[update.payloadId] ?: return
                when (update.status) {
                    PayloadTransferUpdate.Status.SUCCESS -> listener.onMemberSent(fileId, member)
                    PayloadTransferUpdate.Status.FAILURE, PayloadTransferUpdate.Status.CANCELED -> listener.onMemberFailed(fileId, member)
                    PayloadTransferUpdate.Status.IN_PROGRESS -> listener.onMemberActive(fileId, member)
                    else -> Unit
                }
            }
        }
        val callbacks = object : ConnectionLifecycleCallback() {
            override fun onConnectionInitiated(endpointId: String, info: ConnectionInfo) {
                memberOfEndpoint[endpointId] = info.endpointName
                client.acceptConnection(endpointId, payloadCallback)
            }

            override fun onConnectionResult(endpointId: String, result: ConnectionResolution) {
                val member = memberOfEndpoint[endpointId] ?: return
                if (result.status.isSuccess) {
                    val payload = Payload.fromFile(encrypted)
                    memberOfPayload[payload.id] = member
                    listener.onMemberActive(fileId, member)
                    client.sendPayload(endpointId, payload)
                } else {
                    listener.onMemberFailed(fileId, member)
                }
            }

            override fun onDisconnected(endpointId: String) {}
        }
        val options = AdvertisingOptions.Builder().setStrategy(Strategy.P2P_STAR).build()
        client.startAdvertising(fileId, SERVICE_ID, callbacks, options)
    }

    fun stopMulti() = stopAll()

    fun cancel(fileId: String) = fail(fileId)

    companion object {
        const val SERVICE_ID = "com.offgrid.chat.files"
        const val TIMEOUT_MS = 90_000L // with no bytes moving
        const val SEARCH_MS = 10 * 60_000L // looking for the other phone
    }
}
