package com.openvibes.pingset.ui.screens

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.CallMade
import androidx.compose.material.icons.automirrored.rounded.CallMissed
import androidx.compose.material.icons.automirrored.rounded.CallReceived
import androidx.compose.material.icons.rounded.Call
import androidx.compose.material.icons.rounded.CallEnd
import androidx.compose.material.icons.rounded.FlipCameraAndroid
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.MicOff
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material.icons.rounded.VideocamOff
import androidx.compose.material.icons.automirrored.rounded.VolumeDown
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.openvibes.pingset.calls.CallPeer
import com.openvibes.pingset.data.CallInfo
import com.openvibes.pingset.data.Chat
import com.openvibes.pingset.data.PingsetStore
import com.openvibes.pingset.data.formatDuration
import com.openvibes.pingset.data.formatListTime
import com.openvibes.pingset.ui.Avatar
import com.openvibes.pingset.ui.EmptyState
import com.openvibes.pingset.ui.Hairline
import com.openvibes.pingset.ui.LoadingBox
import com.openvibes.pingset.ui.LocalStore
import com.openvibes.pingset.ui.NavState
import com.openvibes.pingset.ui.TopBar
import com.openvibes.pingset.ui.ping
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.webrtc.EglBase
import org.webrtc.RendererCommon
import org.webrtc.SurfaceViewRenderer
import org.webrtc.VideoTrack

/** Returns a function that asks for mic/camera permission when needed, then starts the call. */
@Composable
fun rememberCallStarter(): (Chat, Boolean) -> Unit {
    val store = LocalStore.current
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var pending by remember { mutableStateOf<Pair<Chat, Boolean>?>(null) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        pending?.let { (c, v) -> scope.launch { store.startCall(c, v) } }
        pending = null
    }
    return { chat, video ->
        val need = (if (video) arrayOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.CAMERA) else arrayOf(Manifest.permission.RECORD_AUDIO))
            .filter { ContextCompat.checkSelfPermission(ctx, it) != PackageManager.PERMISSION_GRANTED }
        if (need.isEmpty()) scope.launch { store.startCall(chat, video) }
        else { pending = chat to video; launcher.launch(need.toTypedArray()) }
    }
}

// ----------------------------------------------------------------------------- history

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CallsScreen(nav: NavState) {
    val store = LocalStore.current
    val calls by store.calls.collectAsState()
    val chatState by store.chatState.collectAsState()
    val me by store.me.collectAsState()
    val scope = rememberCoroutineScope()
    var loading by remember { mutableStateOf(true) }
    var refreshing by remember { mutableStateOf(false) }
    val start = rememberCallStarter()
    LaunchedEffect(Unit) { store.refreshCalls(); loading = false }

    Column(Modifier.fillMaxSize().background(ping.bg)) {
        TopBar("Calls")
        PullToRefreshBox(
            isRefreshing = refreshing,
            onRefresh = { scope.launch { refreshing = true; store.refreshCalls(); refreshing = false } },
            modifier = Modifier.weight(1f),
        ) {
            when {
                loading && calls.isEmpty() -> LoadingBox()
                calls.isEmpty() -> EmptyState(Icons.Rounded.Call, "No calls yet", "Voice and video calls you make or receive will show up here.")
                else -> LazyColumn(Modifier.fillMaxSize()) {
                    items(calls, key = { it.id }) { call ->
                        val outgoing = call.callerId == me?.id
                        val missed = call.status == "missed" && !outgoing
                        val chat = chatState.chats.firstOrNull { it.id == call.chatId }
                        Row(
                            Modifier.fillMaxWidth().clickable(enabled = chat != null) { chat?.let { start(it, call.isVideo) } }.padding(horizontal = 16.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Avatar(call.chatName.ifBlank { call.callerName }, call.chatId, chat?.avatarUrl ?: chat?.peer(me?.id.orEmpty())?.avatarUrl, 46.dp)
                            Spacer(Modifier.width(14.dp))
                            Column(Modifier.weight(1f)) {
                                Text(
                                    call.chatName.ifBlank { call.callerName }, color = if (missed) ping.danger else ping.text, fontSize = 16.sp,
                                    fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                )
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(
                                        when { missed -> Icons.AutoMirrored.Rounded.CallMissed; outgoing -> Icons.AutoMirrored.Rounded.CallMade; else -> Icons.AutoMirrored.Rounded.CallReceived },
                                        null, tint = if (missed) ping.danger else if (outgoing) ping.muted else ping.success, modifier = Modifier.size(15.dp),
                                    )
                                    Spacer(Modifier.width(4.dp))
                                    Text(callSummary(call, outgoing), color = ping.muted, fontSize = 13.sp)
                                }
                            }
                            Text(formatListTime(call.startedAt), color = ping.muted, fontSize = 12.sp)
                            IconButton(onClick = { chat?.let { start(it, call.isVideo) } }, enabled = chat != null) {
                                Icon(if (call.isVideo) Icons.Rounded.Videocam else Icons.Rounded.Call, if (call.isVideo) "Video call back" else "Call back", tint = ping.accent)
                            }
                        }
                        Hairline(Modifier.padding(start = 76.dp))
                    }
                }
            }
        }
    }
}

