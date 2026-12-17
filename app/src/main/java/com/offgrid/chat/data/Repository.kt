package com.offgrid.chat.data

import android.Manifest
import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.os.Build
import android.os.CancellationSignal
import android.os.Handler
import android.os.HandlerThread
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.offgrid.chat.MainActivity
import com.offgrid.chat.OffgridApp
import com.offgrid.chat.R
import com.offgrid.chat.crypto.ContactCard
import com.offgrid.chat.crypto.Crypto
import com.offgrid.chat.crypto.Identity
import com.offgrid.chat.mesh.BleTransport
import com.offgrid.chat.mesh.ForwardStore
import com.offgrid.chat.mesh.Packet
import com.offgrid.chat.mesh.PacketType
import com.offgrid.chat.mesh.Router
import com.offgrid.chat.util.Hex
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.io.File
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean

/**
 * App-wide state and the glue between the UI, the [Router] and the BLE transport.
 * Everything that touches the router or the disk runs on one background thread.
 */
class Repository(private val app: Context) : Router.Host, BleTransport.Listener {
    val identity = Identity(app)
    private val storage = Storage(File(app.filesDir, "data"))
    private val thread = HandlerThread("offgrid-engine").apply { start() }
    private val handler = Handler(thread.looper)
    private val forwardStore = ForwardStore()
    private val router = Router(identity.id, this, forwardStore)

    /** Every 30 s ask neighbours for anything we are missing (covers messages that arrived before we could read them). */
    private val resyncTask = object : Runnable {
        override fun run() {
            try {
                router.resyncAll()
            } finally {
                handler.postDelayed(this, RESYNC_MS)
            }
        }
    }
    init {
        handler.postDelayed(resyncTask, RESYNC_MS)
    }

    @Volatile
    var transport: BleTransport? = null

    @Volatile
    var appInForeground = false

    private val _name = MutableStateFlow(storage.name)
    val name: StateFlow<String> = _name.asStateFlow()

    private val _contacts = MutableStateFlow(storage.loadContacts())
    val contacts: StateFlow<List<Contact>> = _contacts.asStateFlow()

    private val _requests = MutableStateFlow(storage.loadRequests())
    /** Messages from people who are not contacts yet. The user accepts or blocks them. */
    val requests: StateFlow<List<MessageRequest>> = _requests.asStateFlow()

    private val _blocked = MutableStateFlow(storage.loadBlocked().toSet())

    private val _nearby = MutableStateFlow<List<NearbyPeer>>(emptyList())
    /** Phones in Bluetooth range right now that have introduced themselves. */
    val nearby: StateFlow<List<NearbyPeer>> = _nearby.asStateFlow()

