package com.offgrid.chat.ui

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** The app's own colour; [dark] is a little brighter so it shows on black. */
class Accent(val name: String, val light: Color, val dark: Color)

/** The look of an open chat: its background and the bubbles of the other person. */
class ChatLook(
    val name: String,
    val lightBg: Color,
    val lightBubble: Color,
    val darkBg: Color,
    val darkBubble: Color,
    val dots: Boolean = false,
)

/** The theme choices made in Settings. Kept on this phone only. */
object Appearance {
    val modes = listOf("Same as phone", "Light", "Dark")

    val accents = listOf(
        Accent("Blue", Color(0xFF2563EB), Color(0xFF3B82F6)),
        Accent("Green", Color(0xFF15803D), Color(0xFF16A34A)),
        Accent("Teal", Color(0xFF0F766E), Color(0xFF0D9488)),
        Accent("Orange", Color(0xFFC2410C), Color(0xFFEA580C)),
        Accent("Pink", Color(0xFFBE185D), Color(0xFFDB2777)),
        Accent("Grey", Color(0xFF475569), Color(0xFF64748B)),
    )

    val chatLooks = listOf(
        ChatLook("Default", Color(0xFFFFFFFF), Color(0xFFF4F4F5), Color(0xFF0A0A0A), Color(0xFF1C1C1E)),
        ChatLook("Cream", Color(0xFFF7F0E3), Color(0xFFFFFFFF), Color(0xFF17130D), Color(0xFF2A241A)),
        ChatLook("Mint", Color(0xFFE6F4EC), Color(0xFFFFFFFF), Color(0xFF0B1611), Color(0xFF17271F)),
        ChatLook("Sky", Color(0xFFE5F0FB), Color(0xFFFFFFFF), Color(0xFF0A121C), Color(0xFF17232F)),
        ChatLook("Rose", Color(0xFFFBEBEF), Color(0xFFFFFFFF), Color(0xFF180E11), Color(0xFF2B1B20)),
        ChatLook("Dots", Color(0xFFF1F1F3), Color(0xFFFFFFFF), Color(0xFF0E0E10), Color(0xFF222226), dots = true),
    )

    var mode by mutableStateOf(0)
        private set
    var accent by mutableStateOf(0)
        private set
    var chat by mutableStateOf(0)
        private set

    fun load(context: Context) {
        val prefs = context.getSharedPreferences("appearance", Context.MODE_PRIVATE)
        mode = prefs.getInt("mode", 0).coerceIn(0, modes.lastIndex)
        accent = prefs.getInt("accent", 0).coerceIn(0, accents.lastIndex)
        chat = prefs.getInt("chat", 0).coerceIn(0, chatLooks.lastIndex)
    }

    fun choose(context: Context, newMode: Int = mode, newAccent: Int = accent, newChat: Int = chat) {
        mode = newMode
        accent = newAccent
        chat = newChat
        context.getSharedPreferences("appearance", Context.MODE_PRIVATE).edit()
            .putInt("mode", newMode).putInt("accent", newAccent).putInt("chat", newChat).apply()
    }

    fun isDark(phoneIsDark: Boolean): Boolean = when (mode) {
        1 -> false
        2 -> true
        else -> phoneIsDark
    }
}

/** Puts the chosen chat theme behind an open chat. */
@Composable
fun ChatTheme(content: @Composable () -> Unit) {
    val look = Appearance.chatLooks[Appearance.chat]
    val scheme = MaterialTheme.colorScheme
    // the app's background says whether it is dark right now
    val dark = scheme.background.red < 0.5f
    val bg = if (dark) look.darkBg else look.lightBg
    val bubble = if (dark) look.darkBubble else look.lightBubble
    MaterialTheme(colorScheme = scheme.copy(background = bg, surface = bg, surfaceVariant = bubble)) {
        Box(Modifier.fillMaxSize().background(bg).chatDots(look.dots, scheme.onSurfaceVariant)) { content() }
    }
}

private fun Modifier.chatDots(on: Boolean, color: Color): Modifier = if (!on) this else drawBehind {
    val step = 22.dp.toPx()
    val r = 1.3.dp.toPx()
    val dot = color.copy(alpha = 0.25f)
    var y = step / 2
    while (y < size.height) {
        var x = step / 2
        while (x < size.width) {
            drawCircle(dot, radius = r, center = Offset(x, y))
            x += step
        }
        y += step
    }
}

@Composable
fun ThemeDialog(context: Context, onDismiss: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val dark = scheme.background.red < 0.5f
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = onDismiss) { Text("Done") } },
        title = { Text("Theme") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text("App theme", fontSize = 14.sp, color = scheme.onSurfaceVariant)
                Appearance.modes.forEachIndexed { i, name ->
                    val on = Appearance.mode == i
                    Text(
                        name,
                        color = if (on) scheme.onPrimary else scheme.onSurface,
                        modifier = Modifier.padding(top = 6.dp).clip(RoundedCornerShape(20.dp))
                            .background(if (on) scheme.primary else scheme.surfaceVariant)
                            .clickable { Appearance.choose(context, newMode = i) }
                            .padding(horizontal = 16.dp, vertical = 8.dp),
                    )
                }
                Text("Colour", fontSize = 14.sp, color = scheme.onSurfaceVariant, modifier = Modifier.padding(top = 16.dp, bottom = 8.dp))
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Appearance.accents.forEachIndexed { i, a ->
                        Box(
                            Modifier.size(40.dp).clip(CircleShape).background(if (dark) a.dark else a.light)
                                .clickable { Appearance.choose(context, newAccent = i) }
                                .semantics { contentDescription = a.name },
                            contentAlignment = Alignment.Center,
                        ) {
                            if (Appearance.accent == i) Text("✓", color = Color.White, fontSize = 18.sp)
                        }
                    }
                }
                Text("Chat theme", fontSize = 14.sp, color = scheme.onSurfaceVariant, modifier = Modifier.padding(top = 16.dp, bottom = 8.dp))
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Appearance.chatLooks.forEachIndexed { i, look ->
                        val on = Appearance.chat == i
                        Column(
                            Modifier.clickable { Appearance.choose(context, newChat = i) },
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            // a tiny chat: one bubble from each side
                            Column(
                                Modifier.width(64.dp).height(84.dp).clip(RoundedCornerShape(10.dp))
                                    .background(if (dark) look.darkBg else look.lightBg)
                                    .chatDots(look.dots, scheme.onSurfaceVariant)
                                    .border(if (on) 2.dp else 1.dp, if (on) scheme.primary else scheme.outline, RoundedCornerShape(10.dp))
                                    .padding(8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Box(Modifier.width(34.dp).height(14.dp).clip(RoundedCornerShape(7.dp)).background(if (dark) look.darkBubble else look.lightBubble))
                                Box(Modifier.align(Alignment.End).width(34.dp).height(14.dp).clip(RoundedCornerShape(7.dp)).background(scheme.primary))
                            }
                            Text(look.name, fontSize = 12.sp, color = if (on) scheme.primary else scheme.onSurface)
                        }
                    }
                }
            }
        },
    )
}
