package com.openvibes.pingset.ui.screens

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Archive
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.automirrored.rounded.Chat
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Group
import androidx.compose.material.icons.rounded.GroupAdd
import androidx.compose.material.icons.rounded.MarkChatUnread
import androidx.compose.material.icons.rounded.NotificationsOff
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Unarchive
import androidx.compose.material.icons.rounded.Done
import androidx.compose.material.icons.rounded.DoneAll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.openvibes.pingset.data.Chat
import com.openvibes.pingset.data.Feature
import com.openvibes.pingset.data.Message
import com.openvibes.pingset.data.SearchResult
import com.openvibes.pingset.data.User
import com.openvibes.pingset.data.chatRowPreview
import com.openvibes.pingset.data.formatListTime
import com.openvibes.pingset.data.lastSeenText
import com.openvibes.pingset.data.may
import com.openvibes.pingset.data.previewText
import com.openvibes.pingset.data.agentStatusText
import com.openvibes.pingset.data.typingText
import com.openvibes.pingset.ui.Avatar
import com.openvibes.pingset.ui.Badge
import com.openvibes.pingset.ui.ConnectionBanner
import com.openvibes.pingset.ui.EmptyState
import com.openvibes.pingset.ui.ErrorState
import com.openvibes.pingset.ui.Hairline
import com.openvibes.pingset.ui.LoadingBox
import com.openvibes.pingset.ui.LocalCompact
import com.openvibes.pingset.ui.LocalStore
import com.openvibes.pingset.ui.NavState
import com.openvibes.pingset.ui.PingField
import com.openvibes.pingset.ui.PrimaryButton
import com.openvibes.pingset.ui.Route
import com.openvibes.pingset.ui.SecondaryButton
import com.openvibes.pingset.ui.SectionLabel
import com.openvibes.pingset.ui.ConfirmDialog
import com.openvibes.pingset.ui.TopBar
import com.openvibes.pingset.ui.ping
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
fun SearchBox(value: String, onChange: (String) -> Unit, hint: String, modifier: Modifier = Modifier) {
    Row(
        modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp).height(42.dp).clip(RoundedCornerShape(12.dp)).background(ping.surface)
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Rounded.Search, null, tint = ping.muted, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(8.dp))
        Box(Modifier.weight(1f)) {
            if (value.isEmpty()) Text(hint, color = ping.muted, fontSize = 15.sp)
            BasicTextField(
                value, onChange, singleLine = true,
                textStyle = TextStyle(color = ping.text, fontSize = 15.sp), cursorBrush = SolidColor(ping.accent),
                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(imeAction = ImeAction.Search),
                modifier = Modifier.fillMaxWidth(),
            )
        }
        if (value.isNotEmpty()) {
            IconButton(onClick = { onChange("") }, Modifier.size(28.dp)) { Icon(Icons.Rounded.Close, "Clear", tint = ping.muted, modifier = Modifier.size(18.dp)) }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun ChatListScreen(nav: NavState) {
    val store = LocalStore.current
    val state by store.chatState.collectAsState()
    val loading by store.chatsLoading.collectAsState()
    val error by store.chatsError.collectAsState()
    val wsStatus by store.ws.status.collectAsState()
    val me by store.me.collectAsState()
    val myId = me?.id.orEmpty()
    val scope = rememberCoroutineScope()

    var query by remember { mutableStateOf("") }
    var archived by remember { mutableStateOf(false) }
    var menuFor by remember { mutableStateOf<Chat?>(null) }
    var confirmClear by remember { mutableStateOf<Chat?>(null) }
    var fabMenu by remember { mutableStateOf(false) }
    var results by remember { mutableStateOf<SearchResult?>(null) }
    var searching by remember { mutableStateOf(false) }

    LaunchedEffect(archived) { if (archived) store.refreshArchived() }
    LaunchedEffect(query) {
        if (query.trim().length < 2) { results = null; searching = false; return@LaunchedEffect }
        searching = true
        delay(300)
        results = try { store.api?.search(query.trim()) } catch (_: Exception) { null }
        searching = false
    }

    val shown = remember(state.chats, archived, query) {
        val q = query.trim().lowercase()
        state.chats.filter { it.archived == archived && (q.isEmpty() || it.name.lowercase().contains(q) || it.members.any { m -> m.displayName.lowercase().contains(q) }) }
    }
    val activeNames = remember(state.chats) { state.chats.associate { it.id to it.name } }

    Column(Modifier.fillMaxSize().background(ping.bg)) {
        TopBar(
            if (archived) "Archived" else "Chats",
            onBack = if (archived) ({ archived = false }) else null,
            actions = {
                if (!archived) IconButton(onClick = { archived = true }) { Icon(Icons.Rounded.Archive, "Archived chats", tint = ping.muted) }
            },
        )
        ConnectionBanner(wsStatus)
        SearchBox(query, { query = it }, "Search chats and messages")
        Box(Modifier.weight(1f)) {
            PullToRefreshBox(
                isRefreshing = loading && state.chats.isNotEmpty(),
                onRefresh = { scope.launch { if (archived) store.refreshArchived() else store.refreshChats() } },
                modifier = Modifier.fillMaxSize(),
            ) {
                when {
                    loading && state.chats.isEmpty() -> LoadingBox()
                    error != null && state.chats.isEmpty() -> ErrorState(error!!, { scope.launch { store.refreshChats() } })
                    shown.isEmpty() && (results == null || query.isEmpty()) -> {
                        if (query.isNotEmpty()) EmptyState(Icons.Rounded.Search, "No matches", if (searching) "Searching…" else "No chat matches “${query.trim()}”.")
                        else if (archived) EmptyState(Icons.Rounded.Archive, "Nothing archived", "Archived chats show up here. Swipe a chat to archive it.")
                        else if (!me.may(Feature.PEOPLE)) EmptyState(Icons.AutoMirrored.Rounded.Chat, "No chats yet", "When somebody writes to you, the chat opens here and you can answer.")
                        else EmptyState(Icons.AutoMirrored.Rounded.Chat, "No chats yet", "Start a conversation with someone on your server.") {
                            PrimaryButton("New chat", onClick = { nav.push(Route.NewChat) })
                        }
                    }
                    else -> LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 88.dp)) {
                        items(shown, key = { it.id }) { chat ->
                            ChatRow(
                                chat, myId, typingText(state, chat.id, chat.isGroup),
                                onClick = { nav.openChat(chat.id) },
                                onLongClick = { menuFor = chat },
                                onSwipeArchive = { store.setChatPrefs(chat.id, archived = !chat.archived) },
                                onSwipePin = { store.setChatPrefs(chat.id, pinned = !chat.pinned) },
                            )
                        }
                        val msgs = results?.messages.orEmpty()
                        if (query.isNotEmpty() && msgs.isNotEmpty()) {
                            item(key = "msgs-header") { SectionLabel("Messages") }
                            items(msgs, key = { "m-" + it.id }) { m ->
                                MessageHit(m, activeNames[m.chatId].orEmpty()) { nav.openChat(m.chatId, m.id) }
                            }
                        }
                    }
                }
            }
            if (!archived && (me.may(Feature.PEOPLE) || me.may(Feature.GROUPS))) {
                Box(Modifier.align(Alignment.BottomEnd).padding(16.dp)) {
                    FloatingActionButton(
                        onClick = { fabMenu = true }, containerColor = ping.accent, contentColor = ping.onAccent,
                        shape = RoundedCornerShape(14.dp),
                    ) { Icon(Icons.Rounded.Edit, "New chat") }
                    DropdownMenu(fabMenu, { fabMenu = false }, containerColor = ping.elevated) {
                        if (me.may(Feature.PEOPLE)) DropdownMenuItem(
                            text = { Text("New chat", color = ping.text) },
                            leadingIcon = { Icon(Icons.AutoMirrored.Rounded.Chat, null, tint = ping.muted) },
                            onClick = { fabMenu = false; nav.push(Route.NewChat) },
                        )
                        if (me.may(Feature.GROUPS)) DropdownMenuItem(
                            text = { Text("New group", color = ping.text) },
                            leadingIcon = { Icon(Icons.Rounded.GroupAdd, null, tint = ping.muted) },
                            onClick = { fabMenu = false; nav.push(Route.NewGroup) },
                        )
                    }
                }
            }
        }
    }

    menuFor?.let { chat ->
        val sheet = rememberModalBottomSheetState()
        ModalBottomSheet(onDismissRequest = { menuFor = null }, sheetState = sheet, containerColor = ping.elevated) {
            Column(Modifier.navigationBarsPadding().padding(bottom = 12.dp)) {
                Text(chat.name, color = ping.text, fontWeight = FontWeight.SemiBold, fontSize = 17.sp, modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp))
                SheetAction(Icons.Rounded.PushPin, if (chat.pinned) "Unpin" else "Pin") { store.setChatPrefs(chat.id, pinned = !chat.pinned); menuFor = null }
                SheetAction(Icons.Rounded.NotificationsOff, if (chat.muted) "Unmute" else "Mute") { store.setChatPrefs(chat.id, muted = !chat.muted); menuFor = null }
                SheetAction(if (chat.archived) Icons.Rounded.Unarchive else Icons.Rounded.Archive, if (chat.archived) "Unarchive" else "Archive") {
                    store.setChatPrefs(chat.id, archived = !chat.archived); menuFor = null
                }
                if (chat.unreadCount > 0) SheetAction(Icons.Rounded.Done, "Mark as read") { store.markRead(chat.id); menuFor = null }
                else SheetAction(Icons.Rounded.MarkChatUnread, "Mark as unread") { store.setChatPrefs(chat.id, markUnread = true); menuFor = null }
                SheetAction(Icons.Rounded.Delete, "Clear chat", danger = true) { confirmClear = chat; menuFor = null }
            }
        }
    }
    confirmClear?.let { chat ->
        ConfirmDialog(
            "Clear this chat?", "All messages in “${chat.name}” are removed for you. Other people keep theirs.", "Clear", danger = true,
            onConfirm = { store.clearChat(chat.id) }, onDismiss = { confirmClear = null },
        )
    }
}

