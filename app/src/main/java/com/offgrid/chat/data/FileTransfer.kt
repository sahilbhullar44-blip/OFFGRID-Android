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

        /** The receiver got all the (still encrypted) bytes. */
        fun onReceived(fileId: String, sealed: ByteArray)

        fun onFailed(fileId: String)
    }

    private val client: ConnectionsClient get() = Nearby.getConnectionsClient(app)
    private val main = Handler(Looper.getMainLooper())
    private val active = HashMap<String, Runnable>() // file id -> timeout

    private fun arm(fileId: String) {
        val timeout = Runnable { fail(fileId) }
        active[fileId] = timeout
        main.postDelayed(timeout, TIMEOUT_MS)
    }

    private fun finish(fileId: String): Boolean {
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
        arm(fileId)
        val callbacks = object : ConnectionLifecycleCallback() {
            override fun onConnectionInitiated(endpointId: String, info: ConnectionInfo) {
                client.acceptConnection(endpointId, object : PayloadCallback() {
                    override fun onPayloadReceived(endpointId: String, payload: Payload) {}

                    override fun onPayloadTransferUpdate(endpointId: String, update: PayloadTransferUpdate) {
                        when (update.status) {
                            PayloadTransferUpdate.Status.SUCCESS -> if (finish(fileId)) {
                                stopAll()
                                listener.onSent(fileId)
                            }
                            PayloadTransferUpdate.Status.FAILURE, PayloadTransferUpdate.Status.CANCELED -> fail(fileId)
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
    fun receive(fileId: String, myName: String) {
        arm(fileId)
        var payloadId = -1L
        var payload: Payload? = null
        val connection = object : ConnectionLifecycleCallback() {
            override fun onConnectionInitiated(endpointId: String, info: ConnectionInfo) {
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
                                val bytes = try {
                                    val uri = payload?.asFile()?.asUri()
                                    uri?.let { app.contentResolver.openInputStream(it)?.use { s -> s.readBytes() } }
                                } catch (_: Exception) {
                                    null
                                }
                                if (bytes != null && finish(fileId)) {
                                    stopAll()
                                    listener.onReceived(fileId, bytes)
                                } else {
                                    fail(fileId)
                                }
                            }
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
        val options = DiscoveryOptions.Builder().setStrategy(Strategy.P2P_POINT_TO_POINT).build()
        client.startDiscovery(SERVICE_ID, discovery, options).addOnFailureListener { fail(fileId) }
    }

    fun cancel(fileId: String) = fail(fileId)

    companion object {
        const val SERVICE_ID = "com.offgrid.chat.files"
        const val TIMEOUT_MS = 120_000L
    }
}
