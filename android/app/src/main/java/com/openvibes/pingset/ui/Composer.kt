package com.openvibes.pingset.ui

import android.content.Context
import android.media.MediaRecorder
import android.os.Build
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.AddCircleOutline
import androidx.compose.material.icons.rounded.AttachFile
import androidx.compose.material.icons.rounded.CameraAlt
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.EmojiEmotions
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.openvibes.pingset.data.Message
import com.openvibes.pingset.data.StickerRef
import com.openvibes.pingset.data.formatDuration
import com.openvibes.pingset.data.previewText
import kotlinx.coroutines.delay
import java.io.File

/** Records AAC in an .m4a container (uploaded as `category=audio`). */
class VoiceRecorder(private val ctx: Context) {
    private var recorder: MediaRecorder? = null
    private var file: File? = null
    private var startedAt = 0L

    fun start(): Boolean {
        return try {
            val f = File(ctx.cacheDir, "voice-${System.currentTimeMillis()}.m4a")
            @Suppress("DEPRECATION")
            val r = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(ctx) else MediaRecorder()
            r.setAudioSource(MediaRecorder.AudioSource.MIC)
            r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            r.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            r.setAudioEncodingBitRate(64_000)
            r.setAudioSamplingRate(44_100)
            r.setOutputFile(f.absolutePath)
            r.prepare()
            r.start()
            recorder = r
            file = f
            startedAt = System.currentTimeMillis()
            true
        } catch (_: Exception) {
            cancel()
            false
        }
    }

    /** Returns the finished file and its length, or null if nothing usable was recorded. */
    fun finish(): Pair<File, Long>? {
        val r = recorder ?: return null
        val f = file
        val ms = System.currentTimeMillis() - startedAt
        recorder = null
        file = null
        return try {
            r.stop()
            r.release()
            if (f != null && f.length() > 0 && ms >= 600) f to ms else { f?.delete(); null }
        } catch (_: Exception) {
            runCatching { r.release() }
            f?.delete()
            null
        }
    }

    fun cancel() {
        recorder?.let { runCatching { it.stop() }; runCatching { it.release() } }
        recorder = null
        file?.delete()
        file = null
    }
}