@Composable
fun SheetAction(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, danger: Boolean = false, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 20.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, tint = if (danger) ping.danger else ping.muted, modifier = Modifier.size(22.dp))
        Spacer(Modifier.width(18.dp))
        Text(label, color = if (danger) ping.danger else ping.text, fontSize = 16.sp)
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
private fun ChatRow(
    chat: Chat,
    myId: String,
    typing: String?,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onSwipeArchive: () -> Unit,
    onSwipePin: () -> Unit,
) {
    val compact = LocalCompact.current
    val dismiss = rememberSwipeToDismissBoxState(confirmValueChange = { v ->
        when (v) {
            SwipeToDismissBoxValue.EndToStart -> onSwipeArchive()
            SwipeToDismissBoxValue.StartToEnd -> onSwipePin()
            else -> {}
        }
        false
    })
    SwipeToDismissBox(
        state = dismiss,
        backgroundContent = {
            val toEnd = dismiss.dismissDirection == SwipeToDismissBoxValue.StartToEnd
            Box(
                Modifier.fillMaxSize().background(if (toEnd) ping.accent else ping.warning.copy(alpha = 0.85f)).padding(horizontal = 24.dp),
                contentAlignment = if (toEnd) Alignment.CenterStart else Alignment.CenterEnd,
            ) {
                Icon(
                    if (toEnd) Icons.Rounded.PushPin else if (chat.archived) Icons.Rounded.Unarchive else Icons.Rounded.Archive, null,
                    tint = ping.onAccent,
                )
            }
        },
    ) {
        val peer = chat.peer(myId)
        val last = chat.lastMessage
        val unread = chat.unreadCount > 0
        Row(
            Modifier.fillMaxWidth().background(ping.bg).combinedClickable(onClick = onClick, onLongClick = onLongClick)
                .padding(horizontal = 14.dp, vertical = if (compact) 8.dp else 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Avatar(chat.name, chat.id, chat.avatarUrl ?: peer?.avatarUrl, size = if (compact) 44.dp else 52.dp, online = if (!chat.isGroup && peer != null && !peer.isAgent) peer.online else null)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (chat.isGroup) {
                        Icon(Icons.Rounded.Group, null, tint = ping.muted, modifier = Modifier.size(16.dp).padding(end = 2.dp))
                        Spacer(Modifier.width(3.dp))
                    }
                    Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            chat.name, color = ping.text, fontSize = 16.sp, fontWeight = if (unread) FontWeight.Bold else FontWeight.SemiBold,
                            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false),
                        )
                        if (chat.muted) Icon(Icons.Rounded.NotificationsOff, "Muted", tint = ping.muted, modifier = Modifier.padding(start = 6.dp).size(14.dp))
                    }
                    Spacer(Modifier.width(8.dp))
                    Text(
                        formatListTime(last?.createdAt ?: chat.updatedAt), color = if (unread) ping.accent else ping.muted, fontSize = 12.sp,
                    )
                }
                Spacer(Modifier.height(3.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (typing != null) {
                        Text(typing, color = ping.accent, fontSize = 14.sp, maxLines = 1, modifier = Modifier.weight(1f))
                    } else {
                        if (last != null && last.senderId == myId && !last.deletedForAll && last.kind != "system") {
                            Icon(
                                if (last.status == "sent") Icons.Rounded.Done else Icons.Rounded.DoneAll, null,
                                tint = if (last.status == "read") ping.accent else ping.muted, modifier = Modifier.size(15.dp).padding(end = 2.dp),
                            )
                            Spacer(Modifier.width(2.dp))
                        }
                        Text(
                            chatRowPreview(chat, myId), color = if (unread) ping.text else ping.muted, fontSize = 14.sp,
                            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
                        )
                    }
                    if (chat.pinned) Icon(Icons.Rounded.PushPin, "Pinned", tint = ping.muted, modifier = Modifier.padding(start = 6.dp).size(15.dp))
                    if (unread) Badge(chat.unreadCount, Modifier.padding(start = 8.dp), muted = chat.muted)
                }
            }
        }
    }
    Hairline(Modifier.padding(start = 80.dp))
}

