package com.openvibes.pingset.ui.screens

import android.content.Context
import android.graphics.Bitmap
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.InsertDriveFile
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.PictureAsPdf
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import coil.compose.AsyncImage
import com.openvibes.pingset.data.MediaRef
import com.openvibes.pingset.data.Message
import com.openvibes.pingset.data.formatBytes
import com.openvibes.pingset.ui.LoadingBox
import com.openvibes.pingset.ui.LocalStore
import com.openvibes.pingset.ui.NavState
import com.openvibes.pingset.ui.PrimaryButton
import com.openvibes.pingset.ui.SecondaryButton
import com.openvibes.pingset.ui.TopBar
import com.openvibes.pingset.ui.downloadAndOpen
import com.openvibes.pingset.ui.ping
import com.openvibes.pingset.ui.rememberImageRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

// ----------------------------------------------------------------------------- image / video viewer

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ViewerScreen(chatId: String, mediaId: String, nav: NavState) {
    val store = LocalStore.current
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val state by store.chatState.collectAsState()
    val loaded = state.messages[chatId].orEmpty().filter { (it.kind == "image" || it.kind == "video") && it.media != null && !it.deletedForAll }
    // The tapped item may be older than the loaded page (opened from "Media and files"): fetch it.
    val fetched by produceState(emptyList<Message>(), chatId, mediaId) {
        if (loaded.none { it.media?.id == mediaId }) {
            val out = mutableListOf<Message>()
            for (k in listOf("image", "video")) runCatching { out += store.api!!.messages(chatId, kind = k, limit = 100).messages }
            value = out
        }
    }
    val all = (loaded + fetched).distinctBy { it.id }.sortedBy { it.createdAt }
    if (all.isEmpty()) {
        Box(Modifier.fillMaxSize().background(Color.Black)) { LoadingBox(); BackBar(null, nav) }
        return
    }
    val start = all.indexOfFirst { it.media?.id == mediaId }.coerceAtLeast(0)
    val pager = rememberPagerState(initialPage = start) { all.size }
    var chromeVisible by remember { mutableStateOf(true) }
    val current = all[pager.currentPage.coerceIn(0, all.lastIndex)]

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        HorizontalPager(pager, Modifier.fillMaxSize(), key = { all[it].id }, beyondViewportPageCount = 1) { page ->
            val m = all[page]
            if (m.kind == "video") VideoPage(m, active = pager.currentPage == page) { chromeVisible = !chromeVisible }
            else ZoomableImage(m) { chromeVisible = !chromeVisible }
        }
        if (chromeVisible) {
            Column(Modifier.fillMaxWidth().background(Color.Black.copy(alpha = 0.5f))) {
                BackBar(current, nav) {
                    current.media?.let { media -> scope.launch { downloadAndOpen(store, ctx, media, chatId, share = true) } }
                }
            }
            val caption = current.body
            Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(Color.Black.copy(alpha = 0.5f)).navigationBarsPadding().padding(14.dp)) {
                Text("${current.senderName} · ${com.openvibes.pingset.data.formatListTime(current.createdAt)}", color = Color.White.copy(alpha = 0.8f), fontSize = 13.sp)
                if (caption.isNotBlank()) Text(caption, color = Color.White, fontSize = 15.sp, modifier = Modifier.padding(top = 2.dp))
            }
        }
    }
}

