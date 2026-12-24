package com.offgrid.chat.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.sp

/** What to switch on so the phone does not stop OFFGRID in the background. It only opens system settings. */
@Composable
internal fun KeepRunningDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val maker = android.os.Build.MANUFACTURER.lowercase()
    val steps = when {
        maker.contains("xiaomi") || maker.contains("redmi") || maker.contains("poco") ->
            "1. App settings: turn on Autostart.\n2. Battery saver: choose No restrictions.\n3. In recent apps, lock OFFGRID."
        maker.contains("oppo") || maker.contains("realme") || maker.contains("oneplus") ->
            "1. App settings, Battery usage: allow background activity.\n2. Allow Auto-launch.\n3. In recent apps, lock OFFGRID."
        maker.contains("samsung") ->
            "1. App settings, Battery: choose Unrestricted.\n2. Battery, Background usage limits: keep OFFGRID out of sleeping apps."
        else -> "App settings, Battery: choose Unrestricted or Not optimised."
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Keep OFFGRID running") },
        text = {
            Column {
                Text("Some phones stop apps in the background, and then messages do not arrive. Menu names differ a little between phones.\n", fontSize = 13.sp)
                Text(steps, fontSize = 14.sp)
            }
        },
        confirmButton = {
            TextButton(onClick = { open(context, Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))) }) {
                Text("App settings")
            }
        },
        dismissButton = {
            TextButton(onClick = { open(context, Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }) { Text("Battery list") }
        },
    )
}

private fun open(context: Context, intent: Intent) {
    try {
        context.startActivity(intent)
    } catch (_: Exception) {
        Toast.makeText(context, "Open the phone's Settings, then Apps, then OFFGRID.", Toast.LENGTH_LONG).show()
    }
}
