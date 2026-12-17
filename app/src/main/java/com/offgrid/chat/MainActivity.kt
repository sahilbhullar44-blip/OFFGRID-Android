package com.offgrid.chat

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import com.offgrid.chat.ui.App
import com.offgrid.chat.ui.OffgridTheme

class MainActivity : ComponentActivity() {
    private val repo get() = (application as OffgridApp).repo

    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        super.onCreate(savedInstanceState)
        setContent {
            OffgridTheme {
                Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    App(repo)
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
