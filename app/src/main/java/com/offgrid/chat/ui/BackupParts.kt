package com.offgrid.chat.ui

import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.offgrid.chat.data.AutoBackup
import com.offgrid.chat.data.Repository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Reads a backup file the person picks. The text can be large, so it is never put in a text box. */
@Composable
internal fun PickBackupFile(chosen: Boolean, onText: (String) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) {
            scope.launch {
                val text = withContext(Dispatchers.IO) {
                    try {
                        context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
                    } catch (_: Exception) {
                        null
                    } catch (_: OutOfMemoryError) {
                        null
                    }
                }
                if (text == null) Toast.makeText(context, "Could not read that file", Toast.LENGTH_LONG).show() else onText(text)
            }
        }
    }
    TextButton(onClick = { pick.launch(arrayOf("*/*")) }) {
        Text(if (chosen) "Backup file chosen. Tap to change" else "Choose backup file")
    }
}

@Composable
internal fun AutoBackupSection(repo: Repository) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var pass by remember { mutableStateOf("") }
    var again by remember { mutableStateOf("") }
    var on by remember { mutableStateOf(repo.autoBackup.enabled) }
    var tick by remember { mutableStateOf(0) }
    LaunchedEffect(on) {
        while (on) {
            delay(1_000)
            tick++
        }
    }
    val choose = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri: Uri? ->
        if (uri != null) {
            val secret = pass
            scope.launch {
                val error = withContext(Dispatchers.Default) { repo.enableAutoBackup(uri, secret) }
                if (error != null) {
                    Toast.makeText(context, error, Toast.LENGTH_LONG).show()
                } else {
                    on = true
                    pass = ""
                    again = ""
                }
            }
        }
    }
    val dim = MaterialTheme.colorScheme.onSurfaceVariant
    Text("Automatic backup", fontSize = 16.sp)
    Text(
        "Chat messages, contacts, groups and your identity, locked with a passphrase, kept up to date in a folder you choose. " +
            "Files and photos are not included. Anyone with the file and the passphrase can read your chats and pretend to be you.",
        fontSize = 13.sp, color = dim,
    )
    Spacer(Modifier.height(12.dp))
    if (on) {
        // tick makes this read again while the screen is open
        val last = remember(tick) { repo.autoBackup.lastAt }
        val error = remember(tick) { repo.autoBackup.lastError }
        Text(
            error ?: if (last == 0L) "Writing the first backup\u2026" else "On. Last backup: " + SimpleDateFormat("d MMM HH:mm", Locale.getDefault()).format(Date(last)),
            fontSize = 14.sp, color = if (error != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
        )
        Button(onClick = { repo.backUpNow() }) { Text("Back up now") }
        TextButton(onClick = {
            repo.autoBackup.disable()
            on = false
        }) { Text("Turn off") }
    } else {
        TextField(
            value = pass, onValueChange = { pass = it },
            placeholder = { Text("Passphrase (${AutoBackup.MIN_PASSPHRASE}+ characters)") },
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
        Spacer(Modifier.height(12.dp))
        Button(enabled = pass.length >= AutoBackup.MIN_PASSPHRASE && pass == again, onClick = { choose.launch(null) }) {
            Text("Choose folder and turn on")
        }
    }
}
