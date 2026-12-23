package com.offgrid.chat.ui

import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import com.offgrid.chat.data.FileLog
import java.io.File

/** Plays a received or sent video inside the app: play, pause, seek, and speed from the player's settings button. */
class VideoPlayerActivity : ComponentActivity() {
    private var player: ExoPlayer? = null
    private var position = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        position = savedInstanceState?.getLong(KEY_POSITION) ?: 0L
    }

    override fun onStart() {
        super.onStart()
        val path = intent.getStringExtra(EXTRA_PATH) ?: return finish()
        val p = ExoPlayer.Builder(this).build()
        val view = PlayerView(this)
        view.setBackgroundColor(android.graphics.Color.BLACK)
        view.keepScreenOn = true
        view.player = p
        setContentView(view)
        p.addListener(object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                FileLog.add("video", null, "cannot play: ${error.errorCodeName}")
                Toast.makeText(this@VideoPlayerActivity, "This phone cannot play this video. Try Save and another player.", Toast.LENGTH_LONG).show()
            }
        })
        p.setMediaItem(MediaItem.fromUri(Uri.fromFile(File(path))))
        p.seekTo(position)
        p.prepare()
        p.play()
        player = p
    }

    override fun onStop() {
        player?.let {
            position = it.currentPosition
            it.release()
        }
        player = null
        super.onStop()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putLong(KEY_POSITION, player?.currentPosition ?: position)
        super.onSaveInstanceState(outState)
    }

    companion object {
        const val EXTRA_PATH = "path"
        private const val KEY_POSITION = "position"
    }
}
