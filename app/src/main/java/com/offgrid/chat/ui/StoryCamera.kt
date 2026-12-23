package com.offgrid.chat.ui

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.view.LifecycleCameraController
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import java.io.File

/** The camera for stories: take a photo (front or back, with flash), or go to the gallery or to a text story. */
@Composable
internal fun StoryCamera(onPhoto: (Uri) -> Unit, onGallery: () -> Unit, onText: () -> Unit, onClose: () -> Unit) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    var allowed by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
    }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed = it }
    LaunchedEffect(Unit) { if (!allowed) ask.launch(Manifest.permission.CAMERA) }
    var front by rememberSaveable { mutableStateOf(false) }
    var flash by rememberSaveable { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    val controller = remember { LifecycleCameraController(context) }

    DisposableEffect(allowed) {
        if (allowed) controller.bindToLifecycle(owner)
        onDispose { controller.unbind() }
    }
    LaunchedEffect(front, flash) {
        try {
            controller.cameraSelector = if (front) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA
        } catch (_: Exception) {
            front = false // this phone has no such camera
        }
        controller.imageCaptureFlashMode = if (flash) ImageCapture.FLASH_MODE_ON else ImageCapture.FLASH_MODE_OFF
    }

    fun shoot() {
        if (busy || !allowed) return
        busy = true
        fun failed() {
            busy = false
            Toast.makeText(context, "Could not take the photo", Toast.LENGTH_SHORT).show()
        }
        try {
            val dir = File(context.cacheDir, "camera").apply { mkdirs() }
            val file = File(dir, "shot_${System.currentTimeMillis()}.jpg")
            controller.takePicture(
                ImageCapture.OutputFileOptions.Builder(file).build(),
                ContextCompat.getMainExecutor(context),
                object : ImageCapture.OnImageSavedCallback {
                    override fun onImageSaved(outputFileResults: ImageCapture.OutputFileResults) {
                        busy = false
                        onPhoto(Uri.fromFile(file))
                    }

                    override fun onError(exception: ImageCaptureException) = failed()
                },
            )
        } catch (_: Exception) {
            failed()
        }
    }

    BackHandler(onBack = onClose)
    Column(Modifier.fillMaxSize().background(Color.Black)) {
        Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onClose) { Text("\u2715", fontSize = 22.sp, color = Color.White) }
            Box(Modifier.weight(1f))
            TextButton(onClick = { flash = !flash }) { Text(if (flash) "Flash on" else "Flash off", color = Color.White) }
        }
        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
            if (allowed) {
                AndroidView(
                    factory = {
                        PreviewView(it).apply {
                            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
                            this.controller = controller
                        }
                    },
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                TextButton(onClick = { ask.launch(Manifest.permission.CAMERA) }) { Text("Allow the camera", color = Color.White) }
            }
        }
        Row(
            Modifier.fillMaxWidth().padding(vertical = 12.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier.size(52.dp).clip(CircleShape).background(Color.DarkGray).clickable(onClick = onGallery)
                    .semantics { contentDescription = "Gallery" },
                contentAlignment = Alignment.Center,
            ) { GalleryIcon(Color.White) }
            Box(
                Modifier.size(72.dp).clip(CircleShape).border(4.dp, Color.White, CircleShape).padding(8.dp).clip(CircleShape)
                    .background(if (busy) Color.Gray else Color.White).clickable { shoot() }
                    .semantics { contentDescription = "Take photo" },
            )
            Box(
                Modifier.size(52.dp).clip(CircleShape).background(Color.DarkGray).clickable { front = !front }
                    .semantics { contentDescription = "Switch camera" },
                contentAlignment = Alignment.Center,
            ) { Text("\u21BB", fontSize = 26.sp, color = Color.White) }
        }
        Row(Modifier.fillMaxWidth().padding(bottom = 8.dp), horizontalArrangement = Arrangement.Center) {
            TextButton(onClick = {}) { Text("Photo", color = Color.White, fontSize = 15.sp) }
            TextButton(onClick = onText) { Text("Text", color = Color.White.copy(alpha = 0.6f), fontSize = 15.sp) }
        }
    }
}
