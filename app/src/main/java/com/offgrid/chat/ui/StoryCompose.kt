package com.offgrid.chat.ui

import android.net.Uri
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.offgrid.chat.data.Repository
import com.offgrid.chat.mesh.Envelope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** Backgrounds for text stories. The position in this list travels with the story, so only add at the end. */
private val storyColors = listOf(
    0xFF1F6F5F, 0xFF6B4E9B, 0xFF9B4E4E, 0xFF2F5F8F, 0xFF7A5C1E, 0xFF455A64,
    0xFFC62828, 0xFFAD1457, 0xFF6A1B9A, 0xFF283593, 0xFF1565C0, 0xFF00838F,
    0xFF2E7D32, 0xFF9E9D24, 0xFFE65100, 0xFF5D4037, 0xFF212121, 0xFF000000,
)

/** [style] 0 picks one from the story id, the same on every phone. */
internal fun storyColor(id: String, style: Int): Color = Color(
    storyColors.getOrNull(style - 1) ?: storyColors[(id.hashCode() and 0x7fffffff) % 6],
)

@Composable
internal fun GalleryIcon(tint: Color) {
    Canvas(Modifier.size(22.dp)) {
        val u = size.width / 24f
        val line = Stroke(width = 2f * u)
        drawRoundRect(tint, topLeft = Offset(3f * u, 4f * u), size = Size(18f * u, 16f * u), cornerRadius = CornerRadius(3f * u), style = line)
        drawCircle(tint, radius = 1.8f * u, center = Offset(9f * u, 9f * u))
        drawPath(
            Path().apply {
                moveTo(4f * u, 18f * u); lineTo(10f * u, 13f * u); lineTo(13f * u, 16f * u); lineTo(16f * u, 12f * u); lineTo(20f * u, 17f * u)
            },
            tint, style = line,
        )
    }
}

private fun fits(text: String) = text.toByteArray(Charsets.UTF_8).size <= Envelope.MAX_STORY_BYTES

/** Full screen: type on a colour. Emoji come from the keyboard. */
@Composable
internal fun TextStoryComposer(onClose: () -> Unit, onShare: (String, Int) -> Unit) {
    var words by rememberSaveable { mutableStateOf("") }
    var style by rememberSaveable { mutableStateOf(1) }
    val focus = remember { FocusRequester() }
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(Modifier.fillMaxSize().background(storyColor("", style)).imePadding()) {
            Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = onClose) { Text("\u2715", fontSize = 22.sp, color = Color.White) }
                Spacer(Modifier.weight(1f))
                TextButton(onClick = { onShare(words, style) }, enabled = words.isNotBlank()) {
                    Text("Share", fontSize = 17.sp, color = if (words.isNotBlank()) Color.White else Color.White.copy(alpha = 0.4f))
                }
            }
            Box(Modifier.weight(1f).fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
                if (words.isEmpty()) Text("Type a story", fontSize = 28.sp, color = Color.White.copy(alpha = 0.5f))
                BasicTextField(
                    value = words,
                    onValueChange = { if (fits(it)) words = it },
                    textStyle = TextStyle(color = Color.White, fontSize = 28.sp, lineHeight = 36.sp, textAlign = TextAlign.Center),
                    cursorBrush = SolidColor(Color.White),
                    modifier = Modifier.fillMaxWidth().focusRequester(focus),
                )
            }
            LazyRow(
                Modifier.fillMaxWidth().padding(vertical = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 16.dp),
            ) {
                items(storyColors.indices.toList()) { n ->
                    Box(
                        Modifier.size(36.dp).clip(CircleShape).background(Color(storyColors[n]))
                            .border(if (style == n + 1) 3.dp else 1.dp, Color.White, CircleShape)
                            .clickable { style = n + 1 },
                    )
                }
            }
        }
        LaunchedEffect(Unit) {
            delay(150) // the dialog window has to be there before the keyboard can open
            focus.requestFocus()
        }
    }
}

@Composable
private fun preview(repo: Repository, uri: Uri, side: Int): ImageBitmap? {
    val picture by produceState<ImageBitmap?>(null, uri) {
        value = null
        value = withContext(Dispatchers.IO) { repo.stories.preview(uri, side)?.asImageBitmap() }
    }
    return picture
}

/** Full screen: the chosen photos, each with its own caption. */
@Composable
internal fun PhotoStoryComposer(
    repo: Repository,
    photos: List<Uri>,
    onRemove: (Uri) -> Unit,
    onGallery: () -> Unit,
    onCamera: () -> Unit,
    onClose: () -> Unit,
    onShare: (List<Pair<Uri, String>>) -> Unit,
) {
    val captions = remember { mutableStateMapOf<Uri, String>() }
    var picked by remember { mutableStateOf(0) }
    var before by remember { mutableStateOf(photos.size) }
    // show the photo that was just added
    LaunchedEffect(photos.size) {
        if (photos.size > before) picked = before
        before = photos.size
    }
    val index = picked.coerceIn(0, photos.lastIndex)
    val current = photos[index]
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(Modifier.fillMaxSize().background(Color.Black).imePadding()) {
            Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = onClose) { Text("\u2715", fontSize = 22.sp, color = Color.White) }
                Text("${index + 1} of ${photos.size}", fontSize = 14.sp, color = Color.White, modifier = Modifier.weight(1f), textAlign = TextAlign.Center)
                TextButton(onClick = { onRemove(current) }) { Text("Remove", color = Color.White) }
            }
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                preview(repo, current, 1280)?.let { Image(it, contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize()) }
            }
            LazyRow(
                Modifier.fillMaxWidth().padding(vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 12.dp),
            ) {
                items(photos, key = { it.toString() }) { uri ->
                    Box(
                        Modifier.size(56.dp).clip(RoundedCornerShape(8.dp)).background(Color.DarkGray)
                            .border(if (uri == current) 2.dp else 0.dp, if (uri == current) Color.White else Color.Transparent, RoundedCornerShape(8.dp))
                            .clickable { picked = photos.indexOf(uri) },
                    ) {
                        preview(repo, uri, 160)?.let { Image(it, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
                    }
                }
            }
            Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), horizontalArrangement = Arrangement.Center) {
                TextButton(onClick = onGallery) { Text("+ Gallery", color = Color.White) }
                TextButton(onClick = onCamera) { Text("+ Camera", color = Color.White) }
            }
            Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                TextField(
                    value = captions[current].orEmpty(),
                    onValueChange = { if (fits(it)) captions[current] = it },
                    placeholder = { Text("Caption for this photo") },
                    colors = fieldColors(),
                    shape = RoundedCornerShape(24.dp),
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = { onShare(photos.map { it to captions[it].orEmpty() }) }) {
                    Text(if (photos.size == 1) "Share" else "Share ${photos.size}", color = Color.White)
                }
            }
        }
    }
}