@Composable
private fun MessageHit(m: Message, chatName: String, onClick: () -> Unit) {
    Column(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 10.dp)) {
        Row {
            Text(chatName.ifBlank { "Chat" }, color = ping.accent, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            Text(formatListTime(m.createdAt), color = ping.muted, fontSize = 12.sp)
        }
        Text("${m.senderName}: ${previewText(m)}", color = ping.text, fontSize = 14.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

// ----------------------------------------------------------------------------- user rows & pickers

@Composable
fun UserRow(user: User, onClick: (() -> Unit)? = null, trailing: @Composable (() -> Unit)? = null, subtitle: String? = null) {
    Row(
        Modifier.fillMaxWidth().then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier).padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Avatar(user.displayName, user.id, user.avatarUrl, 44.dp, online = if (user.isAgent) null else user.online)
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(user.displayName, color = ping.text, fontSize = 16.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val line = subtitle ?: if (user.isAgent) agentStatusText(user.agent?.status) else lastSeenText(user.online, user.lastSeen)
            Text(line, color = if (user.online && subtitle == null && !user.isAgent) ping.accent else ping.muted, fontSize = 13.sp, maxLines = 1)
        }
        trailing?.invoke()
    }
}

@Composable
fun NewChatScreen(nav: NavState) {
    val store = LocalStore.current
    val all by store.users.collectAsState()
    val me by store.me.collectAsState()
    var query by remember { mutableStateOf("") }
    var remote by remember { mutableStateOf<List<User>?>(null) }
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) { store.refreshUsers() }
    LaunchedEffect(query) {
        if (query.isBlank()) { remote = null; return@LaunchedEffect }
        delay(250)
        remote = try { store.api?.users(query.trim()) } catch (_: Exception) { null }
    }
    val list = (remote ?: all).filter { it.id != me?.id && !it.isBlocked }

    Column(Modifier.fillMaxSize().background(ping.bg)) {
        TopBar("New chat", onBack = { nav.pop() })
        SearchBox(query, { query = it }, "Search people")
        LazyColumn(Modifier.weight(1f)) {
            if (me.may(Feature.GROUPS)) item(key = "new-group") {
                Row(
                    Modifier.fillMaxWidth().clickable { nav.pop(); nav.push(Route.NewGroup) }.padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.size(44.dp).clip(CircleShape).background(ping.accentSoft), contentAlignment = Alignment.Center) {
                        Icon(Icons.Rounded.GroupAdd, null, tint = ping.accent)
                    }
                    Spacer(Modifier.width(14.dp))
                    Text("New group", color = ping.text, fontSize = 16.sp, fontWeight = FontWeight.Medium)
                }
            }
            if (list.isEmpty()) {
                item(key = "empty") {
                    Box(Modifier.fillMaxWidth().height(200.dp), contentAlignment = Alignment.Center) {
                        Text(if (query.isBlank()) "No other people on this server yet." else "Nobody matches “${query.trim()}”.", color = ping.muted)
                    }
                }
            }
            items(list, key = { it.id }) { u ->
                UserRow(u, onClick = {
                    if (!busy) {
                        busy = true
                        scope.launch {
                            val chat = store.openDirect(u.id)
                            busy = false
                            if (chat != null) nav.openChat(chat.id)
                        }
                    }
                })
            }
        }
    }
}