    // engine thread only
    private val linkPeers = HashMap<String, NearbyPeer>()
    private val introCache = object : LinkedHashMap<String, NearbyPeer>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, NearbyPeer>?): Boolean = size > 200
    }

    private val _messages = MutableStateFlow(storage.loadMessages().groupBy { it.contactId })
    val messages: StateFlow<Map<String, List<Msg>>> = _messages.asStateFlow()

    private val _alerts = MutableStateFlow(storage.loadAlerts())
    val alerts: StateFlow<List<SosAlert>> = _alerts.asStateFlow()

    private val _peers = MutableStateFlow(0)
    val peerCount: StateFlow<Int> = _peers.asStateFlow()

    private val _meshError = MutableStateFlow<String?>(null)
    /** Non-null when the background mesh service could not start. Shown as a banner. */
    val meshError: StateFlow<String?> = _meshError.asStateFlow()

    fun setMeshError(message: String?) {
        _meshError.value = message
    }

    private val _sosSentAt = MutableStateFlow(0L)
    val sosSentAt: StateFlow<Long> = _sosSentAt.asStateFlow()

    init {
        forwardStore.load(storage.loadForward())
        forwardStore.onChange = { scheduleSave(saveForward) }
    }

    // ------------------------------------------------------------ profile + contacts

    fun setName(value: String) {
        val clean = value.trim().take(24)
        if (clean.isEmpty()) return
        storage.name = clean
        _name.value = clean
    }

    fun myCard(): String = ContactCard.encode(_name.value.ifBlank { "anon" }, identity.publicRaw)

    /** Returns an error message, or null when the contact was added. */
    fun addContact(cardText: String): String? {
        val (name, pub) = ContactCard.decode(cardText) ?: return "That is not a valid OFFGRID contact code."
        val id = Hex.encode(Crypto.idOf(pub))
        if (id == identity.idHex) return "That is your own code."
        if (_contacts.value.any { it.idHex == id }) return "Already in your contacts."
        _contacts.update { it + Contact(id, name, pub) }
        scheduleSave(saveContacts)
        clearRequest(id)
        handler.post { router.resyncAll() } // ask neighbours for messages that arrived before this contact existed
        return null
    }

    fun removeContact(idHex: String) {
        _contacts.update { list -> list.filter { it.idHex != idHex } }
        _messages.update { it - idHex }
        scheduleSave(saveContacts)
        scheduleSave(saveMessages)
    }

    private fun clearRequest(idHex: String) {
        if (_requests.value.any { it.idHex == idHex }) {
            _requests.update { list -> list.filter { it.idHex != idHex } }
            scheduleSave(saveRequests)
        }
    }

    /** Start a chat with a phone from the Nearby list. Returns an error message, or null on success. */
    fun addNearby(idHex: String): String? {
        val peer = _nearby.value.firstOrNull { it.idHex == idHex } ?: return "That phone is no longer nearby."
        if (_contacts.value.none { it.idHex == idHex }) {
            if (_blocked.value.contains(idHex)) {
                _blocked.update { it - idHex }
                scheduleSave(saveBlocked)
            }
            _contacts.update { it + Contact(peer.idHex, peer.name, peer.pub) }
            scheduleSave(saveContacts)
            clearRequest(idHex)
        }
        return null
    }

    /**
     * The same person came back with a new key (for example after reinstalling the app).
     * Moves the old chat to the new code and removes the old contact. The user confirms this in the UI.
     */
    fun replaceContact(oldId: String, newId: String) {
        if (oldId == newId) return
        val nearby = _nearby.value.firstOrNull { it.idHex == newId }
        val request = _requests.value.firstOrNull { it.idHex == newId }
        val existing = _contacts.value.firstOrNull { it.idHex == newId }
        val name = existing?.name ?: nearby?.name ?: request?.name ?: return
        val pub = existing?.pub ?: nearby?.pub ?: request?.pub ?: return
        _contacts.update { list ->
            val kept = list.filter { it.idHex != oldId && it.idHex != newId }
            kept + Contact(newId, name, pub)
        }
        // Messages that never reached the old key are encrypted for a key nobody holds any more: send them again.
        val resend = _messages.value[oldId].orEmpty().filter { it.outgoing && !it.delivered }.map { it.text }
        _messages.update { map ->
            val moved = map[oldId].orEmpty().filterNot { it.outgoing && !it.delivered }.map { it.copy(contactId = newId) }
            val merged = (map[newId].orEmpty() + moved).sortedBy { it.ts }.takeLast(MAX_MESSAGES_PER_CONTACT)
            (map - oldId) + (newId to merged)
        }
        clearRequest(newId)
        if (_blocked.value.contains(newId)) {
            _blocked.update { it - newId }
            scheduleSave(saveBlocked)
        }
        scheduleSave(saveContacts)
        scheduleSave(saveMessages)
        resend.forEach { sendMessage(newId, it) }
    }

    fun acceptRequest(idHex: String) {
        val request = _requests.value.firstOrNull { it.idHex == idHex } ?: return
        if (_contacts.value.none { it.idHex == idHex }) {
            _contacts.update { it + Contact(request.idHex, request.name, request.pub) }
            scheduleSave(saveContacts)
        }
        clearRequest(idHex)
    }

    fun blockRequest(idHex: String) {
        _blocked.update { it + idHex }
        _messages.update { it - idHex }
        clearRequest(idHex)
        scheduleSave(saveBlocked)
        scheduleSave(saveMessages)
    }

    // ------------------------------------------------------------ sending

    fun sendMessage(contactId: String, rawText: String) {
        val text = rawText.trim()
        if (text.isEmpty() || text.toByteArray(Charsets.UTF_8).size > MAX_TEXT_BYTES) return
        val contact = _contacts.value.firstOrNull { it.idHex == contactId } ?: return
        handler.post {
            val id = Crypto.randomBytes(Packet.ID_SIZE)
            val recipient = Hex.decode(contactId)
            val aad = Packet.aad(id, identity.id, recipient)
            val sealed = Crypto.seal(identity.sharedKey(contact.pub), text.toByteArray(Charsets.UTF_8), aad)
            val now = System.currentTimeMillis()
            val packet = Packet(PacketType.DM, TTL_DM, id, identity.id, recipient, now, sealed)
            addMessage(Msg(Hex.encode(id), contactId, text, outgoing = true, ts = now, delivered = false))
            router.sendOwn(packet)
        }
    }

    fun sendSos(text: String = "SOS") {
        val body = text.trim().ifEmpty { "SOS" }.toByteArray(Charsets.UTF_8).let {
            if (it.size > MAX_SOS_TEXT_BYTES) it.copyOf(MAX_SOS_TEXT_BYTES) else it
        }
        val last = lastKnownLocation()
        if (last != null || Build.VERSION.SDK_INT < 30 || !hasLocationPermission()) {
            transmitSos(body, last)
        } else {
            // No recent location on the phone: ask the GPS for a fresh fix (works offline), wait at most 8 s.
            freshLocation { fix -> transmitSos(body, fix) }
        }
    }

    private fun transmitSos(body: ByteArray, location: Location?) {
        handler.post {
            val buf = ByteBuffer.allocate(1 + (if (location != null) 8 else 0) + body.size)
            if (location != null) {
                buf.put(1)
                buf.putFloat(location.latitude.toFloat())
                buf.putFloat(location.longitude.toFloat())
            } else {
                buf.put(0)
            }
            buf.put(body)
            val packet = Packet(
                PacketType.SOS, TTL_SOS, Crypto.randomBytes(Packet.ID_SIZE), identity.id,
                Packet.ZERO_ID, System.currentTimeMillis(), buf.array(),
            )
            router.sendOwn(packet)
            _sosSentAt.value = System.currentTimeMillis()
        }
    }

    fun dismissAlert(id: String) {
        _alerts.update { list -> list.filter { it.id != id } }
        scheduleSave(saveAlerts)
    }

    fun clearAlerts() {
        _alerts.value = emptyList()
        scheduleSave(saveAlerts)
    }

    private fun hasLocationPermission(): Boolean =
        ContextCompat.checkSelfPermission(app, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(app, Manifest.permission.ACCESS_COARSE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED

    /** One fresh GPS fix, or null after 8 s. [done] is called exactly once. */
    @SuppressLint("MissingPermission")
    private fun freshLocation(done: (Location?) -> Unit) {
        if (Build.VERSION.SDK_INT < 30) {
            done(null)
            return
        }
        val finished = AtomicBoolean(false)
        fun finish(loc: Location?) {
            if (finished.compareAndSet(false, true)) done(loc)
        }
        try {
            val lm = app.getSystemService(Context.LOCATION_SERVICE) as LocationManager
            val provider = if (lm.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
                LocationManager.GPS_PROVIDER
            } else {
                LocationManager.NETWORK_PROVIDER
            }
            val cancel = CancellationSignal()
            lm.getCurrentLocation(provider, cancel, { r -> handler.post(r) }) { loc -> finish(loc) }
            handler.postDelayed({
                cancel.cancel()
                finish(null)
            }, 8_000L)
        } catch (e: Exception) {
            finish(null)
        }
    }

    @SuppressLint("MissingPermission")
    private fun lastKnownLocation(): Location? {
        if (!hasLocationPermission()) return null
        val lm = app.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        return listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER, LocationManager.PASSIVE_PROVIDER)
            .mapNotNull { provider ->
                try {
                    lm.getLastKnownLocation(provider)
                } catch (e: Exception) {
                    null
                }
            }
            .maxByOrNull { it.time }
    }

    // ------------------------------------------------------------ Router.Host

    override fun peers(): Collection<String> = transport?.peers() ?: emptyList()

    override fun sendTo(peer: String, data: ByteArray) {
        transport?.send(peer, data)
    }

    override fun postDelayed(delayMs: Long, block: () -> Unit) {
        handler.postDelayed(block, delayMs)
    }

    override fun onDirectMessage(packet: Packet): Boolean {
        val senderHex = Hex.encode(packet.sender)
        if (_blocked.value.contains(senderHex)) return true // dropped silently, acknowledged so the sender stops retrying
        val contact = _contacts.value.firstOrNull { it.idHex == senderHex }
        if (contact != null) {
            val plain = Crypto.open(identity.sharedKey(contact.pub), packet.payload, packet.aad()) ?: return false
            val text = String(plain, Charsets.UTF_8)
            addMessage(Msg(packet.idHex, senderHex, text, outgoing = false, ts = System.currentTimeMillis(), delivered = true))
            notifyMessage(contact, text)
            return true
        }
        // Not a contact. We can only read it if this phone introduced itself to us over Bluetooth.
        val intro = introCache[senderHex] ?: return false
        val existing = _requests.value.any { it.idHex == senderHex }
        if (!existing && _requests.value.size >= MAX_REQUESTS) return false
        if (existing && _messages.value[senderHex].orEmpty().size >= MAX_REQUEST_MESSAGES) return true
        val plain = Crypto.open(identity.sharedKey(intro.pub), packet.payload, packet.aad()) ?: return false
        val text = String(plain, Charsets.UTF_8)
        if (!existing) {
            _requests.update { it + MessageRequest(intro.idHex, intro.name, intro.pub) }
            scheduleSave(saveRequests)
        }
        addMessage(Msg(packet.idHex, senderHex, text, outgoing = false, ts = System.currentTimeMillis(), delivered = true))
        notifyRequest(intro.name, text, senderHex)
        return true
    }

    override fun introPayload(): ByteArray =
        identity.publicRaw + _name.value.ifBlank { "anon" }.toByteArray(Charsets.UTF_8).let {
            if (it.size > 96) it.copyOf(96) else it
        }

    override fun onIntro(peer: String, packet: Packet) {
        val p = packet.payload
        if (p.size < PUBLIC_KEY_SIZE || packet.sender.contentEquals(identity.id)) return
        val pub = p.copyOfRange(0, PUBLIC_KEY_SIZE)
        // The id must belong to the key, and the key must be a real P-256 point.
        if (!Crypto.idOf(pub).contentEquals(packet.sender)) return
        try {
            Crypto.rawToPublic(pub)
        } catch (_: Exception) {
            return
        }
        val name = String(p, PUBLIC_KEY_SIZE, p.size - PUBLIC_KEY_SIZE, Charsets.UTF_8)
            .filter { !it.isISOControl() }.trim().take(24).ifEmpty { "Unknown" }
        val nearby = NearbyPeer(Hex.encode(packet.sender), name, pub)
        linkPeers[peer] = nearby
        introCache[nearby.idHex] = nearby
        publishNearby()
    }

    private fun publishNearby() {
        _nearby.value = linkPeers.values.distinctBy { it.idHex }.sortedBy { it.name.lowercase() }
        refreshPeopleCount()
    }

    /** People, not links: one phone with two links counts once; links that have not introduced themselves yet count one each. */
    private fun refreshPeopleCount() {
        val links = transport?.peers()?.size ?: 0
        val introduced = linkPeers.size
        _peers.value = linkPeers.values.map { it.idHex }.toSet().size + (links - introduced).coerceAtLeast(0)
    }

    override fun onSos(packet: Packet) {
        if (packet.sender.contentEquals(identity.id)) return
        val p = packet.payload
        if (p.isEmpty()) return
        var lat: Double? = null
        var lon: Double? = null
        var offset = 1
        if ((p[0].toInt() and 1) != 0 && p.size >= 9) {
            val buf = ByteBuffer.wrap(p, 1, 8)
            lat = buf.getFloat().toDouble()
            lon = buf.getFloat().toDouble()
            offset = 9
        }
        val text = String(p, offset, p.size - offset, Charsets.UTF_8)
        val senderHex = Hex.encode(packet.sender)
        val senderName = _contacts.value.firstOrNull { it.idHex == senderHex }?.name ?: introCache[senderHex]?.name
        val alert = SosAlert(packet.idHex, senderHex, text, lat, lon, System.currentTimeMillis(), senderName)
        _alerts.update { list -> (listOf(alert) + list.filter { it.id != alert.id }).take(MAX_ALERTS) }
        scheduleSave(saveAlerts)
        notifySos(alert)
    }

    override fun onAck(messageId: ByteArray) {
        val id = Hex.encode(messageId)
        var changed = false
        _messages.update { map ->
            map.mapValues { (_, list) ->
                list.map {
                    if (it.id == id && it.outgoing && !it.delivered) {
                        changed = true
                        it.copy(delivered = true)
                    } else {
                        it
                    }
                }
            }
        }
        if (changed) scheduleSave(saveMessages)
    }

    // ------------------------------------------------------------ BleTransport.Listener

    override fun onPeerUp(peer: String) {
        handler.post {
            router.onPeerConnected(peer)
            refreshPeopleCount()
        }
    }

    override fun onPeerDown(peer: String) {
        handler.post {
            router.onPeerDisconnected(peer)
            linkPeers.remove(peer)
            publishNearby()
        }
    }

    override fun onFrame(peer: String, frame: ByteArray) {
        handler.post { router.onReceive(peer, frame) }
    }

    fun resetPeerCount() {
        _peers.value = 0
        handler.post {
            linkPeers.clear()
            publishNearby()
        }
    }

    // ------------------------------------------------------------ messages + persistence

    private fun addMessage(msg: Msg) {
        _messages.update { map ->
            val current = map[msg.contactId].orEmpty()
            if (current.any { it.id == msg.id }) {
                map
            } else {
                map + (msg.contactId to (current + msg).takeLast(MAX_MESSAGES_PER_CONTACT))
            }
        }
        scheduleSave(saveMessages)
    }

    private val saveContacts = Runnable { storage.saveContacts(_contacts.value) }
    private val saveMessages = Runnable { storage.saveMessages(_messages.value.values.flatten()) }
    private val saveRequests = Runnable { storage.saveRequests(_requests.value) }
    private val saveBlocked = Runnable { storage.saveBlocked(_blocked.value) }
    private val saveAlerts = Runnable { storage.saveAlerts(_alerts.value) }
    private val saveForward = Runnable { storage.saveForward(forwardStore.snapshot()) }

    private fun scheduleSave(task: Runnable) {
        handler.removeCallbacks(task)
        handler.postDelayed(task, 400)
    }

    // ------------------------------------------------------------ notifications

    private fun openAppIntent(): PendingIntent = PendingIntent.getActivity(
        app, 0, Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    @SuppressLint("MissingPermission")
    private fun notifyMessage(contact: Contact, text: String) {
        if (appInForeground) return
        val n = NotificationCompat.Builder(app, OffgridApp.CHANNEL_MESSAGES)
            .setSmallIcon(R.drawable.ic_stat_mesh)
            .setContentTitle(contact.name)
            .setContentText(text)
            .setAutoCancel(true)
            .setContentIntent(openAppIntent())
            .build()
        notifySafely(contact.idHex.hashCode(), n)
    }

    @SuppressLint("MissingPermission")
    private fun notifyRequest(name: String, text: String, senderHex: String) {
        if (appInForeground) return
        val n = NotificationCompat.Builder(app, OffgridApp.CHANNEL_MESSAGES)
            .setSmallIcon(R.drawable.ic_stat_mesh)
            .setContentTitle("Message request")
            .setContentText("$name: $text")
            .setAutoCancel(true)
            .setContentIntent(openAppIntent())
            .build()
        notifySafely(senderHex.hashCode(), n)
    }

    @SuppressLint("MissingPermission")
    private fun notifySos(alert: SosAlert) {
        val where = if (alert.lat != null && alert.lon != null) " (%.4f, %.4f)".format(alert.lat, alert.lon) else ""
        val n = NotificationCompat.Builder(app, OffgridApp.CHANNEL_SOS)
            .setSmallIcon(R.drawable.ic_stat_mesh)
            .setContentTitle("SOS nearby")
            .setContentText(alert.text + where)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setAutoCancel(true)
            .setContentIntent(openAppIntent())
            .build()
        notifySafely(alert.id.hashCode(), n)
    }

    @SuppressLint("MissingPermission")
    private fun notifySafely(id: Int, notification: android.app.Notification) {
        try {
            val nm = NotificationManagerCompat.from(app)
            if (nm.areNotificationsEnabled()) nm.notify(id, notification)
        } catch (_: SecurityException) {
        }
    }

    companion object {
        const val RESYNC_MS = 30_000L
        const val PUBLIC_KEY_SIZE = 65
        const val MAX_REQUESTS = 50
        const val MAX_REQUEST_MESSAGES = 20
        const val MAX_TEXT_BYTES = 160
        const val MAX_SOS_TEXT_BYTES = 120
        const val TTL_DM = 7
        const val TTL_SOS = 10
        const val MAX_ALERTS = 30
        const val MAX_MESSAGES_PER_CONTACT = 500
    }
}
