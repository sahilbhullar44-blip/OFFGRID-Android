package com.offgrid.chat.ui

import android.content.Context
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** The app's own colour. [dark] is softer for dark mode, [darkBubble] deeper for large message bubbles. */
class Accent(val name: String, val light: Color, val dark: Color, val darkBubble: Color)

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
        Accent("Blue", Color(0xFF2563EB), Color(0xFF4A80E0), Color(0xFF2A5298)),
        Accent("Green", Color(0xFF15803D), Color(0xFF2E9E6A), Color(0xFF1F6B48)),
        Accent("Teal", Color(0xFF0F766E), Color(0xFF23958A), Color(0xFF1B645E)),
        Accent("Orange", Color(0xFFC2410C), Color(0xFFD0672F), Color(0xFF8F451F)),
        Accent("Pink", Color(0xFFBE185D), Color(0xFFD4527F), Color(0xFF8E3458)),
        Accent("Grey", Color(0xFF475569), Color(0xFF6B7A8F), Color(0xFF424D5E)),
    )

    val chatLooks = listOf(
        ChatLook("Default", Color(0xFFFFFFFF), Color(0xFFF4F4F5), Color(0xFF111318), Color(0xFF22262E)),
        ChatLook("Cream", Color(0xFFF7F0E3), Color(0xFFFFFFFF), Color(0xFF191612), Color(0xFF2C2720)),
        ChatLook("Mint", Color(0xFFE6F4EC), Color(0xFFFFFFFF), Color(0xFF101815), Color(0xFF1F2B26)),
        ChatLook("Sky", Color(0xFFE5F0FB), Color(0xFFFFFFFF), Color(0xFF0F1721), Color(0xFF1E2937)),
        ChatLook("Rose", Color(0xFFFBEBEF), Color(0xFFFFFFFF), Color(0xFF1A1316), Color(0xFF2D2327)),
        ChatLook("Dots", Color(0xFFF1F1F3), Color(0xFFFFFFFF), Color(0xFF111318), Color(0xFF24282F), dots = true),
    )

    var mode by mutableStateOf(0)
        private set
    var accent by mutableStateOf(0)
        private set
    var chat by mutableStateOf(0)
        private set

    /** The open chat's background, so the status and navigation bar areas can match it. */
    var bars by mutableStateOf<Color?>(null)

    /** The colours in use now. */
    fun accentColors(): Accent = accents[accent]

    private fun prefs(context: Context) = context.getSharedPreferences("appearance", Context.MODE_PRIVATE)

    fun load(context: Context) {
        val prefs = prefs(context)
        mode = prefs.getInt("mode", 0).coerceIn(0, modes.lastIndex)
        accent = prefs.getInt("accent", 0).takeIf { it in accents.indices } ?: 0
        chat = prefs.getInt("chat", 0).takeIf { it in chatLooks.indices } ?: 0
    }

    fun choose(
        context: Context,
        newMode: Int = mode,
        newAccent: Int = accent,
        newChat: Int = chat,
    ) {
        mode = newMode
        accent = newAccent
        chat = newChat
        prefs(context).edit()
            .putInt("mode", newMode).putInt("accent", newAccent).putInt("chat", newChat).apply()
    }

    fun isDark(phoneIsDark: Boolean): Boolean = when (mode) {
        1 -> false
        2 -> true
        else -> phoneIsDark
    }
}