class ComposerActions(
    val onSend: () -> Unit,
    val onAttach: () -> Unit,
    val onSticker: () -> Unit,
    val onCancelContext: () -> Unit,
    val onVoice: (File, Long) -> Unit,
    val hasMicPermission: () -> Boolean,
    val requestMicPermission: () -> Unit,
)

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun Composer(
    text: String,
    onText: (String) -> Unit,
    replyTo: Message?,
    editing: Message?,
    enabled: Boolean,
    actions: ComposerActions,
    modifier: Modifier = Modifier,
) {
    val ctx = LocalContext.current
    val recorder = remember { VoiceRecorder(ctx) }
    var recording by remember { mutableStateOf(false) }
    var latched by remember { mutableStateOf(false) }
    var cancelling by remember { mutableStateOf(false) }
    var elapsedMs by remember { mutableLongStateOf(0L) }

    LaunchedEffect(recording) {
        val t0 = System.currentTimeMillis()
        while (recording) {
            elapsedMs = System.currentTimeMillis() - t0
            delay(200)
        }
        elapsedMs = 0
    }
    androidx.compose.runtime.DisposableEffect(Unit) { onDispose { recorder.cancel() } }

    Column(modifier.background(ping.surface)) {
        if (replyTo != null || editing != null) {
            val target = editing ?: replyTo!!
            Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 4.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.width(3.dp).heightIn(min = 34.dp).background(ping.accent, RoundedCornerShape(2.dp)))
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(if (editing != null) "Edit message" else "Reply to ${target.senderName}", color = ping.accent, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    Text(previewText(target), color = ping.muted, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                IconButton(onClick = actions.onCancelContext) { Icon(Icons.Rounded.Close, "Cancel", tint = ping.muted) }
            }
        }
        if (recording) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp).heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                if (latched) {
                    IconButton(onClick = { recorder.cancel(); recording = false; latched = false }) { Icon(Icons.Rounded.Delete, "Discard", tint = ping.danger) }
                }
                Box(Modifier.padding(horizontal = 8.dp).size(10.dp).clip(CircleShape).background(ping.danger))
                Text(formatDuration(elapsedMs / 1000), color = ping.text, fontSize = 16.sp)
                Spacer(Modifier.weight(1f))
                if (!latched) {
                    Text(if (cancelling) "Release to cancel" else "◀ Slide to cancel", color = if (cancelling) ping.danger else ping.muted, fontSize = 13.sp)
                    Spacer(Modifier.weight(1f))
                } else {
                    SendCircle(Icons.AutoMirrored.Rounded.Send) {
                        val r = recorder.finish()
                        recording = false; latched = false
                        if (r != null) actions.onVoice(r.first, r.second)
                    }
                }
            }
        } else {
            Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 6.dp), verticalAlignment = Alignment.Bottom) {
                IconButton(onClick = actions.onAttach, enabled = enabled && editing == null) {
                    Icon(Icons.Rounded.AttachFile, "Attach", tint = if (enabled) ping.muted else ping.muted.copy(alpha = 0.4f))
                }
                Row(
                    Modifier.weight(1f).clip(RoundedCornerShape(22.dp)).background(ping.elevated).padding(start = 14.dp, end = 4.dp, top = 2.dp, bottom = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.weight(1f).padding(vertical = 9.dp)) {
                        if (text.isEmpty()) Text(if (enabled) "Message" else "You can't message this chat", color = ping.muted, fontSize = 16.sp)
                        BasicTextField(
                            value = text, onValueChange = onText, enabled = enabled,
                            textStyle = TextStyle(color = ping.text, fontSize = 16.sp), cursorBrush = SolidColor(ping.accent),
                            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                            maxLines = 6, modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    if (editing == null) {
                        IconButton(onClick = actions.onSticker, enabled = enabled, modifier = Modifier.size(40.dp)) {
                            Icon(Icons.Rounded.EmojiEmotions, "Stickers", tint = ping.muted)
                        }
                    }
                }
                Spacer(Modifier.width(6.dp))
                if (text.isNotBlank() || editing != null) {
                    SendCircle(if (editing != null) Icons.Rounded.Check else Icons.AutoMirrored.Rounded.Send, enabled && text.isNotBlank()) { actions.onSend() }
                } else {
                    Box(
                        Modifier.padding(bottom = 2.dp).size(44.dp).clip(CircleShape).background(if (enabled) ping.accent else ping.accent.copy(alpha = 0.3f))
                            .pointerInput(enabled) {
                                if (!enabled) return@pointerInput
                                awaitEachGesture {
                                    val down = awaitFirstDown()
                                    if (!actions.hasMicPermission()) {
                                        actions.requestMicPermission()
                                        return@awaitEachGesture
                                    }
                                    if (!recorder.start()) return@awaitEachGesture
                                    recording = true; latched = false; cancelling = false
                                    val t0 = System.currentTimeMillis()
                                    val cancelDist = 90.dp.toPx()
                                    while (true) {
                                        val ev = awaitPointerEvent()
                                        val c = ev.changes.firstOrNull() ?: break
                                        cancelling = c.position.x - down.position.x < -cancelDist
                                        if (c.changedToUp() || !c.pressed) break
                                        c.consume()
                                    }
                                    val held = System.currentTimeMillis() - t0
                                    when {
                                        cancelling -> { recorder.cancel(); recording = false; cancelling = false }
                                        held < 350 -> latched = true // a tap: keep recording until Send or Discard
                                        else -> {
                                            val r = recorder.finish()
                                            recording = false
                                            if (r != null) actions.onVoice(r.first, r.second)
                                        }
                                    }
                                }
                            },
                        contentAlignment = Alignment.Center,
                    ) { Icon(Icons.Rounded.Mic, "Record voice note", tint = ping.onAccent) }
                }
            }
        }
    }
}

