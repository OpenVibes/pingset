package com.openvibes.pingset.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.media.MediaPlayer
import android.os.Handler
import android.os.Looper
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.automirrored.rounded.InsertDriveFile
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.PictureAsPdf
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import coil.compose.AsyncImage
import com.openvibes.pingset.data.MediaRef
import com.openvibes.pingset.data.Message
import com.openvibes.pingset.data.PingsetStore
import com.openvibes.pingset.data.formatBytes
import com.openvibes.pingset.data.formatDuration
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.io.File

// ---------------------------------------------------------------- audio playback (one at a time)

data class AudioState(val id: String? = null, val playing: Boolean = false, val loading: Boolean = false, val positionMs: Int = 0, val durationMs: Int = 0)

object AudioPlayer {
    private val _state = MutableStateFlow(AudioState())
    val state: StateFlow<AudioState> = _state
    private var player: MediaPlayer? = null
    private val handler = Handler(Looper.getMainLooper())
    private val ticker = object : Runnable {
        override fun run() {
            val p = player ?: return
            if (_state.value.playing) {
                _state.value = _state.value.copy(positionMs = runCatching { p.currentPosition }.getOrDefault(0))
                handler.postDelayed(this, 120)
            }
        }
    }

    fun toggle(id: String, url: String, onError: () -> Unit) {
        val cur = _state.value
        if (cur.id == id && player != null && !cur.loading) {
            val p = player!!
            if (cur.playing) {
                p.pause()
                _state.value = cur.copy(playing = false)
            } else {
                p.start()
                _state.value = cur.copy(playing = true)
                handler.post(ticker)
            }
            return
        }
        stop()
        _state.value = AudioState(id = id, loading = true)
        val p = MediaPlayer()
        player = p
        try {
            p.setAudioAttributes(android.media.AudioAttributes.Builder().setUsage(android.media.AudioAttributes.USAGE_MEDIA).setContentType(android.media.AudioAttributes.CONTENT_TYPE_SPEECH).build())
            p.setDataSource(url)
            p.setOnPreparedListener {
                if (player !== p) return@setOnPreparedListener
                _state.value = AudioState(id = id, playing = true, durationMs = it.duration.coerceAtLeast(0))
                it.start()
                handler.post(ticker)
            }
            p.setOnCompletionListener {
                if (player === p) _state.value = AudioState(id = id, durationMs = _state.value.durationMs)
            }
            p.setOnErrorListener { _, _, _ ->
                if (player === p) { stop(); onError() }
                true
            }
            p.prepareAsync()
        } catch (_: Exception) {
            stop()
            onError()
        }
    }

    fun seek(id: String, fraction: Float) {
        val p = player ?: return
        if (_state.value.id != id || _state.value.loading) return
        val to = (fraction.coerceIn(0f, 1f) * _state.value.durationMs).toInt()
        runCatching { p.seekTo(to) }
        _state.value = _state.value.copy(positionMs = to)
    }

    fun stop() {
        handler.removeCallbacks(ticker)
        player?.let { runCatching { it.stop() }; runCatching { it.release() } }
        player = null
        _state.value = AudioState()
    }
}

// ---------------------------------------------------------------- opening / sharing files

fun fileUri(ctx: Context, file: File) = FileProvider.getUriForFile(ctx, ctx.packageName + ".files", file)

