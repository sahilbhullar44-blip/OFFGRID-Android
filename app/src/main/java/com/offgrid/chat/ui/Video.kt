package com.offgrid.chat.ui

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.PowerManager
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
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationCompat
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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

internal class VideoInfo(val uri: Uri, val name: String, val size: Long, val width: Int, val height: Int)

/** Smaller copy: [shortSide] pixels on the shorter edge, at about [bitrate] bits per second. */
internal class Quality(val label: String, val shortSide: Int, val bitrate: Int)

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

/** The first [clipMs] of a video, small enough for a story. Main thread only. False if this phone cannot read it. */
internal suspend fun storyVideo(context: Context, uri: Uri, out: File, clipMs: Long): Boolean = try {
    val video = withContext(Dispatchers.IO) { readVideo(context, uri) }
    if (video == null) {
        false
    } else {
        val side = minOf(480, video.width, video.height) / 2 * 2
        compress(context, video, Quality("", side, 900_000), out, {}, clipMs)
        true
    }
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    FileLog.add("story", null, "could not prepare the video: $e")
    false
}

/** Sends a picked file. For a video larger than 720p it first asks which quality to send, like other chat apps. */
@Composable
fun rememberFileSender(repo: Repository, chatId: String): (Uri) -> Unit {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var choosing by remember { mutableStateOf<VideoInfo?>(null) }
    var hidden by remember(chatId) { mutableStateOf(false) }
    val jobs by VideoJobs.jobs.collectAsState()

    choosing?.let { video ->
        AlertDialog(
            onDismissRequest = { choosing = null },
            title = { Text("Send video") },
            text = {
                Column {
                    Text("A smaller copy sends much faster and plays on more phones.")
                    QUALITIES.filter { it.shortSide < minOf(video.width, video.height) }.forEach { q ->
                        TextButton(
                            onClick = { choosing = null; hidden = false; VideoJobs.start(context, repo, chatId, video, q) },
                            modifier = Modifier.fillMaxWidth(),
                        ) { Text(q.label) }
                    }
                    TextButton(
                        onClick = { choosing = null; scope.launch { sendPicked(context, repo, chatId, video.uri) } },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("Original (" + Formatter.formatShortFileSize(context, video.size) + ")") }
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = { choosing = null }) { Text("Cancel") } },
        )
    }
    val mine = jobs.filter { it.chatId == chatId }
    if (!hidden) mine.firstOrNull()?.let { job ->
        AlertDialog(
            onDismissRequest = { hidden = true },
            title = { Text("Making a smaller video") },
            text = {
                Column {
                    Text("${job.percent}%" + (if (mine.size > 1) "  (${mine.size - 1} more waiting)" else "") + "  It carries on if you hide this, and sends by itself.")
                    LinearProgressIndicator(progress = { job.percent / 100f }, modifier = Modifier.fillMaxWidth().padding(top = 12.dp))
                }
            },
            confirmButton = { TextButton(onClick = { hidden = true }) { Text("Hide") } },
            dismissButton = { TextButton(onClick = { VideoJobs.cancel(job.id) }) { Text("Cancel video") } },
        )
    }

    return { uri ->
        scope.launch {
            val video = withContext(Dispatchers.IO) { try { readVideo(context, uri) } catch (_: Exception) { null } }
            if (video != null && minOf(video.width, video.height) > QUALITIES.first().shortSide) choosing = video else sendPicked(context, repo, chatId, uri)
        }
    }
}

private suspend fun sendPicked(context: Context, repo: Repository, chatId: String, uri: Uri, name: String? = null) {
    val error = withContext(Dispatchers.IO) { repo.sendFile(chatId, uri, name) }
    if (error != null) Toast.makeText(context.applicationContext, error, Toast.LENGTH_LONG).show()
}

class VideoJob(val id: Long, val chatId: String, val percent: Int)

/**
 * Shrinks videos one after the other, independent of any screen: leaving the chat or the app does not stop it. The mesh
 * foreground service keeps the process alive; a wake lock keeps the processor on while the screen is off.
 */
object VideoJobs {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val oneAtATime = Mutex()
    private val running = HashMap<Long, Job>()
    private var nextId = System.currentTimeMillis()
    private val _jobs = MutableStateFlow<List<VideoJob>>(emptyList())
    val jobs: StateFlow<List<VideoJob>> = _jobs.asStateFlow()

    fun cancel(id: Long) {
        cancelled.add(id)
        running[id]?.cancel()
    }

    private val cancelled = HashSet<Long>()

    private fun prefs(context: Context) = context.getSharedPreferences("video_jobs", Context.MODE_PRIVATE)
    private fun source(context: Context, id: Long) = File(File(context.filesDir, "video_jobs").apply { mkdirs() }, "$id.src")

    /** tries|chat|shortSide|bitrate|size|width|height|name */
    private fun save(context: Context, id: Long, chatId: String, video: VideoInfo, q: Quality, tries: Int) {
        prefs(context).edit().putString("$id", listOf(tries, chatId, q.shortSide, q.bitrate, video.size, video.width, video.height, video.name).joinToString("|")).commit()
    }

    /** Videos that were not finished when the app was closed or stopped by the phone start again. Main thread. */
    fun resume(context: Context, repo: Repository) {
        val app = context.applicationContext
        prefs(app).all.forEach { (key, value) ->
            val id = key.toLongOrNull() ?: return@forEach
            if (running.containsKey(id)) return@forEach
            val f = (value as? String)?.split("|", limit = 8)
            val src = source(app, id)
            // a video that keeps crashing the app is given up after a few tries
            if (f == null || f.size < 8 || !src.exists() || f[0].toInt() >= 5) {
                prefs(app).edit().remove(key).commit()
                src.delete()
                return@forEach
            }
            FileLog.add("video", null, "carrying on with a video that was interrupted")
            val video = VideoInfo(Uri.fromFile(src), f[7], f[4].toLong(), f[5].toInt(), f[6].toInt())
            start(app, repo, f[1], video, Quality("", f[2].toInt(), f[3].toInt()), id, f[0].toInt() + 1)
        }
    }