/** Puts the chosen chat theme behind an open chat (and behind the preview on the Theme page). */
@Composable
fun ChatTheme(modifier: Modifier = Modifier.fillMaxSize(), fillBars: Boolean = false, content: @Composable () -> Unit) {
    val chat = Appearance.chat
    val accent = Appearance.accentColors()
    // the app's background says whether it is dark right now
    val appDark = MaterialTheme.colorScheme.background.red < 0.5f
    val dark = appDark
    val scheme = appScheme(dark, accent)
    val look = Appearance.chatLooks[chat]
    val bg = if (dark) look.darkBg else look.lightBg
    val bubble = if (dark) look.darkBubble else look.lightBubble
    if (fillBars) {
        DisposableEffect(bg) {
            Appearance.bars = bg
            onDispose { Appearance.bars = null }
        }
    }
    MaterialTheme(colorScheme = scheme.copy(background = bg, surface = bg, surfaceVariant = bubble)) {
        CompositionLocalProvider(LocalContentColor provides scheme.onBackground) {
            Box(modifier.background(bg).chatDots(look.dots, scheme.onSurfaceVariant)) {
                content()
            }
        }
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

/** Settings, Theme: a full page with a live preview on top. */
@Composable
fun ThemeScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val scheme = MaterialTheme.colorScheme
    val dark = scheme.background.red < 0.5f
    @Composable
    fun Heading(text: String) {
        Text(
            text, fontSize = 13.sp, fontWeight = FontWeight.Medium, color = scheme.primary,
            modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 20.dp, bottom = 8.dp),
        )
    }

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBack) { Text("←", fontSize = 22.sp) }
            Text("Theme", fontSize = 18.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
        }
        HorizontalDivider(color = scheme.outline)
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
            // how a chat looks with the choices below
            ChatTheme(
                Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 16.dp).clip(RoundedCornerShape(18.dp))
                    .border(1.dp, scheme.outline, RoundedCornerShape(18.dp)),
            ) {
                val chatScheme = MaterialTheme.colorScheme
                Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "Are you near the library?", fontSize = 14.sp, color = chatScheme.onSurface,
                        modifier = Modifier.clip(RoundedCornerShape(16.dp)).background(chatScheme.surfaceVariant)
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                    )
                    Text(
                        "Yes, coming in 5 minutes", fontSize = 14.sp, color = chatScheme.onPrimary,
                        modifier = Modifier.align(Alignment.End).clip(RoundedCornerShape(16.dp))
                            .background(chatScheme.primaryContainer)
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                    )
                }
            }

            Heading("App theme")
            Appearance.modes.forEachIndexed { i, name ->
                Row(
                    Modifier.fillMaxWidth().clickable { Appearance.choose(context, newMode = i) }
                        .padding(horizontal = 20.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(name, fontSize = 16.sp, modifier = Modifier.weight(1f))
                    if (Appearance.mode == i) Text("✓", fontSize = 18.sp, color = scheme.primary)
                }
                HorizontalDivider(color = scheme.outline, modifier = Modifier.padding(start = 20.dp))
            }

            Heading("Colour")
            Row(
                Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 20.dp),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Appearance.accents.forEachIndexed { i, a ->
                    Column(
                        Modifier.clickable { Appearance.choose(context, newAccent = i) },
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Box(
                            Modifier.size(46.dp).clip(CircleShape).background(if (dark) a.dark else a.light),
                            contentAlignment = Alignment.Center,
                        ) {
                            if (Appearance.accent == i) Text("✓", color = Color.White, fontSize = 20.sp)
                        }
                        Text(a.name, fontSize = 12.sp, color = scheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))
                    }
                }
            }

            Heading("Chat theme")
            Row(
                Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 20.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Appearance.chatLooks.forEachIndexed { i, item ->
                    val on = Appearance.chat == i
                    Column(
                        Modifier.clickable { Appearance.choose(context, newChat = i) },
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        // a tiny chat: one bubble from each side
                        Column(
                            Modifier.width(74.dp).height(104.dp).clip(RoundedCornerShape(12.dp))
                                .background(if (dark) item.darkBg else item.lightBg)
                                .chatDots(item.dots, scheme.onSurfaceVariant)
                                .border(if (on) 2.dp else 1.dp, if (on) scheme.primary else scheme.outline, RoundedCornerShape(12.dp))
                                .padding(9.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Box(Modifier.width(40.dp).height(16.dp).clip(RoundedCornerShape(8.dp)).background(if (dark) item.darkBubble else item.lightBubble))
                            Box(Modifier.align(Alignment.End).width(40.dp).height(16.dp).clip(RoundedCornerShape(8.dp)).background(scheme.primaryContainer))
                        }
                        Text(item.name, fontSize = 12.sp, color = if (on) scheme.primary else scheme.onSurface, modifier = Modifier.padding(top = 4.dp))
                    }
                }
            }
            Text(
                "These change only your phone.", fontSize = 12.sp, color = scheme.onSurfaceVariant,
                modifier = Modifier.padding(20.dp),
            )
        }
    }
}