fun openFileExternally(ctx: Context, file: File, mime: String, share: Boolean) {
    val uri = fileUri(ctx, file)
    val intent = if (share) {
        Intent(Intent.ACTION_SEND).setType(mime.ifBlank { "*/*" }).putExtra(Intent.EXTRA_STREAM, uri)
    } else {
        Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime.ifBlank { "*/*" })
    }.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    try {
        ctx.startActivity(Intent.createChooser(intent, if (share) "Share" else "Open with").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (_: ActivityNotFoundException) {
        if (!share) openFileExternally(ctx, file, mime, share = true)
    }
}

suspend fun downloadAndOpen(store: PingsetStore, ctx: Context, media: MediaRef, chatId: String?, share: Boolean) {
    try {
        val f = store.downloadMedia(media, chatId)
        openFileExternally(ctx, f, media.mimeType, share)
    } catch (e: Exception) {
        store.toast("Couldn't download: ${e.message ?: "unknown error"}")
    }
}

// ---------------------------------------------------------------- bubble content

@Composable
fun ImageContent(m: Message, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val store = LocalStore.current
    val media = m.media
    val ratio = remember(media) {
        val w = media?.width ?: 0
        val h = media?.height ?: 0
        if (w > 0 && h > 0) (w.toFloat() / h).coerceIn(0.6f, 1.8f) else 1.33f
    }
    val src = m.localUri ?: store.abs(media?.url)
    Box(modifier.widthIn(max = 280.dp).fillMaxWidth().aspectRatio(ratio).clip(RoundedCornerShape(9.dp)).background(ping.elevated).clickable(enabled = !m.isLocal, onClick = onClick)) {
        AsyncImage(
            model = rememberImageRequest(src, media?.id?.takeIf { it.isNotEmpty() && m.localUri == null }),
            contentDescription = media?.filename, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize(),
        )
        UploadOverlay(m)
    }
}

@Composable
fun UploadOverlay(m: Message) {
    if (m.localState == com.openvibes.pingset.data.LocalState.Sending) {
        Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.35f)), contentAlignment = Alignment.Center) {
            if (m.progress > 0f && m.progress < 1f) CircularProgressIndicator(progress = { m.progress }, color = Color.White, strokeWidth = 3.dp, modifier = Modifier.size(38.dp))
            else CircularProgressIndicator(color = Color.White, strokeWidth = 3.dp, modifier = Modifier.size(38.dp))
        }
    }
}

@Composable
fun VideoContent(m: Message, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val store = LocalStore.current
    val media = m.media
    val ratio = remember(media) {
        val w = media?.width ?: 0
        val h = media?.height ?: 0
        if (w > 0 && h > 0) (w.toFloat() / h).coerceIn(0.6f, 1.8f) else 1.78f
    }
    val thumbOk = (media?.sizeBytes ?: Long.MAX_VALUE) < 15L * 1024 * 1024
    Box(modifier.widthIn(max = 280.dp).fillMaxWidth().aspectRatio(ratio).clip(RoundedCornerShape(9.dp)).background(ping.elevated).clickable(enabled = !m.isLocal, onClick = onClick)) {
        if (thumbOk) {
            AsyncImage(
                model = rememberImageRequest(m.localUri ?: store.abs(media?.url), media?.id?.takeIf { it.isNotEmpty() && m.localUri == null }),
                contentDescription = media?.filename, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize(),
            )
        } else {
            Icon(Icons.Rounded.Videocam, null, tint = ping.muted, modifier = Modifier.align(Alignment.Center).size(40.dp))
        }
        if (!m.isLocal) {
            Box(Modifier.align(Alignment.Center).size(48.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.55f)), contentAlignment = Alignment.Center) {
                Icon(Icons.Rounded.PlayArrow, "Play", tint = Color.White, modifier = Modifier.size(30.dp))
            }
        }
        media?.durationMs?.takeIf { it > 0 }?.let {
            Text(
                formatDuration(it / 1000), color = Color.White, fontSize = 11.sp,
                modifier = Modifier.align(Alignment.BottomStart).padding(6.dp).clip(RoundedCornerShape(6.dp)).background(Color.Black.copy(alpha = 0.55f)).padding(horizontal = 6.dp, vertical = 2.dp),
            )
        }
        UploadOverlay(m)
    }
}

