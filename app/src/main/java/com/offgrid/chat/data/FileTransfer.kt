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

        /** Which radio the link uses: 0 Bluetooth low energy, 1 Bluetooth, 2 Wi-Fi (the fast one). */
        fun onLink(fileId: String, quality: Int)

        /** Group file, sender side: one member has the whole file / their transfer broke. */
        fun onMemberSent(fileId: String, memberId: String)

        fun onMemberFailed(fileId: String, memberId: String)

        /** Group file, sender side: this member is connected or bytes are still moving to them. */
        fun onMemberActive(fileId: String, memberId: String)

        fun onFailed(fileId: String)

        /** True while a phone is actually connected and moving a file: the radio is busy, messages should not compete with it. */
        fun onBusy(busy: Boolean) {}

        /**
         * A phone connected for a file can also carry messages over the same fast link, so chat does not have to push
         * through Bluetooth while the file is taking the radio.
         */
        fun onLinkUp(endpointId: String) {}
        fun onLinkDown(endpointId: String) {}
        fun onFrame(endpointId: String, frame: ByteArray) {}
    }

    private val links = HashSet<String>()

    private fun linkUp(endpointId: String) {
        if (links.add(endpointId)) listener.onLinkUp(endpointId)
    }

    private fun linkDown(endpointId: String) {
        if (links.remove(endpointId)) listener.onLinkDown(endpointId)
    }

    /** A message travels as bytes longer than the 8 (position) and 1 (got it) that file sharing itself uses. */
    private fun frameOf(p: Payload): ByteArray? = if (p.type == Payload.Type.BYTES) p.asBytes()?.takeIf { it.size > 8 } else null

    fun sendFrame(endpointId: String, data: ByteArray) {
        if (endpointId !in links || data.size > com.google.android.gms.nearby.connection.ConnectionsClient.MAX_BYTES_DATA_SIZE) return
        client.sendPayload(endpointId, Payload.fromBytes(data))
    }

    private val client: ConnectionsClient get() = Nearby.getConnectionsClient(app)
    private val main = Handler(Looper.getMainLooper())
    private val active = HashMap<String, Runnable>() // file id -> timeout

    private val searchingSince = HashMap<String, Long>()

    /** What is left of the time to find the other phone, however many turns it takes. */
    private fun searchTimeLeft(fileId: String): Long {
        val now = android.os.SystemClock.elapsedRealtime()
        return (SEARCH_MS - (now - searchingSince.getOrPut(fileId) { now })).coerceAtLeast(1_000L)
    }

    private fun arm(fileId: String, ms: Long = TIMEOUT_MS) {
        val timeout = Runnable {
            FileLog.add("net", fileId, "timed out after ${ms / 1000}s with no progress")
            fail(fileId)
        }
        active[fileId] = timeout
        main.postDelayed(timeout, ms)
    }

    /** The other phone was found: from now on only a long quiet stretch counts as failure. */
    private fun setBusy(busy: Boolean) {
        if (busy == this.busy) return
        this.busy = busy
        FileLog.add("radio", null, if (busy) "file transfer started: Bluetooth scanning set to gentle so the file gets the radio" else "file transfer over: Bluetooth scanning back to normal")
        listener.onBusy(busy)
    }

    private var busy = false

    private fun connected(fileId: String) {
        linked = true
        searchingSince.remove(fileId)
        setBusy(true)
        if (!active.containsKey(fileId)) return
        active.remove(fileId)?.let { main.removeCallbacks(it) }
        arm(fileId)
        // connected: show 0% straight away instead of staying on "Connecting"
        if (lastPercent[fileId] == null) {
            lastPercent[fileId] = 0
            listener.onProgress(fileId, 0)
        }
    }

    /** Bytes are still moving: start the quiet-time clock again and report the percentage. */
    private fun alive(fileId: String, percent: Int) {
        if (!active.containsKey(fileId)) return
        active.remove(fileId)?.let { main.removeCallbacks(it) }
        arm(fileId)
        if (percent != lastPercent[fileId]) {
            lastPercent[fileId] = percent
            listener.onProgress(fileId, percent)
        }
    }

    private val generation = java.util.concurrent.ConcurrentHashMap<String, Int>()

    private val lastPercent = HashMap<String, Int>()

    private fun finish(fileId: String): Boolean {
        lastPercent.remove(fileId)
        val t = active.remove(fileId) ?: return false
        main.removeCallbacks(t)
        return true
    }

    private fun fail(fileId: String) {
        searchingSince.remove(fileId)
        if (finish(fileId)) {
            FileLog.add("net", fileId, "transfer failed, everything stopped")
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
        links.toList().forEach { linkDown(it) }
        setBusy(false)
        turn?.let { main.removeCallbacks(it) }
        // closing: anything asked for now waits in the queue, and only one "start next" is ever pending
        running = ""
        main.removeCallbacks(nextJob)
        main.postDelayed(nextJob, 400)
    }

    /** The sender streams the file from byte [offset], so a transfer that broke carries on where it stopped. */
    private fun streamFrom(encrypted: File, offset: Long): Payload {
        val input = java.io.FileInputStream(encrypted)
        input.channel.position(offset.coerceIn(0L, encrypted.length()))
        return Payload.fromStream(input)
    }

    private fun offsetOf(p: Payload): Long? =
        if (p.type == Payload.Type.BYTES) p.asBytes()?.takeIf { it.size == 8 }?.let { java.nio.ByteBuffer.wrap(it).long } else null

    private fun isAck(p: Payload) = p.type == Payload.Type.BYTES && p.asBytes()?.size == 1

    /**
     * Sender: wait for the receiver and send [encrypted]. The receiver first says how many bytes it already has; the
     * file is streamed from there, and the receiver confirms when it holds all of it.
     */
    fun send(fileId: String, encrypted: File) = startOrQueue(fileId) { doSend(fileId, encrypted) }

    fun receive(fileId: String, myName: String, multi: Boolean, part: File, expected: Long) =
        startOrQueue(fileId) { doReceive(fileId, myName, multi, part, expected) }

    fun sendMulti(fileId: String, encrypted: File) = startOrQueue(fileId) { doSendMulti(fileId, encrypted) }

    // Nearby Connections handles one transfer at a time per phone cleanly (a second advertise or discover at the same
    // time fails, and stopping one stops all). So files go one after the other; the next starts when this one ends.
    @Volatile private var running: String? = null
    /** Nothing is being sent or received. */
    val idle: Boolean get() = running == null
    private val queue = ArrayDeque<Pair<String, () -> Unit>>()

    private var runningBlock: (() -> Unit)? = null
    private var linked = false // the other phone has been found for the running job
    private var turn: Runnable? = null
    private val nextJob = Runnable { startNext() }

    private fun begin(fileId: String, block: () -> Unit) {
        running = fileId
        runningBlock = block
        linked = false
        armTurn()
        block()
    }

    /**
     * Two phones can each be waiting for the other: both sending, or both receiving, for ever. So a job that has not
     * found its phone steps back after a while and lets the next one in line try. The time is random, so that two
     * phones do not keep swapping in step.
     */
    private fun armTurn() {
        turn?.let { main.removeCallbacks(it) }
        val step = Runnable { yieldTurn() }
        turn = step
        main.postDelayed(step, TURN_MS + (Math.random() * TURN_SPREAD_MS).toLong())
    }

    private fun yieldTurn() {
        val id = running ?: return
        val block = runningBlock ?: return
        if (id.isEmpty() || linked) return
        if (queue.isEmpty()) {
            armTurn()
            return
        }
        FileLog.add("queue", id, "other phone not found yet, letting the next file try first (${queue.size} waiting)")
        finish(id)
        queue.addLast(id to block)
        stopAll()
    }

    private fun startOrQueue(fileId: String, block: () -> Unit) {
        if (running == null || running == fileId) {
            begin(fileId, block)
        } else {
            queue.removeAll { it.first == fileId }
            queue.addLast(fileId to block)
            FileLog.add("queue", fileId, "waiting: ${FileLog.short(running ?: "")} is transferring now (${queue.size} waiting)")
        }
    }

    private fun startNext() {
        running = null
        val n = queue.removeFirstOrNull() ?: return
        FileLog.add("queue", n.first, "starting now")
        begin(n.first, n.second)
    }

    private fun doSend(fileId: String, encrypted: File) {
        FileLog.add("send", fileId, "advertising, encrypted size ${encrypted.length()}")
        arm(fileId, searchTimeLeft(fileId))
        val total = encrypted.length().coerceAtLeast(1L)
        var offset = 0L
        var payloadId = -1L
        val callbacks = object : ConnectionLifecycleCallback() {
            override fun onConnectionInitiated(endpointId: String, info: ConnectionInfo) {
                FileLog.add("send", fileId, "receiver found, connection starting")
                connected(fileId)
                client.acceptConnection(endpointId, object : PayloadCallback() {
                    override fun onPayloadReceived(endpointId: String, payload: Payload) {
                        frameOf(payload)?.let {
                            listener.onFrame(endpointId, it)
                            return
                        }
                        val off = offsetOf(payload)
                        if (off != null) {
                            FileLog.add("send", fileId, "receiver already has $off of $total bytes, streaming the rest")
                            try {
                                offset = off
                                val stream = streamFrom(encrypted, off)
                                payloadId = stream.id
                                client.sendPayload(endpointId, stream)
                            } catch (e: Exception) {
                                FileLog.add("send", fileId, "could not start streaming: $e")
                                fail(fileId)
                            }
                        } else if (isAck(payload) && finish(fileId)) {
                            FileLog.add("send", fileId, "receiver confirmed it has the whole file")
                            stopAll()
                            listener.onSent(fileId)
                        }
                    }

                    override fun onPayloadTransferUpdate(endpointId: String, update: PayloadTransferUpdate) {
                        if (update.payloadId != payloadId) return
                        when (update.status) {
                            PayloadTransferUpdate.Status.FAILURE, PayloadTransferUpdate.Status.CANCELED -> {
                                FileLog.add("send", fileId, "stream ${update.status} after ${offset + update.bytesTransferred} of $total bytes")
                                fail(fileId)
                            }
                            PayloadTransferUpdate.Status.IN_PROGRESS ->
                                alive(fileId, ((offset + update.bytesTransferred) * 100 / total).toInt().coerceIn(0, 99))
                            else -> Unit
                        }
                    }
                })
            }

            override fun onConnectionResult(endpointId: String, result: ConnectionResolution) {
                FileLog.add("send", fileId, "connection result: ${result.status.statusCode} ${result.status.statusMessage ?: ""}")
                if (result.status.isSuccess) {
                    client.stopAdvertising()
                    linkUp(endpointId)
                } else {
                    fail(fileId)
                }
            }

            override fun onBandwidthChanged(endpointId: String, info: com.google.android.gms.nearby.connection.BandwidthInfo) {
                val q = when (info.quality) {
                    com.google.android.gms.nearby.connection.BandwidthInfo.Quality.HIGH -> 2
                    com.google.android.gms.nearby.connection.BandwidthInfo.Quality.MEDIUM -> 1
                    else -> 0
                }
                FileLog.add("send", fileId, "link quality $q (0 BLE, 1 Bluetooth, 2 Wi-Fi)")
                main.post { listener.onLink(fileId, q) }
            }

            override fun onDisconnected(endpointId: String) {
                FileLog.add("send", fileId, "disconnected")
                linkDown(endpointId)
            }
        }
        val options = AdvertisingOptions.Builder().setStrategy(Strategy.P2P_POINT_TO_POINT).build()
        client.startAdvertising(fileId, SERVICE_ID, callbacks, options).addOnFailureListener {
            FileLog.add("send", fileId, "could not start advertising: $it")
            fail(fileId)
        }
    }

    /**
     * Receiver: find the sender and take the file. Bytes already in [part] are kept, so a broken transfer resumes;
     * [expected] is the full size of the encrypted file. When complete, [part] becomes the encrypted file.
     */
    private fun doReceive(fileId: String, myName: String, multi: Boolean, part: File, expected: Long) {
        FileLog.add("recv", fileId, "looking for sender, have ${if (part.exists()) part.length() else 0} of $expected bytes, group=$multi")
        arm(fileId, searchTimeLeft(fileId))
        val gen = (generation[fileId] ?: 0) + 1
        generation[fileId] = gen
        if (part.exists() && part.length() > expected) part.delete()
        var streamId = -1L
        val connection = object : ConnectionLifecycleCallback() {
            override fun onConnectionInitiated(endpointId: String, info: ConnectionInfo) {
                FileLog.add("recv", fileId, "sender found, connection starting")
                connected(fileId)
                client.acceptConnection(endpointId, object : PayloadCallback() {
                    override fun onPayloadReceived(endpointId: String, p: Payload) {
                        frameOf(p)?.let { listener.onFrame(endpointId, it) }
                        if (p.type == Payload.Type.STREAM) {
                            streamId = p.id
                            readStream(fileId, gen, endpointId, p, part, expected)
                        }
                    }

                    override fun onPayloadTransferUpdate(endpointId: String, update: PayloadTransferUpdate) {
                        if (update.payloadId != streamId) return
                        if (update.status == PayloadTransferUpdate.Status.FAILURE || update.status == PayloadTransferUpdate.Status.CANCELED) {
                            // the reader thread notices the cut and keeps what arrived
                        }
                    }
                })
            }

            override fun onConnectionResult(endpointId: String, result: ConnectionResolution) {
                FileLog.add("recv", fileId, "connection result: ${result.status.statusCode} ${result.status.statusMessage ?: ""}")
                if (result.status.isSuccess) {
                    val have = java.nio.ByteBuffer.allocate(8).putLong(if (part.exists()) part.length() else 0L).array()
                    client.sendPayload(endpointId, Payload.fromBytes(have))
                    linkUp(endpointId)
                } else {
                    fail(fileId)
                }
            }

            override fun onBandwidthChanged(endpointId: String, info: com.google.android.gms.nearby.connection.BandwidthInfo) {
                val q = when (info.quality) {
                    com.google.android.gms.nearby.connection.BandwidthInfo.Quality.HIGH -> 2
                    com.google.android.gms.nearby.connection.BandwidthInfo.Quality.MEDIUM -> 1
                    else -> 0
                }
                FileLog.add("recv", fileId, "link quality $q (0 BLE, 1 Bluetooth, 2 Wi-Fi)")
                main.post { listener.onLink(fileId, q) }
            }

            override fun onDisconnected(endpointId: String) {
                FileLog.add("recv", fileId, "disconnected")
                linkDown(endpointId)
            }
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

    /** Appends the incoming stream to [part] on its own thread. Everything that arrived stays, even if the link breaks. */
    private fun readStream(fileId: String, gen: Int, endpointId: String, payload: Payload, part: File, expected: Long) {
        Thread {
            var ok = false
            try {
                val input = payload.asStream()?.asInputStream() ?: throw java.io.IOException("no stream")
                var have = if (part.exists()) part.length() else 0L
                java.io.FileOutputStream(part, true).use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        // a newer attempt owns the part file now: this old reader must not write to it any more
                        if (generation[fileId] != gen) break
                        val n = input.read(buf)
                        if (n < 0) break
                        if (generation[fileId] != gen) break
                        out.write(buf, 0, n)
                        have = part.length()
                        val percent = if (expected > 0) (have * 100 / expected).toInt().coerceIn(0, 99) else 0
                        main.post { if (generation[fileId] == gen) alive(fileId, percent) }
                    }
                }
                ok = part.length() == expected
                FileLog.add("recv", fileId, "stream ended, part file ${part.length()} of $expected bytes, complete=$ok")
            } catch (e: Exception) {
                FileLog.add("recv", fileId, "stream broke: $e, part file ${if (part.exists()) part.length() else 0} of $expected bytes")
                ok = false
            }
            main.post {
                if (generation[fileId] != gen) {
                    FileLog.add("recv", fileId, "old attempt ended, a newer one is running")
                    return@post
                }
                if (ok) {
                    if (finish(fileId)) {
                        val whole = File(app.cacheDir, "in_$fileId.enc")
                        whole.delete()
                        FileLog.add("recv", fileId, "all bytes in, handing to decrypt")
                        if (part.renameTo(whole)) {
                            try {
                                client.sendPayload(endpointId, Payload.fromBytes(byteArrayOf(1))) // "I have it all"
                            } catch (_: Exception) {
                            }
                            main.postDelayed({ stopAll() }, 1500)
                            listener.onReceived(fileId, whole)
                        } else {
                            stopAll()
                            listener.onFailed(fileId)
                        }
                    }
                } else {
                    fail(fileId)
                }
            }
        }.start()
    }

    /**
     * Group file, sender side: stay visible and serve the same (already encrypted) file to every member that connects,
     * one connection each, each from the point that member already has. Members are told apart by the name they
     * connect with, which is their node id. Runs until [stopMulti]; the caller owns the timeout.
     */
    private fun doSendMulti(fileId: String, encrypted: File) {
        val memberOfEndpoint = HashMap<String, String>()
        val memberOfPayload = HashMap<Long, String>()
        val done = HashSet<String>()
        val serving = HashSet<String>() // endpoints being served right now
        FileLog.add("group-send", fileId, "advertising for the group, encrypted size ${encrypted.length()}")
        val payloadCallback = object : PayloadCallback() {
            override fun onPayloadReceived(endpointId: String, payload: Payload) {
                frameOf(payload)?.let {
                    listener.onFrame(endpointId, it)
                    return
                }
                val member = memberOfEndpoint[endpointId] ?: return
                val off = offsetOf(payload)
                if (off != null) {
                    FileLog.add("group-send", fileId, "member ${member.take(6)} already has $off bytes, streaming the rest")
                    try {
                        val stream = streamFrom(encrypted, off)
                        memberOfPayload[stream.id] = member
                        listener.onMemberActive(fileId, member)
                        client.sendPayload(endpointId, stream)
                    } catch (e: Exception) {
                        FileLog.add("group-send", fileId, "member ${member.take(6)} could not start: $e")
                        listener.onMemberFailed(fileId, member)
                    }
                } else if (isAck(payload)) {
                    FileLog.add("group-send", fileId, "member ${member.take(6)} confirmed the whole file")
                    done.add(member)
                    listener.onMemberSent(fileId, member)
                }
            }

            override fun onPayloadTransferUpdate(endpointId: String, update: PayloadTransferUpdate) {
                val member = memberOfPayload[update.payloadId] ?: return
                when (update.status) {
                    PayloadTransferUpdate.Status.FAILURE, PayloadTransferUpdate.Status.CANCELED -> {
                        FileLog.add("group-send", fileId, "member ${member.take(6)} stream ${update.status} at ${update.bytesTransferred} bytes")
                        if (member !in done) listener.onMemberFailed(fileId, member)
                    }
                    PayloadTransferUpdate.Status.IN_PROGRESS -> listener.onMemberActive(fileId, member)
                    else -> Unit
                }
            }
        }
        val callbacks = object : ConnectionLifecycleCallback() {
            override fun onConnectionInitiated(endpointId: String, info: ConnectionInfo) {
                // a few at a time, so each gets real speed; the others are offered again shortly
                if (serving.size >= MAX_AT_ONCE) {
                    FileLog.add("group-send", fileId, "busy with ${serving.size} members, ${info.endpointName.take(6)} has to wait")
                    client.rejectConnection(endpointId)
                    return
                }
                serving.add(endpointId)
                memberOfEndpoint[endpointId] = info.endpointName
                FileLog.add("group-send", fileId, "member ${info.endpointName.take(6)} connecting")
                client.acceptConnection(endpointId, payloadCallback)
            }

            override fun onConnectionResult(endpointId: String, result: ConnectionResolution) {
                val member = memberOfEndpoint[endpointId] ?: return
                FileLog.add("group-send", fileId, "member ${member.take(6)} connection result: ${result.status.statusCode} ${result.status.statusMessage ?: ""}")
                if (result.status.isSuccess) {
                    linked = true
                    setBusy(true)
                    listener.onMemberActive(fileId, member)
                    linkUp(endpointId)
                } else {
                    serving.remove(endpointId)
                    listener.onMemberFailed(fileId, member)
                }
            }

            override fun onDisconnected(endpointId: String) {
                linkDown(endpointId)
                serving.remove(endpointId)
                if (serving.isEmpty() && running == fileId) {
                    // nobody connected any more: others in line may have their turn
                    linked = false
                    armTurn()
                }
                val member = memberOfEndpoint[endpointId] ?: return
                FileLog.add("group-send", fileId, "member ${member.take(6)} disconnected, done=${member in done}")
                if (member !in done) listener.onMemberFailed(fileId, member)
            }
        }
        val options = AdvertisingOptions.Builder().setStrategy(Strategy.P2P_STAR).build()
        client.startAdvertising(fileId, SERVICE_ID, callbacks, options).addOnFailureListener { FileLog.add("group-send", fileId, "could not start advertising: $it") }
    }

    /** Stops serving [fileId]. A transfer of another file that is running now is left alone. */
    fun stopMulti(fileId: String) {
        queue.removeAll { it.first == fileId }
        if (running != fileId) return
        FileLog.add("group-send", fileId, "stopped advertising")
        stopAll()
    }

    fun cancel(fileId: String) {
        searchingSince.remove(fileId)
        queue.removeAll { it.first == fileId }
        fail(fileId)
    }

    companion object {
        const val SERVICE_ID = "com.offgrid.chat.files"
        const val TIMEOUT_MS = 90_000L // with no bytes moving
        const val SEARCH_MS = 10 * 60_000L // looking for the other phone
        const val TURN_MS = 30_000L // searching this long while others wait: step back
        const val TURN_SPREAD_MS = 20_000L
        const val MAX_AT_ONCE = 3 // group members served at the same time
    }
}