@Composable
fun NewGroupScreen(nav: NavState) {
    val store = LocalStore.current
    val all by store.users.collectAsState()
    val me by store.me.collectAsState()
    var name by remember { mutableStateOf("") }
    var description by remember { mutableStateOf("") }
    var selected by remember { mutableStateOf(setOf<String>()) }
    var query by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(Unit) { store.refreshUsers() }
    val people = all.filter { it.id != me?.id && !it.isBlocked && (query.isBlank() || it.displayName.contains(query.trim(), true)) }

    Column(Modifier.fillMaxSize().background(ping.bg)) {
        TopBar("New group", onBack = { nav.pop() })
        LazyColumn(Modifier.weight(1f)) {
            item(key = "fields") {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    PingField(name, { name = it }, "Group name")
                    PingField(description, { description = it }, "Description (optional)", singleLine = false)
                }
                SectionLabel("Members (${selected.size})")
                SearchBox(query, { query = it }, "Search people")
            }
            items(people, key = { it.id }) { u ->
                val on = u.id in selected
                UserRow(u, onClick = { selected = if (on) selected - u.id else selected + u.id }, trailing = {
                    Box(
                        Modifier.size(24.dp).clip(CircleShape).background(if (on) ping.accent else ping.elevated),
                        contentAlignment = Alignment.Center,
                    ) { if (on) Icon(Icons.Rounded.Check, null, tint = ping.onAccent, modifier = Modifier.size(16.dp)) }
                })
            }
        }
        Box(Modifier.fillMaxWidth().background(ping.surface).navigationBarsPadding().padding(12.dp)) {
            PrimaryButton("Create group", Modifier.fillMaxWidth(), enabled = name.isNotBlank() && selected.isNotEmpty(), loading = busy) {
                busy = true
                scope.launch {
                    val chat = store.createGroup(name, description, selected.toList())
                    busy = false
                    if (chat != null) nav.openChat(chat.id)
                }
            }
        }
    }
}
