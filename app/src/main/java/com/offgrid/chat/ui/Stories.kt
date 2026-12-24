package com.offgrid.chat.ui

import android.content.Context
import android.graphics.BitmapFactory
import android.view.TextureView
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.runtime.key
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.AudioAttributes
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.exoplayer.ExoPlayer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableStateMapOf
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import java.io.File
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import kotlinx.coroutines.delay
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.offgrid.chat.data.Repository
import com.offgrid.chat.data.Story
import com.offgrid.chat.data.StoryCenter
import com.offgrid.chat.mesh.Envelope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private fun storyTime(ts: Long) = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(ts))

@Composable
fun StoriesScreen(repo: Repository, onFullScreen: (Boolean) -> Unit) {
    val context = LocalContext.current
    val all by repo.stories.stories.collectAsState()
    val contacts by repo.contacts.collectAsState()
    val names = remember(contacts) { contacts.associate { it.idHex to it.name } }
    var writing by remember { mutableStateOf(false) }
    var shooting by remember { mutableStateOf(false) } // the camera screen is open
    var photos by remember { mutableStateOf<List<Uri>>(emptyList()) }
    val captions = remember { mutableStateMapOf<Uri, String>() }
    var viewing by remember { mutableStateOf<String?>(null) } // author id
    fun say(text: String) = Toast.makeText(context, text, Toast.LENGTH_SHORT).show()
    fun take(more: List<Uri>) {
        if (more.isEmpty()) return
        val all = (photos + more).distinct()
        if (all.size > StoryCenter.MAX_PER_PERSON) say("At most ${StoryCenter.MAX_PER_PERSON} at a time")
        photos = all.take(StoryCenter.MAX_PER_PERSON)
        shooting = false
    }
    val gallery = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { take(it) }
    fun clearShots() {
        File(context.cacheDir, "camera").listFiles()?.forEach { it.delete() }
    }
    val full = writing || shooting || photos.isNotEmpty() || viewing != null
    LaunchedEffect(full) { onFullScreen(full) }
    DisposableEffect(Unit) { onDispose { onFullScreen(false) } }

    val live = all.filter { !it.expired() }.sortedBy { it.ts }
    val mine = live.filter { it.mine }
    val others = live.filter { !it.mine && it.authorId in names }
        .groupBy { it.authorId }.entries.sortedByDescending { e -> e.value.last().ts }

    val recent = others.filter { e -> e.value.any { !it.seen } }
    val viewed = others.filter { e -> e.value.all { it.seen } }

    // Full screens are drawn in place of the list (not as dialogs), so nothing ends up below the edge of the phone.
    val watching = viewing?.let { author -> live.filter { it.authorId == author } }
    if (watching != null) {
        if (watching.isEmpty()) {
            viewing = null
        } else {
            val author = watching.first().authorId
            StoryViewer(repo, watching, if (watching.first().mine) "My story" else names[author].orEmpty(), names, onClose = { viewing = null })
        }
        return
    }
    if (writing) {
        TextStoryComposer(
            onClose = { writing = false },
            onShare = { words, style ->
                val error = repo.stories.postText(words, style)
                if (error != null) say(error) else writing = false
            },
        )
        return
    }
    if (shooting) {
        StoryCamera(
            onPhoto = { take(listOf(it)) },
            onGallery = { gallery.launch(arrayOf("image/*", "video/*")) },
            onText = {
                shooting = false
                writing = true
            },
            onClose = { shooting = false },
        )
        return
    }
    if (photos.isNotEmpty()) {
        PhotoStoryComposer(
            repo, photos, captions,
            onRemove = { gone -> photos = photos - gone },
            onAdd = { shooting = true },
            onClose = {
                photos = emptyList()
                captions.clear()
                clearShots()
            },
            onShare = { chosen ->
                photos = emptyList()
                captions.clear()
                postStories(context.applicationContext, repo, chosen)
            },
        )
        return
    }

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            Text("Stories", fontSize = 22.sp, fontWeight = FontWeight.Medium, modifier = Modifier.padding(start = 20.dp, top = 16.dp, bottom = 8.dp))
            LazyColumn(Modifier.fillMaxSize()) {
                item {
                    val views = mine.flatMap { it.views }.toSet().size
                    StoryRow(
                        "My story",
                        if (mine.isEmpty()) "Tap to add" else "${storyTime(mine.last().ts)} \u00b7 seen by $views",
                        mine, plus = true, onPlus = { shooting = true },
                    ) { if (mine.isEmpty()) shooting = true else viewing = mine.first().authorId }
                }
                if (recent.isNotEmpty()) item { SectionTitle("Recent updates") }
                items(recent, key = { it.key }) { (author, list) ->
                    StoryRow(names[author].orEmpty(), storyTime(list.last().ts), list) { viewing = author }
                }
                if (viewed.isNotEmpty()) item { SectionTitle("Viewed updates") }
                items(viewed, key = { it.key }) { (author, list) ->
                    StoryRow(names[author].orEmpty(), storyTime(list.last().ts), list) { viewing = author }
                }
                if (others.isEmpty()) {
                    item {
                        Text(
                            "No stories yet. You see a saved contact's story after their phone has been near yours.",
                            fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(20.dp),
                        )
                    }
                }
            }
        }
        Box(
            Modifier.align(Alignment.BottomEnd).padding(16.dp).size(56.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primary)
                .clickable { shooting = true }.semantics { contentDescription = "New story" },
            contentAlignment = Alignment.Center,
        ) { CameraIcon(MaterialTheme.colorScheme.onPrimary) }
    }
}

