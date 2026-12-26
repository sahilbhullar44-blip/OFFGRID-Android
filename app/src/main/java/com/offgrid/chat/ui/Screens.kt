package com.offgrid.chat.ui

import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.CircularProgressIndicator
import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import java.io.File
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.runtime.produceState
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import com.offgrid.chat.data.FileState
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.unit.IntOffset
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.foundation.Canvas
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.window.Dialog
import androidx.compose.foundation.Image
import androidx.compose.runtime.produceState
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.painterResource
import com.offgrid.chat.R
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import com.offgrid.chat.crypto.Backup
import com.offgrid.chat.data.Contact
import com.offgrid.chat.data.Group
import com.offgrid.chat.data.Msg
import com.offgrid.chat.data.Repository
import com.offgrid.chat.data.SosAlert
import com.offgrid.chat.service.MeshService
import androidx.compose.runtime.collectAsState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.system.exitProcess
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private sealed interface Screen {
    object Chats : Screen
    object Stories : Screen
    object Me : Screen
    object Settings : Screen
    object Blocked : Screen
    object Backup : Screen
    object Restore : Screen
    object FileLogScreen : Screen
    object Nearby : Screen
    class Chat(val id: String) : Screen
    class Request(val id: String) : Screen
    class GroupChat(val id: String) : Screen
    object Guide : Screen
    object ThemePage : Screen
    object Notifications : Screen
}

private fun unreadCount(list: List<Msg>?, readAt: Long): Int =
    list.orEmpty().count { !it.outgoing && !it.system && it.ts > readAt }

// ------------------------------------------------------------------ entry

@Composable
fun App(repo: Repository) {
    val name by repo.name.collectAsState()
    val vibrate by repo.haptics.collectAsState()
    SideEffect { Haptics.on = vibrate }
    if (name.isBlank()) {
        NameScreen(repo, onDone = { repo.setName(it) })
    } else {
        PermissionGate { Shell(repo) }
    }
}

@Composable
private fun NotificationsScreen(
    repo: Repository,
    onBack: () -> Unit,
    onOpenChat: (String) -> Unit,
    onOpenGroup: (String) -> Unit,
    onOpenRequest: (String) -> Unit,
) {
    val context = LocalContext.current
    val all by repo.messages.collectAsState()
    val readTimes by repo.readAt.collectAsState()
    val contacts by repo.contacts.collectAsState()
    val groups by repo.groups.collectAsState()
    val requests by repo.requests.collectAsState()
    val alerts by repo.alerts.collectAsState()
    val notificationsOn = remember { NotificationManagerCompat.from(context).areNotificationsEnabled() }

    class Item(val id: String, val title: String, val count: Int, val last: Msg, val kind: Int)
    val items = all.mapNotNull { (id, list) ->
        val unread = list.filter { !it.outgoing && it.ts > (readTimes[id] ?: 0L) }
        val last = unread.lastOrNull() ?: return@mapNotNull null
        when {
            groups.any { it.chatId == id } -> Item(id, groups.first { it.chatId == id }.name, unread.size, last, 2)
            contacts.any { it.idHex == id } -> Item(id, contacts.first { it.idHex == id }.name, unread.size, last, 0)
            requests.any { it.idHex == id } -> Item(id, requests.first { it.idHex == id }.name, unread.size, last, 1)
            else -> null
        }
    }.sortedByDescending { it.last.ts }

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBack) { Text("←", fontSize = 22.sp) }
            Text("Notifications", fontSize = 18.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outline)
        LazyColumn(Modifier.fillMaxSize()) {
            item {
                Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(if (notificationsOn) "Notifications are on" else "Notifications are off", fontSize = 15.sp, fontWeight = FontWeight.Medium)
                        Text(
                            if (notificationsOn) "You get an alert for new messages when the app is closed." else "Turn them on to see new messages and keep OFFGRID running.",
                            fontSize = 13.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    TextButton(onClick = {
                        context.startActivity(
                            Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                                .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                        )
                    }) { Text("Settings") }
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outline)
            }
            if (alerts.isNotEmpty()) {
                item {
                    Text(
                        "${alerts.size} SOS alert" + (if (alerts.size > 1) "s" else "") + " on the Chats screen",
                        fontSize = 14.sp,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
                    )
                    HorizontalDivider(color = MaterialTheme.colorScheme.outline)
                }
            }
            if (items.isEmpty()) {
                item {
                    Text(
                        "You are all caught up.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(20.dp),
                    )
                }
            }
            items(items, key = { it.id }) { item ->
                Row(
                    Modifier.fillMaxWidth().clickable {
                        when (item.kind) {
                            2 -> onOpenGroup(item.id)
                            1 -> onOpenRequest(item.id)
                            else -> onOpenChat(item.id)
                        }
                    }.padding(horizontal = 20.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            (if (item.kind == 1) "Request: " else "") + item.title,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            (if (item.kind == 2) repo.nameOf(item.last.senderId) + ": " else "") + item.last.text,
                            fontSize = 14.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Spacer(Modifier.size(12.dp))
                    Column(horizontalAlignment = Alignment.End) {
                        Text(formatTime(item.last.ts), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Spacer(Modifier.height(4.dp))
                        UnreadBadge(item.count)
                    }
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outline, modifier = Modifier.padding(start = 20.dp))
            }
        }
    }
}

/** The OFFGRID logo for a moment at start, so the app always opens with its logo. */
@Composable
private fun SplashScreen() {
    Box(Modifier.fillMaxSize().background(Color(0xFF0A0A0A)), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Image(painterResource(R.drawable.ic_launcher_foreground), contentDescription = null, modifier = Modifier.size(160.dp))
            Text("OFFGRID", color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Medium, letterSpacing = 6.sp)
        }
    }
}

@Composable
private fun NameScreen(repo: Repository, onDone: (String) -> Unit) {
    var name by remember { mutableStateOf("") }
    var showRestore by remember { mutableStateOf(false) }
    Column(
        Modifier.fillMaxSize().padding(32.dp),
        verticalArrangement = Arrangement.Center,
    ) {
        Text("OFFGRID", fontSize = 28.sp, fontWeight = FontWeight.Medium, letterSpacing = 4.sp)
        Spacer(Modifier.height(8.dp))
        Text(
            "Message people nearby without internet.",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(32.dp))
        TextField(
            value = name,
            onValueChange = { if (it.length <= 24) name = it },
            placeholder = { Text("Your name") },
            singleLine = true,
            colors = fieldColors(),
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(16.dp))
        Button(onClick = { onDone(name) }, enabled = name.isNotBlank(), modifier = Modifier.fillMaxWidth()) {
            Text("Continue")
        }
        TextButton(onClick = { showRestore = true }, modifier = Modifier.fillMaxWidth()) {
            Text("Restore from backup")
        }
    }
    if (showRestore) RestoreDialog(repo, onDismiss = { showRestore = false })
}

private fun requiredPermissions(): Array<String> =
    if (Build.VERSION.SDK_INT >= 31) {
        arrayOf(
            Manifest.permission.BLUETOOTH_SCAN,
            Manifest.permission.BLUETOOTH_ADVERTISE,
            Manifest.permission.BLUETOOTH_CONNECT,
        )
    } else {
        arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
    }

private fun hasAll(context: Context, permissions: Array<String>): Boolean =
    permissions.all { ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED }

@Composable
private fun PermissionGate(content: @Composable () -> Unit) {
    val context = LocalContext.current
    val required = remember { requiredPermissions() }
    var granted by remember { mutableStateOf(hasAll(context, required)) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        granted = hasAll(context, required)
    }
    LaunchedEffect(granted) {
        if (granted) {
            ContextCompat.startForegroundService(context, Intent(context, MeshService::class.java))
        }
    }
    if (granted) {
        content()
    } else {
        Column(
            Modifier.fillMaxSize().padding(32.dp),
            verticalArrangement = Arrangement.Center,
        ) {
            Text("Allow nearby devices", fontSize = 22.sp, fontWeight = FontWeight.Medium)
            Spacer(Modifier.height(8.dp))
            Text(
                "OFFGRID talks to phones around you over Bluetooth. Nothing is sent over the internet.",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(24.dp))
            Button(
                onClick = {
                    val all = if (Build.VERSION.SDK_INT >= 33) {
                        required + Manifest.permission.POST_NOTIFICATIONS
                    } else {
                        required
                    }
                    launcher.launch(all)
                },
                modifier = Modifier.fillMaxWidth(),
            ) { Text("Allow") }
        }
    }
}

// ------------------------------------------------------------------ shell

@Composable
private fun Shell(repo: Repository) {
    val context = LocalContext.current
    var screen by remember { mutableStateOf<Screen>(Screen.Chats) }
    // the screens we came from, so Back (button or gesture) returns to the previous screen like a stack
    val backStack = remember { mutableStateListOf<Screen>() }
    fun open(next: Screen) {
        backStack.add(screen)
        screen = next
    }
    fun back() {
        screen = if (backStack.isNotEmpty()) backStack.removeAt(backStack.lastIndex) else Screen.Chats
    }
    fun tab(next: Screen) {
        backStack.clear()
        screen = next
    }
    var storyFull by remember { mutableStateOf(false) } // a story screen that covers the tabs
    val bluetoothOn by rememberBluetoothOn()
    val enableBluetooth = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {}
    val scan = rememberCardScanner { text ->
        val error = repo.addContact(text)
        Toast.makeText(context, error ?: "Contact added", Toast.LENGTH_SHORT).show()
    }

    BackHandler(enabled = screen !is Screen.Chats || backStack.isNotEmpty()) { back() }
    LaunchedEffect(Unit) {
        repo.notice.collect { Toast.makeText(context, it, Toast.LENGTH_LONG).show() }
    }

    // Notifications, and what a file needs to arrive by itself in the background (location, nearby Wi-Fi).
    // Without these a phone could never take a group file on its own, so ask for them once, up front.
    val askExtras = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {}
    LaunchedEffect(Unit) {
        val wanted = ArrayList<String>()
        if (Build.VERSION.SDK_INT >= 33) {
            wanted += Manifest.permission.POST_NOTIFICATIONS
            wanted += Manifest.permission.NEARBY_WIFI_DEVICES
        }
        wanted += Manifest.permission.ACCESS_FINE_LOCATION
        val missing = wanted.filter { ContextCompat.checkSelfPermission(context, it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isNotEmpty()) askExtras.launch(missing.toTypedArray())
    }
    val meshError by repo.meshError.collectAsState()
    var notificationsOn by remember { mutableStateOf(NotificationManagerCompat.from(context).areNotificationsEnabled()) }
    LaunchedEffect(Unit) {
        while (true) {
            notificationsOn = NotificationManagerCompat.from(context).areNotificationsEnabled()
            delay(2000)
        }
    }

    Column(Modifier.fillMaxSize()) {
        meshError?.let { message ->
            StatusBanner(message, "Retry") {
                repo.setMeshError(null)
                ContextCompat.startForegroundService(context, Intent(context, MeshService::class.java))
            }
        }
        if (!notificationsOn) {
            StatusBanner("Notifications are off. Android may stop OFFGRID in the background.", "Settings") {
                context.startActivity(
                    Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                        .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                )
            }
        }
        if (!bluetoothOn) {
            Row(
                Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceVariant).padding(horizontal = 20.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Bluetooth is off", modifier = Modifier.weight(1f), fontSize = 14.sp)
                TextButton(onClick = { enableBluetooth.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE)) }) {
                    Text("Turn on")
                }
            }
        }
        Box(Modifier.weight(1f)) {
            when (val s = screen) {
                is Screen.Chats -> ChatsScreen(
                    repo,
                    onOpen = { open(Screen.Chat(it)) },
                    onScan = scan,
                    onNearby = { open(Screen.Nearby) },
                    onRequest = { open(Screen.Request(it)) },
                    onOpenGroup = { open(Screen.GroupChat(it)) },
                    onBell = { open(Screen.Notifications) },
                )
                is Screen.Stories -> StoriesScreen(repo, onFullScreen = { storyFull = it })
                is Screen.Me -> MeScreen(repo, onScan = scan)
                is Screen.Settings -> SettingsScreen(
                    repo,
                    onGuide = { open(Screen.Guide) },
                    onTheme = { open(Screen.ThemePage) },
                    onBlocked = { open(Screen.Blocked) },
                    onBackup = { open(Screen.Backup) },
                    onRestore = { open(Screen.Restore) },
                    onFileLog = { open(Screen.FileLogScreen) },
                )
                is Screen.Blocked -> BlockedScreen(repo, onBack = { back() })
                is Screen.Backup -> BackupScreen(repo, onBack = { back() })
                is Screen.Restore -> RestoreScreen(repo, onBack = { back() })
                is Screen.FileLogScreen -> FileLogView(repo, onBack = { back() })
                is Screen.Notifications -> NotificationsScreen(
                    repo,
                    onBack = { back() },
                    onOpenChat = { open(Screen.Chat(it)) },
                    onOpenGroup = { open(Screen.GroupChat(it)) },
                    onOpenRequest = { open(Screen.Request(it)) },
                )
                is Screen.Guide -> GuideScreen(onBack = { back() })
                is Screen.ThemePage -> ThemeScreen(onBack = { back() })
                is Screen.Nearby -> NearbyScreen(
                    repo,
                    onBack = { back() },
                    onOpenChat = { open(Screen.Chat(it)) },
                )
                is Screen.Chat -> ChatTheme(fillBars = true) { ChatScreen(repo, s.id, onBack = { back() }) }
                is Screen.GroupChat -> ChatTheme(fillBars = true) { GroupChatScreen(repo, s.id, onBack = { back() }) }
                is Screen.Request -> RequestScreen(
                    repo,
                    s.id,
                    onBack = { back() },
                    onAccepted = {
                        backStack.removeAll { st -> st is Screen.Request }
                        screen = Screen.Chat(it)
                    },
                )
            }
        }
        if (screen is Screen.Chats || (screen is Screen.Stories && !storyFull) || screen is Screen.Me || screen is Screen.Settings) {
            // a floating rounded bar with icons only
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp).clip(RoundedCornerShape(36.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant).padding(horizontal = 6.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val allMessages by repo.messages.collectAsState()
                val readTimes by repo.readAt.collectAsState()
                val totalUnread = allMessages.entries.sumOf { (id, list) -> unreadCount(list, readTimes[id] ?: 0L) }
                TabButton("Chats", screen is Screen.Chats, Modifier.weight(1f), badge = totalUnread) { tab(Screen.Chats) }
                val storyList by repo.stories.stories.collectAsState()
                val newStories = storyList.filter { !it.mine && !it.seen }.map { it.authorId }.toSet().size
                TabButton("Stories", screen is Screen.Stories, Modifier.weight(1f), badge = newStories) { tab(Screen.Stories) }
                TabButton("Me", screen is Screen.Me, Modifier.weight(1f)) { tab(Screen.Me) }
                TabButton("Settings", screen is Screen.Settings, Modifier.weight(1f)) { tab(Screen.Settings) }
            }
        }
    }
}

@Composable
private fun StatusBanner(text: String, action: String, onAction: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceVariant).padding(horizontal = 20.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text, modifier = Modifier.weight(1f), fontSize = 14.sp)
        TextButton(onClick = onAction) { Text(action) }
    }
}

@Composable
private fun TabButton(label: String, active: Boolean, modifier: Modifier, badge: Int = 0, onClick: () -> Unit) {
    // the open tab is white on a round blue circle
    val tint = if (active) Color.White else MaterialTheme.colorScheme.onSurfaceVariant
    val tabHaptic = LocalHapticFeedback.current
    Box(modifier, contentAlignment = Alignment.Center) {
        Box(
            Modifier.size(52.dp).clip(CircleShape)
                .background(if (active) MaterialTheme.colorScheme.primary else Color.Transparent)
                .clickable {
                    buzz(tabHaptic, HapticFeedbackType.TextHandleMove)
                    onClick()
                }
                .semantics { contentDescription = label },
            contentAlignment = Alignment.Center,
        ) {
            Canvas(Modifier.size(26.dp)) {
                scale(size.width / 24f, pivot = Offset.Zero) {
                    val line = Stroke(width = 2f, cap = StrokeCap.Round, join = StrokeJoin.Round)
                    if (label.startsWith("Chats")) {
                        // a round speech bubble with two lines of text
                        drawPath(
                            Path().apply {
                                moveTo(12f, 3f)
                                cubicTo(17f, 3f, 21f, 7f, 21f, 12f)
                                cubicTo(21f, 17f, 17f, 21f, 12f, 21f)
                                lineTo(3f, 21f); lineTo(3f, 12f)
                                cubicTo(3f, 7f, 7f, 3f, 12f, 3f)
                                close()
                            },
                            tint, style = line,
                        )
                        drawLine(tint, Offset(8f, 10f), Offset(16f, 10f), strokeWidth = 2f, cap = StrokeCap.Round)
                        drawLine(tint, Offset(8f, 14f), Offset(13f, 14f), strokeWidth = 2f, cap = StrokeCap.Round)
                    } else if (label == "Stories") {
                        // a ring with a dot in the middle
                        drawCircle(tint, radius = 9f, center = Offset(12f, 12f), style = line)
                        drawCircle(tint, radius = 3.5f, center = Offset(12f, 12f))
                    } else if (label == "Settings") {
                        // a gear: eight teeth around a round body, with a hole in the middle
                        val gear = Path()
                        for (k in 0 until 8) {
                            val base = Math.toRadians(k * 45.0)
                            for ((da, r) in listOf(-15.0 to 7.6f, -9.0 to 10.4f, 9.0 to 10.4f, 15.0 to 7.6f)) {
                                val a = base + Math.toRadians(da)
                                val x = 12f + r * Math.cos(a).toFloat()
                                val y = 12f + r * Math.sin(a).toFloat()
                                if (k == 0 && da == -15.0) gear.moveTo(x, y) else gear.lineTo(x, y)
                            }
                        }
                        gear.close()
                        drawPath(gear, tint, style = line)
                        drawCircle(tint, radius = 3.2f, center = Offset(12f, 12f), style = line)
                    } else {
                        // a person
                        drawCircle(tint, radius = 4.5f, center = Offset(12f, 8f), style = line)
                        drawPath(Path().apply { moveTo(4f, 21f); cubicTo(4f, 14f, 20f, 14f, 20f, 21f) }, tint, style = line)
                    }
                }
            }
        }
        if (badge > 0) {
            // outside the round button so it is not cut off
            Box(
                Modifier.align(Alignment.Center).offset(x = 14.dp, y = (-14).dp).clip(CircleShape)
                    .background(Color(0xFFDC2626)).padding(horizontal = 5.dp, vertical = 1.dp),
            ) { Text(if (badge > 99) "99+" else badge.toString(), fontSize = 10.sp, color = Color.White) }
        }
    }
}