    /** Our own copy of the picked video, so the job no longer depends on the screen that picked it. */
    private suspend fun keepCopy(context: Context, id: Long, video: VideoInfo): VideoInfo = withContext(Dispatchers.IO) {
        val target = source(context, id)
        if (video.uri == Uri.fromFile(target)) return@withContext video
        if (context.filesDir.usableSpace < video.size * 2 + 100_000_000L) return@withContext video
        try {
            val input = context.contentResolver.openInputStream(video.uri) ?: return@withContext video
            input.use { src ->
                target.outputStream().use { dst ->
                    val buf = ByteArray(256 * 1024)
                    while (true) {
                        ensureActive()
                        val n = src.read(buf)
                        if (n < 0) break
                        dst.write(buf, 0, n)
                    }
                }
            }
            VideoInfo(Uri.fromFile(target), video.name, video.size, video.width, video.height)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            FileLog.add("video", null, "could not keep a copy, the app must stay open: $e")
            target.delete()
            video
        }
    }

    internal fun start(context: Context, repo: Repository, chatId: String, picked: VideoInfo, q: Quality, resumed: Long? = null, tries: Int = 1) {
        val app = context.applicationContext
        val id = resumed ?: ++nextId
        _jobs.update { it + VideoJob(id, chatId, 0) }
        val job = scope.launch(start = CoroutineStart.LAZY) {
            val out = File(app.cacheDir, "small_${System.currentTimeMillis()}_$id.mp4")
            val lock = (app.getSystemService(Context.POWER_SERVICE) as PowerManager)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "offgrid:video")
            var video = picked
            try {
                video = keepCopy(app, id, picked)
                if (video.uri == Uri.fromFile(source(app, id))) save(app, id, chatId, video, q, tries)
                oneAtATime.withLock {
                    lock.acquire(60 * 60_000L)
                    FileLog.add("video", null, "making a ${q.shortSide}p copy of a ${video.width}x${video.height} video, ${video.size} bytes")
                    notify(app, "Making a smaller video", 0)
                    var shown = 0
                    compress(app, video, q, out) { p ->
                        _jobs.update { list -> list.map { if (it.id == id) VideoJob(id, chatId, p) else it } }
                        if (p != shown) {
                            shown = p
                            notify(app, "Making a smaller video", p)
                        }
                    }
                    FileLog.add("video", null, "smaller copy ready: ${out.length()} bytes")
                    if (video.size > 0 && out.length() >= video.size) {
                        sendPicked(app, repo, chatId, video.uri, video.name)
                    } else {
                        sendPicked(app, repo, chatId, Uri.fromFile(out), video.name.substringBeforeLast('.') + "_${q.shortSide}p.mp4")
                    }
                    notify(app, null, 0)
                }
                forget(app, id)
            } catch (e: CancellationException) {
                if (id in cancelled) forget(app, id)
                FileLog.add("video", null, "video cancelled")
                notify(app, null, 0)
                throw e
            } catch (e: Exception) {
                forget(app, id)
                FileLog.add("video", null, "could not make the smaller copy: $e")
                notify(app, "Video was not sent. Open the chat and send the original.", -1)
                Toast.makeText(app, "This phone could not shrink the video. You can send the original.", Toast.LENGTH_LONG).show()
            } finally {
                if (lock.isHeld) lock.release()
                out.delete()
                running.remove(id)
                _jobs.update { list -> list.filter { it.id != id } }
            }
        }
        running[id] = job
        job.start()
    }

    private fun forget(context: Context, id: Long) {
        prefs(context).edit().remove("$id").commit()
        source(context, id).delete()
    }

    /** [text] null removes the notification; [percent] below zero shows the text without a progress bar. */
    private fun notify(context: Context, text: String?, percent: Int) {
        try {
            val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (text == null) {
                manager.cancel(NOTIFICATION_ID)
                return
            }
            manager.createNotificationChannel(NotificationChannel(CHANNEL, "Video sending", NotificationManager.IMPORTANCE_LOW))
            val open = context.packageManager.getLaunchIntentForPackage(context.packageName)
            val builder = NotificationCompat.Builder(context, CHANNEL)
                .setSmallIcon(android.R.drawable.stat_sys_upload)
                .setContentTitle(text)
                .setOnlyAlertOnce(true)
                .setContentIntent(open?.let { PendingIntent.getActivity(context, 0, it, PendingIntent.FLAG_IMMUTABLE) })
            if (percent >= 0) builder.setProgress(100, percent, false).setOngoing(true) else builder.setAutoCancel(true)
            manager.notify(NOTIFICATION_ID, builder.build())
        } catch (_: Exception) {
        }
    }

    private const val CHANNEL = "video"
    private const val NOTIFICATION_ID = 7301
}

/** Re-encodes on this phone (H.264, HDR turned into normal colours so older phones can play it). Main thread only. */
private suspend fun compress(context: Context, video: VideoInfo, q: Quality, out: File, onProgress: (Int) -> Unit, clipMs: Long? = null) {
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
    val source = MediaItem.Builder().setUri(video.uri)
    if (clipMs != null) source.setClippingConfiguration(MediaItem.ClippingConfiguration.Builder().setEndPositionMs(clipMs).build())
    val item = EditedMediaItem.Builder(source.build())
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
