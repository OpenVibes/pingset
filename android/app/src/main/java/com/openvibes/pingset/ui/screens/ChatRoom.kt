package com.openvibes.pingset.ui.screens

import android.Manifest
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Forward
import androidx.compose.material.icons.automirrored.rounded.Reply
import androidx.compose.material.icons.rounded.AccessTime
import androidx.compose.material.icons.rounded.Call
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Done
import androidx.compose.material.icons.rounded.DoneAll
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.material.icons.rounded.SmartToy
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withLink
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import com.openvibes.pingset.data.Chat
import com.openvibes.pingset.data.LocalState
import com.openvibes.pingset.data.Message
import com.openvibes.pingset.data.formatClock
import com.openvibes.pingset.data.formatDayDivider
import com.openvibes.pingset.data.lastSeenText
import com.openvibes.pingset.data.parseIso
import com.openvibes.pingset.data.previewText
import com.openvibes.pingset.data.AgentStatus
import com.openvibes.pingset.data.Card
import com.openvibes.pingset.data.Member
import com.openvibes.pingset.data.agentHeaderLine
import com.openvibes.pingset.data.pressedText
import com.openvibes.pingset.data.statusLookup
import com.openvibes.pingset.data.workingAgents
import com.openvibes.pingset.data.replyPreview
import com.openvibes.pingset.data.typingText
import com.openvibes.pingset.data.avatarColorFor
import com.openvibes.pingset.data.dayKey
import com.openvibes.pingset.ui.Avatar
import com.openvibes.pingset.ui.AttachSheet
import com.openvibes.pingset.ui.ComposerActions
import com.openvibes.pingset.ui.Composer
import com.openvibes.pingset.ui.ConfirmDialog
import com.openvibes.pingset.ui.ConnectionBanner
import com.openvibes.pingset.ui.ErrorState
import com.openvibes.pingset.ui.FileContent
import com.openvibes.pingset.ui.ImageContent
import com.openvibes.pingset.ui.LoadingBox
import com.openvibes.pingset.ui.LocalCompact
import com.openvibes.pingset.ui.LocalStore
import com.openvibes.pingset.ui.MoreEmoji
import com.openvibes.pingset.ui.NavState
import com.openvibes.pingset.ui.Route
import com.openvibes.pingset.ui.StickerSheet
import com.openvibes.pingset.ui.VideoContent
import com.openvibes.pingset.ui.VoiceNoteContent
import com.openvibes.pingset.ui.downloadAndOpen
import com.openvibes.pingset.ui.ping
import com.openvibes.pingset.ui.rememberImageRequest
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File
import java.time.Instant
import kotlin.math.roundToInt

// ----------------------------------------------------------------------------- list model

sealed interface ChatItem {
    val key: String
}

data class MsgItem(val m: Message, val showName: Boolean, val lastInCluster: Boolean, val firstInCluster: Boolean) : ChatItem {
    override val key get() = m.id
}

data class DayItem(val label: String, val id: String) : ChatItem {
    override val key get() = "day-$id"
}

/** Newest first (the list uses reverseLayout). Hides messages whose disappearing timer has run out. */
fun buildChatItems(messages: List<Message>, isGroup: Boolean, myId: String, now: Instant = Instant.now()): List<ChatItem> {
    val visible = messages.filter { m ->
        val exp = parseIso(m.expiresAt)
        exp == null || exp.isAfter(now)
    }
    val out = ArrayList<ChatItem>(visible.size + 8)
    for (i in visible.indices) {
        val m = visible[i]
        val prev = visible.getOrNull(i - 1)
        val next = visible.getOrNull(i + 1)
        val newDay = prev == null || dayKey(prev.createdAt) != dayKey(m.createdAt)
        if (newDay) out.add(DayItem(formatDayDivider(m.createdAt, now), dayKey(m.createdAt)?.toString() ?: m.id))
        fun sameCluster(a: Message?, b: Message) = a != null && a.senderId == b.senderId && a.kind != "system" && a.kind != "call" && b.kind != "system" && b.kind != "call" &&
            !a.note && !b.note &&
            dayKey(a.createdAt) == dayKey(b.createdAt)
        val firstInCluster = !sameCluster(prev, m)
        val lastInCluster = !sameCluster(next, m) || (next != null && dayKey(next.createdAt) != dayKey(m.createdAt))
        out.add(MsgItem(m, showName = isGroup && m.senderId != myId && firstInCluster, lastInCluster = lastInCluster, firstInCluster = firstInCluster))
    }
    out.reverse()
    return out
}

// ----------------------------------------------------------------------------- screen