/** Outlives the screen: making a video small takes a while, and the person may switch tabs meanwhile. */
private val postScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

private fun postStories(context: Context, repo: Repository, chosen: List<Pair<Uri, String>>) {
    fun say(text: String) = Toast.makeText(context, text, Toast.LENGTH_SHORT).show()
    postScope.launch {
        if (chosen.any { repo.stories.isVideo(it.first) }) say("Preparing the video\u2026")
        var failed = 0
        for ((uri, words) in chosen) {
            val error = if (repo.stories.isVideo(uri)) {
                val out = File(context.cacheDir, "story_${System.currentTimeMillis()}.mp4")
                try {
                    if (!storyVideo(context, uri, out, StoryCenter.VIDEO_MS)) "no" else withContext(Dispatchers.IO) { repo.stories.postVideo(out, words) }
                } finally {
                    out.delete()
                }
            } else {
                withContext(Dispatchers.IO) { repo.stories.postPhoto(uri, words) }
            }
            if (error != null) failed++
        }
        withContext(Dispatchers.IO) { File(context.cacheDir, "camera").listFiles()?.forEach { it.delete() } }
        say(if (failed == 0) "Story shared" else "$failed item(s) could not be added")
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(text, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 20.dp, top = 14.dp, bottom = 4.dp))
}

@Composable
internal fun CameraIcon(tint: Color) {
    Canvas(Modifier.size(26.dp)) {
        val u = size.width / 24f
        val line = Stroke(width = 2f * u)
        drawRoundRect(tint, topLeft = Offset(2f * u, 7f * u), size = Size(20f * u, 13f * u), cornerRadius = CornerRadius(3f * u), style = line)
        drawCircle(tint, radius = 3.5f * u, center = Offset(12f * u, 13.5f * u), style = line)
        drawLine(tint, Offset(8f * u, 7f * u), Offset(10f * u, 4f * u), 2f * u)
        drawLine(tint, Offset(10f * u, 4f * u), Offset(14f * u, 4f * u), 2f * u)
        drawLine(tint, Offset(14f * u, 4f * u), Offset(16f * u, 7f * u), 2f * u)
    }
}

