package com.offgrid.chat.ui

import android.view.Gravity
import androidx.compose.ui.window.DialogWindowProvider
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.runtime.SideEffect
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldColors
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

/**
 * Every popup of the app: a rounded card that sits at the bottom, within reach of the thumb.
 * It takes the same arguments as Material's AlertDialog.
 */
@Composable
fun AppDialog(
    onDismissRequest: () -> Unit,
    confirmButton: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    dismissButton: (@Composable () -> Unit)? = null,
    title: (@Composable () -> Unit)? = null,
    text: (@Composable () -> Unit)? = null,
) {
    // read outside the popup: its own window does not report them reliably
    val navigation = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val tallest = (LocalConfiguration.current.screenHeightDp * 0.8f).dp
    Dialog(onDismissRequest = onDismissRequest, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        // only as tall as the card, and placed at the bottom: nothing can end up below the screen
        val view = LocalView.current
        SideEffect { (view.parent as? DialogWindowProvider)?.window?.setGravity(Gravity.BOTTOM) }
        val scheme = MaterialTheme.colorScheme
        Surface(
            shape = RoundedCornerShape(28.dp),
            color = scheme.surfaceContainer,
            contentColor = scheme.onSurface,
            modifier = modifier.fillMaxWidth().padding(start = 8.dp, end = 8.dp, bottom = navigation + 8.dp)
                .heightIn(max = tallest),
        ) {
                // fields and chips inside must stand out from the card
                MaterialTheme(colorScheme = scheme.copy(surfaceVariant = scheme.surfaceContainerHighest)) {
                    Column(Modifier.padding(start = 20.dp, end = 20.dp, top = 20.dp, bottom = 10.dp)) {
                        if (title != null) {
                            ProvideTextStyle(MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold)) {
                                Box(Modifier.padding(bottom = 12.dp)) { title() }
                            }
                        }
                        if (text != null) {
                            CompositionLocalProvider(LocalContentColor provides scheme.onSurfaceVariant) {
                                ProvideTextStyle(MaterialTheme.typography.bodyLarge) {
                                    Box(Modifier.weight(1f, fill = false)) { text() }
                                }
                            }
                        }
                        Row(
                            Modifier.fillMaxWidth().padding(top = 10.dp),
                            horizontalArrangement = Arrangement.End,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            dismissButton?.invoke()
                            confirmButton()
                        }
                    }
                }
            }
    }
}

/** A round letter in place of a photo. */
@Composable
fun Initial(name: String, modifier: Modifier = Modifier) {
    Box(
        modifier.size(40.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primaryContainer),
        contentAlignment = Alignment.Center,
    ) {
        val letter = name.trim().take(1).uppercase()
        Text(letter.ifEmpty { "?" }, color = MaterialTheme.colorScheme.onPrimary, fontSize = 17.sp, fontWeight = FontWeight.Medium)
    }
}

private val attachChoices = listOf("Photo" to "image/*", "Video" to "video/*", "Audio" to "audio/*", "File" to "*/*")

/**
 * The bar under a chat: the text field with the paper clip inside it, and a round Send button.
 * [onAttach] is null while a message is being edited.
 */