@Composable
private fun SendCircle(icon: androidx.compose.ui.graphics.vector.ImageVector, enabled: Boolean = true, onClick: () -> Unit) {
    Box(
        Modifier.padding(bottom = 2.dp, end = 2.dp).size(44.dp).clip(CircleShape).background(if (enabled) ping.accent else ping.accent.copy(alpha = 0.35f)).clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { Icon(icon, "Send", tint = ping.onAccent) }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AttachSheet(onDismiss: () -> Unit, onLibrary: () -> Unit, onPhoto: () -> Unit, onVideo: () -> Unit, onFile: () -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(), containerColor = ping.elevated) {
        Row(Modifier.fillMaxWidth().navigationBarsPadding().padding(bottom = 20.dp, top = 4.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
            AttachItem(Icons.Rounded.Image, "Gallery", Color(0xFF1D4ED8), onLibrary)
            AttachItem(Icons.Rounded.CameraAlt, "Photo", Color(0xFF0F766E), onPhoto)
            AttachItem(Icons.Rounded.Videocam, "Video", Color(0xFF9A3412), onVideo)
            AttachItem(Icons.Rounded.AddCircleOutline, "File / PDF", Color(0xFF4338CA), onFile)
        }
    }
}

@Composable
private fun AttachItem(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, color: Color, onClick: () -> Unit) {
    Column(Modifier.clip(RoundedCornerShape(12.dp)).clickable(onClick = onClick).padding(10.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(56.dp).clip(CircleShape).background(color), contentAlignment = Alignment.Center) { Icon(icon, null, tint = Color.White, modifier = Modifier.size(26.dp)) }
        Spacer(Modifier.padding(top = 6.dp))
        Text(label, color = ping.text, fontSize = 12.sp)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StickerSheet(onDismiss: () -> Unit, onPick: (StickerRef) -> Unit) {
    val store = LocalStore.current
    val packs by store.packs.collectAsState()
    var selected by remember { mutableStateOf(0) }
    LaunchedEffect(Unit) { store.refreshStickers() }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = ping.elevated) {
        Column(Modifier.fillMaxWidth().heightIn(min = 360.dp, max = 460.dp).navigationBarsPadding()) {
            if (packs.isEmpty()) {
                Box(Modifier.fillMaxWidth().padding(40.dp), contentAlignment = Alignment.Center) { Text("No stickers yet", color = ping.muted) }
            } else {
                val idx = selected.coerceIn(0, packs.lastIndex)
                LazyRow(Modifier.fillMaxWidth().padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(packs.size) { i ->
                        Text(
                            packs[i].name, color = if (i == idx) ping.accent else ping.muted, fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.clip(RoundedCornerShape(18.dp)).background(if (i == idx) ping.accentSoft else Color.Transparent).clickable { selected = i }.padding(horizontal = 14.dp, vertical = 8.dp),
                        )
                    }
                }
                val stickers = packs[idx].stickers
                if (stickers.isEmpty()) {
                    Box(Modifier.fillMaxWidth().padding(40.dp), contentAlignment = Alignment.Center) { Text("This pack is empty. Add stickers in Settings.", color = ping.muted, fontSize = 14.sp) }
                } else {
                    LazyVerticalGrid(GridCells.Adaptive(84.dp), Modifier.fillMaxWidth().padding(8.dp)) {
                        items(stickers, key = { it.id }) { s ->
                            Box(Modifier.padding(4.dp).size(80.dp).clip(RoundedCornerShape(9.dp)).clickable { onPick(s) }, contentAlignment = Alignment.Center) {
                                AsyncImage(
                                    model = rememberImageRequest(store.abs(s.url), "stk-" + s.id), contentDescription = s.label,
                                    contentScale = ContentScale.Fit, modifier = Modifier.size(72.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

val MoreEmoji = listOf(
    "😀", "😁", "😂", "🤣", "😊", "😍", "😘", "😎", "🤔", "😅", "😭", "😡", "🥳", "😴", "🙄", "😬",
    "👍", "👎", "👏", "🙌", "🙏", "💪", "👀", "🤝", "❤️", "🧡", "💛", "💚", "💙", "💜", "💔", "🔥",
    "✨", "🎉", "💯", "✅", "❌", "⭐", "☕", "🍕", "🌲", "🚗", "📌", "😮", "😢", "🤯", "🫶", "👌",
)