@Composable
fun VoiceNoteContent(m: Message, mine: Boolean, modifier: Modifier = Modifier) {
    val store = LocalStore.current
    val media = m.media
    val key = media?.id?.ifEmpty { m.id } ?: m.id
    val audio by AudioPlayer.state.collectAsState()
    val active = audio.id == key
    val duration = if (active && audio.durationMs > 0) audio.durationMs else (media?.durationMs?.toInt() ?: 0)
    val progress = if (active && duration > 0) (audio.positionMs.toFloat() / duration).coerceIn(0f, 1f) else 0f
    val bars = remember(key) {
        var seed = key.hashCode().toLong() and 0xffffffffL
        List(30) {
            seed = (seed * 1103515245L + 12345L) and 0x7fffffffL
            0.25f + (seed % 1000) / 1000f * 0.75f
        }
    }
    val accent = ping.accent
    val unplayed = ping.muted.copy(alpha = 0.45f)
    Row(modifier.widthIn(min = 220.dp, max = 280.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier.size(40.dp).clip(CircleShape).background(accent).clickable(enabled = !m.isLocal && media != null) {
                AudioPlayer.toggle(key, store.abs(media?.url).orEmpty()) { store.toast("Couldn't play this voice note") }
            },
            contentAlignment = Alignment.Center,
        ) {
            if (active && audio.loading) CircularProgressIndicator(color = ping.onAccent, strokeWidth = 2.dp, modifier = Modifier.size(20.dp))
            else Icon(if (active && audio.playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, null, tint = ping.onAccent, modifier = Modifier.size(26.dp))
        }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Canvas(
                Modifier.fillMaxWidth().height(28.dp).pointerInput(key) {
                    detectTapGestures { off -> AudioPlayer.seek(key, off.x / size.width) }
                },
            ) {
                val n = bars.size
                val gap = 3.dp.toPx()
                val bw = (size.width - gap * (n - 1)) / n
                bars.forEachIndexed { i, h ->
                    val played = (i + 0.5f) / n <= progress
                    val bh = size.height * h
                    drawRoundRect(
                        if (played) accent else unplayed,
                        topLeft = Offset(i * (bw + gap), (size.height - bh) / 2), size = Size(bw, bh), cornerRadius = CornerRadius(bw / 2),
                    )
                }
            }
            Text(
                if (active && (audio.playing || audio.positionMs > 0)) "${formatDuration(audio.positionMs / 1000L)} / ${formatDuration(duration / 1000L)}" else formatDuration(duration / 1000L),
                color = ping.muted, fontSize = 11.sp,
            )
        }
    }
}

@Composable
fun FileContent(m: Message, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val media = m.media ?: return
    val isPdf = m.kind == "pdf" || media.category == "pdf"
    Row(
        modifier.widthIn(min = 200.dp, max = 280.dp).clip(RoundedCornerShape(9.dp)).background(Color.Black.copy(alpha = 0.18f)).clickable(enabled = !m.isLocal, onClick = onClick).padding(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(40.dp).clip(RoundedCornerShape(9.dp)).background(if (isPdf) ping.danger.copy(alpha = 0.18f) else ping.accentSoft), contentAlignment = Alignment.Center) {
            if (m.localState == com.openvibes.pingset.data.LocalState.Sending) CircularProgressIndicator(strokeWidth = 2.dp, color = ping.accent, modifier = Modifier.size(22.dp))
            else Icon(if (isPdf) Icons.Rounded.PictureAsPdf else Icons.AutoMirrored.Rounded.InsertDriveFile, null, tint = if (isPdf) ping.danger else ping.accent)
        }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(media.filename.ifBlank { "File" }, color = ping.text, fontSize = 14.sp, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(
                listOfNotNull(formatBytes(media.sizeBytes).takeIf { media.sizeBytes > 0 }, if (isPdf) "PDF" else media.mimeType.substringAfter('/').uppercase().takeIf { it.isNotBlank() }).joinToString(" · "),
                color = ping.muted, fontSize = 12.sp,
            )
        }
    }
}