private fun callSummary(c: CallInfo, outgoing: Boolean): String {
    val kind = if (c.isVideo) "Video" else "Voice"
    val dir = if (outgoing) "outgoing" else "incoming"
    return when (c.status) {
        "ringing" -> "$kind · ringing"
        "active" -> "$kind · ongoing"
        "missed" -> if (outgoing) "$kind · no answer" else "$kind · missed"
        "declined" -> "$kind · declined"
        else -> "$kind · $dir" + if (c.durationSeconds > 0) " · ${formatDuration(c.durationSeconds.toLong())}" else ""
    }
}

// ----------------------------------------------------------------------------- incoming

@Composable
fun IncomingCallScreen(store: PingsetStore, call: CallInfo) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var pendingVideo by remember { mutableStateOf<Boolean?>(null) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        pendingVideo?.let { v -> scope.launch { store.acceptIncoming(call, v) } }
        pendingVideo = null
    }
    fun accept(video: Boolean) {
        val need = (if (video) arrayOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.CAMERA) else arrayOf(Manifest.permission.RECORD_AUDIO))
            .filter { ContextCompat.checkSelfPermission(ctx, it) != PackageManager.PERMISSION_GRANTED }
        if (need.isEmpty()) scope.launch { store.acceptIncoming(call, video) } else { pendingVideo = video; launcher.launch(need.toTypedArray()) }
    }
    DisposableEffect(call.id) {
        onDispose { }
    }
    BackHandler { (ctx as? Activity)?.moveTaskToBack(true) }

    Box(Modifier.fillMaxSize().background(ping.bg).clickable(enabled = false) {}) {
        Column(
            Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Spacer(Modifier.weight(1f))
            Text(if (call.isVideo) "Incoming video call" else "Incoming voice call", color = ping.muted, fontSize = 15.sp)
            Spacer(Modifier.height(24.dp))
            val chat = store.chatById(call.chatId)
            Avatar(call.callerName.ifBlank { "?" }, call.callerId, chat?.peer(store.me.value?.id.orEmpty())?.avatarUrl, 132.dp)
            Spacer(Modifier.height(20.dp))
            Text(call.callerName, color = ping.text, fontSize = 28.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
            if (chat?.isGroup == true || (call.chatName.isNotBlank() && call.chatName != call.callerName)) {
                Text("in ${call.chatName}", color = ping.muted, fontSize = 16.sp, modifier = Modifier.padding(top = 4.dp))
            }
            Spacer(Modifier.weight(1.4f))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.Top) {
                CallAction(Icons.Rounded.CallEnd, "Decline", ping.danger, Color.White) { scope.launch { store.declineIncoming(call) } }
                if (call.isVideo) {
                    CallAction(Icons.Rounded.Call, "Voice only", ping.success, Color.White) { accept(false) }
                    CallAction(Icons.Rounded.Videocam, "Video", ping.success, Color.White) { accept(true) }
                } else {
                    CallAction(Icons.Rounded.Call, "Accept", ping.success, Color.White) { accept(false) }
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun CallAction(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, bg: Color, fg: Color, size: Int = 68, onClick: () -> Unit) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(size.dp).clip(CircleShape).background(bg).clickable(onClick = onClick), contentAlignment = Alignment.Center) {
            Icon(icon, label, tint = fg, modifier = Modifier.size((size * 0.42f).dp))
        }
        Spacer(Modifier.height(8.dp))
        Text(label, color = ping.text, fontSize = 13.sp)
    }
}

// ----------------------------------------------------------------------------- in call

@Composable
fun VideoRenderer(track: VideoTrack?, egl: EglBase, modifier: Modifier = Modifier, mirror: Boolean = false, fill: Boolean = true, overlay: Boolean = false) {
    var renderer by remember { mutableStateOf<SurfaceViewRenderer?>(null) }
    DisposableEffect(Unit) { onDispose { renderer?.release(); renderer = null } }
    DisposableEffect(track, renderer) {
        val r = renderer
        if (r != null && track != null) track.addSink(r)
        onDispose { if (r != null && track != null) runCatching { track.removeSink(r) } }
    }
    AndroidView(
        factory = { c ->
            SurfaceViewRenderer(c).apply {
                init(egl.eglBaseContext, null)
                setEnableHardwareScaler(true)
                setScalingType(if (fill) RendererCommon.ScalingType.SCALE_ASPECT_FILL else RendererCommon.ScalingType.SCALE_ASPECT_FIT)
                setMirror(mirror)
                if (overlay) setZOrderMediaOverlay(true)
                renderer = this
            }
        },
        update = { it.setMirror(mirror) },
        modifier = modifier,
    )
}

@Composable
fun InCallScreen(store: PingsetStore) {
    val cm = store.callManager
    val state by cm.state.collectAsState()
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val call = state.call ?: return
    val camLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) cm.toggleCamera() else store.toast("Allow the camera to turn video on.")
    }
    BackHandler { (ctx as? Activity)?.moveTaskToBack(true) }

    val elapsed by produceState(0L, state.connectedAtMs) {
        while (true) {
            value = state.connectedAtMs?.let { (System.currentTimeMillis() - it) / 1000 } ?: -1
            delay(500)
        }
    }
    val status = when {
        state.anyConnected && elapsed >= 0 -> formatDuration(elapsed)
        state.peers.isEmpty() -> if (call.status == "ringing") "Ringing…" else "Waiting for others…"
        state.peers.any { it.connection == "failed" } -> "Connection problem"
        else -> "Connecting…"
    }
    val title = call.chatName.ifBlank { call.callerName }
    val showVideo = state.peers.any { it.videoEnabled && it.video != null } || (state.demo && state.peers.any { it.videoEnabled })

    Box(Modifier.fillMaxSize().background(Color(0xFF080A0D)).clickable(enabled = false) {}) {
        // --- remote area
        val peers = state.peers
        when {
            peers.isEmpty() -> Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                Avatar(title, call.chatId, null, 120.dp)
            }
            peers.size == 1 -> PeerTile(peers[0], cm.eglBase, Modifier.fillMaxSize(), big = true)
            else -> {
                val rows = peers.chunked(2)
                Column(Modifier.fillMaxSize().statusBarsPadding().padding(top = 70.dp, bottom = 150.dp, start = 8.dp, end = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    rows.forEach { r ->
                        Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            r.forEach { p -> PeerTile(p, cm.eglBase, Modifier.weight(1f).fillMaxHeight().clip(RoundedCornerShape(12.dp)), big = false) }
                            if (r.size == 1) Spacer(Modifier.weight(1f))
                        }
                    }
                }
            }
        }

        // --- header
        Column(Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(top = 14.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(title, color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
            Text(status, color = Color.White.copy(alpha = 0.75f), fontSize = 14.sp)
            if (state.mediaError.isNotEmpty()) {
                Text(
                    state.mediaError, color = ping.warning, fontSize = 12.sp, textAlign = TextAlign.Center,
                    modifier = Modifier.padding(top = 6.dp, start = 24.dp, end = 24.dp),
                )
            }
        }

        // --- local preview
        if (state.cameraEnabled) {
            Box(
                Modifier.align(Alignment.TopEnd).statusBarsPadding().padding(top = 70.dp, end = 12.dp).size(width = 100.dp, height = 140.dp)
                    .clip(RoundedCornerShape(12.dp)).background(Color(0xFF1C222B)),
            ) {
                if (state.localVideo != null) VideoRenderer(state.localVideo, cm.eglBase, Modifier.fillMaxSize(), mirror = state.frontCamera, overlay = true)
                else Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Text("You", color = Color.White.copy(alpha = 0.7f)) }
            }
        }

        // --- controls
        Row(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth().navigationBarsPadding().padding(bottom = 24.dp, start = 12.dp, end = 12.dp)
                .clip(RoundedCornerShape(36.dp)).background(Color.Black.copy(alpha = if (showVideo) 0.45f else 0.0f)).padding(vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically,
        ) {
            RoundToggle(if (state.muted) Icons.Rounded.MicOff else Icons.Rounded.Mic, state.muted, "Mute") { cm.toggleMute() }
            RoundToggle(if (state.cameraEnabled) Icons.Rounded.Videocam else Icons.Rounded.VideocamOff, state.cameraEnabled, "Camera") {
                if (state.cameraEnabled || ContextCompat.checkSelfPermission(ctx, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) cm.toggleCamera()
                else camLauncher.launch(Manifest.permission.CAMERA)
            }
            if (state.cameraEnabled) RoundToggle(Icons.Rounded.FlipCameraAndroid, false, "Flip") { cm.switchCamera() }
            RoundToggle(if (state.speakerOn) Icons.AutoMirrored.Rounded.VolumeUp else Icons.AutoMirrored.Rounded.VolumeDown, state.speakerOn, "Speaker") { cm.toggleSpeaker() }
            Box(Modifier.size(60.dp).clip(CircleShape).background(ping.danger).clickable { scope.launch { store.hangUp() } }, contentAlignment = Alignment.Center) {
                Icon(Icons.Rounded.CallEnd, "End call", tint = Color.White, modifier = Modifier.size(28.dp))
            }
        }
    }
}

@Composable
private fun RoundToggle(icon: androidx.compose.ui.graphics.vector.ImageVector, active: Boolean, label: String, onClick: () -> Unit) {
    Box(
        Modifier.size(52.dp).clip(CircleShape).background(if (active) Color.White else Color.White.copy(alpha = 0.16f)).clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { Icon(icon, label, tint = if (active) Color(0xFF0E1114) else Color.White, modifier = Modifier.size(24.dp)) }
}

@Composable
private fun PeerTile(peer: CallPeer, egl: EglBase, modifier: Modifier, big: Boolean) {
    Box(modifier.background(Color(0xFF111418))) {
        if (peer.videoEnabled && peer.video != null) {
            VideoRenderer(peer.video, egl, Modifier.fillMaxSize(), fill = big)
        } else {
            Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                Avatar(peer.name, peer.userId, peer.avatarUrl, if (big) 120.dp else 72.dp)
                if (big) Spacer(Modifier.height(14.dp))
            }
        }
        Row(
            Modifier.align(Alignment.BottomStart).padding(10.dp).clip(RoundedCornerShape(8.dp)).background(Color.Black.copy(alpha = 0.5f)).padding(horizontal = 8.dp, vertical = 3.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (peer.muted) { Icon(Icons.Rounded.MicOff, null, tint = ping.danger, modifier = Modifier.size(14.dp)); Spacer(Modifier.width(4.dp)) }
            Text(peer.name, color = Color.White, fontSize = 13.sp)
            if (peer.connection != "connected") Text("  ${peer.connection.replaceFirstChar { it.uppercase() }}…", color = Color.White.copy(alpha = 0.6f), fontSize = 12.sp)
        }
    }
}

