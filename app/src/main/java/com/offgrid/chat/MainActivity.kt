package com.offgrid.chat

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import com.offgrid.chat.ui.App
import com.offgrid.chat.ui.Appearance
import com.offgrid.chat.ui.OffgridTheme

class MainActivity : ComponentActivity() {
    private val repo get() = (application as OffgridApp).repo

    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        super.onCreate(savedInstanceState)
        // Android 15+ always draws behind the system bars; the app pads itself so nothing is hidden.
        enableEdgeToEdge()
        Appearance.load(this)
        setContent {
            OffgridTheme {
                Surface(modifier = Modifier.fillMaxSize(), color = Appearance.bars ?: MaterialTheme.colorScheme.background) {
                    Box(Modifier.fillMaxSize().systemBarsPadding().imePadding()) {
                        App(repo)
                    }
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        repo.appInForeground = true
    }

    override fun onStop() {
        repo.appInForeground = false
        super.onStop()
    }
}