/** The round picture of a row: the latest story inside a ring with one piece per story, bright while unseen. */
@Composable
private fun StoryAvatar(title: String, list: List<Story>, plus: Boolean, onPlus: () -> Unit) {
    val fresh = MaterialTheme.colorScheme.primary
    val old = MaterialTheme.colorScheme.outline
    val last = list.lastOrNull()
    val thumb by produceState<ImageBitmap?>(null, last?.thumb) {
        value = withContext(Dispatchers.IO) {
            last?.thumb?.let { BitmapFactory.decodeFile(it, BitmapFactory.Options().apply { inSampleSize = 8 })?.asImageBitmap() }
        }
    }
    Box(Modifier.size(54.dp)) {
        Canvas(Modifier.fillMaxSize()) {
            val w = 2.5.dp.toPx()
            val gap = if (list.size > 1) 8f else 0f
            val sweep = 360f / list.size.coerceAtLeast(1)
            list.forEachIndexed { n, s ->
                drawArc(
                    if (!s.mine && !s.seen) fresh else old, -90f + n * sweep + gap / 2, sweep - gap, useCenter = false,
                    topLeft = Offset(w / 2, w / 2), size = Size(size.width - w, size.height - w), style = Stroke(w),
                )
            }
        }
        Box(
            Modifier.align(Alignment.Center).size(44.dp).clip(CircleShape)
                .background(if (last != null && !last.photo) storyColor(last.id, last.style) else MaterialTheme.colorScheme.surfaceVariant),
            contentAlignment = Alignment.Center,
        ) {
            val picture = thumb
            if (picture != null) {
                Image(picture, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            } else {
                Text(
                    (last?.takeIf { !it.photo }?.text ?: title).take(1).uppercase(), fontSize = 18.sp,
                    color = if (last != null && !last.photo) Color.White else MaterialTheme.colorScheme.onSurface,
                )
            }
        }
        if (plus) {
            Box(
                Modifier.align(Alignment.BottomEnd).size(20.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primary).clickable(onClick = onPlus),
                contentAlignment = Alignment.Center,
            ) { Text("+", fontSize = 15.sp, lineHeight = 15.sp, color = MaterialTheme.colorScheme.onPrimary) }
        }
    }
}

@Composable
private fun StoryRow(title: String, under: String, list: List<Story>, plus: Boolean = false, onPlus: () -> Unit = {}, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 18.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        StoryAvatar(title, list, plus, onPlus)
        Spacer(Modifier.size(14.dp))
        Column {
            Text(title, fontSize = 16.sp)
            Text(under, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/**
 * Full screen on black. Bars on top fill as each story plays; tap the right side for the next one, the left side for the
 * one before, press and hold to pause. Typing a reply also pauses.
 */
@Composable
private fun StoryViewer(repo: Repository, list: List<Story>, title: String, names: Map<String, String>, onClose: () -> Unit) {
    val context = LocalContext.current
    // Follow the story itself, not its place: stories arriving or expiring must not move the viewer.
    var currentId by remember { mutableStateOf((list.firstOrNull { !it.mine && !it.seen } ?: list.first()).id) }
    var lastPlace by remember { mutableStateOf(0) }
    val found = list.indexOfFirst { it.id == currentId }
    val index = if (found >= 0) found else lastPlace.coerceIn(0, list.lastIndex)
    val story = list[index]
    SideEffect {
        currentId = story.id
        lastPlace = index
    }
    val shownList by rememberUpdatedState(list)
    val close by rememberUpdatedState(onClose)
    var held by remember { mutableStateOf(false) }
    var reply by remember { mutableStateOf("") }
    var typing by remember { mutableStateOf(false) }
    var progress by remember { mutableStateOf(0f) }
    var showViews by remember { mutableStateOf(false) } // the list of who viewed; the story waits meanwhile
    // a photo counts as viewed once it can actually be seen
    LaunchedEffect(story.id, story.path) { if (!story.photo || story.path != null) repo.stories.markSeen(story.id) }
    val picture by produceState<ImageBitmap?>(null, story.path) {
        value = null
        value = withContext(Dispatchers.IO) { story.path?.takeIf { !story.video }?.let { BitmapFactory.decodeFile(it)?.asImageBitmap() } }
    }
    // A video has its own player; the bar above follows it instead of a timer.
    val player = remember(story.id, story.path) {
        story.path?.takeIf { story.video }?.let { path ->
            ExoPlayer.Builder(context).build().apply {
                setAudioAttributes(AudioAttributes.DEFAULT, true)
                setMediaItem(MediaItem.fromUri(Uri.fromFile(File(path))))
                prepare()
            }
        }
    }
    DisposableEffect(player) { onDispose { player?.release() } }
    var shape by remember(player) { mutableStateOf(9f / 16f) }
    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onVideoSizeChanged(videoSize: VideoSize) {
                if (videoSize.width > 0 && videoSize.height > 0) shape = videoSize.width.toFloat() / videoSize.height
            }
        }
        player?.addListener(listener)
        onDispose { player?.removeListener(listener) }
    }
    val waiting = story.photo && (if (story.video) player == null else picture == null)
    fun place() = shownList.indexOfFirst { it.id == currentId }.coerceAtLeast(0)
    fun next() {
        val n = place()
        if (n >= shownList.lastIndex) close() else currentId = shownList[n + 1].id
    }
    fun previous() {
        currentId = shownList[(place() - 1).coerceAtLeast(0)].id
    }
    val screen = LocalConfiguration.current.screenHeightDp
    val density = LocalDensity.current.density
    val tallest = (screen - 220).coerceAtLeast(240).toFloat()
    var sheet by remember { mutableStateOf(320f) } // height of the viewer list, dragged by its top
    LaunchedEffect(story.id) { progress = 0f }
    LaunchedEffect(story.id, held, typing, showViews, waiting, player) {
        val paused = held || typing || showViews || waiting
        player?.playWhenReady = !paused
        if (paused) return@LaunchedEffect
        if (player != null) {
            // a video this phone cannot play is passed over instead of standing still
            while (player.playbackState != Player.STATE_ENDED && player.playerError == null) {
                delay(50)
                if (player.duration > 0) progress = player.currentPosition.toFloat() / player.duration
            }
            next()
            return@LaunchedEffect
        }
        while (progress < 1f) {
            delay(50)
            progress += 50f / STORY_SHOW_MS
        }
        next()
    }
    BackHandler(onBack = onClose)
        Column(Modifier.fillMaxSize().background(if (story.photo) Color.Black else storyColor(story.id, story.style))) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                list.indices.forEach { n ->
                    Box(Modifier.weight(1f).height(3.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.35f))) {
                        val part = if (n < index) 1f else if (n == index) progress.coerceIn(0f, 1f) else 0f
                        Box(Modifier.fillMaxHeight().fillMaxWidth(part).background(Color.White))
                    }
                }
            }
            Row(Modifier.fillMaxWidth().padding(start = 4.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = onClose) { Text("\u2190", fontSize = 22.sp, color = Color.White) }
                Column(Modifier.weight(1f)) {
                    Text(title, fontSize = 16.sp, color = Color.White)
                    Text(storyTime(story.ts), fontSize = 12.sp, color = Color.White.copy(alpha = 0.75f))
                }
                if (story.mine) TextButton(onClick = { repo.stories.delete(story.id) }) { Text("Delete", color = Color.White) }
            }
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                if (player != null) {
                    key(player) {
                        AndroidView(
                            factory = { TextureView(it).also { view -> player.setVideoTextureView(view) } },
                            modifier = Modifier.aspectRatio(shape),
                        )
                    }
                } else if (story.photo) {
                    val shown = picture
                    if (shown != null) {
                        Image(shown, contentDescription = story.text, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
                    } else {
                        Text(
                            "Getting the ${if (story.video) "video" else "photo"}\u2026\nKeep the phones close, with Wi-Fi on in both.",
                            fontSize = 15.sp, textAlign = TextAlign.Center, color = Color.White, modifier = Modifier.padding(24.dp),
                        )
                    }
                } else {
                    Text(story.text, fontSize = 28.sp, lineHeight = 36.sp, textAlign = TextAlign.Center, color = Color.White, modifier = Modifier.padding(24.dp))
                }
                // on top, so taps work over the video too
                Box(Modifier.fillMaxSize().pointerInput(Unit) {
                    detectTapGestures(
                        onPress = {
                            held = true
                            tryAwaitRelease()
                            held = false
                        },
                        onLongPress = {},
                        onTap = {
                            if (showViews) showViews = false else if (it.x < size.width / 3) previous() else next()
                        },
                    )
                })
            }
            if (story.photo && story.text.isNotEmpty()) {
                Text(story.text, fontSize = 16.sp, textAlign = TextAlign.Center, color = Color.White, modifier = Modifier.fillMaxWidth().padding(12.dp))
            }
            if (story.mine) {
                Row(
                    Modifier.fillMaxWidth().clickable { showViews = true }.padding(16.dp)
                        .semantics { contentDescription = "${story.views.size} views" },
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    EyeIcon(Color.White)
                    Spacer(Modifier.size(8.dp))
                    Text("${story.views.size}", fontSize = 17.sp, color = Color.White)
                    if (story.reactions.isNotEmpty()) {
                        val kinds = story.reactions.values.distinct().take(3).joinToString("")
                        Text("   $kinds ${story.reactions.size}", fontSize = 17.sp, color = Color.White)
                    }
                }
                if (showViews) {
                    BackHandler { showViews = false }
                    Column(
                        Modifier.fillMaxWidth().height(sheet.coerceIn(200f, tallest).dp)
                            .clip(RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp)).background(MaterialTheme.colorScheme.surface),
                    ) {
                        val drag = rememberDraggableState { moved -> sheet = (sheet - moved / density).coerceIn(200f, tallest) }
                        Box(
                            Modifier.fillMaxWidth().draggable(drag, Orientation.Vertical).padding(vertical = 8.dp)
                                .semantics { contentDescription = "Drag to resize the list" },
                            contentAlignment = Alignment.Center,
                        ) { Box(Modifier.width(40.dp).height(4.dp).clip(CircleShape).background(MaterialTheme.colorScheme.outline)) }
                        Row(
                            Modifier.fillMaxWidth().draggable(drag, Orientation.Vertical).padding(start = 20.dp, end = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text("Viewed by ${story.views.size}", fontSize = 16.sp, color = MaterialTheme.colorScheme.onSurface, modifier = Modifier.weight(1f))
                            TextButton(onClick = { showViews = false }) { Text("Close") }
                        }
                        LazyColumn(Modifier.fillMaxWidth()) {
                            if (story.views.isEmpty()) {
                                item { Text("No views yet", color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(20.dp)) }
                            }
                            // those who reacted first
                            items(story.views.toList().sortedByDescending { it in story.reactions }) { id ->
                                Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp)) {
                                    Text(names[id] ?: "Removed contact", fontSize = 15.sp, color = MaterialTheme.colorScheme.onSurface, modifier = Modifier.weight(1f))
                                    story.reactions[id]?.let { Text(it, fontSize = 18.sp) }
                                }
                            }
                        }
                    }
                }
            } else {
                // The reaction goes to the author's viewer list, and into the chat with them (once for each emoji).
                fun quoted() = Repository.Quote(
                    story.authorId,
                    Envelope.fitUtf8("Story: ${story.text.ifBlank { if (story.video) "video" else "photo" }}", Envelope.MAX_QUOTE_BYTES),
                )
                fun react(emoji: String) {
                    val take = story.reaction == emoji
                    repo.stories.react(story.id, if (take) "" else emoji)
                    if (!take && emoji !in story.told) {
                        repo.sendMessage(story.authorId, emoji, quote = quoted())
                        Toast.makeText(context, "Reaction sent", Toast.LENGTH_SHORT).show()
                    }
                }
                Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
                    reactionChoices.forEach { emoji ->
                        Box(
                            Modifier.size(44.dp).clip(CircleShape)
                                .background(if (story.reaction == emoji) Color.White.copy(alpha = 0.3f) else Color.Transparent)
                                .clickable { react(emoji) },
                            contentAlignment = Alignment.Center,
                        ) { Text(emoji, fontSize = 24.sp) }
                    }
                }
                Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    TextField(
                        value = reply,
                        onValueChange = { if (it.length <= 500) reply = it },
                        placeholder = { Text("Reply") },
                        colors = fieldColors(),
                        shape = RoundedCornerShape(24.dp),
                        modifier = Modifier.weight(1f).onFocusChanged { typing = it.isFocused },
                    )
                    TextButton(
                        enabled = reply.isNotBlank(),
                        onClick = {
                            repo.sendMessage(story.authorId, reply, quote = quoted())
                            reply = ""
                            Toast.makeText(context, "Reply sent", Toast.LENGTH_SHORT).show()
                            onClose()
                        },
                    ) { Text("Send", color = Color.White) }
                }
            }
        }
}

private const val STORY_SHOW_MS = 5_000f

@Composable
private fun EyeIcon(tint: Color) {
    Canvas(Modifier.size(22.dp)) {
        val u = size.width / 24f
        val line = Stroke(width = 2f * u)
        drawPath(
            Path().apply {
                moveTo(2f * u, 12f * u)
                quadraticBezierTo(12f * u, 2f * u, 22f * u, 12f * u)
                quadraticBezierTo(12f * u, 22f * u, 2f * u, 12f * u)
                close()
            },
            tint, style = line,
        )
        drawCircle(tint, radius = 3f * u, center = Offset(12f * u, 12f * u))
    }
}