@Composable
private fun rememberBluetoothOn(): State<Boolean> {
    val context = LocalContext.current
    val state = remember { mutableStateOf(isBluetoothOn(context)) }
    DisposableEffect(context) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) {
                state.value = isBluetoothOn(c)
            }
        }
        ContextCompat.registerReceiver(
            context, receiver, IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        onDispose { context.unregisterReceiver(receiver) }
    }
    return state
}

private fun isBluetoothOn(context: Context): Boolean {
    val manager = context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
    return manager.adapter?.isEnabled == true
}

@Composable
private fun rememberCardScanner(onCard: (String) -> Unit): () -> Unit {
    val launcher = rememberLauncherForActivityResult(ScanContract()) { result ->
        result.contents?.let(onCard)
    }
    return {
        launcher.launch(
            ScanOptions()
                .setDesiredBarcodeFormats(ScanOptions.QR_CODE)
                .setPrompt("Scan a contact's code")
                .setBeepEnabled(false)
                .setOrientationLocked(false),
        )
    }
}

// ------------------------------------------------------------------ shared bits

@Composable
private fun Header(title: String, actions: @Composable () -> Unit = {}) {
    Row(
        Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 12.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, fontSize = 22.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
        actions()
    }
}

private fun formatAgo(ts: Long): String {
    val minutes = (System.currentTimeMillis() - ts) / 60_000
    return when {
        minutes < 1 -> "just now"
        minutes < 60 -> "$minutes min ago"
        minutes < 24 * 60 -> "${minutes / 60} h ago"
        else -> formatTime(ts)
    }
}

private fun formatTime(ts: Long): String {
    val recent = System.currentTimeMillis() - ts < 24L * 60 * 60 * 1000
    val pattern = if (recent) "HH:mm" else "d MMM"
    return SimpleDateFormat(pattern, Locale.getDefault()).format(Date(ts))
}

// ------------------------------------------------------------------ chats list

