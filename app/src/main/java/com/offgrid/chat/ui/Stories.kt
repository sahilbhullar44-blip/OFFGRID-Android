package com.offgrid.chat.ui

import android.graphics.BitmapFactory
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.material3.AlertDialog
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
import androidx.compose.runtime.rememberCoroutineScope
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
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.offgrid.chat.data.Repository
import com.offgrid.chat.data.Story
import com.offgrid.chat.mesh.Envelope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private fun storyTime(ts: Long) = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(ts))

@Composable
fun StoriesScreen(repo: Repository) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val all by repo.stories.stories.collectAsState()
    val contacts by repo.contacts.collectAsState()
    val names = remember(contacts) { contacts.associate { it.idHex to it.name } }
    var writing by remember { mutableStateOf(false) }
    var draft by remember { mutableStateOf("") }
    var photo by remember { mutableStateOf<android.net.Uri?>(null) }
    var caption by remember { mutableStateOf("") }
    var viewing by remember { mutableStateOf<String?>(null) } // author id
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri -> photo = uri }
    fun say(text: String) = Toast.makeText(context, text, Toast.LENGTH_SHORT).show()

    val live = all.filter { !it.expired() }.sortedBy { it.ts }
    val mine = live.filter { it.mine }
    // a photo that has not arrived yet is not shown until the picture is here
    val others = live.filter { !it.mine && it.authorId in names && (!it.photo || it.path != null) }
        .groupBy { it.authorId }.entries.sortedByDescending { e -> e.value.last().ts }

    Column(Modifier.fillMaxSize()) {
        Text("Stories", fontSize = 22.sp, fontWeight = FontWeight.Medium, modifier = Modifier.padding(start = 20.dp, top = 16.dp, bottom = 8.dp))
        Row(Modifier.padding(horizontal = 12.dp)) {
            TextButton(onClick = { writing = true }) { Text("+ Text") }
            TextButton(onClick = { pick.launch("image/*") }) { Text("+ Photo") }
        }
        LazyColumn(Modifier.fillMaxSize()) {
            if (mine.isNotEmpty()) {
                item {
                    val views = mine.flatMap { it.views }.toSet().size
                    StoryRow("My story", "${mine.size} \u00b7 seen by $views", fresh = false) { viewing = mine.first().authorId }
                }
            }
            items(others, key = { it.key }) { (author, list) ->
                StoryRow(names[author].orEmpty(), "${list.size} \u00b7 ${storyTime(list.last().ts)}", fresh = list.any { !it.seen }) { viewing = author }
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

    if (writing) {
        AlertDialog(
            onDismissRequest = { writing = false },
            title = { Text("Text story") },
            text = {
                TextField(
                    value = draft,
                    onValueChange = { if (it.toByteArray(Charsets.UTF_8).size <= Envelope.MAX_STORY_BYTES) draft = it },
                    placeholder = { Text("Shown to saved contacts nearby for 24 hours") },
                    colors = fieldColors(),
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    val error = repo.stories.postText(draft)
                    if (error != null) say(error) else {
                        draft = ""
                        writing = false
                    }
                }) { Text("Share") }
            },
            dismissButton = { TextButton(onClick = { writing = false }) { Text("Cancel") } },
        )
    }

    photo?.let { uri ->
        AlertDialog(
            onDismissRequest = { photo = null },
            title = { Text("Photo story") },
            text = {
                TextField(
                    value = caption,
                    onValueChange = { if (it.toByteArray(Charsets.UTF_8).size <= Envelope.MAX_STORY_BYTES) caption = it },
                    placeholder = { Text("Caption (optional)") },
                    colors = fieldColors(),
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    val words = caption
                    photo = null
                    caption = ""
                    scope.launch {
                        val error = withContext(Dispatchers.IO) { repo.stories.postPhoto(uri, words) }
                        say(error ?: "Story shared")
                    }
                }) { Text("Share") }
            },
            dismissButton = { TextButton(onClick = { photo = null }) { Text("Cancel") } },
        )
    }

    viewing?.let { author ->
        val list = live.filter { it.authorId == author && (!it.photo || it.path != null) }
        if (list.isEmpty()) {
            viewing = null
        } else {
            val isMine = list.first().mine
            StoryViewer(
                repo, list, if (isMine) "My story" else names[author].orEmpty(), names,
                onClose = { viewing = null },
            )
        }
    }
}

@Composable
private fun StoryRow(title: String, under: String, fresh: Boolean, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 20.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        val ring = if (fresh) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline
        Box(Modifier.size(46.dp).clip(CircleShape).background(ring), contentAlignment = Alignment.Center) {
            Box(Modifier.size(40.dp).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceVariant), contentAlignment = Alignment.Center) {
                Text(title.take(1).uppercase(), fontSize = 17.sp)
            }
        }
        Spacer(Modifier.size(14.dp))
        Column {
            Text(title, fontSize = 16.sp)
            Text(under, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** Full screen. Tap for the next one; the last tap closes. */
@Composable
private fun StoryViewer(repo: Repository, list: List<Story>, title: String, names: Map<String, String>, onClose: () -> Unit) {
    var at by remember { mutableStateOf(list.indexOfFirst { !it.mine && !it.seen }.coerceAtLeast(0)) }
    val index = at.coerceIn(0, list.lastIndex)
    val story = list[index]
    LaunchedEffect(story.id) { repo.stories.markSeen(story.id) }
    val picture by produceState<ImageBitmap?>(null, story.path) {
        value = withContext(Dispatchers.IO) { story.path?.let { BitmapFactory.decodeFile(it)?.asImageBitmap() } }
    }
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(
            Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)
                .clickable { if (index >= list.lastIndex) onClose() else at = index + 1 }.padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(title, fontSize = 17.sp, color = MaterialTheme.colorScheme.onSurface)
                    Text("${index + 1} of ${list.size} \u00b7 ${storyTime(story.ts)}", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (story.mine) TextButton(onClick = { repo.stories.delete(story.id) }) { Text("Delete") }
                TextButton(onClick = onClose) { Text("Close") }
            }
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                if (story.photo) {
                    picture?.let { Image(it, contentDescription = story.text, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize()) }
                } else {
                    Text(story.text, fontSize = 26.sp, textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurface)
                }
            }
            if (story.photo && story.text.isNotEmpty()) {
                Text(story.text, fontSize = 16.sp, textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurface)
            }
            if (story.mine) {
                val who = story.views.mapNotNull { names[it] }.joinToString()
                Column(verticalArrangement = Arrangement.spacedBy(2.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(if (who.isEmpty()) "Not seen yet" else "Seen by $who", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text("Received by ${story.got.size}", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}
