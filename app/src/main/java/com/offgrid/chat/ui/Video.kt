package com.offgrid.chat.ui

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import android.text.format.Formatter
import android.widget.Toast
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.effect.Presentation
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.VideoEncoderSettings
import com.offgrid.chat.data.FileLog
import com.offgrid.chat.data.Repository
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private class VideoInfo(val uri: Uri, val name: String, val size: Long, val width: Int, val height: Int)

/** Smaller copy: [shortSide] pixels on the shorter edge, at about [bitrate] bits per second. */
private class Quality(val label: String, val shortSide: Int, val bitrate: Int)

private val QUALITIES = listOf(Quality("720p (small, fastest to send)", 720, 2_500_000), Quality("1080p HD", 1080, 6_000_000))

/** Size on screen, after rotation. Null when this is not a readable video. */
private fun readVideo(context: Context, uri: Uri): VideoInfo? {
    if (context.contentResolver.getType(uri)?.startsWith("video/") != true) return null
    var name = "video.mp4"
    var size = 0L
    context.contentResolver.query(uri, null, null, null, null)?.use { c ->
        if (c.moveToFirst()) {
            val ni = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            val si = c.getColumnIndex(OpenableColumns.SIZE)
            if (ni >= 0) c.getString(ni)?.let { name = it }
            if (si >= 0 && !c.isNull(si)) size = c.getLong(si)
        }
    }
    val r = MediaMetadataRetriever()
    return try {
        r.setDataSource(context, uri)
        val w = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toInt() ?: return null
        val h = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toInt() ?: return null
        val turned = (r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toInt() ?: 0) % 180 != 0
        VideoInfo(uri, name, size, if (turned) h else w, if (turned) w else h)
    } catch (_: Exception) {
        null
    } finally {
        r.release()
    }
}

/** Re-encodes on this phone (H.264, HDR turned into normal colours so older phones can play it). Main thread only. */
private suspend fun compress(context: Context, video: VideoInfo, q: Quality, out: File, onProgress: (Int) -> Unit) {
    val result = CompletableDeferred<Unit>()
    val height = if (video.width >= video.height) q.shortSide else (q.shortSide.toLong() * video.height / video.width).toInt() / 2 * 2
    val encoder = DefaultEncoderFactory.Builder(context)
        .setRequestedVideoEncoderSettings(VideoEncoderSettings.Builder().setBitrate(q.bitrate).build())
        .build()
    val transformer = Transformer.Builder(context)
        .setVideoMimeType(MimeTypes.VIDEO_H264)
        .setAudioMimeType(MimeTypes.AUDIO_AAC)
        .setEncoderFactory(encoder)
        .addListener(object : Transformer.Listener {
            override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                result.complete(Unit)
            }

            override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                result.completeExceptionally(exportException)
            }
        })
        .build()
    val item = EditedMediaItem.Builder(MediaItem.fromUri(video.uri))
        .setEffects(Effects(emptyList(), listOf(Presentation.createForHeight(height))))
        .build()
    val composition = Composition.Builder(EditedMediaItemSequence.Builder(item).build())
        .setHdrMode(Composition.HDR_MODE_TONE_MAP_HDR_TO_SDR_USING_OPEN_GL)
        .build()
    var finished = false
    try {
        transformer.start(composition, out.absolutePath)
        val progress = ProgressHolder()
        while (!result.isCompleted) {
            if (transformer.getProgress(progress) == Transformer.PROGRESS_STATE_AVAILABLE) onProgress(progress.progress)
            delay(500)
        }
        result.await()
        finished = true
    } finally {
        if (!finished) {
            transformer.cancel()
            out.delete()
        }
    }
}

/** Sends a picked file. For a video larger than 720p it first asks which quality to send, like other chat apps. */
@Composable
fun rememberFileSender(repo: Repository, chatId: String): (Uri) -> Unit {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var choosing by remember { mutableStateOf<VideoInfo?>(null) }
    var percent by remember { mutableStateOf<Int?>(null) }
    var job by remember { mutableStateOf<Job?>(null) }

    suspend fun send(uri: Uri, name: String? = null) {
        val error = withContext(Dispatchers.IO) { repo.sendFile(chatId, uri, name) }
        if (error != null) Toast.makeText(context, error, Toast.LENGTH_LONG).show()
    }

    fun sendSmaller(video: VideoInfo, q: Quality) {
        choosing = null
        percent = 0
        job = scope.launch {
            val out = File(context.cacheDir, "small_${System.currentTimeMillis()}.mp4")
            try {
                FileLog.add("video", null, "making a ${q.shortSide}p copy of a ${video.width}x${video.height} video, ${video.size} bytes")
                compress(context, video, q, out) { percent = it }
                FileLog.add("video", null, "smaller copy ready: ${out.length()} bytes")
                percent = null
                if (video.size > 0 && out.length() >= video.size) {
                    send(video.uri)
                } else {
                    send(Uri.fromFile(out), video.name.substringBeforeLast('.') + "_${q.shortSide}p.mp4")
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                FileLog.add("video", null, "could not make the smaller copy: $e")
                Toast.makeText(context, "This phone could not shrink the video. You can send the original.", Toast.LENGTH_LONG).show()
                choosing = video
            } finally {
                percent = null
                out.delete()
            }
        }
    }

    choosing?.let { video ->
        AlertDialog(
            onDismissRequest = { choosing = null },
            title = { Text("Send video") },
            text = {
                Column {
                    Text("A smaller copy sends much faster and plays on more phones.")
                    QUALITIES.filter { it.shortSide < minOf(video.width, video.height) }.forEach { q ->
                        TextButton(onClick = { sendSmaller(video, q) }, modifier = Modifier.fillMaxWidth()) { Text(q.label) }
                    }
                    TextButton(
                        onClick = { choosing = null; scope.launch { send(video.uri) } },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("Original (" + Formatter.formatShortFileSize(context, video.size) + ")") }
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = { choosing = null }) { Text("Cancel") } },
        )
    }
    percent?.let { p ->
        AlertDialog(
            onDismissRequest = {},
            title = { Text("Making a smaller video") },
            text = {
                Column {
                    Text("$p%  Keep this screen open.")
                    LinearProgressIndicator(progress = { p / 100f }, modifier = Modifier.fillMaxWidth().padding(top = 12.dp))
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = { job?.cancel(); percent = null }) { Text("Cancel") } },
        )
    }

    return { uri ->
        scope.launch {
            val video = withContext(Dispatchers.IO) { try { readVideo(context, uri) } catch (_: Exception) { null } }
            if (video != null && minOf(video.width, video.height) > QUALITIES.first().shortSide) choosing = video else send(uri)
        }
    }
}