@Composable
fun MessageBar(
    value: TextFieldValue,
    onValueChange: (TextFieldValue) -> Unit,
    placeholder: String,
    colors: TextFieldColors,
    editing: Boolean,
    onAttach: ((mime: String) -> Unit)?,
    onSend: () -> Unit,
) {
    var choosing by remember { mutableStateOf(false) }
    val scheme = MaterialTheme.colorScheme
    val canSend = value.text.isNotBlank()
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp),
        verticalAlignment = Alignment.Bottom,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        TextField(
            value = value,
            onValueChange = onValueChange,
            placeholder = { Text(placeholder) },
            colors = colors,
            shape = RoundedCornerShape(28.dp),
            maxLines = 4,
            modifier = Modifier.weight(1f),
            trailingIcon = if (onAttach == null) null else {
                { ClipButton { choosing = true } }
            },
        )
        Box(
            Modifier.padding(bottom = 4.dp).size(48.dp).clip(CircleShape)
                .background(if (canSend) scheme.primaryContainer else scheme.surfaceVariant)
                .clickable(enabled = canSend, onClick = onSend)
                .semantics { contentDescription = if (editing) "Save" else "Send" },
            contentAlignment = Alignment.Center,
        ) {
            val tint = if (canSend) scheme.onPrimary else scheme.onSurfaceVariant
            Canvas(Modifier.size(22.dp)) {
                val line = Stroke(width = 2.2f, cap = StrokeCap.Round, join = StrokeJoin.Round)
                scale(size.width / 24f, pivot = androidx.compose.ui.geometry.Offset.Zero) {
                    if (editing) {
                        drawPath(Path().apply { moveTo(4f, 12.5f); lineTo(10f, 18f); lineTo(20f, 7f) }, tint, style = line)
                    } else {
                        // a paper plane
                        drawPath(
                            Path().apply {
                                moveTo(3f, 4f); lineTo(22f, 12f); lineTo(3f, 20f); lineTo(6f, 12f); close()
                            },
                            tint,
                        )
                    }
                }
            }
        }
    }
    if (choosing && onAttach != null) {
        AppDialog(
            onDismissRequest = { choosing = false },
            title = { Text("Send") },
            text = {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                    attachChoices.forEach { (label, mime) ->
                        Column(
                            Modifier.clip(RoundedCornerShape(16.dp)).clickable {
                                choosing = false
                                onAttach(mime)
                            }.padding(8.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            AttachIcon(label)
                            Text(label, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurface, modifier = Modifier.padding(top = 6.dp))
                        }
                    }
                }
            },
            confirmButton = { androidx.compose.material3.TextButton(onClick = { choosing = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun ClipButton(onClick: () -> Unit) {
    val tint = MaterialTheme.colorScheme.onSurfaceVariant
    Box(
        Modifier.size(44.dp).clip(CircleShape).clickable(onClick = onClick).semantics { contentDescription = "Send a file" },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.size(22.dp)) {
            scale(size.width / 24f, pivot = androidx.compose.ui.geometry.Offset.Zero) {
                drawPath(
                    Path().apply {
                        moveTo(20f, 11f); lineTo(12f, 19f)
                        cubicTo(9f, 22f, 2f, 17f, 6f, 12f)
                        lineTo(14f, 4f)
                        cubicTo(17f, 1f, 22f, 6f, 18f, 9f)
                        lineTo(10f, 17f)
                        cubicTo(8f, 18.5f, 6f, 16.5f, 8f, 14.5f)
                        lineTo(15f, 8f)
                    },
                    tint,
                    style = Stroke(width = 2f, cap = StrokeCap.Round, join = StrokeJoin.Round),
                )
            }
        }
    }
}

@Composable
private fun AttachIcon(kind: String) {
    val colour = MaterialTheme.colorScheme.primaryContainer
    val ink = Color.White
    Box(Modifier.size(56.dp).clip(CircleShape).background(colour), contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(26.dp)) {
            val line = Stroke(width = 2f, cap = StrokeCap.Round, join = StrokeJoin.Round)
            scale(size.width / 24f, pivot = androidx.compose.ui.geometry.Offset.Zero) {
                val path = Path().apply {
                    when (kind) {
                        "Photo" -> {
                            moveTo(3f, 5f); lineTo(21f, 5f); lineTo(21f, 19f); lineTo(3f, 19f); close()
                            moveTo(4f, 17f); lineTo(9f, 11f); lineTo(13f, 15f); lineTo(16f, 12f); lineTo(20f, 17f)
                        }
                        "Video" -> {
                            moveTo(3f, 6f); lineTo(15f, 6f); lineTo(15f, 18f); lineTo(3f, 18f); close()
                            moveTo(15f, 10f); lineTo(21f, 7f); lineTo(21f, 17f); lineTo(15f, 14f)
                        }
                        "Audio" -> {
                            moveTo(9f, 17f); lineTo(9f, 5f); lineTo(19f, 3f); lineTo(19f, 15f)
                            addOval(androidx.compose.ui.geometry.Rect(4f, 15f, 9f, 20f))
                            addOval(androidx.compose.ui.geometry.Rect(14f, 13f, 19f, 18f))
                        }
                        else -> {
                            moveTo(6f, 3f); lineTo(14f, 3f); lineTo(19f, 8f); lineTo(19f, 21f); lineTo(6f, 21f); close()
                            moveTo(14f, 3f); lineTo(14f, 8f); lineTo(19f, 8f)
                        }
                    }
                }
                drawPath(path, ink, style = line)
            }
        }
    }
}