class MessageCallbacks(
    val onLongPress: (Message) -> Unit,
    val onReply: (Message) -> Unit,
    val onOpenMedia: (Message) -> Unit,
    val onReact: (Message, String) -> Unit,
    val onRetry: (Message) -> Unit,
    val onJumpToReply: (String) -> Unit,
    val onPress: (Message, String) -> Unit,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatRoomScreen(chatId: String, jumpTo: String?, nav: NavState) {
    val store = LocalStore.current
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val state by store.chatState.collectAsState()
    val me by store.me.collectAsState()
    val users by store.users.collectAsState()
    val agents by store.agents.collectAsState()
    val loadingSet by store.loadingChats.collectAsState()
    val errors by store.chatErrors.collectAsState()
    val pinnedMap by store.pinned.collectAsState()
    val wsStatus by store.ws.status.collectAsState()
    val foreground by store.inForeground.collectAsState()
    val myId = me?.id.orEmpty()

    val chat = state.chats.firstOrNull { it.id == chatId }
    val messages = state.messages[chatId]
    val hasMore = state.hasMore[chatId] == true
    val loadingOlder = chatId in loadingSet
    val typing = typingText(state, chatId, chat?.isGroup == true)
    val peerBlocked = chat?.peer(myId)?.let { p -> users.firstOrNull { it.id == p.userId }?.isBlocked } == true
    val statusOf = statusLookup(state.agentStatus, agents, users)
    val working = chat?.let { workingAgents(it, myId, statusOf) }.orEmpty()
    val agentLine = chat?.let { agentHeaderLine(it, myId, statusOf, working.size) }

    DisposableEffect(chatId) {
        store.enterChat(chatId)
        onDispose { store.leaveChatScreen(chatId); store.stopTyping(chatId) }
    }
    var wasForeground by remember { mutableStateOf(foreground) }
    LaunchedEffect(foreground) {
        if (foreground && !wasForeground) { store.refreshNewest(chatId); store.markRead(chatId) }
        wasForeground = foreground
    }

    // Kept in the store per chat, so it survives leaving the chat and live updates.
    var text by remember(chatId) { mutableStateOf(store.draft(chatId)) }
    var replyTo by remember(chatId) { mutableStateOf<Message?>(null) }
    var editing by remember(chatId) { mutableStateOf<Message?>(null) }
    LaunchedEffect(chatId) { store.prefills.collect { (id, t) -> if (id == chatId) { editing = null; text = t } } }
    var actionsFor by remember { mutableStateOf<Message?>(null) }
    var deleteFor by remember { mutableStateOf<Message?>(null) }
    var forwardOf by remember { mutableStateOf<Message?>(null) }
    var showAttach by remember { mutableStateOf(false) }
    var showStickers by remember { mutableStateOf(false) }
    var highlightId by remember { mutableStateOf<String?>(null) }
    var pinnedCursor by remember { mutableStateOf(0) }

    val items = remember(messages, chat?.type, myId) { buildChatItems(messages.orEmpty(), chat?.isGroup == true, myId) }
    val itemsNow by rememberUpdatedState(items)
    val listState = rememberLazyListState()

    // --- permissions & pickers
    val micLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (!granted) store.toast("Allow the microphone to record voice notes.")
    }
    var pendingCapture by remember { mutableStateOf<Uri?>(null) }
    val photoLauncher = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        val u = pendingCapture; pendingCapture = null
        if (ok && u != null) { store.sendMedia(chatId, u, "", replyTo); replyTo = null }
    }
    val videoLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CaptureVideo()) { ok ->
        val u = pendingCapture; pendingCapture = null
        if (ok && u != null) { store.sendMedia(chatId, u, "", replyTo); replyTo = null }
    }
    fun newCaptureUri(ext: String): Uri {
        val f = File(ctx.cacheDir, "camera").apply { mkdirs() }.let { File(it, "capture-${System.currentTimeMillis()}.$ext") }
        return FileProvider.getUriForFile(ctx, ctx.packageName + ".files", f)
    }
    var wantCapture by remember { mutableStateOf<String?>(null) }
    val camPermLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val want = wantCapture; wantCapture = null
        if (granted && want != null) {
            if (want == "photo") { val u = newCaptureUri("jpg"); pendingCapture = u; photoLauncher.launch(u) }
            else { val u = newCaptureUri("mp4"); pendingCapture = u; videoLauncher.launch(u) }
        } else if (!granted) store.toast("Allow the camera to take photos and videos.")
    }
    fun capture(kind: String) {
        if (androidx.core.content.ContextCompat.checkSelfPermission(ctx, Manifest.permission.CAMERA) == android.content.pm.PackageManager.PERMISSION_GRANTED) {
            if (kind == "photo") { val u = newCaptureUri("jpg"); pendingCapture = u; photoLauncher.launch(u) }
            else { val u = newCaptureUri("mp4"); pendingCapture = u; videoLauncher.launch(u) }
        } else {
            wantCapture = kind
            camPermLauncher.launch(Manifest.permission.CAMERA)
        }
    }
    val galleryLauncher = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(10)) { uris ->
        uris.forEach { store.sendMedia(chatId, it, "", replyTo) }
        if (uris.isNotEmpty()) replyTo = null
    }
    val fileLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        uris.forEach { store.sendMedia(chatId, it, "", replyTo) }
        if (uris.isNotEmpty()) replyTo = null
    }

    // --- scrolling behaviour
    val newest = items.firstOrNull { it is MsgItem } as? MsgItem
    LaunchedEffect(newest?.m?.id) {
        val n = newest ?: return@LaunchedEffect
        if (n.m.senderId == myId || listState.firstVisibleItemIndex <= 2) listState.animateScrollToItem(0)
    }
    val atBottom by remember { derivedStateOf { listState.firstVisibleItemIndex <= 1 } }
    LaunchedEffect(chatId) {
        snapshotFlow { (listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0) >= itemsNow.size - 8 }.collect { nearTop ->
            if (nearTop && state.hasMore[chatId] == true) store.loadOlder(chatId)
        }
    }
    suspend fun jumpToMessage(id: String) {
        var guard = 0
        while (guard++ < 25) {
            val idx = itemsNow.indexOfFirst { it is MsgItem && it.m.id == id }
            if (idx >= 0) {
                listState.animateScrollToItem(idx, scrollOffset = -200)
                highlightId = id
                delay(1600)
                if (highlightId == id) highlightId = null
                return
            }
            if (store.chatState.value.hasMore[chatId] != true) return
            store.loadOlder(chatId)
        }
    }
    LaunchedEffect(jumpTo, messages != null) { if (jumpTo != null && messages != null) jumpToMessage(jumpTo) }

    val cb = remember(chatId) {
        MessageCallbacks(
            onLongPress = { actionsFor = it },
            onReply = { replyTo = it; editing = null },
            onOpenMedia = { m ->
                val media = m.media ?: return@MessageCallbacks
                when {
                    m.kind == "image" || m.kind == "video" -> nav.push(Route.Viewer(chatId, media.id))
                    m.kind == "pdf" || media.category == "pdf" -> nav.push(Route.Document(media, chatId))
                    else -> scope.launch { downloadAndOpen(store, ctx, media, chatId, share = false) }
                }
            },
            onReact = { m, e -> store.react(m, e) },
            onRetry = { m -> if (m.refusal != null) store.discardLocal(m) else if (m.localState == LocalState.Failed) store.retrySend(m) },
            onJumpToReply = { id -> scope.launch { jumpToMessage(id) } },
            onPress = { m, buttonId -> store.pressButton(m, buttonId) },
        )
    }

    Column(Modifier.fillMaxSize().background(ping.bg).imePadding()) {
        ChatHeader(chat, myId, typing, agentLine, nav, onBack = { nav.pop() })
        if (chat != null && working.isNotEmpty()) AgentStrip(chat, working)
        ConnectionBanner(wsStatus)
        val pinned = pinnedMap[chatId].orEmpty()
        if (pinned.isNotEmpty()) {
            val p = pinned[pinnedCursor.coerceIn(0, pinned.lastIndex)]
            Row(
                Modifier.fillMaxWidth().background(ping.surface).clickable {
                    scope.launch { jumpToMessage(p.id) }
                    pinnedCursor = (pinnedCursor + 1) % pinned.size
                }.padding(horizontal = 14.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Rounded.PushPin, null, tint = ping.accent, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(if (pinned.size > 1) "Pinned message ${pinnedCursor.coerceIn(0, pinned.lastIndex) + 1} of ${pinned.size}" else "Pinned message", color = ping.accent, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                    Text("${p.senderName}: ${previewText(p)}", color = ping.text, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            Box(Modifier.fillMaxWidth().height(1.dp).background(ping.border))
        }

        Box(Modifier.weight(1f).fillMaxWidth()) {
            when {
                chat == null && errors[chatId] != null -> ErrorState(errors[chatId]!!, { store.enterChat(chatId) })
                messages == null && errors[chatId] != null -> ErrorState(errors[chatId]!!, { scope.launch { store.loadInitial(chatId) } })
                messages == null -> LoadingBox()
                items.isEmpty() -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(32.dp)) {
                        Text("👋", fontSize = 40.sp)
                        Spacer(Modifier.height(8.dp))
                        Text("No messages yet", color = ping.text, fontWeight = FontWeight.SemiBold, fontSize = 17.sp)
                        Text("Say hello to ${chat?.name ?: "them"}.", color = ping.muted, fontSize = 14.sp)
                    }
                }
                else -> LazyColumn(
                    state = listState, reverseLayout = true, modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(vertical = 8.dp),
                ) {
                    items(items, key = { it.key }, contentType = { if (it is DayItem) 0 else (it as MsgItem).m.kind }) { item ->
                        when (item) {
                            is DayItem -> DayChip(item.label)
                            is MsgItem -> MessageRow(item, chat, myId, highlightId == item.m.id, cb)
                        }
                    }
                    if (loadingOlder || hasMore) item(key = "older") {
                        Box(Modifier.fillMaxWidth().padding(12.dp), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator(Modifier.size(22.dp), color = ping.accent, strokeWidth = 2.dp)
                        }
                    }
                }
            }
            if (!atBottom && items.isNotEmpty()) {
                FloatingActionButton(
                    onClick = { scope.launch { listState.animateScrollToItem(0) } },
                    modifier = Modifier.align(Alignment.BottomEnd).padding(14.dp).size(42.dp),
                    containerColor = ping.elevated, contentColor = ping.text, shape = CircleShape,
                ) {
                    Icon(Icons.Rounded.KeyboardArrowDown, "Latest")
                }
                val unread = chat?.unreadCount ?: 0
                if (unread > 0) com.openvibes.pingset.ui.Badge(unread, Modifier.align(Alignment.BottomEnd).padding(end = 12.dp, bottom = 50.dp))
            }
        }

        val canWrite = chat != null && !peerBlocked
        if (peerBlocked) {
            Text(
                "You blocked this person. Unblock them in Contacts to send messages.", color = ping.muted, fontSize = 13.sp,
                modifier = Modifier.fillMaxWidth().background(ping.surface).navigationBarsPadding().padding(16.dp),
            )
        } else {
            Composer(
                text = text,
                onText = { text = it; if (editing == null) store.setDraft(chatId, it); store.onComposerChanged(chatId, it) },
                replyTo = replyTo, editing = editing, enabled = canWrite,
                modifier = Modifier.navigationBarsPadding(),
                actions = ComposerActions(
                    onSend = {
                        val e = editing
                        if (e != null) { store.editMessage(e, text); editing = null; text = store.draft(chatId) }
                        else { store.sendText(chatId, text, replyTo); text = ""; store.setDraft(chatId, ""); replyTo = null; store.stopTyping(chatId) }
                    },
                    onAttach = { showAttach = true },
                    onSticker = { showStickers = true },
                    onCancelContext = { if (editing != null) text = store.draft(chatId); editing = null; replyTo = null },
                    onVoice = { file, ms -> store.sendMedia(chatId, Uri.fromFile(file), "", replyTo, forceKind = "audio", durationMs = ms); replyTo = null },
                    hasMicPermission = { androidx.core.content.ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED },
                    requestMicPermission = { micLauncher.launch(Manifest.permission.RECORD_AUDIO) },
                ),
            )
        }
    }

    if (showAttach) AttachSheet(
        onDismiss = { showAttach = false },
        onLibrary = { showAttach = false; galleryLauncher.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)) },
        onPhoto = { showAttach = false; capture("photo") },
        onVideo = { showAttach = false; capture("video") },
        onFile = { showAttach = false; fileLauncher.launch(arrayOf("*/*")) },
    )
    if (showStickers) StickerSheet(onDismiss = { showStickers = false }, onPick = { s ->
        showStickers = false
        store.sendSticker(chatId, s, replyTo); replyTo = null
    })

    actionsFor?.let { m ->
        MessageActionsSheet(
            m, mine = m.senderId == myId, onDismiss = { actionsFor = null },
            onReact = { e -> store.react(m, e) },
            onReply = { replyTo = m; editing = null },
            onCopy = { /* handled below */ },
            onEdit = { editing = m; replyTo = null; text = m.body },
            onForward = { forwardOf = m },
            onPin = { store.setPinned(m, !m.pinned) },
            onStar = { store.setStarred(m, !m.starred) },
            onDelete = { deleteFor = m },
            onShare = {
                val media = m.media
                if (media != null) scope.launch { downloadAndOpen(store, ctx, media, chatId, share = true) }
            },
        )
    }
    deleteFor?.let { m ->
        val mine = m.senderId == myId && !m.deletedForAll && !m.isLocal
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { deleteFor = null }, containerColor = ping.elevated,
            title = { Text("Delete message?", color = ping.text, fontWeight = FontWeight.SemiBold) },
            text = { Text(if (mine) "Choose who it disappears for." else "This removes it from your device only.", color = ping.muted) },
            confirmButton = {
                Column(horizontalAlignment = Alignment.End) {
                    if (mine) TextButton(onClick = { store.deleteMessage(m, true); deleteFor = null }) { Text("Delete for everyone", color = ping.danger) }
                    TextButton(onClick = { store.deleteMessage(m, false); deleteFor = null }) { Text("Delete for me", color = ping.danger) }
                    TextButton(onClick = { deleteFor = null }) { Text("Cancel", color = ping.muted) }
                }
            },
        )
    }
    forwardOf?.let { m -> ForwardSheet(m, onDismiss = { forwardOf = null }) }
}