@Composable
private fun BackBar(m: Message?, nav: NavState, onShare: (() -> Unit)? = null) {
    Row(Modifier.fillMaxWidth().statusBarsPadding().height(56.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = { nav.pop() }) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back", tint = Color.White) }
        Text(m?.media?.filename.orEmpty(), color = Color.White, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        if (onShare != null) IconButton(onClick = onShare) { Icon(Icons.Rounded.Share, "Share", tint = Color.White) }
    }
}

@Composable
private fun ZoomableImage(m: Message, onTap: () -> Unit) {
    val store = LocalStore.current
    var scale by remember { mutableFloatStateOf(1f) }
    var offX by remember { mutableFloatStateOf(0f) }
    var offY by remember { mutableFloatStateOf(0f) }
    val media = m.media!!
    Box(
        Modifier.fillMaxSize().pointerInput(Unit) {
            detectTapGestures(
                onTap = { onTap() },
                onDoubleTap = { if (scale > 1.05f) { scale = 1f; offX = 0f; offY = 0f } else scale = 2.5f },
            )
        }.pointerInput(Unit) {
            detectTransformGestures { _, pan, zoom, _ ->
                scale = (scale * zoom).coerceIn(1f, 6f)
                if (scale > 1f) { offX += pan.x; offY += pan.y } else { offX = 0f; offY = 0f }
            }
        },
        contentAlignment = Alignment.Center,
    ) {
        AsyncImage(
            model = rememberImageRequest(store.abs(media.url), media.id), contentDescription = media.filename, contentScale = ContentScale.Fit,
            modifier = Modifier.fillMaxSize().graphicsLayer { scaleX = scale; scaleY = scale; translationX = offX; translationY = offY },
        )
    }
}

@Composable
private fun VideoPage(m: Message, active: Boolean, onTap: () -> Unit) {
    val ctx = LocalContext.current
    val store = LocalStore.current
    val media = m.media!!
    val player = remember(media.id) {
        ExoPlayer.Builder(ctx).build().apply {
            setMediaItem(MediaItem.fromUri(store.abs(media.url).orEmpty()))
            prepare()
            playWhenReady = false
        }
    }
    DisposableEffect(player) { onDispose { player.release() } }
    LaunchedEffect(active) { if (active) player.play() else player.pause() }
    AndroidView(
        factory = { c -> PlayerView(c).apply { this.player = player; useController = true; setBackgroundColor(android.graphics.Color.BLACK); setOnClickListener { onTap() } } },
        modifier = Modifier.fillMaxSize(),
    )
}

// ----------------------------------------------------------------------------- documents (PDF viewer / other files)

@Composable
fun DocumentScreen(media: MediaRef, chatId: String?, nav: NavState) {
    val store = LocalStore.current
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val isPdf = media.category == "pdf" || media.mimeType == "application/pdf" || media.filename.lowercase().endsWith(".pdf")
    var attempt by remember { mutableStateOf(0) }
    val file by produceState<Result<File>?>(null, media.id, attempt) {
        value = null
        value = runCatching { store.downloadMedia(media, chatId) }
    }

    Column(Modifier.fillMaxSize().background(ping.bg)) {
        TopBar(
            media.filename.ifBlank { "File" }, onBack = { nav.pop() }, subtitle = formatBytes(media.sizeBytes),
            actions = {
                IconButton(onClick = { scope.launch { downloadAndOpen(store, ctx, media, chatId, share = true) } }) { Icon(Icons.Rounded.Share, "Share", tint = ping.text) }
                IconButton(onClick = { scope.launch { downloadAndOpen(store, ctx, media, chatId, share = false) } }) { Icon(Icons.AutoMirrored.Rounded.OpenInNew, "Open in another app", tint = ping.text) }
            },
        )
        val r = file
        when {
            r == null -> LoadingBox()
            r.isFailure -> Column(Modifier.fillMaxSize().padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                Text("Couldn't download this file.", color = ping.text, fontSize = 16.sp)
                Text(r.exceptionOrNull()?.message.orEmpty(), color = ping.muted, fontSize = 13.sp, modifier = Modifier.padding(top = 4.dp, bottom = 16.dp))
                PrimaryButton("Try again", onClick = { attempt++ })
            }
            isPdf -> PdfPages(r.getOrThrow())
            else -> Column(Modifier.fillMaxSize().padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                Icon(Icons.AutoMirrored.Rounded.InsertDriveFile, null, tint = ping.accent, modifier = Modifier.size(64.dp))
                Spacer(Modifier.height(12.dp))
                Text(media.filename, color = ping.text, fontSize = 17.sp)
                Spacer(Modifier.height(16.dp))
                PrimaryButton("Open", onClick = { scope.launch { downloadAndOpen(store, ctx, media, chatId, share = false) } })
                Spacer(Modifier.height(8.dp))
                SecondaryButton("Share", onClick = { scope.launch { downloadAndOpen(store, ctx, media, chatId, share = true) } })
            }
        }
    }
}

private class PdfDoc(file: File) : AutoCloseable {
    private val fd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    private val renderer = PdfRenderer(fd)
    private val lock = Mutex()
    val pageCount get() = renderer.pageCount

    suspend fun render(index: Int, targetWidth: Int): Bitmap = lock.withLock {
        withContext(Dispatchers.IO) {
            renderer.openPage(index).use { page ->
                val w = targetWidth.coerceAtLeast(200)
                val h = (w.toFloat() * page.height / page.width).toInt().coerceAtLeast(1)
                val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                bmp.eraseColor(android.graphics.Color.WHITE)
                page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                bmp
            }
        }
    }

    suspend fun aspect(index: Int): Float = lock.withLock {
        withContext(Dispatchers.IO) { renderer.openPage(index).use { it.height.toFloat() / it.width } }
    }

    override fun close() {
        runCatching { renderer.close() }
        runCatching { fd.close() }
    }
}

@Composable
private fun PdfPages(file: File) {
    val doc by produceState<PdfDoc?>(null, file) { value = runCatching { PdfDoc(file) }.getOrNull() }
    DisposableEffect(doc) { onDispose { doc?.close() } }
    val d = doc
    if (d == null) { LoadingBox(); return }
    val widthPx = with(androidx.compose.ui.platform.LocalDensity.current) { (androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp.dp - 16.dp).roundToPx() }.coerceAtMost(1600)
    val listState = rememberLazyListState()
    val current by remember { derivedStateOf { listState.firstVisibleItemIndex + 1 } }
    Box(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize().background(Color(0xFF2A2F37)), state = listState, contentPadding = androidx.compose.foundation.layout.PaddingValues(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            itemsIndexed(List(d.pageCount) { it }, key = { _, i -> i }) { _, index ->
                val bmp by produceState<Bitmap?>(null, index, widthPx) { value = runCatching { d.render(index, widthPx) }.getOrNull() }
                val ratio by produceState(1.4f, index) { value = runCatching { d.aspect(index) }.getOrDefault(1.4f) }
                Box(Modifier.fillMaxWidth().aspectRatio(1f / ratio).background(Color.White), contentAlignment = Alignment.Center) {
                    bmp?.let { Image(it.asImageBitmap(), "Page ${index + 1}", Modifier.fillMaxSize(), contentScale = ContentScale.FillWidth) }
                        ?: CircularProgressIndicator(color = ping.accent, strokeWidth = 2.dp, modifier = Modifier.size(24.dp))
                }
            }
        }
        Text(
            "$current / ${d.pageCount}", color = Color.White, fontSize = 12.sp,
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 16.dp).navigationBarsPadding().background(Color.Black.copy(alpha = 0.6f), androidx.compose.foundation.shape.RoundedCornerShape(12.dp)).padding(horizontal = 12.dp, vertical = 4.dp),
        )
    }
}