/** One row in the chats list: a group or a contact, sorted by the latest message. */
private class ChatEntry(val id: String, val ts: Long, val group: Group?, val contact: Contact?)

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ChatsScreen(
    repo: Repository,
    onOpen: (String) -> Unit,
    onScan: () -> Unit,
    onNearby: () -> Unit,
    onRequest: (String) -> Unit,
    onOpenGroup: (String) -> Unit,
    onBell: () -> Unit,
) {
    val context = LocalContext.current
    val groups by repo.groups.collectAsState()
    val readTimes by repo.readAt.collectAsState()
    var showNewGroup by remember { mutableStateOf(false) }
    var deleteGroup by remember { mutableStateOf<Group?>(null) }
    val mutedChats by repo.muted.collectAsState()
    val contacts by repo.contacts.collectAsState()
    val messages by repo.messages.collectAsState()
    val alerts by repo.alerts.collectAsState()
    val requests by repo.requests.collectAsState()
    val nearby by repo.nearby.collectAsState()
    val names = remember(contacts, nearby, requests) {
        nearby.associate { it.idHex to it.name } + requests.associate { it.idHex to it.name } +
            contacts.associate { it.idHex to it.name }
    }
    val duplicateNames = remember(contacts) {
        contacts.groupBy { it.name }.filter { it.value.size > 1 }.keys
    }
    val peers by repo.peerCount.collectAsState()
    var showAdd by remember { mutableStateOf(false) }
    var deleteTarget by remember { mutableStateOf<Contact?>(null) }
    val favorites by repo.favorites.collectAsState()
    val pinned by repo.pinned.collectAsState()
    val lists by repo.lists.collectAsState()
    var query by remember { mutableStateOf("") }
    var filter by remember { mutableStateOf("all") } // all, unread, groups, fav, or "list:<name>"
    var optionsFor by remember { mutableStateOf<Pair<String, String>?>(null) } // chat id to title
    var newList by remember { mutableStateOf(false) }
    var deleteList by remember { mutableStateOf<String?>(null) }
    if (filter.startsWith("list:") && lists.none { "list:" + it.name == filter }) filter = "all"
    val q = query.trim()
    fun isUnread(id: String) = unreadCount(messages[id], readTimes[id] ?: 0L) > 0
    fun inFilter(id: String, isGroup: Boolean): Boolean = when {
        filter == "unread" -> isUnread(id)
        filter == "groups" -> isGroup
        filter == "fav" -> id in favorites
        filter.startsWith("list:") -> lists.firstOrNull { "list:" + it.name == filter }?.ids?.contains(id) == true
        else -> true
    }
    fun matches(name: String, id: String) =
        q.isEmpty() || name.contains(q, true) || (messages[id]?.lastOrNull()?.takeIf { !it.deleted }?.text?.contains(q, true) == true)
    val shownGroups = groups.filter { inFilter(it.chatId, true) && matches(it.name, it.chatId) }
    val shownContacts = contacts.filter { inFilter(it.idHex, false) && matches(it.name, it.idHex) }
    val shownRequests = requests.filter {
        (filter == "all" || (filter == "unread" && isUnread(it.idHex))) && matches(it.name, it.idHex)
    }

    val entries = (
        shownGroups.map { ChatEntry(it.chatId, messages[it.chatId]?.lastOrNull()?.ts ?: 0L, it, null) } +
            shownContacts.map { ChatEntry(it.idHex, messages[it.idHex]?.lastOrNull()?.ts ?: 0L, null, it) }
        ).sortedWith(compareBy<ChatEntry> { val i = pinned.indexOf(it.id); if (i < 0) Int.MAX_VALUE else i }.thenByDescending { it.ts }.thenBy { (it.group?.name ?: it.contact?.name ?: "").lowercase() })

    Column(Modifier.fillMaxSize()) {
        Header("Chats") {
            val dot = if (peers > 0) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline
            Row(
                Modifier.clip(RoundedCornerShape(8.dp)).clickable(onClick = onNearby).padding(horizontal = 8.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.size(8.dp).clip(CircleShape).background(dot))
                Spacer(Modifier.size(6.dp))
                Text(
                    if (peers == 0) "No one nearby" else "$peers nearby",
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            TextButton(onClick = { showNewGroup = true }, contentPadding = PaddingValues(horizontal = 8.dp)) {
                Text("Group", fontSize = 14.sp)
            }
            TextButton(onClick = { showAdd = true }, contentPadding = PaddingValues(horizontal = 8.dp)) { Text("+", fontSize = 24.sp) }
        }
        TextField(
            value = query,
            onValueChange = { if (it.length <= 40) query = it },
            placeholder = { Text("Search chats") },
            singleLine = true,
            trailingIcon = { if (query.isNotEmpty()) TextButton(onClick = { query = "" }) { Text("Clear", fontSize = 13.sp) } },
            colors = fieldColors(),
            shape = RoundedCornerShape(20.dp),
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
        )
        LazyRow(
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val unreadChats = (groups.map { it.chatId } + contacts.map { it.idHex } + requests.map { it.idHex }).count { isUnread(it) }
            val chips = listOf("all" to "All", "unread" to if (unreadChats > 0) "Unread $unreadChats" else "Unread", "groups" to "Groups", "fav" to "Favorites") +
                lists.map { ("list:" + it.name) to it.name }
            items(chips, key = { it.first }) { (key, label) ->
                val on = filter == key
                Box(
                    Modifier.clip(RoundedCornerShape(16.dp))
                        .background(if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant)
                        .combinedClickable(
                            onClick = { filter = key },
                            onLongClick = { if (key.startsWith("list:")) deleteList = key.removePrefix("list:") },
                        )
                        .padding(horizontal = 14.dp, vertical = 7.dp),
                ) {
                    Text(label, fontSize = 13.sp, color = if (on) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface)
                }
            }
            item(key = "new-list") {
                Box(
                    Modifier.clip(RoundedCornerShape(16.dp)).clickable { newList = true }.padding(horizontal = 12.dp, vertical = 7.dp),
                ) { Text("+ New list", fontSize = 13.sp, color = MaterialTheme.colorScheme.primary) }
            }
        }
        LazyColumn(Modifier.fillMaxSize()) {
            if (alerts.isNotEmpty() && filter == "all" && q.isEmpty()) {
                item { AlertsBlock(alerts.take(3), names, onDismiss = { repo.dismissAlert(it) }, onClear = { repo.clearAlerts() }) }
            }
            if (shownRequests.isNotEmpty()) {
                item {
                    Text(
                        "Message requests",
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(start = 20.dp, top = 12.dp, bottom = 2.dp),
                    )
                }
                items(shownRequests, key = { "request-" + it.idHex }) { request ->
                    ContactRow(
                        Contact(request.idHex, request.name, request.pub),
                        messages[request.idHex]?.lastOrNull(),
                        codeHint = request.idHex.take(8),
                        unread = unreadCount(messages[request.idHex], readTimes[request.idHex] ?: 0L),
                    ) {
                        onRequest(request.idHex)
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outline, modifier = Modifier.padding(start = 20.dp))
                }
            }
            if (shownContacts.isEmpty() && shownRequests.isEmpty() && shownGroups.isEmpty()) {
                item {
                    Text(
                        if (contacts.isEmpty() && requests.isEmpty() && groups.isEmpty()) {
                            "No contacts yet. Tap the nearby count to see who is around, or tap + at the top right."
                        } else if (q.isNotEmpty()) {
                            "No chats match \"$q\"."
                        } else if (filter == "unread") {
                            "No unread chats."
                        } else {
                            "Nothing here yet. Press and hold a chat to add it to Favorites or a list."
                        },
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(20.dp),
                    )
                }
            }
            items(entries, key = { if (it.group != null) "group-" + it.group.idHex else it.id }) { entry ->
                val group = entry.group
                val contact = entry.contact
                if (group != null) {
                SwipeToDeleteRow(onDelete = { deleteGroup = group }, muted = group.chatId in mutedChats, onMute = {
                    Toast.makeText(context, if (group.chatId in mutedChats) "Unmuted ${group.name}" else "Muted ${group.name}", Toast.LENGTH_SHORT).show()
                    repo.toggleMute(group.chatId)
                }) {
                    ContactRow(
                        Contact(group.chatId, group.name, ByteArray(0)),
                        messages[group.chatId]?.lastOrNull(),
                        codeHint = "Group · ${group.members.size + 1} people",
                        unread = unreadCount(messages[group.chatId], readTimes[group.chatId] ?: 0L),
                        favorite = group.chatId in favorites,
                        muted = group.chatId in mutedChats,
                        pinned = group.chatId in pinned,
                        onLongClick = { optionsFor = group.chatId to group.name },
                    ) { onOpenGroup(group.chatId) }
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outline, modifier = Modifier.padding(start = 20.dp))
                } else if (contact != null) {
                SwipeToDeleteRow(onDelete = { deleteTarget = contact }, muted = contact.idHex in mutedChats, onMute = {
                    Toast.makeText(context, if (contact.idHex in mutedChats) "Unmuted ${contact.name}" else "Muted ${contact.name}", Toast.LENGTH_SHORT).show()
                    repo.toggleMute(contact.idHex)
                }) {
                    ContactRow(
                        contact,
                        messages[contact.idHex]?.lastOrNull(),
                        codeHint = if (contact.name in duplicateNames) contact.idHex.take(8) else null,
                        unread = unreadCount(messages[contact.idHex], readTimes[contact.idHex] ?: 0L),
                        favorite = contact.idHex in favorites,
                        muted = contact.idHex in mutedChats,
                        pinned = contact.idHex in pinned,
                        onLongClick = { optionsFor = contact.idHex to contact.name },
                    ) { onOpen(contact.idHex) }
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outline, modifier = Modifier.padding(start = 20.dp))
                }
            }
        }
    }

    deleteTarget?.let { target ->
        AppDialog(
            onDismissRequest = { deleteTarget = null },
            title = { Text("Delete ${target.name}?") },
            text = { Text("The contact and the conversation are deleted from this phone.") },
            confirmButton = {
                TextButton(onClick = {
                    deleteTarget = null
                    repo.removeContact(target.idHex)
                }) { Text("Delete", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { deleteTarget = null }) { Text("Cancel") } },
        )
    }

    deleteGroup?.let { target ->
        AppDialog(
            onDismissRequest = { deleteGroup = null },
            title = { Text((if (repo.isAdmin(target)) "Delete " else "Leave ") + target.name + "?") },
            text = { Text(if (repo.isAdmin(target)) "You are the admin: the group ends for everyone." else "You leave the group and its messages are deleted from this phone.") },
            confirmButton = {
                TextButton(onClick = {
                    deleteGroup = null
                    repo.leaveGroup(target.chatId)
                }) { Text("Delete", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { deleteGroup = null }) { Text("Cancel") } },
        )
    }

    optionsFor?.let { (id, title) -> ChatOptionsDialog(repo, id, title) { optionsFor = null } }
    if (newList) {
        val choices = (groups.map { it.chatId to it.name } + contacts.map { it.idHex to it.name }).sortedBy { it.second.lowercase() }
        NewListDialog(
            choices = choices,
            onCreate = { n, ids ->
                repo.createList(n) ?: run {
                    val clean = n.filter { !it.isISOControl() }.trim()
                    ids.forEach { repo.toggleInList(clean, it) }
                    null
                }
            },
            onDismiss = { newList = false },
        )
    }
    deleteList?.let { name ->
        AppDialog(
            onDismissRequest = { deleteList = null },
            title = { Text("Delete the list $name?") },
            text = { Text("Only the list is deleted. The chats stay.") },
            confirmButton = {
                TextButton(onClick = {
                    deleteList = null
                    repo.deleteList(name)
                }) { Text("Delete", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { deleteList = null }) { Text("Cancel") } },
        )
    }

    if (showNewGroup) {
        NewGroupDialog(
            repo,
            onDismiss = { showNewGroup = false },
            onCreated = { chatId ->
                showNewGroup = false
                onOpenGroup(chatId)
            },
        )
    }

    if (showAdd) {
        AddContactDialog(
            onDismiss = { showAdd = false },
            onScan = {
                showAdd = false
                onScan()
            },
            onPaste = { text ->
                val error = repo.addContact(text)
                Toast.makeText(context, error ?: "Contact added", Toast.LENGTH_SHORT).show()
                if (error == null) showAdd = false
            },
        )
    }
}

/** Swipe right to delete, swipe left to mute or unmute. The row springs back; a coloured area grows under it. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SwipeToDeleteRow(onDelete: () -> Unit, muted: Boolean = false, onMute: () -> Unit = {}, content: @Composable () -> Unit) {
    val swipeHaptic = LocalHapticFeedback.current
    val state = rememberSwipeToDismissBoxState(
        confirmValueChange = { value ->
            if (value != SwipeToDismissBoxValue.Settled) buzz(swipeHaptic)
            if (value == SwipeToDismissBoxValue.StartToEnd) onDelete()
            if (value == SwipeToDismissBoxValue.EndToStart) onMute()
            false // always spring back; the dialog decides
        },
    )
    SwipeToDismissBox(
        state = state,
        backgroundContent = {
            val right = state.dismissDirection == SwipeToDismissBoxValue.StartToEnd
            val left = state.dismissDirection == SwipeToDismissBoxValue.EndToStart
            val progress = if (right || left) state.progress.coerceIn(0f, 1f) else 0f
            val tint = if (right) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
            Box(
                Modifier.fillMaxSize().background(if (right || left) tint.copy(alpha = 0.2f + 0.8f * progress) else Color.Transparent),
                contentAlignment = if (left) Alignment.CenterEnd else Alignment.CenterStart,
            ) {
                if (right) Text("Delete", color = Color.White, fontWeight = FontWeight.Medium, modifier = Modifier.padding(start = 24.dp))
                if (left) Text(if (muted) "Unmute" else "Mute", color = Color.White, fontWeight = FontWeight.Medium, modifier = Modifier.padding(end = 24.dp))
            }
        },
    ) {
        Box(Modifier.background(MaterialTheme.colorScheme.background)) { content() }
    }
}

@Composable
private fun NearbyScreen(repo: Repository, onBack: () -> Unit, onOpenChat: (String) -> Unit) {
    val context = LocalContext.current
    val nearby by repo.nearby.collectAsState()
    val contacts by repo.contacts.collectAsState()

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBack) { Text("←", fontSize = 22.sp) }
            Text("Nearby", fontSize = 18.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outline)
        LazyColumn(Modifier.fillMaxSize()) {
            item {
                Text(
                    "People in range who run OFFGRID. Tap one to message them. They can accept or block you. " +
                        "Names are chosen by each person, so compare the code if it matters.",
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(20.dp),
                )
            }
            if (nearby.isEmpty()) {
                item {
                    Text(
                        "No one nearby yet.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 20.dp),
                    )
                }
            }
            items(nearby, key = { "nearby-" + it.idHex }) { peer ->
                val isContact = contacts.any { it.idHex == peer.idHex }
                Row(
                    Modifier.fillMaxWidth().clickable {
                        val error = repo.addNearby(peer.idHex)
                        if (error != null) Toast.makeText(context, error, Toast.LENGTH_SHORT).show() else onOpenChat(peer.idHex)
                    }.padding(horizontal = 20.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(peer.name, fontSize = 16.sp, fontWeight = FontWeight.Medium)
                        Text("Code ${peer.code}", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        val sameName = if (isContact) null else contacts.firstOrNull { it.name == peer.name }
                        if (sameName != null) {
                            Text(
                                "Same name as your contact (code ${sameName.idHex.take(8)}). If they reinstalled the app, this is a new code.",
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.error,
                            )
                            TextButton(onClick = {
                                repo.replaceContact(sameName.idHex, peer.idHex)
                                onOpenChat(peer.idHex)
                            }) { Text("Same person: replace old contact", fontSize = 13.sp) }
                        }
                    }
                    Text(if (isContact) "Open" else "Message", fontSize = 14.sp, color = MaterialTheme.colorScheme.primary)
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outline, modifier = Modifier.padding(start = 20.dp))
            }
        }
    }
}

@Composable
private fun RequestScreen(repo: Repository, id: String, onBack: () -> Unit, onAccepted: (String) -> Unit) {
    val requests by repo.requests.collectAsState()
    val all by repo.messages.collectAsState()
    val contacts by repo.contacts.collectAsState()
    val request = requests.firstOrNull { it.idHex == id }
    val messages = all[id].orEmpty()
    val sameName = contacts.firstOrNull { it.name == request?.name && it.idHex != id }

    LaunchedEffect(request == null) { if (request == null) onBack() }
    val inForeground by repo.foreground.collectAsState()
    LaunchedEffect(id, messages.size, inForeground) { repo.markRead(id) }

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBack) { Text("←", fontSize = 22.sp) }
            Text(
                request?.name.orEmpty(),
                fontSize = 18.sp,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.weight(1f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outline)
        Text(
            "Not in your contacts. Accept to reply, or block to delete this and ignore them.",
            fontSize = 13.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
        )
        val days = remember(messages) { dayStarts(messages.map { it.id to it.ts }) }
        LazyColumn(
            Modifier.weight(1f).fillMaxWidth(),
            reverseLayout = true,
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            items(messages.asReversed(), key = { it.id }) {
                Column(Modifier.fillMaxWidth()) {
                if (it.id in days) DayLine(dayLabel(it.ts))
                Bubble(it)
                }
            }
        }
        if (sameName != null) {
            OutlinedButton(
                onClick = {
                    repo.replaceContact(sameName.idHex, id)
                    onAccepted(id)
                },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            ) { Text("Same person as ${sameName.name} (code ${sameName.idHex.take(8)}): replace") }
        }
        Row(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedButton(onClick = { repo.blockRequest(id) }, modifier = Modifier.weight(1f)) { Text("Block") }
            Button(
                onClick = {
                    repo.acceptRequest(id)
                    onAccepted(id)
                },
                modifier = Modifier.weight(1f),
            ) { Text("Accept") }
        }
    }
}

/** A round badge with the unread count. Always a full circle. */
@Composable
private fun UnreadBadge(count: Int, size: androidx.compose.ui.unit.Dp = 22.dp) {
    Box(
        Modifier.size(size).clip(CircleShape).background(MaterialTheme.colorScheme.primary),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            if (count > 99) "99+" else count.toString(),
            fontSize = if (count > 99) 9.sp else if (count > 9) 11.sp else 12.sp,
            lineHeight = 12.sp,
            fontWeight = FontWeight.Medium,
            color = MaterialTheme.colorScheme.onPrimary,
            maxLines = 1,
            softWrap = false,
        )
    }
}

@Composable
private fun BellIcon(tint: Color, modifier: Modifier = Modifier) {
    Canvas(modifier.size(24.dp)) {
        val w = size.width
        val h = size.height
        val stroke = Stroke(width = w * 0.08f, cap = StrokeCap.Round)
        val body = Path().apply {
            moveTo(w * 0.22f, h * 0.72f)
            lineTo(w * 0.22f, h * 0.46f)
            cubicTo(w * 0.22f, h * 0.22f, w * 0.78f, h * 0.22f, w * 0.78f, h * 0.46f)
            lineTo(w * 0.78f, h * 0.72f)
            lineTo(w * 0.88f, h * 0.80f)
            lineTo(w * 0.12f, h * 0.80f)
            close()
        }
        drawPath(body, tint, style = stroke)
        drawCircle(tint, radius = w * 0.07f, center = androidx.compose.ui.geometry.Offset(w * 0.5f, h * 0.9f))
        drawLine(tint, androidx.compose.ui.geometry.Offset(w * 0.5f, h * 0.12f), androidx.compose.ui.geometry.Offset(w * 0.5f, h * 0.2f), strokeWidth = w * 0.08f, cap = StrokeCap.Round)
    }
}

@Composable
@OptIn(ExperimentalFoundationApi::class)
private fun ContactRow(
    contact: Contact,
    last: Msg?,
    codeHint: String? = null,
    unread: Int = 0,
    favorite: Boolean = false,
    muted: Boolean = false,
    pinned: Boolean = false,
    onLongClick: (() -> Unit)? = null,
    onClick: () -> Unit,
) {
    val rowHaptic = LocalHapticFeedback.current
    Row(
        Modifier.fillMaxWidth().combinedClickable(
            onClick = onClick,
            onLongClick = onLongClick?.let { lc -> { buzz(rowHaptic); lc() } },
        ).padding(horizontal = 20.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(contact.name + if (favorite) "  ★" else "", fontSize = 16.sp, fontWeight = FontWeight.Medium)
            if (codeHint != null) {
                Text(if (codeHint.startsWith("Group")) codeHint else "Code $codeHint", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Text(
                last?.let { (if (it.outgoing) "You: " else "") + (if (it.deleted) "This message was deleted" else it.text) } ?: "No messages yet",
                fontSize = 14.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                fontWeight = if (unread > 0) FontWeight.Medium else FontWeight.Normal,
            )
        }
        Spacer(Modifier.size(12.dp))
        Column(Modifier.height(44.dp), horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.SpaceBetween) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (last != null) formatTime(last.ts) else "",
                    fontSize = 12.sp,
                    color = if (unread > 0) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Row(Modifier.height(22.dp), verticalAlignment = Alignment.CenterVertically) {
                if (muted) MutedIcon(Modifier.padding(end = if (unread > 0 || pinned) 6.dp else 0.dp))
                if (pinned) PinIcon(Modifier.padding(end = if (unread > 0) 6.dp else 0.dp))
                if (unread > 0) UnreadBadge(unread)
            }
        }
    }
}

/** A small grey pin, the mark on chats pinned to the top. */
@Composable
private fun PinIcon(modifier: Modifier = Modifier) {
    val c = MaterialTheme.colorScheme.onSurfaceVariant
    Canvas(modifier.size(15.dp)) {
        scale(size.width / 24f, pivot = Offset.Zero) {
            val st = Stroke(width = 2.2f, cap = StrokeCap.Round, join = StrokeJoin.Round)
            drawPath(Path().apply {
                moveTo(9f, 3f); lineTo(15f, 3f); lineTo(14f, 9f); lineTo(18f, 13f); lineTo(6f, 13f); lineTo(10f, 9f); close()
            }, c, style = st)
            drawLine(c, Offset(12f, 13f), Offset(12f, 21f), strokeWidth = 2.2f, cap = StrokeCap.Round)
        }
    }
}

/** A small bent arrow, the mark on forwarded messages. */
@Composable
private fun ForwardedIcon(color: Color) {
    Canvas(Modifier.size(13.dp)) {
        scale(size.width / 24f, pivot = Offset.Zero) {
            val stroke = Stroke(width = 2.4f, cap = StrokeCap.Round)
            val tail = Path().apply {
                moveTo(4f, 20f)
                cubicTo(4f, 12f, 9f, 10f, 19f, 10f)
            }
            val head = Path().apply {
                moveTo(14f, 4f)
                lineTo(20f, 10f)
                lineTo(14f, 16f)
            }
            drawPath(tail, color, style = stroke)
            drawPath(head, color, style = stroke)
        }
    }
}

/** A plain grey bell with a line through it, like the muted mark in WhatsApp. */
@Composable
private fun MutedIcon(modifier: Modifier = Modifier) {
    val color = MaterialTheme.colorScheme.onSurfaceVariant
    Canvas(modifier.size(14.dp)) {
        scale(size.width / 24f, pivot = Offset.Zero) {
            val stroke = Stroke(width = 2f, cap = StrokeCap.Round)
            val bell = Path().apply {
                moveTo(4f, 19f)
                lineTo(6f, 17f)
                lineTo(6f, 11f)
                arcTo(Rect(6f, 5f, 18f, 17f), 180f, 180f, false)
                lineTo(18f, 17f)
                lineTo(20f, 19f)
                close()
            }
            drawPath(bell, color, style = stroke)
            drawLine(color, Offset(10f, 22f), Offset(14f, 22f), strokeWidth = 2f, cap = StrokeCap.Round)
            drawLine(color, Offset(3f, 3f), Offset(21f, 21f), strokeWidth = 2f, cap = StrokeCap.Round)
        }
    }
}

@Composable
private fun AlertsBlock(
    alerts: List<SosAlert>,
    names: Map<String, String>,
    onDismiss: (String) -> Unit,
    onClear: () -> Unit,
) {
    val context = LocalContext.current
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "SOS alerts",
                color = MaterialTheme.colorScheme.error,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = onClear) { Text("Clear") }
        }
        for (alert in alerts) {
            val who = alert.senderName ?: names[alert.senderHex] ?: "phone ${alert.senderHex.take(6)}"
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("SOS from $who", color = MaterialTheme.colorScheme.error, fontWeight = FontWeight.Medium)
                    val detail = if (alert.text.isBlank() || alert.text == "SOS") "" else alert.text + " · "
                    Text(detail + formatAgo(alert.ts), fontSize = 13.sp, color = MaterialTheme.colorScheme.error)
                }
                TextButton(onClick = { onDismiss(alert.id) }) { Text("Dismiss", fontSize = 13.sp) }
            }
            if (alert.lat != null && alert.lon != null) {
                TextButton(onClick = {
                    val uri = Uri.parse("geo:${alert.lat},${alert.lon}?q=${alert.lat},${alert.lon}(SOS)")
                    try {
                        context.startActivity(Intent(Intent.ACTION_VIEW, uri))
                    } catch (e: Exception) {
                        Toast.makeText(context, "%.5f, %.5f".format(alert.lat, alert.lon), Toast.LENGTH_LONG).show()
                    }
                }) { Text("%.4f, %.4f  ·  open map".format(alert.lat, alert.lon), fontSize = 13.sp) }
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outline, modifier = Modifier.padding(top = 8.dp))
    }
}

@Composable
private fun AddContactDialog(onDismiss: () -> Unit, onScan: () -> Unit, onPaste: (String) -> Unit) {
    var text by remember { mutableStateOf("") }
    AppDialog(
        onDismissRequest = onDismiss,
        title = { Text("Add contact") },
        text = {
            Column {
                Text(
                    "Scan their QR code, or paste the code text they sent you.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(12.dp))
                TextField(
                    value = text,
                    onValueChange = { text = it },
                    placeholder = { Text("offgrid:1:…") },
                    singleLine = true,
                    colors = fieldColors(),
                    shape = RoundedCornerShape(12.dp),
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onPaste(text) }, enabled = text.isNotBlank()) { Text("Add") }
        },
        dismissButton = { TextButton(onClick = onScan) { Text("Scan QR") } },
    )
}

// ------------------------------------------------------------------ conversation

@Composable
private fun ChatScreen(repo: Repository, contactId: String, onBack: () -> Unit) {
    val contacts by repo.contacts.collectAsState()
    val all by repo.messages.collectAsState()
    val contact = contacts.firstOrNull { it.idHex == contactId }
    val messages = all[contactId].orEmpty()
    var field by remember { mutableStateOf(TextFieldValue("")) }
    val text = field.text
    val listState = rememberLazyListState()
    val imeBottom = WindowInsets.ime.getBottom(LocalDensity.current)
    LaunchedEffect(messages.size, imeBottom) {
        // Newest message is index 0 (reverse layout): keep it in view when one arrives or the keyboard opens.
        if (listState.firstVisibleItemIndex <= 2 || messages.lastOrNull()?.outgoing == true) listState.scrollToItem(0)
    }
    var selected by remember { mutableStateOf<Msg?>(null) }
    var editing by remember { mutableStateOf<Msg?>(null) }
    var replyTo by remember { mutableStateOf<Msg?>(null) }
    val screenHaptic = LocalHapticFeedback.current
    var forwarding by remember { mutableStateOf<Msg?>(null) }
    val toastContext = LocalContext.current
    val withWifiPermission = rememberNearbyWifiPermission()
    val fileScope = rememberCoroutineScope()
    val sendPicked = rememberFileSender(repo, contactId)
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) sendPicked(uri)
    }
    var confirmRemove by remember { mutableStateOf(false) }
    val blockedMap by repo.blocked.collectAsState()
    val isBlocked = blockedMap.containsKey(contactId)
    val mutedSet by repo.muted.collectAsState()
    val typingNow by repo.typing.collectAsState()
    val fileProgress by repo.fileProgress.collectAsState()
    val fileLink by repo.fileLink.collectAsState()
    var confirmDeleteContact by remember { mutableStateOf(false) }
    val bytes = text.toByteArray(Charsets.UTF_8).size

    LaunchedEffect(contact == null) { if (contact == null) onBack() }
    val inForeground by repo.foreground.collectAsState()
    LaunchedEffect(contactId, messages.size, inForeground) { repo.markRead(contactId) }

    // Someone nearby with this contact's name but a different code: probably the same person after a reinstall.
    val nearby by repo.nearby.collectAsState()
    val reinstalled = nearby.firstOrNull { peer ->
        peer.name == contact?.name && peer.idHex != contactId && contacts.none { it.idHex == peer.idHex }
    }

    Column(Modifier.fillMaxSize()) {
        val sel = selected
        if (sel != null) {
            BackHandler { selected = null }
            MessageActionBar(
                repo, contactId, sel,
                onClose = { selected = null },
                onReply = {
                    replyTo = it
                    if (editing != null) field = TextFieldValue("") // leaving edit mode: do not keep the old text in the box
                    editing = null
                },
                onForward = { forwarding = it },
                onEdit = {
                    editing = it
                    replyTo = null
                    field = TextFieldValue(it.text, TextRange(it.text.length)) // cursor at the end
                },
            )
        } else {
        Row(Modifier.fillMaxWidth().padding(end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBack) { Text("←", fontSize = 22.sp) }
            Column(Modifier.weight(1f)) {
                Text(
                    contact?.name.orEmpty(),
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val typers = typingNow[contactId].orEmpty()
                Text(
                    if (typers.isNotEmpty()) "typing…" else "Code " + contactId.take(8),
                    fontSize = 11.sp,
                    color = if (typers.isNotEmpty()) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            var showOptions by remember { mutableStateOf(false) }
            if (showOptions) ChatOptionsDialog(repo, contactId, contact?.name ?: "Chat") { showOptions = false }
            ChatMenu(
                muted = mutedSet.contains(contactId),
                onMute = {
                    buzz(screenHaptic)
                    repo.toggleMute(contactId)
                },
                items = listOf(
                    "Favorite and lists" to { showOptions = true },
                    (if (isBlocked) "Unblock" else "Block") to { if (isBlocked) repo.unblock(contactId) else confirmRemove = true },
                    "Remove contact" to { confirmDeleteContact = true },
                ),
            )
        }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outline)
        if (reinstalled != null) {
            Row(
                Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceVariant).padding(horizontal = 16.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "${reinstalled.name} is nearby with a new code (${reinstalled.code}). Reinstalled the app?",
                    modifier = Modifier.weight(1f),
                    fontSize = 13.sp,
                )
                TextButton(onClick = { repo.replaceContact(contactId, reinstalled.idHex) }) { Text("Same person") }
            }
        }
        val days = remember(messages) { dayStarts(messages.map { it.id to it.ts }) }
        Box(Modifier.weight(1f).fillMaxWidth()) {
        LazyColumn(
            Modifier.fillMaxSize().pointerInput(selected != null) {
                if (selected != null) detectTapGestures(onTap = { selected = null })
            },
            state = listState,
            reverseLayout = true,
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            items(messages.asReversed(), key = { it.id }) {
                Column(Modifier.fillMaxWidth()) {
                if (it.id in days) DayLine(dayLabel(it.ts))
                Bubble(
                it,
                onLongPress = { m -> selected = m },
                selected = selected?.id == it.id,
                selecting = selected != null,
                onTap = { selected = null },
                myReaction = it.reactions[repo.myId],
                onReact = { e ->
                    repo.react(contactId, it.id, e)
                    selected = null
                },
                quoteName = it.qa?.let { a -> if (a == repo.myId) "You" else repo.nameOf(a) },
                onSwipeReply = { m ->
                    replyTo = m
                    if (editing != null) field = TextFieldValue("")
                    editing = null
                },
                progress = it.fid?.let { fileProgress[it] },
                thumbPath = it.fid?.let { f -> repo.thumbFile(f).absolutePath },
                onFile = { m, action ->
                    val fid = m.fid
                    if (fid != null) {
                        when (action) {
                            "accept" -> withWifiPermission {
                                repo.answerFile(fid, true)?.let { Toast.makeText(toastContext, it, Toast.LENGTH_LONG).show() }
                            }
                            "decline" -> repo.answerFile(fid, false)
                            "cancel" -> repo.cancelFile(fid)
                            "open" -> openReceivedFile(toastContext, m)
                            "save" -> saveCopyToPhone(toastContext, m)
                        }
                    }
                },
            )
                }
            }
        }
            FloatingDay(listState, messages, days, Modifier.align(Alignment.TopCenter))
        }
        if (bytes > 120) {
            Text(
                "$bytes / ${Repository.MAX_TEXT_BYTES}",
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.align(Alignment.End).padding(end = 20.dp),
            )
        }
        editing?.let { e -> ComposerBanner("Edit message", e.text) { editing = null; field = TextFieldValue("") } }
        if (editing == null) {
            replyTo?.let { r ->
                val q = repo.quoteFor(r)
                ComposerBanner("Replying to " + (if (r.outgoing) "You" else repo.nameOf(q.authorHex)), q.text) { replyTo = null }
            }
        }
        if (isBlocked) {
            Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "You blocked this person.",
                    modifier = Modifier.weight(1f).padding(start = 12.dp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                TextButton(onClick = { repo.unblock(contactId) }) { Text("Unblock") }
            }
        } else {
        if (editing == null) PasteFileBar { m -> withWifiPermission { repo.forwardFile(contactId, m)?.let { Toast.makeText(toastContext, it, Toast.LENGTH_SHORT).show() }; forgetCopiedFile() } }
        MessageBar(
            value = field,
            onValueChange = { v ->
                val it = v.text
                if (it.toByteArray(Charsets.UTF_8).size <= Repository.MAX_TEXT_BYTES) field = v
                if (it.isNotEmpty() && editing == null) repo.typing(contactId)
            },
            placeholder = "Message",
            colors = fieldColors(),
            editing = editing != null,
            onAttach = if (editing != null) null else { mime -> withWifiPermission { picker.launch(mime) } },
            onSend = {
                val target = editing
                if (target != null) {
                    repo.editMessage(contactId, target.id, text)?.let { Toast.makeText(toastContext, it, Toast.LENGTH_SHORT).show() }
                    editing = null
                } else {
                    repo.sendMessage(contactId, text, quote = replyTo?.let { repo.quoteFor(it) })
                    replyTo = null
                }
                field = TextFieldValue("")
                },
        )
        }
    }

    var hiddenRadar by remember { mutableStateOf(setOf<String>()) }
    messages.lastOrNull { FileState.inFlight(it.fstate) }?.let { active ->
        val fid = active.fid
        if (fid != null && fid !in hiddenRadar) {
            RadarDialog(
                name = contact?.name.orEmpty(),
                sending = active.outgoing,
                state = active.fstate,
                progress = fileProgress[fid],
                link = fileLink[fid],
                onCancel = { repo.cancelFile(fid) },
                onHide = { hiddenRadar = hiddenRadar + fid },
            )
        }
    }
    forwarding?.let { m -> ForwardDialog(repo, m, onDismiss = { forwarding = null }) }

    if (confirmDeleteContact) {
        AppDialog(
            onDismissRequest = { confirmDeleteContact = false },
            title = { Text("Remove ${contact?.name.orEmpty()}?") },
            text = { Text("The contact and this conversation are deleted from this phone.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmDeleteContact = false
                    repo.removeContact(contactId)
                }) { Text("Remove", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { confirmDeleteContact = false }) { Text("Cancel") } },
        )
    }

    if (confirmRemove) {
        AppDialog(
            onDismissRequest = { confirmRemove = false },
            title = { Text("Block ${contact?.name.orEmpty()}?") },
            text = { Text("They cannot message you. The chat stays here, and when you unblock they continue from where you left off.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmRemove = false
                    repo.blockContact(contactId)
                }) { Text("Block", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { confirmRemove = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun GroupChatScreen(repo: Repository, chatId: String, onBack: () -> Unit) {
    val groups by repo.groups.collectAsState()
    val knownAll by repo.knownNames.collectAsState()
    val all by repo.messages.collectAsState()
    val contacts by repo.contacts.collectAsState()
    val group = groups.firstOrNull { it.chatId == chatId }
    val messages = all[chatId].orEmpty()
    var field by remember { mutableStateOf(TextFieldValue("")) }
    val text = field.text
    val listState = rememberLazyListState()
    val imeBottom = WindowInsets.ime.getBottom(LocalDensity.current)
    LaunchedEffect(messages.size, imeBottom) {
        // Newest message is index 0 (reverse layout): keep it in view when one arrives or the keyboard opens.
        if (listState.firstVisibleItemIndex <= 2 || messages.lastOrNull()?.outgoing == true) listState.scrollToItem(0)
    }
    var selected by remember { mutableStateOf<Msg?>(null) }
    var editing by remember { mutableStateOf<Msg?>(null) }
    var replyTo by remember { mutableStateOf<Msg?>(null) }
    val screenHaptic = LocalHapticFeedback.current
    var forwarding by remember { mutableStateOf<Msg?>(null) }
    val toastContext = LocalContext.current
    val withWifiPermission = rememberNearbyWifiPermission()
    val fileScope = rememberCoroutineScope()
    val fileInfo by repo.fileInfo.collectAsState()
    val sendPicked = rememberFileSender(repo, chatId)
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) sendPicked(uri)
    }
    var confirmRemove by remember { mutableStateOf(false) }
    var showMembers by remember { mutableStateOf(false) }
    val mutedSet by repo.muted.collectAsState()
    val typingNow by repo.typing.collectAsState()
    val fileProgress by repo.fileProgress.collectAsState()
    val bytes = text.toByteArray(Charsets.UTF_8).size

    LaunchedEffect(group == null) { if (group == null) onBack() }
    val inForeground by repo.foreground.collectAsState()
    LaunchedEffect(chatId, messages.size, inForeground) { repo.markRead(chatId) }

    Column(Modifier.fillMaxSize()) {
        val sel = selected
        if (sel != null) {
            BackHandler { selected = null }
            MessageActionBar(
                repo, chatId, sel,
                onClose = { selected = null },
                onReply = {
                    replyTo = it
                    if (editing != null) field = TextFieldValue("") // leaving edit mode: do not keep the old text in the box
                    editing = null
                },
                onForward = { forwarding = it },
                onEdit = {
                    editing = it
                    replyTo = null
                    field = TextFieldValue(it.text, TextRange(it.text.length)) // cursor at the end
                },
            )
        } else {
        Row(Modifier.fillMaxWidth().padding(end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBack) { Text("←", fontSize = 22.sp) }
            Column(Modifier.weight(1f)) {
                Text(
                    group?.name.orEmpty(),
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val knownNow by repo.knownNames.collectAsState() // redraw names when members share them
                val people = group?.members.orEmpty().joinToString { m ->
                    contacts.firstOrNull { it.idHex == m.idHex }?.name ?: knownNow[m.idHex] ?: repo.nameOf(m.idHex)
                }
                val typerNames = typingNow[chatId].orEmpty().keys.map { repo.nameOf(it).substringBefore(' ') }
                val typingText = when (typerNames.size) {
                    0 -> null
                    1 -> typerNames[0] + " is typing…"
                    2 -> typerNames[0] + " and " + typerNames[1] + " are typing…"
                    else -> typerNames.size.toString() + " people are typing…"
                }
                Text(
                    typingText ?: ((if (group != null && repo.isAdmin(group)) "You (admin), " else "You, ") + people),
                    fontSize = 11.sp,
                    color = if (typingText != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            var showOptions by remember { mutableStateOf(false) }
            if (showOptions) ChatOptionsDialog(repo, chatId, group?.name ?: "Group") { showOptions = false }
            ChatMenu(
                muted = mutedSet.contains(chatId),
                onMute = {
                    buzz(screenHaptic)
                    repo.toggleMute(chatId)
                },
                items = listOf(
                    "Favorite and lists" to { showOptions = true },
                    "Members" to { showMembers = true },
                    (if (group != null && repo.isAdmin(group)) "Delete group" else "Leave group") to { confirmRemove = true },
                ),
            )
        }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outline)
        val days = remember(messages) { dayStarts(messages.map { it.id to it.ts }) }
        Box(Modifier.weight(1f).fillMaxWidth()) {
        LazyColumn(
            Modifier.fillMaxSize().pointerInput(selected != null) {
                if (selected != null) detectTapGestures(onTap = { selected = null })
            },
            state = listState,
            reverseLayout = true,
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            items(messages.asReversed(), key = { it.id }) { raw ->
                Column(Modifier.fillMaxWidth()) {
                if (raw.id in days) DayLine(dayLabel(raw.ts))
                knownAll.size // names that arrive later redraw the notes and sender names
                val it = if (raw.system) raw.copy(text = repo.resolveMentions(raw.text)) else raw
                Bubble(
                    it,
                    senderName = repo.nameOf(it.senderId),
                    onLongPress = { m -> selected = m },
                    selected = selected?.id == it.id,
                    selecting = selected != null,
                    onTap = { selected = null },
                    myReaction = it.reactions[repo.myId],
                    onReact = { e ->
                        repo.react(chatId, it.id, e)
                        selected = null
                    },
                    quoteName = it.qa?.let { a -> if (a == repo.myId) "You" else repo.nameOf(a) },
                    onSwipeReply = { m ->
                        replyTo = m
                        if (editing != null) field = TextFieldValue("")
                        editing = null
                    },
                    progress = it.fid?.let { f -> fileProgress[f] },
                    thumbPath = it.fid?.let { f -> repo.thumbFile(f).absolutePath },
                    detail = it.fid?.let { f -> fileInfo[f] },
                    onFile = { m, action ->
                        val fid = m.fid
                        if (fid != null) {
                            when (action) {
                                "accept" -> withWifiPermission {
                                    repo.answerFile(fid, true)?.let { e -> Toast.makeText(toastContext, e, Toast.LENGTH_LONG).show() }
                                }
                                "decline" -> repo.answerFile(fid, false)
                                "cancel" -> repo.cancelFile(fid)
                                "open" -> openReceivedFile(toastContext, m)
                                "save" -> saveCopyToPhone(toastContext, m)
                            }
                        }
                    },
                )
                }
            }
        }
            FloatingDay(listState, messages, days, Modifier.align(Alignment.TopCenter))
        }
        if (bytes > 120) {
            Text(
                "$bytes / ${Repository.MAX_TEXT_BYTES}",
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.align(Alignment.End).padding(end = 20.dp),
            )
        }
        editing?.let { e -> ComposerBanner("Edit message", e.text) { editing = null; field = TextFieldValue("") } }
        if (editing == null) {
            replyTo?.let { r ->
                val q = repo.quoteFor(r)
                ComposerBanner("Replying to " + (if (r.outgoing) "You" else repo.nameOf(q.authorHex)), q.text) { replyTo = null }
            }
        }
        if (editing == null) PasteFileBar { m -> withWifiPermission { repo.forwardFile(chatId, m)?.let { Toast.makeText(toastContext, it, Toast.LENGTH_SHORT).show() }; forgetCopiedFile() } }
        MessageBar(
            value = field,
            onValueChange = { v ->
                val it = v.text
                if (it.toByteArray(Charsets.UTF_8).size <= Repository.MAX_TEXT_BYTES) field = v
                if (it.isNotEmpty() && editing == null) repo.typing(chatId)
            },
            placeholder = "Message the group",
            colors = fieldColors(),
            editing = editing != null,
            onAttach = if (editing != null) null else { mime -> withWifiPermission { picker.launch(mime) } },
            onSend = {
                val target = editing
                if (target != null) {
                    repo.editMessage(chatId, target.id, text)?.let { Toast.makeText(toastContext, it, Toast.LENGTH_SHORT).show() }
                    editing = null
                } else {
                    repo.sendGroupMessage(chatId, text, quote = replyTo?.let { repo.quoteFor(it) })
                    replyTo = null
                }
                field = TextFieldValue("")
                },
        )
    }

    if (showMembers && group != null) MembersDialog(repo, group, onDismiss = { showMembers = false })

    // Group files run quietly in the background: progress is shown in the message, no popup.

    forwarding?.let { m -> ForwardDialog(repo, m, onDismiss = { forwarding = null }) }

    if (confirmRemove) {
        AppDialog(
            onDismissRequest = { confirmRemove = false },
            title = { Text((if (group != null && repo.isAdmin(group)) "Delete " else "Leave ") + group?.name.orEmpty() + "?") },
            text = { Text(if (group != null && repo.isAdmin(group)) "You are the admin: the group ends for everyone." else "You leave the group and its messages are deleted from this phone.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmRemove = false
                    repo.leaveGroup(chatId)
                }) { Text(if (group != null && repo.isAdmin(group)) "Delete" else "Leave") }
            },
            dismissButton = { TextButton(onClick = { confirmRemove = false }) { Text("Cancel") } },
        )
    }
}

/** One person in the members list: letter, name, a small note and what can be done. */
@Composable
private fun MemberRow(name: String, note: String?, modifier: Modifier = Modifier, actions: @Composable () -> Unit = {}) {
    Row(modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Initial(name)
        Column(Modifier.weight(1f).padding(start = 12.dp)) {
            Text(name, color = MaterialTheme.colorScheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (note != null) Text(note, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        actions()
    }
}

@Composable
private fun MembersDialog(repo: Repository, group: Group, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val contacts by repo.contacts.collectAsState()
    val known by repo.knownNames.collectAsState() // so names appear as soon as members share them
    val admin = repo.isAdmin(group)
    var adding by remember { mutableStateOf(false) }
    var removeTarget by remember { mutableStateOf<String?>(null) }
    val candidates = contacts.filter { c -> group.members.none { it.idHex == c.idHex } }
    fun toast(error: String?) { if (error != null) Toast.makeText(context, error, Toast.LENGTH_SHORT).show() }

    AppDialog(
        onDismissRequest = onDismiss,
        title = {
            Column {
                Text(if (adding) "Add to ${group.name}" else "Members")
                if (!adding) {
                    Text(
                        "${group.members.size + 1} people in ${group.name}",
                        fontSize = 13.sp, fontWeight = FontWeight.Normal,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        },
        text = {
            Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                if (adding) {
                    if (candidates.isEmpty()) Text("All your contacts are already in this group.")
                    candidates.forEach { c ->
                        MemberRow(c.name, null, Modifier.clickable {
                            toast(repo.addGroupMember(group.chatId, c.idHex))
                            adding = false
                        })
                    }
                } else {
                    if (admin && group.members.size < Group.MAX_OTHERS) {
                        Row(
                            Modifier.fillMaxWidth().clickable { adding = true }.padding(vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(
                                Modifier.size(40.dp).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceVariant),
                                contentAlignment = Alignment.Center,
                            ) { Text("+", fontSize = 22.sp, color = MaterialTheme.colorScheme.primary) }
                            Text("Add member", color = MaterialTheme.colorScheme.onSurface, modifier = Modifier.padding(start = 12.dp))
                        }
                    }
                    MemberRow("You", if (admin) "Admin" else null)
                    group.members.forEach { m ->
                        val saved = contacts.any { it.idHex == m.idHex }
                        val note = if (m.idHex == group.adminId) "Admin" else if (!saved) "Not saved" else null
                        MemberRow(known[m.idHex] ?: repo.nameOf(m.idHex), note) {
                            if (!saved) {
                                TextButton(onClick = { toast(repo.addMemberAsContact(m.idHex) ?: "Added to your contacts") }) {
                                    Text("Save", fontSize = 14.sp)
                                }
                            }
                            if (admin) {
                                TextButton(onClick = { removeTarget = m.idHex }) {
                                    Text("Remove", fontSize = 14.sp, color = MaterialTheme.colorScheme.error)
                                }
                            }
                        }
                    }
                    if (!admin) {
                        Text(
                            "Only the admin can add or remove people.",
                            fontSize = 13.sp,
                            modifier = Modifier.padding(top = 8.dp),
                        )
                    }
                }
            }
        },
        confirmButton = {
            if (adding) {
                TextButton(onClick = { adding = false }) { Text("Back") }
            } else {
                TextButton(onClick = onDismiss) { Text("Close") }
            }
        },
    )

    removeTarget?.let { id ->
        AppDialog(
            onDismissRequest = { removeTarget = null },
            title = { Text("Remove ${repo.nameOf(id)}?") },
            text = { Text("They are taken out of the group and can no longer read new messages.") },
            confirmButton = {
                TextButton(onClick = {
                    removeTarget = null
                    toast(repo.removeGroupMember(group.chatId, id))
                }) { Text("Remove", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { removeTarget = null }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun NewGroupDialog(repo: Repository, onDismiss: () -> Unit, onCreated: (String) -> Unit) {
    val context = LocalContext.current
    val contacts by repo.contacts.collectAsState()
    var name by remember { mutableStateOf("") }
    var selected by remember { mutableStateOf(setOf<String>()) }
    AppDialog(
        onDismissRequest = onDismiss,
        title = { Text("New group") },
        text = {
            Column {
                TextField(
                    value = name,
                    onValueChange = { if (it.length <= 16) name = it },
                    placeholder = { Text("Group name") },
                    singleLine = true,
                    colors = fieldColors(),
                    shape = RoundedCornerShape(12.dp),
                )
                Spacer(Modifier.height(12.dp))
                Text(
                    "Pick ${Group.MIN_OTHERS} to ${Group.MAX_OTHERS} of your contacts. Each one must also have you as a contact.",
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Column(Modifier.heightIn(max = 260.dp).verticalScroll(rememberScrollState())) {
                    if (contacts.size < Group.MIN_OTHERS) {
                        Text("Add at least ${Group.MIN_OTHERS} contacts first.", modifier = Modifier.padding(top = 8.dp))
                    }
                    contacts.forEach { c ->
                        Row(
                            Modifier.fillMaxWidth().clickable {
                                selected = if (c.idHex in selected) selected - c.idHex else selected + c.idHex
                            },
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(checked = c.idHex in selected, onCheckedChange = null)
                            Spacer(Modifier.size(8.dp))
                            Text(c.name, modifier = Modifier.padding(vertical = 10.dp))
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val error = repo.createGroup(name, selected.toList())
                    if (error != null) {
                        Toast.makeText(context, error, Toast.LENGTH_SHORT).show()
                    } else {
                        onCreated(repo.groups.value.last().chatId)
                    }
                },
                enabled = name.isNotBlank() && selected.size in Group.MIN_OTHERS..Group.MAX_OTHERS,
            ) { Text("Create") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun RestoreDialog(repo: Repository, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var code by remember { mutableStateOf("") }
    var fileText by remember { mutableStateOf("") } // from a chosen file; may be large
    var pass by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    AppDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text("Restore from backup") },
        text = {
            Column {
                Text(
                    "Choose your backup file or paste your backup code, and enter the passphrase. OFFGRID closes afterwards: open it again.",
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(12.dp))
                PickBackupFile(fileText.isNotEmpty()) { fileText = it }
                TextField(
                    value = code, onValueChange = { code = it },
                    placeholder = { Text("offgrid-backup:1:…") },
                    singleLine = true, colors = fieldColors(), shape = RoundedCornerShape(12.dp),
                )
                Spacer(Modifier.height(8.dp))
                TextField(
                    value = pass, onValueChange = { pass = it },
                    placeholder = { Text("Passphrase") },
                    singleLine = true, visualTransformation = PasswordVisualTransformation(),
                    colors = fieldColors(), shape = RoundedCornerShape(12.dp),
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = !busy && (code.isNotBlank() || fileText.isNotBlank()) && pass.isNotEmpty(),
                onClick = {
                    busy = true
                    scope.launch {
                        val error = withContext(Dispatchers.Default) { repo.restoreBackup(pass, fileText.ifBlank { code }) }
                        if (error != null) {
                            busy = false
                            Toast.makeText(context, error, Toast.LENGTH_LONG).show()
                        } else {
                            Toast.makeText(context, "Restored. Open OFFGRID again.", Toast.LENGTH_LONG).show()
                            delay(1500)
                            exitProcess(0)
                        }
                    }
                },
            ) { Text(if (busy) "Working…" else "Restore") }
        },
        dismissButton = { TextButton(onClick = onDismiss, enabled = !busy) { Text("Cancel") } },
    )
}

/**
 * Shown while a file is waiting for the other phone or moving: a radar sweep, who it is with, and the percentage.
 * The transfer itself runs in the background; closing this with Cancel stops it.
 */
@Composable
private fun RadarDialog(
    name: String,
    sending: Boolean,
    state: String?,
    progress: Int?,
    onCancel: () -> Unit,
    group: Boolean = false,
    detail: String? = null,
    link: Int? = null,
    onHide: (() -> Unit)? = null,
) {
    val transition = rememberInfiniteTransition(label = "radar")
    val sweep by transition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(2200, easing = LinearEasing), RepeatMode.Restart),
        label = "sweep",
    )
    val pulse by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(1800, easing = LinearEasing), RepeatMode.Restart),
        label = "pulse",
    )
    val color = MaterialTheme.colorScheme.primary
    val moving = (progress != null || (group && state == FileState.SENDING)) && state != FileState.WAITING
    Dialog(onDismissRequest = { onHide?.invoke() }) {
        Column(
            Modifier.clip(RoundedCornerShape(24.dp)).background(MaterialTheme.colorScheme.surface).padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Canvas(Modifier.size(200.dp)) {
                val c = Offset(size.width / 2, size.height / 2)
                val r = size.minDimension / 2
                for (i in 1..3) {
                    drawCircle(color.copy(alpha = 0.18f), radius = r * i / 3, center = c, style = Stroke(width = 2f))
                }
                drawCircle(color.copy(alpha = 0.25f * (1f - pulse)), radius = r * pulse, center = c)
                val a = Math.toRadians(sweep.toDouble())
                drawLine(
                    color.copy(alpha = 0.8f),
                    c,
                    Offset(c.x + (r * Math.cos(a)).toFloat(), c.y + (r * Math.sin(a)).toFloat()),
                    strokeWidth = 4f,
                    cap = StrokeCap.Round,
                )
                drawCircle(color, radius = 14f, center = c)
            }
            Spacer(Modifier.height(16.dp))
            Text(
                when {
                    moving && sending -> if (group) "Sending to $name" else "Sending to $name"
                    moving -> "Receiving from $name"
                    state == FileState.WAITING -> if (group) "Waiting for members of $name…" else "Looking for $name…"
                    else -> "Connecting to $name…"
                },
                fontSize = 17.sp,
                fontWeight = FontWeight.Medium,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                if (detail != null) detail else if (moving) "$progress%" else "Keep both phones close. Hide this and keep chatting: it carries on in the background.",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 13.sp,
            )
            if (link != null) {
                Text(
                    when (link) {
                        2 -> "Connected over Wi-Fi (fast)"
                        1 -> "Connected over Bluetooth (slower)"
                        else -> "Connected over Bluetooth LE (slowest)"
                    },
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 12.sp,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
            Spacer(Modifier.height(12.dp))
            Row {
                if (onHide != null) TextButton(onClick = onHide) { Text("Hide") }
                TextButton(onClick = onCancel) { Text("Cancel") }
            }
        }
    }
}

/** Top-right of a chat: a mute toggle and a menu of the chat's other actions. */
/**
 * Asks for a list name and, under it, which chats to put in the list ([choices] are chat id to name; empty hides the part).
 * [onCreate] returns an error text, or null when the list was made.
 */
@Composable
private fun NewListDialog(choices: List<Pair<String, String>> = emptyList(), onCreate: (String, Set<String>) -> String?, onDismiss: () -> Unit) {
    var name by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var picked by remember { mutableStateOf(setOf<String>()) }
    AppDialog(
        onDismissRequest = onDismiss,
        title = { Text("New list") },
        text = {
            Column {
                TextField(
                    value = name,
                    onValueChange = { if (it.length <= 20) name = it; error = null },
                    placeholder = { Text("For example Family") },
                    singleLine = true,
                    colors = fieldColors(),
                    shape = RoundedCornerShape(12.dp),
                )
                error?.let { Text(it, color = MaterialTheme.colorScheme.error, fontSize = 13.sp, modifier = Modifier.padding(top = 6.dp)) }
                if (choices.isNotEmpty()) {
                    Text(
                        if (picked.isEmpty()) "Add contacts" else "Add contacts · ${picked.size} chosen",
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 12.dp, bottom = 2.dp),
                    )
                    Column(Modifier.heightIn(max = 260.dp).verticalScroll(rememberScrollState())) {
                        choices.forEach { (id, label) ->
                            val on = id in picked
                            Row(
                                Modifier.fillMaxWidth().clickable { picked = if (on) picked - id else picked + id },
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Checkbox(checked = on, onCheckedChange = { picked = if (on) picked - id else picked + id })
                                Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val result = onCreate(name, picked)
                if (result == null) onDismiss() else error = result
            }) { Text("Create") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** Favourite, mute and lists for one chat. */
@Composable
private fun ChatOptionsDialog(repo: Repository, chatId: String, title: String, onDismiss: () -> Unit) {
    val favorites by repo.favorites.collectAsState()
    val lists by repo.lists.collectAsState()
    val muted by repo.muted.collectAsState()
    val pinnedChats by repo.pinned.collectAsState()
    val pinContext = LocalContext.current
    val pinHaptic = LocalHapticFeedback.current
    var newList by remember { mutableStateOf(false) }
    AppDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                @Composable
                fun option(label: String, on: Boolean, change: () -> Unit) {
                    Row(Modifier.fillMaxWidth().clickable(onClick = change), verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = on, onCheckedChange = { change() })
                        Text(label)
                    }
                }
                option("Pin to top", chatId in pinnedChats) {
                    repo.togglePin(chatId)?.let { Toast.makeText(pinContext, it, Toast.LENGTH_SHORT).show() }
                }
                option("Favorite", chatId in favorites) { repo.toggleFavorite(chatId) }
                option("Mute notifications", chatId in muted) {
                    buzz(pinHaptic)
                    repo.toggleMute(chatId)
                }
                if (lists.isNotEmpty()) {
                    Text("Lists", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 10.dp))
                    lists.forEach { l -> option(l.name, chatId in l.ids) { repo.toggleInList(l.name, chatId) } }
                }
                TextButton(onClick = { newList = true }) { Text("+ New list") }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Done") } },
    )
    if (newList) {
        NewListDialog(
            onCreate = { n, _ -> repo.createList(n) ?: run { repo.toggleInList(n.filter { !it.isISOControl() }.trim(), chatId); null } },
            onDismiss = { newList = false },
        )
    }
}

@Composable
private fun ChatMenu(muted: Boolean, onMute: () -> Unit, items: List<Pair<String, () -> Unit>>) {
    var open by remember { mutableStateOf(false) }
    Box {
        TextButton(onClick = { open = true }) {
            Text(if (muted) "Muted  ⋮" else "⋮", fontSize = 16.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        // a lighter, rounded card, so the menu does not melt into the chat behind it
        val scheme = MaterialTheme.colorScheme
        val card = scheme.surfaceContainerHighest
        MaterialTheme(
            colorScheme = scheme.copy(surface = card, surfaceTint = card, surfaceContainer = card),
            shapes = MaterialTheme.shapes.copy(extraSmall = RoundedCornerShape(18.dp)),
        ) {
            DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                DropdownMenuItem(text = { Text(if (muted) "Unmute notifications" else "Mute notifications") }, onClick = {
                    open = false
                    onMute()
                })
                items.forEach { (label, action) ->
                    DropdownMenuItem(text = { Text(label) }, onClick = {
                        open = false
                        action()
                    })
                }
            }
        }
    }
}

/** Full-screen view of a picture at its real shape (never stretched), with Download or Save and Open. */
@Composable
private fun FullPreview(
    msg: Msg,
    thumb: androidx.compose.ui.graphics.ImageBitmap?,
    outgoing: Boolean,
    onDismiss: () -> Unit,
    onFile: ((Msg, String) -> Unit)?,
) {
    // the real picture when the file is on this phone, else the small preview we have
    val full by produceState(thumb, msg.fpath) {
        value = withContext(Dispatchers.IO) {
            val f = msg.fpath?.let { File(it) }?.takeIf { it.exists() } ?: return@withContext thumb
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(f.absolutePath, bounds)
            if (bounds.outWidth <= 0) return@withContext thumb
            var sample = 1
            while (bounds.outWidth / sample > 2400 || bounds.outHeight / sample > 2400) sample *= 2
            BitmapFactory.decodeFile(f.absolutePath, BitmapFactory.Options().apply { inSampleSize = sample })?.asImageBitmap() ?: thumb
        }
    }
    val here = msg.fpath != null && (outgoing || msg.fstate == FileState.DONE)
    androidx.compose.ui.window.Dialog(
        onDismissRequest = onDismiss,
        properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).clickable(onClick = onDismiss)) {
            full?.let { bmp ->
                Image(
                    bitmap = bmp,
                    contentDescription = msg.fname,
                    contentScale = ContentScale.Fit, // keeps the real shape, no stretching
                    modifier = Modifier.fillMaxSize().padding(vertical = 72.dp),
                )
            }
            TextButton(onClick = onDismiss, modifier = Modifier.align(Alignment.TopStart).padding(8.dp)) { Text("✕", fontSize = 22.sp) }
            Row(Modifier.align(Alignment.BottomCenter).padding(16.dp)) {
                if (here) {
                    IconButton(onClick = { onFile?.invoke(msg, "save") }) { GlyphIcon(Glyph.DOWNLOAD, MaterialTheme.colorScheme.onSurface) }
                    TextButton(onClick = { onFile?.invoke(msg, "open") }) { Text("Open") }
                } else if (!outgoing && onFile != null) {
                    IconButton(onClick = {
                        onFile(msg, "accept")
                        onDismiss()
                    }) { GlyphIcon(Glyph.DOWNLOAD, MaterialTheme.colorScheme.onSurface) }
                }
            }
        }
    }
}

/** Copies a file that is on this phone to the Downloads folder (OFFGRID subfolder). */
private fun saveCopyToPhone(context: android.content.Context, msg: Msg) {
    val file = msg.fpath?.let { File(it) }?.takeIf { it.exists() }
    if (file == null) {
        Toast.makeText(context, "The file is not on this phone.", Toast.LENGTH_SHORT).show()
        return
    }
    val name = msg.fname ?: file.name
    val ok = try {
        val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(file.extension.lowercase()) ?: "application/octet-stream"
        if (android.os.Build.VERSION.SDK_INT >= 29) {
            val values = android.content.ContentValues().apply {
                put(android.provider.MediaStore.Downloads.DISPLAY_NAME, name)
                put(android.provider.MediaStore.Downloads.MIME_TYPE, mime)
                put(android.provider.MediaStore.Downloads.RELATIVE_PATH, android.os.Environment.DIRECTORY_DOWNLOADS + "/OFFGRID")
            }
            val uri = context.contentResolver.insert(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            if (uri == null) {
                false
            } else {
                context.contentResolver.openOutputStream(uri)?.use { out -> file.inputStream().use { it.copyTo(out) } }
                true
            }
        } else {
            val dir = File(context.getExternalFilesDir(null), "Download").apply { mkdirs() }
            file.copyTo(File(dir, name), overwrite = true)
            true
        }
    } catch (_: Exception) {
        false
    }
    Toast.makeText(context, if (ok) "Saved to Downloads/OFFGRID" else "Could not save the file.", Toast.LENGTH_SHORT).show()
}

private fun formatSize(bytes: Long): String = when {
    bytes >= 1024L * 1024 * 1024 -> String.format("%.2f GB", bytes / 1024.0 / 1024.0 / 1024.0)
    bytes >= 1024 * 1024 -> String.format("%.1f MB", bytes / 1024.0 / 1024.0)
    bytes >= 1024 -> (bytes / 1024).toString() + " KB"
    else -> "$bytes B"
}

private fun openReceivedFile(context: android.content.Context, msg: Msg) {
    val path = msg.fpath ?: return
    val file = File(path)
    if (!file.exists()) {
        Toast.makeText(context, "The file is no longer on this phone.", Toast.LENGTH_SHORT).show()
        return
    }
    val uri = FileProvider.getUriForFile(context, context.packageName + ".files", file)
    val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(file.extension.lowercase()) ?: "*/*"
    if (mime.startsWith("video/")) {
        context.startActivity(Intent(context, VideoPlayerActivity::class.java).putExtra(VideoPlayerActivity.EXTRA_PATH, path))
        return
    }
    val view = Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    try {
        context.startActivity(Intent.createChooser(view, "Open with"))
    } catch (_: Exception) {
        Toast.makeText(context, "No app on this phone can open this file.", Toast.LENGTH_SHORT).show()
    }
}

/**
 * Everything file transfer needs, checked just before it starts: the runtime permissions for this Android version,
 * then Wi-Fi, Bluetooth and (on older Android) Location switched on. Runs the action once all is ready; otherwise asks
 * and, for switches, offers a button that opens the right settings page.
 */
@Composable
private fun rememberNearbyWifiPermission(): (() -> Unit) -> Unit {
    val context = LocalContext.current
    var pending by remember { mutableStateOf<(() -> Unit)?>(null) }
    var switchesOff by remember { mutableStateOf<List<String>>(emptyList()) }

    fun missingPermissions(): List<String> {
        val needed = ArrayList<String>()
        needed += Manifest.permission.ACCESS_FINE_LOCATION
        if (Build.VERSION.SDK_INT >= 31) {
            needed += Manifest.permission.BLUETOOTH_SCAN
            needed += Manifest.permission.BLUETOOTH_ADVERTISE
            needed += Manifest.permission.BLUETOOTH_CONNECT
        }
        if (Build.VERSION.SDK_INT >= 33) needed += Manifest.permission.NEARBY_WIFI_DEVICES
        return needed.filter { ContextCompat.checkSelfPermission(context, it) != PackageManager.PERMISSION_GRANTED }
    }

    fun offSwitches(): List<String> {
        val off = ArrayList<String>()
        val wifi = context.applicationContext.getSystemService(android.content.Context.WIFI_SERVICE) as? android.net.wifi.WifiManager
        if (wifi != null && !wifi.isWifiEnabled) off += "Wi-Fi"
        val bt = (context.getSystemService(android.content.Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
        if (bt != null && !bt.isEnabled) off += "Bluetooth"
        if (Build.VERSION.SDK_INT < 33) {
            val loc = context.getSystemService(android.content.Context.LOCATION_SERVICE) as? android.location.LocationManager
            if (loc != null && !androidx.core.location.LocationManagerCompat.isLocationEnabled(loc)) off += "Location"
        }
        return off
    }

    fun proceed() {
        val off = offSwitches()
        if (off.isEmpty()) {
            val action = pending
            pending = null
            action?.invoke()
        } else {
            switchesOff = off
        }
    }

    // Coming back from the settings page: if the switches are on now, close the dialog and carry on.
    val lifecycleOwner = androidx.compose.ui.platform.LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME && switchesOff.isNotEmpty()) {
                if (offSwitches().isEmpty()) {
                    switchesOff = emptyList()
                    val action = pending
                    pending = null
                    action?.invoke()
                } else {
                    switchesOff = offSwitches()
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (missingPermissions().isEmpty()) {
            proceed()
        } else {
            pending = null
            Toast.makeText(context, "Allow the nearby permissions to send or receive files.", Toast.LENGTH_LONG).show()
        }
    }

    if (switchesOff.isNotEmpty()) {
        AppDialog(
            onDismissRequest = {
                switchesOff = emptyList()
                pending = null
            },
            title = { Text("Turn on " + switchesOff.joinToString(" and ")) },
            text = { Text("File transfer needs these on. Turn them on, then try again. Wi-Fi does not need to be connected to a network.") },
            confirmButton = {
                Column(horizontalAlignment = Alignment.End) {
                    switchesOff.forEach { item ->
                        TextButton(onClick = {
                            val action = when (item) {
                                "Wi-Fi" -> android.provider.Settings.ACTION_WIFI_SETTINGS
                                "Bluetooth" -> android.provider.Settings.ACTION_BLUETOOTH_SETTINGS
                                else -> android.provider.Settings.ACTION_LOCATION_SOURCE_SETTINGS
                            }
                            context.startActivity(Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        }) { Text("Open $item settings") }
                    }
                }
            },
            dismissButton = {
                TextButton(onClick = {
                    switchesOff = emptyList()
                    pending = null
                }) { Text("Close") }
            },
        )
    }

    return { action ->
        pending = action
        val missing = missingPermissions()
        if (missing.isEmpty()) proceed() else launcher.launch(missing.toTypedArray())
    }
}

internal val reactionChoices = listOf("👍", "❤️", "😂", "😮", "😢", "🙏")
private val seenBlue = Color(0xFF34B7F1)

/** A small chip in the middle that says which day the messages below are from. */
@Composable
private fun DayLine(label: String, modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth().padding(vertical = 6.dp), contentAlignment = Alignment.Center) {
        Text(
            label, fontSize = 12.sp, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.clip(RoundedCornerShape(10.dp)).background(MaterialTheme.colorScheme.surfaceVariant)
                .padding(horizontal = 12.dp, vertical = 5.dp),
        )
    }
}

/** While scrolling, the day of the topmost message stays visible at the top. */
@Composable
private fun FloatingDay(state: LazyListState, messages: List<Msg>, days: Set<String>, modifier: Modifier) {
    if (!state.isScrollInProgress) return
    // the list is drawn from the bottom, so the last visible item is the one on top
    val index = state.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: return
    val top = messages.getOrNull(messages.size - 1 - index) ?: return
    // while a day's own line is at the top, a second date over it would only smudge it
    val near = with(LocalDensity.current) { 44.dp.toPx() }
    val info = state.layoutInfo
    val covered = info.visibleItemsInfo.any { item ->
        val id = messages.getOrNull(messages.size - 1 - item.index)?.id
        id != null && id in days && kotlin.math.abs(info.viewportEndOffset - (item.offset + item.size)) < near
    }
    if (covered) return
    DayLine(dayLabel(top.ts), modifier)
}

@Composable
private fun Bubble(
    msg: Msg,
    senderName: String? = null,
    onLongPress: ((Msg) -> Unit)? = null,
    onFile: ((Msg, String) -> Unit)? = null,
    progress: Int? = null,
    thumbPath: String? = null,
    selected: Boolean = false,
    selecting: Boolean = false,
    onTap: (() -> Unit)? = null,
    onReact: ((String) -> Unit)? = null,
    myReaction: String? = null,
    quoteName: String? = null,
    onSwipeReply: ((Msg) -> Unit)? = null,
    detail: String? = null,
) {
    if (msg.system) {
        Text(
            msg.text,
            fontSize = 12.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp, horizontal = 24.dp),
        )
        return
    }
    val outgoing = msg.outgoing
    val haptic = LocalHapticFeedback.current
    var dx by remember(msg.id) { mutableStateOf(0f) }
    val threshold = with(LocalDensity.current) { 56.dp.toPx() }
    val band = MaterialTheme.colorScheme.primary.copy(alpha = 0.18f)
    Column(
        Modifier.fillMaxWidth()
            .drawBehind {
                // the selected message gets a light band across the whole screen width, like WhatsApp
                if (selected) {
                    val pad = 16.dp.toPx()
                    drawRect(band, topLeft = Offset(-pad, 0f), size = androidx.compose.ui.geometry.Size(size.width + 2 * pad, size.height))
                }
            }
            .offset { IntOffset(dx.toInt(), 0) }
            .then(
                if (onSwipeReply != null && !msg.deleted) {
                    Modifier.pointerInput(msg.id) {
                        detectHorizontalDragGestures(
                            onDragEnd = {
                                if (dx > threshold) {
                                    buzz(haptic)
                                    onSwipeReply(msg)
                                }
                                dx = 0f
                            },
                            onDragCancel = { dx = 0f },
                        ) { _, amount -> dx = (dx + amount).coerceIn(0f, threshold * 1.6f) }
                    }
                } else {
                    Modifier
                },
            ),
        horizontalAlignment = if (outgoing) Alignment.End else Alignment.Start,
    ) {
        if (senderName != null && !outgoing) {
            Text(
                senderName,
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp),
            )
        }
        if (selected && onReact != null && !msg.deleted) {
            // floats above the message instead of pushing the chat around, and stays out of the highlighted band
            val lift = with(LocalDensity.current) { 46.dp.roundToPx() }
            androidx.compose.ui.window.Popup(
                alignment = if (outgoing) Alignment.TopEnd else Alignment.TopStart,
                offset = IntOffset(0, -lift),
            ) { ReactionStrip(myReaction, onReact) }
        }
        // time and ticks sit inside the bubble, bottom right
        @Composable
        fun MetaRow(color: Color, seenColor: Color) {
            // like WhatsApp: time first, then the ticks, both small and at the bottom
            Row(verticalAlignment = Alignment.Bottom) {
                Text((if (msg.edited && !msg.deleted) "edited " else "") + formatTime(msg.ts), fontSize = 11.sp, color = color)
                if (outgoing && !msg.deleted && msg.fid == null) {
                    Text(" " + (if (msg.delivered || msg.seen) "✓✓" else "✓"), fontSize = 11.sp, color = if (msg.seen) seenColor else color)
                    // one-to-one only: say so when a message has not reached the other phone yet
                    if (!msg.delivered && !msg.seen && msg.gmid == null) {
                        val age = System.currentTimeMillis() - msg.ts
                        if (age > 3L * 24 * 60 * 60 * 1000) Text(" · not delivered", fontSize = 11.sp, color = color)
                        else if (age > 2 * 60 * 1000) Text(" · waiting", fontSize = 11.sp, color = color)
                    }
                }
            }
        }
        val onBubble = (if (outgoing) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant).copy(alpha = 0.75f)
        val seenOnBubble = if (outgoing) Color(0xFF9BE7FF) else seenBlue
        // a picture has no coloured bubble around it, like WhatsApp
        val preview by produceState<androidx.compose.ui.graphics.ImageBitmap?>(null, msg.fid, thumbPath, msg.fstate) {
            value = withContext(Dispatchers.IO) {
                thumbPath?.let { p -> File(p).takeIf { it.exists() }?.let { f -> BitmapFactory.decodeFile(f.absolutePath)?.asImageBitmap() } }
            }
        }
        val bare = !msg.deleted && msg.fid != null && preview != null
        var bigPreview by remember(msg.id) { mutableStateOf(false) }
        var askCancel by remember(msg.id) { mutableStateOf(false) }
        val moving = !msg.deleted && msg.fid != null && onFile != null &&
            (msg.fstate == FileState.WAITING || msg.fstate == FileState.SENDING || msg.fstate == FileState.RECEIVING)
        Box(
            Modifier
                .widthIn(max = 280.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(
                    if (bare) Color.Transparent
                    else if (msg.deleted) MaterialTheme.colorScheme.surfaceVariant
                    else if (outgoing) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
                )
                .pointerInput(msg.id, selecting) { detectTapGestures(onLongPress = {
                    buzz(haptic)
                    onLongPress?.invoke(msg)
                }, onTap = { if (selecting) onTap?.invoke() }) }
                .padding(horizontal = if (bare) 0.dp else 12.dp, vertical = if (bare) 0.dp else 8.dp),
        ) {
            if (msg.deleted) {
                Column(horizontalAlignment = Alignment.End) {
                    Text(
                        "This message was deleted",
                        fontStyle = androidx.compose.ui.text.font.FontStyle.Italic,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    MetaRow(MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f), seenBlue)
                }
            } else if (msg.fid != null) {
                Column {
                    preview?.let { bmp ->
                        Box {
                            Image(
                                bitmap = bmp,
                                contentDescription = msg.fname,
                                contentScale = ContentScale.Fit,
                                modifier = Modifier
                                    .widthIn(max = 280.dp)
                                    .heightIn(max = 320.dp)
                                    .clip(RoundedCornerShape(14.dp))
                                    .pointerInput(msg.id, msg.fstate, selecting) {
                                        detectTapGestures(
                                            onLongPress = {
                    buzz(haptic)
                    onLongPress?.invoke(msg)
                },
                                            onTap = {
                                                // a file that is here opens in a viewer app; otherwise show the preview bigger
                                                if (selecting) onTap?.invoke()
                                                else bigPreview = true
                                            },
                                        )
                                    },
                            )
                            Box(
                                Modifier.align(Alignment.BottomEnd).padding(4.dp).clip(RoundedCornerShape(8.dp))
                                    .background(Color.Black.copy(alpha = 0.4f)).padding(horizontal = 4.dp, vertical = 1.dp),
                            ) { MetaRow(Color.White, Color(0xFF9BE7FF)) }
                            if (moving) {
                                TransferButton(
                                    progress = if (msg.fstate == FileState.WAITING) 0 else progress,
                                    modifier = Modifier.align(Alignment.Center),
                                ) { if (selecting) onTap?.invoke() else askCancel = true }
                            }
                        }
                        Spacer(Modifier.height(6.dp))
                    }
                    // with a preview picture, the name only shows once the file is here
                    if (preview == null || msg.fstate == FileState.DONE) {
                        Text(
                            msg.fname ?: msg.text,
                            modifier = if (preview != null) Modifier.padding(start = 6.dp, top = 2.dp) else Modifier,
                            fontSize = if (preview != null) 12.sp else 16.sp,
                            maxLines = 2,
                            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                            color = if (outgoing && preview == null) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
                        )
                    }
                    if (preview == null) Box(Modifier.align(Alignment.End)) { MetaRow(onBubble, seenOnBubble) }
                    if (bigPreview) {
                        FullPreview(
                            msg = msg,
                            thumb = preview,
                            outgoing = outgoing,
                            onDismiss = { bigPreview = false },
                            onFile = onFile,
                        )
                    }
                }
            } else {
                Column {
                    if (msg.qt != null) {
                        val quoteColor = if (outgoing) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.primary
                        Row(
                            Modifier.padding(bottom = 4.dp).clip(RoundedCornerShape(8.dp)).background(Color.Black.copy(alpha = 0.12f))
                                .height(IntrinsicSize.Min),
                        ) {
                            Box(Modifier.width(3.dp).fillMaxHeight().background(quoteColor))
                            Column(Modifier.padding(horizontal = 8.dp, vertical = 4.dp)) {
                                Text(quoteName ?: "", fontSize = 12.sp, fontWeight = FontWeight.Medium, color = quoteColor, maxLines = 1)
                                Text(
                                    msg.qt,
                                    fontSize = 13.sp,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                    color = (if (outgoing) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface).copy(alpha = 0.85f),
                                )
                            }
                        }
                    }
                    if (msg.fwd) {
                        val soft = (if (outgoing) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface).copy(alpha = 0.65f)
                        Row(Modifier.padding(bottom = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                            ForwardedIcon(soft)
                            Text(
                                " Forwarded",
                                fontSize = 12.sp,
                                fontStyle = androidx.compose.ui.text.font.FontStyle.Italic,
                                color = soft,
                            )
                        }
                    }
                    // like WhatsApp: the time sits on the same line as the text, at the bottom right
                    Row(verticalAlignment = Alignment.Bottom) {
                        Text(
                            msg.text,
                            modifier = Modifier.weight(1f, fill = false),
                            color = if (outgoing) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
                        )
                        Spacer(Modifier.width(10.dp))
                        Box(Modifier.offset(y = 2.dp)) { MetaRow(onBubble, seenOnBubble) }
                    }
                }
            }
        }
        if (msg.reactions.isNotEmpty()) {
            Row(Modifier.padding(top = 2.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                msg.reactions.values.groupingBy { it }.eachCount().forEach { (emoji, n) ->
                    Box(
                        Modifier.clip(RoundedCornerShape(10.dp)).background(MaterialTheme.colorScheme.surfaceVariant)
                            .padding(horizontal = 6.dp, vertical = 1.dp),
                    ) { Text(if (n > 1) "$emoji $n" else emoji, fontSize = 13.sp) }
                }
            }
        }
        if (msg.fid != null && !msg.deleted && onFile != null) {
            val label = when (msg.fstate) {
                FileState.OFFER -> "Wants to send you this file"
                FileState.WAITING -> if (detail != null) "Sending · $detail" else "Waiting for them…"
                FileState.SENDING -> if (detail != null) "Sending · $detail" else "Sending" + (progress?.let { " $it%" } ?: "…")
                FileState.RECEIVING -> "Receiving" + (progress?.let { " $it%" } ?: "…")
                FileState.DONE -> if (outgoing) (detail ?: "Sent") else "Received"
                FileState.DECLINED -> if (outgoing) "Declined" else "Not downloaded"
                FileState.CANCELLED -> "Cancelled by the sender"
                else -> if (outgoing) "Cancelled" else "Not downloaded"
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    label + " · " + formatSize(msg.fsize),
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f, fill = false).padding(horizontal = 4.dp, vertical = 2.dp),
                )
                // without a picture there is nothing to put the ✕ on, so it sits beside the line
                if (moving && preview == null) {
                    Box(
                        Modifier.size(28.dp).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceVariant)
                            .clickable { if (selecting) onTap?.invoke() else askCancel = true }
                            .semantics { contentDescription = "Cancel" },
                        contentAlignment = Alignment.Center,
                    ) { Text("✕", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                when (msg.fstate) {
                    FileState.OFFER -> {
                        FilePill("Accept") { onFile(msg, "accept") }
                        FilePill("Decline") { onFile(msg, "decline") }
                    }
                    FileState.WAITING, FileState.SENDING, FileState.RECEIVING, FileState.CANCELLED -> Unit
                    FileState.DONE -> if (!outgoing || msg.fpath != null) {
                        FilePill("Open") { onFile(msg, "open") }
                        FilePill("Save") { onFile(msg, "save") }
                    }
                    else -> if (!outgoing) FilePill("Download") { onFile(msg, "accept") }
                }
            }
            if (askCancel && moving) {
                AppDialog(
                    onDismissRequest = { askCancel = false },
                    title = { Text("Cancel this file?") },
                    text = { Text(if (outgoing) "It will stop for everyone who has not received it yet." else "The part that arrived is removed.") },
                    confirmButton = { TextButton(onClick = { askCancel = false; onFile(msg, "cancel") }) { Text("Cancel file") } },
                    dismissButton = { TextButton(onClick = { askCancel = false }) { Text("Keep") } },
                )
            }
        }
    }
}

/** The round ✕ on a picture or video that is still moving, with its progress as a ring around it. */
@Composable
private fun TransferButton(progress: Int?, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Box(
        modifier.size(56.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.55f))
            .clickable(onClick = onClick)
            .semantics { contentDescription = "Cancel" },
        contentAlignment = Alignment.Center,
    ) {
        val ring = Modifier.size(46.dp)
        val track = Color.White.copy(alpha = 0.3f)
        if (progress == null) {
            CircularProgressIndicator(modifier = ring, color = Color.White, strokeWidth = 3.dp, trackColor = track)
        } else {
            CircularProgressIndicator(
                progress = { progress / 100f },
                modifier = ring,
                color = Color.White,
                strokeWidth = 3.dp,
                trackColor = track,
            )
        }
        Text("✕", color = Color.White, fontSize = 18.sp)
    }
}

/** A small button under a file: Open, Save, Accept and the like. */
@Composable
private fun FilePill(text: String, onClick: () -> Unit) {
    Text(
        text,
        fontSize = 13.sp,
        fontWeight = FontWeight.Medium,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(top = 2.dp).clip(RoundedCornerShape(50))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 7.dp),
    )
}

private val moreEmojis = listOf(
    "😀", "😁", "😅", "🤣", "😊", "😍", "😘", "😎", "🤔", "😴", "😡", "😭",
    "🥳", "🤩", "😇", "🙄", "😬", "🤗", "😱", "🥺", "😢", "😤", "🤝", "👏",
    "🙌", "👌", "✌️", "🤞", "💪", "👀", "🔥", "🎉", "💯", "✅", "❌", "⭐",
    "💔", "💙", "💚", "💛", "🧡", "💜", "🖤", "🤍", "🌹", "🎂", "☕", "🚀",
)

/** The quick reaction choices shown next to the selected message, with a + for more emojis. */
@Composable
private fun ReactionStrip(mine: String?, onReact: (String) -> Unit) {
    val strip = LocalHapticFeedback.current
    var more by remember { mutableStateOf(false) }
    Row(
        Modifier.clip(RoundedCornerShape(24.dp)).background(MaterialTheme.colorScheme.surfaceVariant).padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        reactionChoices.forEach { e ->
            Box(
                Modifier.clip(CircleShape)
                    .background(if (mine == e) MaterialTheme.colorScheme.outline else Color.Transparent)
                    .clickable {
                        buzz(strip)
                        onReact(e)
                    }.padding(6.dp),
            ) { Text(e, fontSize = 22.sp) }
        }
        Box(Modifier.size(36.dp).clip(CircleShape).clickable { more = true }, contentAlignment = Alignment.Center) {
            Text("+", fontSize = 24.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    if (more) {
        AppDialog(
            onDismissRequest = { more = false },
            title = { Text("React") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    moreEmojis.chunked(6).forEach { rowEmojis ->
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            rowEmojis.forEach { e ->
                                Box(
                                    Modifier.clip(CircleShape).clickable {
                                        more = false
                                        onReact(e)
                                    }.padding(6.dp),
                                ) { Text(e, fontSize = 24.sp) }
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { more = false }) { Text("Close") } },
        )
    }
}

/** The vibration switch from the Me screen, read by [buzz]. */
private object Haptics {
    var on by mutableStateOf(true)
}

/** A short vibration, unless the person switched vibration feedback off. */
private fun buzz(h: androidx.compose.ui.hapticfeedback.HapticFeedback, type: HapticFeedbackType = HapticFeedbackType.LongPress) {
    if (Haptics.on) h.performHapticFeedback(type)
}

/** A file copied with the Copy action; the paste bar in any chat sends it on as a new transfer. */
private object FileClipboard {
    var msg by mutableStateOf<Msg?>(null)
}

private fun forgetCopiedFile() {
    FileClipboard.msg = null
}

/** Shown above the message box while a file is copied: Paste sends it to this chat, X forgets it. */
@Composable
private fun PasteFileBar(onPaste: (Msg) -> Unit) {
    val m = FileClipboard.msg ?: return
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp).clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(start = 12.dp, top = 6.dp, bottom = 6.dp)) {
            Text("Copied file", fontSize = 13.sp, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.primary)
            Text(m.fname ?: "file", fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        // the file stays copied until it is really sent: turning Wi-Fi on first must not forget it
        TextButton(onClick = { onPaste(m) }) { Text("Paste") }
        TextButton(onClick = { FileClipboard.msg = null }, contentPadding = PaddingValues(horizontal = 10.dp)) {
            GlyphIcon(Glyph.CLOSE, MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

private enum class Glyph { CLOSE, REPLY, COPY, FORWARD, EDIT, DELETE, DOWNLOAD }

/** Small line icons for the message action bar. */
@Composable
private fun GlyphIcon(glyph: Glyph, tint: Color) {
    Canvas(Modifier.size(22.dp)) {
        scale(size.width / 24f, pivot = Offset.Zero) {
            val line = Stroke(width = 2f, cap = StrokeCap.Round, join = StrokeJoin.Round)
            fun path(build: Path.() -> Unit) = drawPath(Path().apply(build), tint, style = line)
            when (glyph) {
                Glyph.CLOSE -> {
                    drawLine(tint, Offset(5f, 5f), Offset(19f, 19f), strokeWidth = 2f, cap = StrokeCap.Round)
                    drawLine(tint, Offset(19f, 5f), Offset(5f, 19f), strokeWidth = 2f, cap = StrokeCap.Round)
                }
                Glyph.REPLY -> {
                    path { moveTo(20f, 20f); cubicTo(20f, 12f, 15f, 10f, 5f, 10f) }
                    path { moveTo(10f, 4f); lineTo(4f, 10f); lineTo(10f, 16f) }
                }
                Glyph.FORWARD -> {
                    path { moveTo(4f, 20f); cubicTo(4f, 12f, 9f, 10f, 19f, 10f) }
                    path { moveTo(14f, 4f); lineTo(20f, 10f); lineTo(14f, 16f) }
                }
                Glyph.COPY -> {
                    path { moveTo(9f, 9f); lineTo(20f, 9f); lineTo(20f, 20f); lineTo(9f, 20f); close() }
                    path { moveTo(15f, 9f); lineTo(15f, 4f); lineTo(4f, 4f); lineTo(4f, 15f); lineTo(9f, 15f) }
                }
                Glyph.EDIT -> {
                    path { moveTo(4f, 20f); lineTo(5f, 15f); lineTo(16f, 4f); lineTo(20f, 8f); lineTo(9f, 19f); close() }
                    drawLine(tint, Offset(13f, 7f), Offset(17f, 11f), strokeWidth = 2f, cap = StrokeCap.Round)
                }
                Glyph.DOWNLOAD -> {
                    drawLine(tint, Offset(12f, 3f), Offset(12f, 15f), strokeWidth = 2f, cap = StrokeCap.Round)
                    path { moveTo(6f, 10f); lineTo(12f, 16f); lineTo(18f, 10f) }
                    path { moveTo(4f, 20f); lineTo(20f, 20f) }
                }
                Glyph.DELETE -> {
                    drawLine(tint, Offset(4f, 7f), Offset(20f, 7f), strokeWidth = 2f, cap = StrokeCap.Round)
                    path { moveTo(9f, 7f); lineTo(9f, 4f); lineTo(15f, 4f); lineTo(15f, 7f) }
                    path { moveTo(6f, 7f); lineTo(7f, 20f); lineTo(17f, 20f); lineTo(18f, 7f) }
                }
            }
        }
    }
}

/**
 * Replaces the chat header while a message is selected: close, reply, copy, forward, edit and delete as icons, with the
 * reaction choices under them (like WhatsApp). Every action closes the selection.
 */
@Composable
private fun MessageActionBar(
    repo: Repository,
    chatId: String,
    msg: Msg,
    onClose: () -> Unit,
    onReply: (Msg) -> Unit,
    onForward: (Msg) -> Unit,
    onEdit: (Msg) -> Unit,
) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val mine = msg.outgoing
    val changeable = repo.canChange(msg)
    var confirmDelete by remember { mutableStateOf(false) }
    val haptic = LocalHapticFeedback.current
    val tint = MaterialTheme.colorScheme.onSurface
    val canForward = msg.fid == null || (msg.fpath != null && (mine || msg.fstate == FileState.DONE))

    @Composable
    fun Action(glyph: Glyph, label: String, color: Color = tint, onClick: () -> Unit) {
        Box(
            Modifier.size(48.dp).clickable(onClick = onClick).semantics { contentDescription = label },
            contentAlignment = Alignment.Center,
        ) { GlyphIcon(glyph, color) }
    }

    Column {
        Row(
            Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceVariant).padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Action(Glyph.CLOSE, "Close", onClick = onClose)
            Spacer(Modifier.weight(1f))
            if (!msg.deleted) {
                Action(Glyph.REPLY, "Reply") {
                    onReply(msg)
                    onClose()
                }
                // a file has no text to copy: copy its name instead of the clip mark line
                Action(Glyph.COPY, "Copy") {
                    if (msg.fid != null) {
                        if (msg.fpath != null && (mine || msg.fstate == FileState.DONE)) {
                            FileClipboard.msg = msg
                            Toast.makeText(context, "File copied. Open any chat and tap Paste.", Toast.LENGTH_LONG).show()
                        } else {
                            Toast.makeText(context, "This file is not on your phone, so it cannot be copied.", Toast.LENGTH_SHORT).show()
                        }
                    } else {
                        clipboard.setText(AnnotatedString(msg.text))
                        Toast.makeText(context, "Copied", Toast.LENGTH_SHORT).show()
                    }
                    onClose()
                }
                if (canForward) {
                    Action(Glyph.FORWARD, "Forward") {
                        buzz(haptic)
                        onForward(msg)
                        onClose()
                    }
                }
                if (repo.canEdit(msg)) { // only your own text can be edited, never a file
                    Action(Glyph.EDIT, "Edit") {
                        onEdit(msg)
                        onClose()
                    }
                }
            }
            Action(Glyph.DELETE, "Delete", MaterialTheme.colorScheme.error) { confirmDelete = true }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outline)
    }

    if (confirmDelete) {
        AppDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Delete message?") },
            text = { Text("Choose who it is removed for.") },
            confirmButton = {
                Column(horizontalAlignment = Alignment.End) {
                    if (changeable) {
                        TextButton(onClick = {
                            repo.deleteForEveryone(chatId, msg.id)?.let { Toast.makeText(context, it, Toast.LENGTH_SHORT).show() }
                            onClose()
                        }) { Text("Delete for everyone", color = MaterialTheme.colorScheme.error) }
                    }
                    TextButton(onClick = {
                        repo.deleteForMe(chatId, msg.id)
                        onClose()
                    }) { Text("Delete for me") }
                    TextButton(onClick = { confirmDelete = false }) { Text("Cancel") }
                }
            },
        )
    }
}

/** The bar above the message box while replying or editing: the message in question and a close button. */
@Composable
private fun ComposerBanner(title: String, body: String, onClose: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp).clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant).height(IntrinsicSize.Min),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(4.dp).fillMaxHeight().background(MaterialTheme.colorScheme.primary))
        Column(Modifier.weight(1f).padding(horizontal = 10.dp, vertical = 6.dp)) {
            Text(title, fontSize = 13.sp, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.primary, maxLines = 1)
            Text(body, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        TextButton(onClick = onClose, contentPadding = PaddingValues(horizontal = 10.dp)) {
            GlyphIcon(Glyph.CLOSE, MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** Pick one or more contacts or groups to send a copy of the message (or the file) to. */
@Composable
private fun ForwardDialog(repo: Repository, msg: Msg, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val contacts by repo.contacts.collectAsState()
    val groups by repo.groups.collectAsState()
    val withReady = rememberNearbyWifiPermission() // a file needs Wi-Fi, Bluetooth and the nearby permissions
    var query by remember { mutableStateOf("") }
    var picked by remember { mutableStateOf(setOf<String>()) }
    val q = query.trim()
    val entries = (groups.map { it.chatId to (it.name + "  ·  group") } + contacts.map { it.idHex to it.name })
        .filter { q.isEmpty() || it.second.contains(q, true) }
        .sortedBy { it.second.lowercase() }

    fun send() {
        var error: String? = null
        picked.forEach { id ->
            val e = if (msg.fid != null) repo.forwardFile(id, msg) else repo.forwardMessage(id, msg.text)
            if (e != null && error == null) error = e
        }
        val done = picked.size
        Toast.makeText(
            context,
            error ?: if (msg.fid != null) "Sending the file to $done in the background" else if (done == 1) "Forwarded" else "Forwarded to $done chats",
            Toast.LENGTH_SHORT,
        ).show()
        onDismiss()
    }

    AppDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (msg.fid != null) "Forward file to" else "Forward to") },
        text = {
            Column {
                if (contacts.isEmpty() && groups.isEmpty()) {
                    Text("No chats yet.")
                } else {
                    TextField(
                        value = query,
                        onValueChange = { if (it.length <= 40) query = it },
                        placeholder = { Text("Search") },
                        singleLine = true,
                        colors = fieldColors(),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Column(Modifier.heightIn(max = 300.dp).verticalScroll(rememberScrollState()).padding(top = 4.dp)) {
                        if (entries.isEmpty()) Text("No chats match.", modifier = Modifier.padding(vertical = 12.dp))
                        entries.forEach { (id, label) ->
                            val on = id in picked
                            Row(
                                Modifier.fillMaxWidth().clickable { picked = if (on) picked - id else picked + id },
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Checkbox(checked = on, onCheckedChange = { picked = if (on) picked - id else picked + id })
                                Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                if (picked.isEmpty()) {
                    Toast.makeText(context, "Pick a chat first", Toast.LENGTH_SHORT).show()
                } else if (msg.fid != null) {
                    withReady { send() }
                } else {
                    send()
                }
            }) { Text(if (picked.isEmpty()) "Send" else "Send (${picked.size})") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

// ------------------------------------------------------------------ guide

private class GuideTopic(val title: String, val steps: List<String>)

private val guideTopics = listOf(
    GuideTopic(
        "What OFFGRID is",
        listOf(
            "OFFGRID sends messages between phones over Bluetooth, and files over Wi-Fi Direct. No internet or SIM is needed.",
            "Every phone that runs the app also passes messages on for others, so a message can hop across any number of phones to reach someone out of your direct range.",
            "Messages are end-to-end encrypted. Only you and the person you write to (or the members of the group) can read them.",
            "The first time: type your name (or restore a backup), allow the permissions, then add people by QR code or from the nearby list.",
        ),
    ),
    GuideTopic(
        "Stories",
        listOf(
            "Open the Stories tab. Tap the camera button: take a photo (front or back camera, with flash), choose up to 10 photos or videos from the gallery (only the first 30 seconds of a video are used; the camera takes photos only), or tap Text to write on a colour with emoji from your keyboard. Each photo or video can have its own caption. A story lasts 24 hours.",
            "While watching, tap the right side for the next one, the left side to go back, and hold to pause. Type in Reply to answer in chat.",
            "Only your saved contacts can see it, and only after their phone has been within Bluetooth range of yours. Stories are not relayed through other phones. They must have saved you as a contact too.",
            "For photo and video stories both phones need Wi-Fi and Bluetooth on, and the file permissions given.",
            "Open My story and tap the eye to see how many viewed it and who, with the emoji next to those who reacted. The story waits while the list is open; drag the top of the list up to make it taller. You can delete it there too; deleting also removes it from contacts once the delete reaches them.",
            "Tap an emoji under a contact's story to react. It also appears in your chat with them. Tap the same emoji again to take the reaction off the story (the chat message stays; delete it there if you like).",
            "A story video or photo waits while a chat file is moving, and comes right after. The story itself appears in the list first.",
            "Everyone needs the latest version: an older one misses video stories and reactions, and a very old one shows a story as strange text in the chat.",
        ),
    ),
    GuideTopic(
        "Relay: helping the mesh",
        listOf(
            "A phone relays messages for others only if OFFGRID is installed and has been opened at least once. Open it once after installing, and give the permissions.",
            "After that it keeps relaying in the background, even when you close the app or remove it from recents. You do not need to be a contact or be paired with anyone.",
            "It starts again by itself after the phone restarts or the app is updated. It stops if you force stop the app, switch Bluetooth off, or the phone blocks auto start. Then just open the app once again.",
            "A phone that never opened OFFGRID cannot relay, even if its Bluetooth is on.",
            "When the receiver is in range, your message goes straight to them first. A relaying phone passes a message to every phone it meets, with no cap, but skips phones that already have it, so a crowd does not fill up with copies.",
            "In one-to-one chats, one tick means sent, two ticks mean the other phone got it. After a few minutes without that you may see 'waiting', and after 3 days 'not delivered'. Delivery confirmations are checked, so another phone cannot fake your second tick. Everyone needs the latest version: an older one cannot confirm to a newer one.",
            "A relaying phone keeps only messages that are still waiting for delivery, and hands them to each new phone it meets. Every waiting message, yours or someone else's, is kept for 3 days (room for 2000 of them) and handed on whenever a phone is near. Messages you sent yourself are tried again every minute until the receiver confirms, others every few minutes. Only when the store is completely full does the oldest one go. It never sends a phone the messages that phone already has, and once the receiver confirms, every phone drops its copy. If a confirmation gets lost, the receiver confirms again when the message shows up once more.",
            "A phone that missed a delivery confirmation and still carries the message is told when it meets a phone that knows it arrived, so old copies do not keep going round.",
            "In a crowd a phone holds a few Bluetooth links at a time. When there is no room for someone in range, it swaps one link about every 3 minutes, so no group of phones stays cut off. Messages still travel through the others.",
            "The more phones run OFFGRID, the bigger the mesh. Ask friends and family to install it and open it once.",
        ),
    ),
    GuideTopic(
        "Settings and screens",
        listOf(
            "The bottom bar has four icons: Chats (speech bubble), Stories (ring), Me (person) and Settings (gear). A coloured circle marks the open one, and a red number shows what is new.",
            "Settings holds: Vibration feedback, Pass group files on, Theme, How to use, Blocked people, Keep OFFGRID running, Back up, Restore backup, Logs and Support (Instagram). Blocked people shows the whole list, with Unblock next to each name.",
            "Chats are kept in a database on your phone. It needs no internet. After an update, older chats are moved into it by themselves.",
            "Settings, then Theme opens a page with a preview. App theme follows the phone or stays Light or Dark. Colour changes buttons, your message bubbles and the bottom bar circle. Chat theme changes the background of open chats. It changes only your phone.",
            "Chats show a date line between days: Today, Yesterday, the weekday for the last week, then the date. While you scroll, the day of the messages on top stays visible.",
            "Me shows your name (Edit changes it; people who already added you still see the old one) and short ID, a card with your QR code, Scan and Copy code, the Send SOS card and the app Version.",
            "Back (the button or the swipe gesture) goes to the screen you came from, one step at a time. For example Settings, then How to use, then Back returns to Settings. From the Chats tab, Back leaves the app.",
        ),
    ),
    GuideTopic(
        "Logs",
        listOf(
            "If a message or a file does not go through, open Settings, then Logs. It lists every step, one line each: messages sent, received, delivered (second tick), dropped or resent, the Bluetooth link going up or down, and for files: offer, accept, connecting, which radio was used, how many bytes arrived, resume, decrypt and the exact error.",
            "Tap Share file to send the whole log as a text file (best, nothing gets cut off). Copy all puts the same text on the clipboard, but a very long paste can get cut by the app you paste into. It holds only short ids, sizes, states and errors, never message text, file contents, names or keys, and it stays on your phone until you share it.",
            "Busy mesh traffic (messages passed on for others, delivery confirmations, duplicates) is shown as one summary line every 10 seconds, so the log stays readable. Refresh shows the newest lines. Clear empties it. It keeps the latest part only, so it never grows large.",
        ),
    ),
    GuideTopic(
        "Keep it running",
        listOf(
            "Allow Nearby devices, Location, Nearby Wi-Fi devices and Notifications when asked (the app asks once at the start). Without them a phone cannot take a group file by itself.",
            "For files to arrive on their own keep Bluetooth and Wi-Fi on (and Location on Android 12 or older). The phone takes a group file the moment the sender is near, even if you swiped the app away.",
            "Keep Bluetooth on. A banner appears if it is off.",
            "Leave the OFFGRID notification alone. It keeps the app alive in the background so it can relay messages. Do not force stop the app.",
            "Swiping OFFGRID away from recent apps is fine: it restarts by itself and files still on offer carry on. Some phones (Xiaomi, Oppo, Vivo, Realme, Samsung) refuse that. There, set Battery to No restrictions and turn Autostart on for OFFGRID.",
            "Do not use Force stop. Android then keeps the app off until you open it yourself.",
        ),
    ),
    GuideTopic(
        "Find and add people",
        listOf(
            "Chats, then the \"nearby\" count: lists phones in range that run OFFGRID. Tap a name to message them. They get a message request.",
            "While OFFGRID is open on screen it searches for people at full speed, so nearby phones show up within seconds. In the background it searches more gently to save battery.",
            "Message requests: when someone not in your contacts writes to you, open the request and tap Accept or Block.",
            "QR code: in Me, show your code. A friend taps + at the top right, then Scan QR. Or use Copy code and paste it there on their phone.",
            "Both phones need each other as contacts before they can chat after the first message request.",
        ),
    ),
    GuideTopic(
        "Chatting",
        listOf(
            "Open a contact and type. Messages are up to 160 bytes (about 160 English letters).",
            "The time and ticks sit at the bottom right inside each message: the time first, then the ticks. One tick means sent. Two ticks mean delivered. Two light blue ticks mean the other person opened the chat and saw it.",
            "Press and hold a message to reply, copy, forward, edit, delete or react. See Message actions. Swipe a message to the right to reply quickly.",
            "If the person is out of range, the message waits and is delivered when you meet or when another phone carries it. It is kept for 3 days.",
            "While someone is typing you see typing… under their name. In a group it shows who is typing, such as Amit and Riya are typing…. It only shows for people in range.",
            "A number on a chat shows unread messages, and the Chats tab shows the total. When the app is not on screen your phone shows a notification with the latest unread messages (allow Notifications).",
            "In the Chats list: swipe a row right to delete it (you are asked first), swipe it left to mute or unmute it. A short message tells you which one happened, and a muted chat shows a small grey crossed bell under its time. Works for contacts and groups.",
        ),
    ),
    GuideTopic(
        "Search, filters and lists",
        listOf(
            "On the Chats tab, type in the Search chats box to find a contact, a group or a word from the last message. Clear empties it.",
            "Under it are filters: All, Unread (with how many chats have unread messages), Groups and Favorites. Tap one to show only those chats.",
            "Favorite: press and hold a chat in the list, then tick Favorite. A star appears next to its name. You can also do this inside a chat from the ⋮ menu, Favorite and lists.",
            "At the top right, + adds a contact (scan a QR or paste a code).",
            "Your own lists: tap + New list at the end of the filters, give it a name, and under the name tick the contacts and groups to put in it right away such as Family or Work (up to 10 lists), then press and hold a chat and tick the list. A chat can be in many lists. Each list becomes a filter.",
            "The list is sorted by the latest message, so the chat that moved last is on top, whether it is a person or a group. It stays quick with hundreds of contacts, and search or a filter finds anyone fast.",
            "To delete a list, press and hold its filter. Only the list goes, the chats stay.",
            "The press and hold menu also has Mute notifications.",
            "Pin: press and hold a chat and tick Pin to top. Up to 3 chats stay at the top with a small pin. Tick it again to unpin.",
        ),
    ),
    GuideTopic(
        "Message actions",
        listOf(
            "Photos: a picture shows without a coloured bubble, with the time in a small tag on it. Tap it to see it full screen in its real shape, never stretched. At the bottom there is a download icon: on a photo that is on your phone it saves the file to Downloads/OFFGRID; on a photo you have not received yet it starts the download. Open sends it to another app. A photo you sent can be viewed too, even before the others have it. Until a photo is downloaded you see its small preview.",
            "Press and hold a message to select it. A light band shows across the row and the top bar turns into small icons: Reply, Copy, Forward, Edit and Delete. The six reaction emojis (and a + for more) float above the message. Tap the X, press Back or tap anywhere else to close. The phone gives a short vibration when you press and hold, swipe to reply, swipe a chat to mute or delete, tap Forward, pick a reaction or tap the bottom bar. Settings (the gear icon at the bottom), then Vibration feedback switches it off.",
            "Reply: tap the reply arrow, or swipe a message to the right. A bar shows the message above the box; type and send. Your message carries a small quote of the original. Both phones need the latest app to see quotes. The time and ticks sit at the bottom right inside each message, time first and then the ticks; two ticks mean delivered and light blue means seen.",
            "React: pick one of the six emojis above the selected message, or tap + for 48 more. Tap the same one again to remove it. Everyone in the chat sees reactions.",
            "Copy: copies the text. For a file that is on your phone, Copy keeps the whole file: open any chat or group and tap Paste in the bar above the message box to send it there (X forgets it). Forward: pick one or more contacts or groups (there is a search box) and tap Send. Texts go as a copy marked Forwarded with a small arrow. A chat you blocked, or a group where everyone is blocked, is refused with a message. A file can be forwarded once it is on your phone (one you received): it is sent on as a new transfer to each chat you pick, and the phone first checks Wi-Fi, Bluetooth and permissions like when you send a file yourself. A file you sent yourself can be forwarded too, as long as you have not deleted that message.",
            "A big file takes a moment to get ready after you tap Send, Forward or Paste; you can keep using the app. A copied file stays in the Paste bar until it is sent or you tap X.",
            "Deleting a message or chat whose file is still waiting or moving also stops that transfer.",
            "Edit: change your own text message within 15 minutes of sending. The old message shows in the Edit message bar above the box and the cursor is at the end of the text. Change it and tap Save (X cancels). Shows an edited tag. It never shows on a file, or on a message someone else sent.",
            "Delete for everyone: removes your own text message for both of you and shows This message was deleted. Works for 24 hours. A file has only Delete for me; to stop one that is still going, tap the ✕ on the picture or video, or beside its status line.",
            "Delete for me: removes a message only on your phone.",
            "Edit and Delete for everyone need the other person to have the latest version of the app, and to be in range or reachable by relay.",
        ),
    ),
    GuideTopic(
        "Send files",
        listOf(
            "In any chat tap the paper clip inside the message box, choose Photo, Video, Audio or File (PDF or anything else), then pick it. There is no size limit.",
            "For a video larger than 720p you can choose: 720p (small and fast), 1080p HD, or Original. The smaller copy is made on your phone, without internet, and plays on more phones. It keeps going if you tap Hide, leave the chat or switch to another app, shows its progress in a notification, and sends by itself. Swiping the app away does not cancel it: if the phone stops the app, the video starts again from the beginning when OFFGRID is running again. Only Cancel video, or deleting the app's data, drops it. Open plays a video inside the app, with seek and speed.",
            "The first time, allow the nearby permissions. Turn on Wi-Fi and Bluetooth (and Location on older phones). Wi-Fi does not need to be connected to a network. If something is off, the app tells you and opens the right settings page. When you come back, it carries on.",
            "One-to-one chat: the other person sees the file and taps Accept. Group chat: it reaches every member by itself, so they only need to open it. A member whose Wi-Fi, Bluetooth or permissions are off sees an Accept button instead.",
            "One-to-one: a radar screen shows the progress. It says Connecting while the phones find each other, then the percentage. A line under it says which radio is used: Wi-Fi is fast, Bluetooth is slower. Files go through Google Nearby, which picks the radio by itself; keep Wi-Fi on and allow Nearby Wi-Fi devices so it can use it. Tap Hide to keep chatting, it carries on in the background. Cancel (it asks you to confirm) stops it on both phones.",
            "In a group there is no popup. The file stays on offer for a day. Members who are near get it now, and the others get it by themselves as soon as their phone comes near yours (keep the app running). The message shows how many have it, such as 2 of 3 received. Each member sees the file once.",
            "Members who have received a group file pass it on to the others for a day, so it keeps spreading even if you walk away. A phone serves up to 3 members at a time and messages keep working meanwhile. Turn this off in Settings with 'Pass group files on'. If you cancel a file, members you cannot reach may still pass it on until they hear about it.",
"Keep the phones close (a few metres) until it finishes. The file goes straight from phone to phone, encrypted, with no internet.",
            "Photos, videos and PDFs show a preview in the chat. Tap a photo to see it full screen in its real shape. The download icon saves the file to Downloads/OFFGRID (or starts the download if it has not arrived). Open shows it in another app. Under a finished file, Open and Save do the same. Other files show only the name.",
            "To pass a file on, press and hold it and use Copy then Paste in another chat, or Forward. This works for files you received and files you sent, as long as the message is not deleted.",
            "A file is kept inside the app, both the ones you received and a copy of the ones you send (so you can open, copy or forward them later). Delete for me, or deleting the chat or group, removes the file and its preview from your phone. This uses storage, so delete big files you no longer need.",
            "You need free space: the sender needs room for a temporary encrypted copy, the receiver for two copies while it unpacks. If there is not enough, the app says so.",
            "If a transfer breaks, nothing is lost: the part that already arrived is kept (for 2 days) and the next try carries on from there, not from zero. On the receiving side tap Download to continue when you are near the sender.",
            "The offer reaches a phone only while it is connected to yours over Bluetooth, so the phones must be close. A moving file uses the radio heavily, so messages to phones that are not part of that transfer can arrive a little late. They are not lost. Files go one after the other: the next starts when the one before it ends, and until then it shows waiting.",
            "Needs Google Play services on both phones. Files go only to your contacts and group members.",
            "While a file is moving, messages between those two phones also use the same fast link. When many things happen together, one file moves at a time and text messages keep going.",
        ),
    ),
    GuideTopic(
        "Mute and Block",
        listOf(
            "In any chat, tap the ⋮ at the top. Mute notifications keeps messages coming but stops the pop-ups. Unmute from the same menu. Works for contacts and groups.",
            "Block (contacts): their messages are ignored and not saved, and you cannot message them. The chat stays, and Unblock (in the chat, or Settings, Blocked people) continues from where you left off.",
            "Remove contact: deletes the contact and the chat from your phone.",
            "If someone blocked you, your messages to them show as sent but never arrive, and you cannot add them to a group.",
        ),
    ),
    GuideTopic(
        "Groups",
        listOf(
            "Chats, then Group. Name it and pick 2 to 5 contacts (up to 6 people with you). Each person must have you as a contact.",
            "Whoever creates the group is its admin. The admin opens Members (⋮ menu) to add or remove people.",
            "Everyone in the group can open Members (tap the group name at the top) and see each person by name. Next to anyone who is not your contact there is Add contact, so you can chat with them one-to-one. Only the admin can add or remove people. Anyone can Leave group. When the admin deletes the group, it ends for everyone.",
            "Names come from the members themselves, shared inside the group. A person whose phone has not synced with yours yet shows as Member and a short code until their name arrives. Names in the grey lines (Riya was added) and above messages fill in by themselves when it does.",
            "Grey lines in the chat tell what happened: Amit left, You added Riya, Riya was added, Amit is no longer in the group.",
            "In a group, a name appears above each incoming message. Delivered means at least one member received it. Blue ticks mean at least one member saw it.",
            "Reply, react, copy, edit, delete and forward work in groups too. Files too: tap the paperclip, and every member receives it by itself. A file copied or forwarded from another chat goes to every member of the group the same way.",
            "If someone has blocked you, you cannot add them to a group: you get a message saying they cannot be added, and they are taken off the list.",
            "Files in a group go out in the background, with no popup, so you can keep chatting. The file stays on offer for 24 hours, even if you swipe the app away. Members who are near get it now; the others get it by themselves when their phone comes near yours. Each member sees it once. The message shows how many have it, such as 2 of 3 received. A member whose Wi-Fi, Bluetooth or permissions are off sees Accept and Decline buttons instead. Cancel stops it for everyone still waiting.",
        ),
    ),
    GuideTopic(
        "SOS",
        listOf(
            "Me, then Send SOS. Everyone running OFFGRID within reach, including through relays, gets an alert.",
            "It includes your location if the phone has one. Allow Location for this.",
            "Alerts show at the top of the Chats screen with who sent it and how long ago. Tap the coordinates to open your map app. Dismiss removes one, Clear removes all.",
            "Use it for real emergencies only. SOS is not a replacement for calling emergency services: it reaches only phones running OFFGRID.",
        ),
    ),
    GuideTopic(
        "Reinstalling or changing phone",
        listOf(
            "Reinstalling creates a new identity, so your contacts see a new code.",
            "Before you reinstall: Settings, then Back up. Turn on automatic backup (with chats), or make a backup code (without chats) and save it somewhere safe.",
            "After you reinstall: on the first screen tap Restore from backup (or later Settings, Restore backup), choose the backup file or paste the code, and enter the passphrase. Open the app again.",
            "The backup file holds your key, name, contacts, groups and chat messages; a backup code holds everything but the chats. Neither holds files, photos, favorites, lists or pins. Anyone with a backup and its passphrase can pretend to be you.",
            "Automatic backup: Settings, Back up, choose a passphrase and a folder. OFFGRID keeps offgrid-backup.txt there up to date, about 10 minutes after something changes. To restore, tap Choose backup file and enter that passphrase.",
            "Some phones stop apps in the background. Settings, Keep OFFGRID running, shows what to switch on.",
            "If a contact reinstalled without a backup, tap Same person when OFFGRID offers it to move the old chat to the new code.",
        ),
    ),
    GuideTopic(
        "Good to know",
        listOf(
            "Bluetooth reaches about 10 to 30 metres between phones. More phones around means a longer reach. File transfer needs the two phones close together.",
            "Names are chosen by each person. If it matters, compare the short code under the name.",
            "Blocked people are ignored silently. Their messages are not saved while blocked.",
            "Only the Instagram support link needs the internet.",
        ),
    ),
)

@Composable
private fun GuideScreen(onBack: () -> Unit) {
    var open by remember { mutableStateOf<String?>(guideTopics.first().title) }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBack) { Text("←", fontSize = 22.sp) }
            Text("How to use", fontSize = 18.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outline)
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
            guideTopics.forEach { topic ->
                val expanded = open == topic.title
                Row(
                    Modifier.fillMaxWidth().clickable { open = if (expanded) null else topic.title }
                        .padding(horizontal = 20.dp, vertical = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(topic.title, fontSize = 16.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
                    Text(if (expanded) "−" else "+", fontSize = 20.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (expanded) {
                    Column(Modifier.padding(start = 20.dp, end = 20.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        topic.steps.forEach {
                            Text("•  $it", fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outline, modifier = Modifier.padding(start = 20.dp))
            }
        }
    }
}

// ------------------------------------------------------------------ me

@Composable
private fun SettingsScreen(repo: Repository, onGuide: () -> Unit, onTheme: () -> Unit, onBlocked: () -> Unit, onBackup: () -> Unit, onRestore: () -> Unit, onFileLog: () -> Unit) {
    val vibrationOn by repo.haptics.collectAsState()
    val settingHaptic = LocalHapticFeedback.current
    val context = LocalContext.current
    var confirmRestore by remember { mutableStateOf(false) }

    @Composable
    fun SettingRow(title: String, subtitle: String, onClick: () -> Unit) {
        Column(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 20.dp, vertical = 14.dp)) {
            Text(title, fontSize = 16.sp)
            Text(subtitle, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outline, modifier = Modifier.padding(start = 20.dp))
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        Header("Settings") {}
        HorizontalDivider(color = MaterialTheme.colorScheme.outline)
        Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Vibration feedback", fontSize = 16.sp)
                Text(
                    "A short vibration on press and hold, swipe, mute, Forward, reactions and the bottom bar.",
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Switch(checked = vibrationOn, onCheckedChange = {
                repo.setHaptics(it)
                if (it) settingHaptic.performHapticFeedback(HapticFeedbackType.LongPress)
            })
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outline, modifier = Modifier.padding(start = 20.dp))
        val shareFiles by repo.shareFiles.collectAsState()
        Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(end = 12.dp)) {
                Text("Pass group files on")
                Text(
                    "After you receive a group file, your phone can give it to members who missed it. Uses some battery and storage for a day.",
                    fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Switch(checked = shareFiles, onCheckedChange = { repo.setShareFiles(it) })
        }
        SettingRow("Theme", "Light or dark, colour, and the look of your chats.", onTheme)
        SettingRow("How to use", "Step by step help for every feature.", onGuide)
        SettingRow("Blocked people", "See who you blocked, and unblock them.", onBlocked)
        var keepRunning by remember { mutableStateOf(false) }
        SettingRow("Keep OFFGRID running", "Stop the phone from closing it in the background.") { keepRunning = true }
        if (keepRunning) KeepRunningDialog { keepRunning = false }
        SettingRow("Back up", "Chats, contacts and your identity, by hand or automatically.", onBackup)
        SettingRow("Restore backup", "Bring your identity back after a reinstall or on a new phone.") { confirmRestore = true }
        SettingRow("Logs", "Every step of messages, files and the Bluetooth link between phones. Copy it to find out why something failed.", onFileLog)
        SettingRow("Support (Instagram)", "Opens the support page. Needs internet.") {
            try {
                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.instagram.com/sahilbhullar54")))
            } catch (e: Exception) {
                Toast.makeText(context, "Could not open the link. It needs internet.", Toast.LENGTH_LONG).show()
            }
        }
    }

    if (confirmRestore) {
        AppDialog(
            onDismissRequest = { confirmRestore = false },
            title = { Text("Restore a backup?") },
            text = { Text("This replaces this phone's identity, contacts, groups and chats with those in the backup.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmRestore = false
                    onRestore()
                }) { Text("Continue", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { confirmRestore = false }) { Text("Cancel") } },
        )
    }
}

/** The top of a screen opened from Settings: a back arrow and a title. */
@Composable
private fun SubHeader(title: String, onBack: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        TextButton(onClick = onBack) { Text("←", fontSize = 22.sp) }
        Text(title, fontSize = 18.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
    }
    HorizontalDivider(color = MaterialTheme.colorScheme.outline)
}

@Composable
private fun BlockedScreen(repo: Repository, onBack: () -> Unit) {
    val blocked by repo.blocked.collectAsState()
    Column(Modifier.fillMaxSize()) {
        SubHeader("Blocked people", onBack)
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 8.dp)) {
            if (blocked.isEmpty()) {
                Text("No one is blocked.", color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(vertical = 16.dp))
            }
            blocked.forEach { (id, name) ->
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f).padding(vertical = 10.dp)) {
                        Text(name.ifEmpty { "Unknown" }, fontSize = 16.sp, fontWeight = FontWeight.Medium)
                        Text("Code ${id.take(8)}", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    TextButton(onClick = { repo.unblock(id) }) { Text("Unblock") }
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outline)
            }
            if (blocked.isNotEmpty()) {
                Text(
                    "After you unblock, they can send you a message request again.",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 12.dp),
                )
            }
        }
    }
}

@Composable
private fun FileLogView(repo: Repository, onBack: () -> Unit) {
    val clipboard = LocalClipboardManager.current
    val context = LocalContext.current
    var text by remember { mutableStateOf(repo.fileLogText()) }
    var confirmClear by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize()) {
        SubHeader("Logs") { onBack() }
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            TextButton(onClick = { text = repo.fileLogText() }) { Text("Refresh") }
            TextButton(onClick = {
                clipboard.setText(androidx.compose.ui.text.AnnotatedString(text))
                Toast.makeText(context, "Log copied", Toast.LENGTH_SHORT).show()
            }) { Text("Copy all") }
            TextButton(onClick = {
                try {
                    val dir = File(context.filesDir, "logs").apply { mkdirs() }
                    val f = File(dir, "offgrid-log.txt")
                    f.writeText(repo.fileLogText())
                    val uri = FileProvider.getUriForFile(context, context.packageName + ".files", f)
                    val send = Intent(Intent.ACTION_SEND).setType("text/plain")
                        .putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    context.startActivity(Intent.createChooser(send, "Share log"))
                } catch (_: Exception) {
                    Toast.makeText(context, "Could not share the log.", Toast.LENGTH_SHORT).show()
                }
            }) { Text("Share file") }
            TextButton(onClick = { confirmClear = true }) { Text("Clear") }
        }
        Text(
            "Holds only short ids, sizes, states and errors. No message text, file contents, names or keys. It stays on this phone.",
            fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 20.dp),
        )
        Box(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp)) {
            Text(text, fontSize = 11.sp, fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace)
        }
    }
    if (confirmClear) {
        AppDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("Clear the log?") },
            confirmButton = { TextButton(onClick = { repo.clearFileLog(); text = repo.fileLogText(); confirmClear = false }) { Text("Clear") } },
            dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun BackupScreen(repo: Repository, onBack: () -> Unit) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    var pass by remember { mutableStateOf("") }
    var again by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize()) {
        SubHeader("Back up") { if (!busy) onBack() }
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp)) {
            AutoBackupSection(repo)
            Spacer(Modifier.height(24.dp))
            HorizontalDivider(color = MaterialTheme.colorScheme.outline)
            Spacer(Modifier.height(16.dp))
            Text("Backup code (no chats)", fontSize = 16.sp)
            Text(
                "Creates a code with your key, name, contacts and groups, locked with a passphrase. " +
                    "Keep the code and the passphrase safe: anyone who has both can pretend to be you. " +
                    "Chats, files, favorites, lists and pins are not included.",
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(16.dp))
            TextField(
                value = pass, onValueChange = { pass = it },
                placeholder = { Text("Passphrase (${Backup.MIN_PASSPHRASE}+ characters)") },
                singleLine = true, visualTransformation = PasswordVisualTransformation(),
                colors = fieldColors(), shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(8.dp))
            TextField(
                value = again, onValueChange = { again = it },
                placeholder = { Text("Passphrase again") },
                singleLine = true, visualTransformation = PasswordVisualTransformation(),
                colors = fieldColors(), shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(20.dp))
            Button(
                enabled = !busy && pass.length >= Backup.MIN_PASSPHRASE && pass == again,
                onClick = {
                    busy = true
                    scope.launch {
                        val code = withContext(Dispatchers.Default) { repo.createBackup(pass) }
                        clipboard.setText(AnnotatedString(code))
                        Toast.makeText(context, "Backup code copied", Toast.LENGTH_SHORT).show()
                        try {
                            context.startActivity(
                                Intent.createChooser(
                                    Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, code),
                                    "Save your backup code",
                                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                            )
                        } catch (_: Exception) {
                        }
                        busy = false
                        onBack()
                    }
                },
            ) { Text(if (busy) "Working…" else "Create backup") }
        }
    }
}

@Composable
private fun RestoreScreen(repo: Repository, onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var code by remember { mutableStateOf("") }
    var fileText by remember { mutableStateOf("") } // from a chosen file; may be large
    var pass by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize()) {
        SubHeader("Restore backup") { if (!busy) onBack() }
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp)) {
            Text(
                "Choose your backup file or paste your backup code, and enter the passphrase. OFFGRID closes afterwards: open it again.",
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(16.dp))
            PickBackupFile(fileText.isNotEmpty()) { fileText = it }
            TextField(
                value = code, onValueChange = { code = it },
                placeholder = { Text("offgrid-backup:1:…") },
                singleLine = true, colors = fieldColors(), shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(8.dp))
            TextField(
                value = pass, onValueChange = { pass = it },
                placeholder = { Text("Passphrase") },
                singleLine = true, visualTransformation = PasswordVisualTransformation(),
                colors = fieldColors(), shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(20.dp))
            Button(
                enabled = !busy && (code.isNotBlank() || fileText.isNotBlank()) && pass.isNotEmpty(),
                onClick = {
                    busy = true
                    scope.launch {
                        val error = withContext(Dispatchers.Default) { repo.restoreBackup(pass, fileText.ifBlank { code }) }
                        if (error != null) {
                            busy = false
                            Toast.makeText(context, error, Toast.LENGTH_LONG).show()
                        } else {
                            Toast.makeText(context, "Restored. Open OFFGRID again.", Toast.LENGTH_LONG).show()
                            delay(1500)
                            exitProcess(0)
                        }
                    }
                },
            ) { Text(if (busy) "Working…" else "Restore") }
        }
    }
}

@Composable
private fun MeScreen(repo: Repository, onScan: () -> Unit) {
    val name by repo.name.collectAsState()
    val sosAt by repo.sosSentAt.collectAsState()
    val clipboard = LocalClipboardManager.current
    val context = LocalContext.current
    val card = remember(name) { repo.myCard() }
    var confirmSos by remember { mutableStateOf(false) }
    // null while the name is not being edited
    var newName by remember { mutableStateOf<String?>(null) }
    val locationLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        repo.sendSos()
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        // picture beside the name, so that the whole page fits without scrolling
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(56.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primary),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    name.trim().take(1).uppercase().ifEmpty { "?" },
                    color = MaterialTheme.colorScheme.onPrimary,
                    fontSize = 24.sp,
                    fontWeight = FontWeight.Medium,
                )
            }
            Column(Modifier.weight(1f).padding(start = 14.dp)) {
                Text(name, fontSize = 20.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("ID " + repo.identity.idHex.take(8), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            TextButton(onClick = { newName = name }) { Text("Edit") }
        }

        Spacer(Modifier.height(14.dp))
        Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant).padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            // the code stays black on white in every theme, so that any camera can read it
            Box(Modifier.size(210.dp).clip(RoundedCornerShape(16.dp)).background(Color.White).padding(14.dp)) {
                QrCode(card, Modifier.fillMaxSize())
            }
            Spacer(Modifier.height(10.dp))
            Text(
                "Others scan this to add you.",
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(12.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(onClick = onScan, modifier = Modifier.weight(1f)) { Text("Scan", maxLines = 1) }
                OutlinedButton(
                    onClick = {
                        clipboard.setText(AnnotatedString(card))
                        Toast.makeText(context, "Code copied", Toast.LENGTH_SHORT).show()
                    },
                    modifier = Modifier.weight(1f),
                ) { Text("Copy code", maxLines = 1) }
            }
        }

        Spacer(Modifier.height(12.dp))
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant).padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f).padding(end = 12.dp)) {
                Text("Emergency", fontSize = 15.sp, fontWeight = FontWeight.Medium)
                Text(
                    if (sosAt > 0) "SOS sent at " + formatTime(sosAt) else "Alert people nearby",
                    fontSize = 12.sp,
                    lineHeight = 16.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Button(
                onClick = { confirmSos = true },
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.error,
                    contentColor = MaterialTheme.colorScheme.onError,
                ),
            ) { Text("Send SOS") }
        }

        Spacer(Modifier.height(12.dp))
        val version = remember {
            try {
                context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty()
            } catch (e: Exception) {
                ""
            }
        }
        if (version.isNotEmpty()) {
            Text("Version $version", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }

    newName?.let { typed ->
        AppDialog(
            onDismissRequest = { newName = null },
            title = { Text("Your name") },
            text = {
                OutlinedTextField(
                    value = typed,
                    onValueChange = { newName = it.take(24) },
                    singleLine = true,
                    supportingText = { Text("People who already added you still see the old name.") },
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        repo.setName(typed)
                        newName = null
                    },
                    enabled = typed.isNotBlank(),
                ) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { newName = null }) { Text("Cancel") } },
        )
    }

    if (confirmSos) {
        AppDialog(
            onDismissRequest = { confirmSos = false },
            title = { Text("Send SOS?") },
            text = { Text("Everyone running OFFGRID within reach gets an alert with your location, if available.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmSos = false
                    val hasLocation = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ==
                        PackageManager.PERMISSION_GRANTED
                    if (hasLocation) {
                        repo.sendSos()
                    } else {
                        locationLauncher.launch(
                            arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION),
                        )
                    }
                }) { Text("Send", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { confirmSos = false }) { Text("Cancel") } },
        )
    }
}