// ----------------------------------------------------------------------------- header

@Composable
private fun ChatHeader(chat: Chat?, myId: String, typing: String?, agentLine: String?, nav: NavState, onBack: () -> Unit) {
    val callStarter = rememberCallStarter()
    val peer = chat?.peer(myId)
    val peerIsAgent = peer?.isAgent == true
    val subtitle = when {
        chat == null -> ""
        typing != null -> typing
        agentLine != null -> agentLine
        chat.isGroup -> {
            val online = chat.members.count { it.online && it.userId != myId }
            "${chat.members.size} members" + if (online > 0) ", $online online" else ""
        }
        peer != null -> lastSeenText(peer.online, peer.lastSeen)
        else -> ""
    }
    Row(
        Modifier.fillMaxWidth().background(ping.bg).statusBarsPadding().height(60.dp).padding(end = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back", tint = ping.text) }
        Row(
            Modifier.weight(1f).clip(RoundedCornerShape(10.dp)).clickable(enabled = chat != null) { nav.push(Route.ChatInfo(chat!!.id)) }.padding(vertical = 4.dp, horizontal = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Avatar(chat?.name ?: "?", chat?.id.orEmpty(), chat?.avatarUrl ?: peer?.avatarUrl, 38.dp, online = if (chat != null && !chat.isGroup && peer != null && !peerIsAgent) peer.online else null)
            Spacer(Modifier.width(10.dp))
            Column {
                Text(chat?.name ?: "Chat", color = ping.text, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (subtitle.isNotEmpty()) Text(subtitle, color = if (typing != null || (peer?.online == true && !peerIsAgent)) ping.accent else ping.muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        if (chat != null) {
            // Agents can't take calls (CONTRACT §10).
            if (peer != null && peerIsAgent) {
                IconButton(onClick = { nav.push(Route.AgentProfile(peer.userId)) }) { Icon(Icons.Rounded.SmartToy, "Agent profile", tint = ping.text) }
            } else {
                IconButton(onClick = { callStarter(chat, false) }) { Icon(Icons.Rounded.Call, "Voice call", tint = ping.text) }
                IconButton(onClick = { callStarter(chat, true) }) { Icon(Icons.Rounded.Videocam, "Video call", tint = ping.text) }
            }
            IconButton(onClick = { nav.push(Route.ChatInfo(chat.id)) }) { Icon(Icons.Rounded.Info, "Chat info", tint = ping.text) }
        }
    }
    Box(Modifier.fillMaxWidth().height(1.dp).background(ping.border))
}

/** Under the header while an agent is working in this chat: its line and a Stop button. */
@Composable
private fun AgentStrip(chat: Chat, working: List<Pair<Member, AgentStatus>>) {
    val store = LocalStore.current
    val scope = rememberCoroutineScope()
    working.forEach { (member, status) -> androidx.compose.runtime.key(member.userId) {
        var stopping by remember(status) { mutableStateOf(false) }
        Row(
            Modifier.fillMaxWidth().background(ping.elevated).padding(start = 14.dp, end = 6.dp, top = 2.dp, bottom = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            AgentDot("working")
            Spacer(Modifier.width(8.dp))
            val who = if (chat.isGroup) "${member.displayName}: " else ""
            Text(who + status.line.ifBlank { "Working…" }, color = ping.text, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            TextButton(enabled = !stopping, onClick = {
                stopping = true
                scope.launch { if (!store.agentAction(member.userId, "stop", "Asked the agent to stop", chatId = chat.id)) stopping = false }
            }) { Text("Stop", color = if (stopping) ping.muted else ping.danger, fontWeight = FontWeight.SemiBold) }
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(ping.border))
    } }
}

// ----------------------------------------------------------------------------- rows

@Composable
private fun DayChip(label: String) {
    Box(Modifier.fillMaxWidth().padding(vertical = 8.dp), contentAlignment = Alignment.Center) {
        Text(
            label, color = ping.muted, fontSize = 12.sp, fontWeight = FontWeight.Medium,
            modifier = Modifier.clip(RoundedCornerShape(10.dp)).background(ping.surface).padding(horizontal = 12.dp, vertical = 4.dp),
        )
    }
}

private val urlRegex = Regex("""https?://[^\s<]+""")

fun linkified(text: String, linkColor: Color): AnnotatedString = buildAnnotatedString {
    var last = 0
    for (m in urlRegex.findAll(text)) {
        append(text.substring(last, m.range.first))
        val url = m.value.trimEnd('.', ',', ')', '!', '?', ';', ':')
        withLink(LinkAnnotation.Url(url, TextLinkStyles(SpanStyle(color = linkColor, textDecoration = TextDecoration.Underline)))) { append(url) }
        append(m.value.substring(url.length))
        last = m.range.last + 1
    }
    append(text.substring(last))
}

@Composable
private fun Modifier.swipeToReply(enabled: Boolean, onReply: () -> Unit): Modifier {
    val scope = rememberCoroutineScope()
    val offset = remember { Animatable(0f) }
    val haptic = LocalHapticFeedback.current
    val threshold = with(LocalDensity.current) { 60.dp.toPx() }
    var fired by remember { mutableStateOf(false) }
    return this
        .offset { IntOffset(offset.value.roundToInt(), 0) }
        .pointerInput(enabled) {
            if (!enabled) return@pointerInput
            detectHorizontalDragGestures(
                onDragStart = { fired = false },
                onDragEnd = { scope.launch { offset.animateTo(0f) } },
                onDragCancel = { scope.launch { offset.animateTo(0f) } },
            ) { change, dx ->
                change.consume()
                scope.launch { offset.snapTo((offset.value + dx * 0.6f).coerceIn(0f, threshold * 1.3f)) }
                if (!fired && offset.value + dx * 0.6f >= threshold) {
                    fired = true
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    onReply()
                }
            }
        }
}

@OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
@Composable
private fun MessageRow(item: MsgItem, chat: Chat?, myId: String, highlighted: Boolean, cb: MessageCallbacks) {
    val m = item.m
    val compact = LocalCompact.current
    val mine = m.senderId == myId
    val isGroup = chat?.isGroup == true

    if (m.note && !m.deletedForAll) {
        Text(
            m.body, color = ping.muted, fontSize = 12.sp, textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp, horizontal = 32.dp),
        )
        return
    }
    if (m.kind == "system" || m.kind == "call") {
        Box(Modifier.fillMaxWidth().padding(vertical = 6.dp, horizontal = 24.dp), contentAlignment = Alignment.Center) {
            Text(
                previewText(m).ifBlank { m.body }, color = ping.muted, fontSize = 12.sp, textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                modifier = Modifier.clip(RoundedCornerShape(10.dp)).background(ping.surface).padding(horizontal = 12.dp, vertical = 5.dp),
            )
        }
        return
    }

    val bg by animateColorAsState(
        when {
            highlighted -> ping.accent.copy(alpha = 0.22f)
            else -> Color.Transparent
        }, label = "hl",
    )
    val vPad = if (compact) 1.dp else 2.dp
    val topGap = if (item.firstInCluster) (if (compact) 5.dp else 8.dp) else 0.dp

    Row(
        Modifier.fillMaxWidth().background(bg).padding(start = 8.dp, end = 8.dp, top = topGap + vPad, bottom = vPad)
            .swipeToReply(!m.isLocal && !m.deletedForAll) { cb.onReply(m) },
        horizontalArrangement = if (mine) Arrangement.End else Arrangement.Start,
        verticalAlignment = Alignment.Bottom,
    ) {
        if (!mine && isGroup) {
            Box(Modifier.width(34.dp)) {
                if (item.lastInCluster) Avatar(m.senderName, m.senderId, m.senderAvatarUrl, 28.dp)
            }
        }
        Column(horizontalAlignment = if (mine) Alignment.End else Alignment.Start, modifier = Modifier.widthIn(max = 310.dp)) {
            Bubble(m, mine, item, cb, m.card?.let { pressedText(it, chat, myId) })
            if (m.reactions.isNotEmpty()) {
                FlowRow(Modifier.padding(top = 3.dp, start = 4.dp, end = 4.dp), horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    m.reactions.forEach { r ->
                        val own = r.userIds.contains(myId)
                        Row(
                            Modifier.clip(RoundedCornerShape(12.dp)).background(if (own) ping.accentSoft else ping.elevated)
                                .clickable { cb.onReact(m, r.emoji) }.padding(horizontal = 8.dp, vertical = 3.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(r.emoji, fontSize = 14.sp)
                            if (r.userIds.size > 1) Text(" ${r.userIds.size}", color = if (own) ping.accent else ping.muted, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Bubble(m: Message, mine: Boolean, item: MsgItem, cb: MessageCallbacks, pressedLine: String?) {
    val isSticker = m.kind == "sticker" && !m.deletedForAll
    val shape = RoundedCornerShape(
        topStart = 14.dp, topEnd = 14.dp,
        bottomStart = if (!mine && item.lastInCluster) 4.dp else 14.dp,
        bottomEnd = if (mine && item.lastInCluster) 4.dp else 14.dp,
    )
    val container = if (isSticker) Modifier else Modifier.clip(shape).background(if (mine) ping.bubbleOwn else ping.bubbleOther)
        .then(if (mine) Modifier.border(1.dp, ping.bubbleOwnBorder, shape) else Modifier)
    Column(
        container.combinedClickable(onClick = { if (m.localState == LocalState.Failed) cb.onRetry(m) }, onLongClick = { if (!m.isLocal) cb.onLongPress(m) })
            .padding(horizontal = if (isSticker) 0.dp else 10.dp, vertical = if (isSticker) 0.dp else 6.dp),
    ) {
        if (item.showName) {
            Text(m.senderName, color = Color(avatarColorFor(m.senderId)).lighten(), fontSize = 13.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(bottom = 2.dp))
        }
        if (m.forwarded && !m.deletedForAll) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(bottom = 2.dp)) {
                Icon(Icons.AutoMirrored.Rounded.Forward, null, tint = ping.muted, modifier = Modifier.size(13.dp))
                Spacer(Modifier.width(4.dp))
                Text("Forwarded", color = ping.muted, fontSize = 12.sp, fontStyle = FontStyle.Italic)
            }
        }
        m.replyTo?.takeIf { !m.deletedForAll }?.let { r ->
            Row(
                Modifier.padding(bottom = 4.dp).clip(RoundedCornerShape(8.dp)).background(Color.Black.copy(alpha = 0.2f)).clickable { cb.onJumpToReply(r.id) }.widthIn(min = 120.dp),
            ) {
                Box(Modifier.width(3.dp).height(38.dp).background(ping.accent))
                Column(Modifier.padding(horizontal = 8.dp, vertical = 4.dp)) {
                    Text(r.senderName, color = ping.accent, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                    Text(replyPreview(r), color = ping.muted, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        val card = m.card
        if (m.deletedForAll) {
            Text("🚫 This message was deleted", color = ping.muted, fontSize = 14.sp, fontStyle = FontStyle.Italic)
        } else if (card != null) {
            CardContent(card, pressedLine, enabled = !m.isLocal) { buttonId -> cb.onPress(m, buttonId) }
        } else {
            when (m.kind) {
                "image" -> ImageContent(m, onClick = { cb.onOpenMedia(m) })
                "video" -> VideoContent(m, onClick = { cb.onOpenMedia(m) })
                "audio" -> VoiceNoteContent(m, mine)
                "pdf", "file" -> FileContent(m, onClick = { cb.onOpenMedia(m) })
                "sticker" -> StickerContent(m)
            }
            if (m.body.isNotBlank() && m.kind != "sticker") {
                Text(
                    linkified(m.body, ping.accent), color = ping.text, fontSize = 16.sp, lineHeight = 21.sp,
                    modifier = Modifier.padding(top = if (m.media != null) 5.dp else 0.dp),
                )
            }
        }
        m.refusal?.let { Text(it, color = ping.danger, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp)) }
        // meta row
        Row(Modifier.align(Alignment.End).padding(top = 2.dp), verticalAlignment = Alignment.CenterVertically) {
            if (m.starred) Icon(Icons.Rounded.Star, "Starred", tint = ping.warning, modifier = Modifier.size(12.dp).padding(end = 2.dp))
            if (m.pinned) Icon(Icons.Rounded.PushPin, "Pinned", tint = ping.muted, modifier = Modifier.size(12.dp).padding(end = 2.dp))
            if (m.editedAt != null && !m.deletedForAll) Text("edited ", color = ping.muted, fontSize = 11.sp)
            Text(
                if (m.refusal != null) "Not sent · tap to remove" else if (m.localState == LocalState.Failed) "Not sent · tap to retry" else formatClock(m.createdAt),
                color = if (m.localState == LocalState.Failed) ping.danger else ping.muted, fontSize = 11.sp,
            )
            if (mine && !m.deletedForAll) {
                Spacer(Modifier.width(3.dp))
                when {
                    m.localState == LocalState.Sending -> Icon(Icons.Rounded.AccessTime, "Sending", tint = ping.muted, modifier = Modifier.size(13.dp))
                    m.localState == LocalState.Failed -> Icon(Icons.Rounded.ErrorOutline, "Failed", tint = ping.danger, modifier = Modifier.size(14.dp))
                    m.status == "read" -> Icon(Icons.Rounded.DoneAll, "Read", tint = ping.accent, modifier = Modifier.size(15.dp))
                    m.status == "delivered" -> Icon(Icons.Rounded.DoneAll, "Delivered", tint = ping.muted, modifier = Modifier.size(15.dp))
                    else -> Icon(Icons.Rounded.Done, "Sent", tint = ping.muted, modifier = Modifier.size(15.dp))
                }
            }
        }
    }
}

/** An agent's card: title, text, buttons; a single-use card locks once pressed (as on the web). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CardContent(card: Card, pressedLine: String?, enabled: Boolean, onPress: (String) -> Unit) {
    Column(Modifier.widthIn(min = 200.dp)) {
        if (card.title.isNotBlank()) Text(card.title, color = ping.text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
        if (card.text.isNotBlank()) Text(linkified(card.text, ping.accent), color = ping.text, fontSize = 15.sp, lineHeight = 20.sp)
        FlowRow(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            card.buttons.forEach { b ->
                val chosen = card.pressed?.buttonId == b.id
                val shape = RoundedCornerShape(6.dp)
                val fill = if (b.style == "primary") ping.accent else ping.surface
                val ink = when {
                    b.style == "primary" -> ping.onAccent
                    b.style == "danger" -> ping.danger
                    else -> ping.text
                }
                val edge = when {
                    chosen -> ping.accent
                    b.style == "danger" -> ping.danger.copy(alpha = 0.6f)
                    else -> ping.border
                }
                val clickable = enabled && !card.locked
                Row(
                    Modifier.clip(shape).background(fill).border(1.dp, edge, shape)
                        .clickable(enabled = clickable) { onPress(b.id) }
                        .alpha(if (card.locked && !chosen) 0.45f else 1f)
                        .padding(horizontal = 12.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (chosen) {
                        Icon(Icons.Rounded.Check, null, tint = ink, modifier = Modifier.size(14.dp))
                        Spacer(Modifier.width(4.dp))
                    }
                    Text(b.label, color = ink, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }
        if (pressedLine != null) Text(pressedLine, color = ping.muted, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp))
    }
}

private fun Color.lighten(): Color = Color(
    red = (red + (1f - red) * 0.45f), green = (green + (1f - green) * 0.45f), blue = (blue + (1f - blue) * 0.45f), alpha = alpha,
)

@Composable
private fun StickerContent(m: Message) {
    val store = LocalStore.current
    val s = m.sticker
    if (s == null) { Text("Sticker", color = ping.muted); return }
    coil.compose.AsyncImage(
        model = rememberImageRequest(store.abs(s.url), "stk-" + s.id), contentDescription = s.label,
        modifier = Modifier.size(132.dp),
    )
}

// ----------------------------------------------------------------------------- actions sheet

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun MessageActionsSheet(
    m: Message,
    mine: Boolean,
    onDismiss: () -> Unit,
    onReact: (String) -> Unit,
    onReply: () -> Unit,
    onCopy: () -> Unit,
    onEdit: () -> Unit,
    onForward: () -> Unit,
    onPin: () -> Unit,
    onStar: () -> Unit,
    onDelete: () -> Unit,
    onShare: () -> Unit,
) {
    val clipboard = LocalClipboardManager.current
    val store = LocalStore.current
    var more by remember { mutableStateOf(false) }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = ping.elevated) {
        Column(Modifier.navigationBarsPadding().padding(bottom = 10.dp)) {
            if (!m.deletedForAll) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    listOf("👍", "❤️", "😂", "😮", "😢", "🙏").forEach { e ->
                        val own = m.reactions.firstOrNull { it.emoji == e }?.userIds?.isNotEmpty() == true
                        Box(
                            Modifier.size(46.dp).clip(CircleShape).background(if (own) ping.accentSoft else Color.Transparent).clickable { onReact(e); onDismiss() },
                            contentAlignment = Alignment.Center,
                        ) { Text(e, fontSize = 26.sp) }
                    }
                    Box(
                        Modifier.size(40.dp).clip(CircleShape).background(ping.surface).clickable { more = !more },
                        contentAlignment = Alignment.Center,
                    ) { Text(if (more) "–" else "+", color = ping.text, fontSize = 22.sp) }
                }
                if (more) {
                    FlowRow(Modifier.fillMaxWidth().padding(horizontal = 12.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                        MoreEmoji.forEach { e ->
                            Box(Modifier.size(42.dp).clip(CircleShape).clickable { onReact(e); onDismiss() }, contentAlignment = Alignment.Center) { Text(e, fontSize = 24.sp) }
                        }
                    }
                }
                Spacer(Modifier.height(4.dp))
                SheetAction(Icons.AutoMirrored.Rounded.Reply, "Reply") { onReply(); onDismiss() }
                if (m.body.isNotBlank()) SheetAction(Icons.Rounded.ContentCopy, "Copy") {
                    clipboard.setText(AnnotatedString(m.body)); store.toast("Copied"); onCopy(); onDismiss()
                }
                if (mine && m.kind == "text") SheetAction(Icons.Rounded.Edit, "Edit") { onEdit(); onDismiss() }
                SheetAction(Icons.AutoMirrored.Rounded.Forward, "Forward") { onForward(); onDismiss() }
                if (m.media != null) SheetAction(Icons.Rounded.Share, "Share file") { onShare(); onDismiss() }
                SheetAction(Icons.Rounded.PushPin, if (m.pinned) "Unpin" else "Pin") { onPin(); onDismiss() }
                SheetAction(if (m.starred) Icons.Rounded.StarBorder else Icons.Rounded.Star, if (m.starred) "Unstar" else "Star") { onStar(); onDismiss() }
            }
            SheetAction(Icons.Rounded.Delete, "Delete", danger = true) { onDelete(); onDismiss() }
        }
    }
}

// ----------------------------------------------------------------------------- forward

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ForwardSheet(m: Message, onDismiss: () -> Unit) {
    val store = LocalStore.current
    val state by store.chatState.collectAsState()
    var picked by remember { mutableStateOf(setOf<String>()) }
    val chats = state.chats.filter { !it.archived }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = ping.elevated) {
        Column(Modifier.navigationBarsPadding().fillMaxWidth().heightIn(max = 560.dp)) {
            Text("Forward to…", color = ping.text, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp))
            LazyColumn(Modifier.weight(1f, fill = false)) {
                items(chats, key = { it.id }) { c ->
                    val on = c.id in picked
                    Row(
                        Modifier.fillMaxWidth().clickable { picked = if (on) picked - c.id else picked + c.id }.padding(horizontal = 20.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Avatar(c.name, c.id, c.avatarUrl ?: c.peer(store.me.value?.id.orEmpty())?.avatarUrl, 40.dp)
                        Spacer(Modifier.width(12.dp))
                        Text(c.name, color = ping.text, fontSize = 16.sp, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Box(Modifier.size(24.dp).clip(CircleShape).background(if (on) ping.accent else ping.surface), contentAlignment = Alignment.Center) {
                            if (on) Icon(Icons.Rounded.Check, null, tint = ping.onAccent, modifier = Modifier.size(16.dp))
                        }
                    }
                }
            }
            Box(Modifier.padding(16.dp)) {
                com.openvibes.pingset.ui.PrimaryButton(if (picked.isEmpty()) "Pick a chat" else "Send to ${picked.size}", Modifier.fillMaxWidth(), enabled = picked.isNotEmpty()) {
                    store.forward(m, picked.toList()); onDismiss()
                }
            }
        }
    }
}

