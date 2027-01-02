package com.openvibes.pingset.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AdminPanelSettings
import androidx.compose.material.icons.rounded.Archive
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.rounded.Call
import androidx.compose.material.icons.rounded.CameraAlt
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.automirrored.rounded.Logout
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.NotificationsOff
import androidx.compose.material.icons.rounded.PersonAdd
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material.icons.rounded.SmartToy
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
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
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.openvibes.pingset.data.Chat
import com.openvibes.pingset.data.DisappearingOptions
import com.openvibes.pingset.data.Feature
import com.openvibes.pingset.data.Member
import com.openvibes.pingset.data.Message
import com.openvibes.pingset.data.Summary
import com.openvibes.pingset.data.disappearingLabel
import com.openvibes.pingset.data.formatBytes
import com.openvibes.pingset.data.formatListTime
import com.openvibes.pingset.data.lastSeenText
import com.openvibes.pingset.data.may
import com.openvibes.pingset.data.previewText
import com.openvibes.pingset.ui.Avatar
import com.openvibes.pingset.ui.ConfirmDialog
import com.openvibes.pingset.ui.EmptyState
import com.openvibes.pingset.ui.Hairline
import com.openvibes.pingset.ui.LoadingBox
import com.openvibes.pingset.ui.LocalStore
import com.openvibes.pingset.ui.NavState
import com.openvibes.pingset.ui.PingField
import com.openvibes.pingset.ui.Route
import com.openvibes.pingset.ui.SecondaryButton
import com.openvibes.pingset.ui.SectionLabel
import com.openvibes.pingset.ui.SettingRow
import com.openvibes.pingset.ui.SwitchRow
import com.openvibes.pingset.ui.TopBar
import com.openvibes.pingset.ui.downloadAndOpen
import com.openvibes.pingset.ui.ping
import com.openvibes.pingset.ui.rememberImageRequest
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatInfoScreen(chatId: String, nav: NavState) {
    val store = LocalStore.current
    val state by store.chatState.collectAsState()
    val me by store.me.collectAsState()
    val users by store.users.collectAsState()
    val scope = rememberCoroutineScope()
    val myId = me?.id.orEmpty()
    val chat = state.chats.firstOrNull { it.id == chatId }
    val start = rememberCallStarter()

    var summary by remember { mutableStateOf<Summary?>(null) }
    var summarizing by remember { mutableStateOf(false) }
    var summaryError by remember { mutableStateOf<String?>(null) }
    var showTimer by remember { mutableStateOf(false) }
    var showEdit by remember { mutableStateOf(false) }
    var showAdd by remember { mutableStateOf(false) }
    var confirmLeave by remember { mutableStateOf(false) }
    var confirmBlock by remember { mutableStateOf(false) }
    var confirmClear by remember { mutableStateOf(false) }
    var memberMenu by remember { mutableStateOf<Member?>(null) }
    var removeMember by remember { mutableStateOf<Member?>(null) }

    LaunchedEffect(chatId) { store.fetchChat(chatId) }
    val avatarPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) scope.launch {
            val id = store.uploadAvatar(uri)
            if (id != null) store.updateChat(chatId, avatarMediaId = id)
        }
    }

    if (chat == null) {
        Column(Modifier.fillMaxSize().background(ping.bg)) { TopBar("Chat info", onBack = { nav.pop() }); LoadingBox() }
        return
    }
    val peer = chat.peer(myId)
    val iAmAdmin = chat.members.firstOrNull { it.userId == myId }?.role == "admin"
    val peerUser = peer?.let { p -> users.firstOrNull { it.id == p.userId } }

    LazyColumn(Modifier.fillMaxSize().background(ping.bg)) {
        item { TopBar("Chat info", onBack = { nav.pop() }) }
        item {
            Column(Modifier.fillMaxWidth().padding(vertical = 12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Box {
                    Avatar(chat.name, chat.id, chat.avatarUrl ?: peer?.avatarUrl, 104.dp, online = if (!chat.isGroup) peer?.online else null)
                    if (chat.isGroup && iAmAdmin) {
                        Box(
                            Modifier.align(Alignment.BottomEnd).size(34.dp).clip(CircleShape).background(ping.accent).clickable {
                                avatarPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                            },
                            contentAlignment = Alignment.Center,
                        ) { Icon(Icons.Rounded.CameraAlt, "Change photo", tint = ping.onAccent, modifier = Modifier.size(18.dp)) }
                    }
                }
                Spacer(Modifier.height(12.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(chat.name, color = ping.text, fontSize = 22.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
                    if (chat.isGroup && iAmAdmin) IconButton(onClick = { showEdit = true }) { Icon(Icons.Rounded.Edit, "Edit group", tint = ping.muted, modifier = Modifier.size(20.dp)) }
                }
                if (chat.isGroup) {
                    if (chat.description.isNotBlank()) Text(chat.description, color = ping.muted, fontSize = 14.sp, textAlign = TextAlign.Center, modifier = Modifier.padding(horizontal = 32.dp))
                    Text("${chat.members.size} members", color = ping.muted, fontSize = 13.sp, modifier = Modifier.padding(top = 4.dp))
                } else if (peer != null) {
                    if (!peer.isAgent) Text(lastSeenText(peer.online, peer.lastSeen), color = if (peer.online) ping.accent else ping.muted, fontSize = 14.sp)
                    if (peer.email.isNotBlank()) Text(peer.email, color = ping.muted, fontSize = 13.sp)
                    val about = peerUser?.about.orEmpty()
                    if (about.isNotBlank()) Text("“$about”", color = ping.text, fontSize = 14.sp, modifier = Modifier.padding(top = 6.dp, start = 32.dp, end = 32.dp), textAlign = TextAlign.Center)
                }
                Spacer(Modifier.height(14.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (peer != null && peer.isAgent) {
                        InfoAction(Icons.Rounded.SmartToy, "Profile") { nav.push(Route.AgentProfile(peer.userId)) }
                    } else {
                        InfoAction(Icons.Rounded.Call, "Voice") { start(chat, false) }
                        InfoAction(Icons.Rounded.Videocam, "Video") { start(chat, true) }
                    }
                    InfoAction(Icons.Rounded.Search, "Search") { nav.push(Route.ChatSearch(chatId)) }
                }
            }
            Hairline()
        }
        item {
            SwitchRow("Mute notifications", checked = chat.muted, icon = Icons.Rounded.NotificationsOff) { store.setChatPrefs(chatId, muted = it) }
            SwitchRow("Pin chat", checked = chat.pinned, icon = Icons.Rounded.PushPin) { store.setChatPrefs(chatId, pinned = it) }
            SwitchRow("Archive chat", checked = chat.archived, icon = Icons.Rounded.Archive) { store.setChatPrefs(chatId, archived = it) }
            SettingRow(Icons.Rounded.Timer, "Disappearing messages", disappearingLabel(chat.disappearingSeconds), onClick = { showTimer = true })
        }
        item {
            SectionLabel("Shared")
            SettingRow(Icons.Rounded.Image, "Media, files and voice notes", onClick = { nav.push(Route.SharedMedia(chatId)) })
            SettingRow(Icons.Rounded.PushPin, "Pinned messages", onClick = { nav.push(Route.Starred(chatId, pinned = true)) })
            SettingRow(Icons.Rounded.Star, "Starred messages", onClick = { nav.push(Route.Starred(chatId)) })
        }
        if (me.may(Feature.SUMMARIES)) item {
            SectionLabel("AI summary")
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
                if (summary != null) {
                    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(ping.surface).padding(14.dp)) {
                        if (summary!!.available) {
                            Text(summary!!.summary, color = ping.text, fontSize = 15.sp, lineHeight = 21.sp)
                            if (summary!!.model.isNotBlank()) Text("Written by ${summary!!.model}", color = ping.muted, fontSize = 12.sp, modifier = Modifier.padding(top = 8.dp))
                        } else {
                            Text("AI summary isn't available on this server.", color = ping.muted, fontSize = 15.sp)
                            Text("The owner can connect a local Ollama model to turn it on.", color = ping.muted, fontSize = 13.sp, modifier = Modifier.padding(top = 4.dp))
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                }
                summaryError?.let { Text(it, color = ping.danger, fontSize = 13.sp, modifier = Modifier.padding(bottom = 6.dp)) }
                SecondaryButton(if (summarizing) "Summarizing…" else if (summary == null) "Summarize this chat" else "Summarize again", Modifier.fillMaxWidth(), enabled = !summarizing) {
                    summarizing = true; summaryError = null
                    scope.launch {
                        try { summary = store.api!!.summarize(chatId) } catch (e: Exception) { summaryError = e.message }
                        summarizing = false
                    }
                }
            }
        }
        if (chat.isGroup) {
            item {
                SectionLabel("Members")
                if (iAmAdmin && me.may(Feature.GROUPS)) SettingRow(Icons.Rounded.PersonAdd, "Add members", onClick = { showAdd = true })
            }
            items(chat.members, key = { it.userId }) { m ->
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Avatar(m.displayName, m.userId, m.avatarUrl, 42.dp, online = m.online)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(if (m.userId == myId) "${m.displayName} (you)" else m.displayName, color = ping.text, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                            if (m.role == "admin") { Spacer(Modifier.width(8.dp)); com.openvibes.pingset.ui.Pill("Admin") }
                        }
                        Text(lastSeenText(m.online, m.lastSeen), color = if (m.online) ping.accent else ping.muted, fontSize = 12.sp)
                    }
                    if (iAmAdmin && m.userId != myId) {
                        Box {
                            IconButton(onClick = { memberMenu = m }) { Icon(Icons.Rounded.MoreVert, "Member options", tint = ping.muted) }
                            DropdownMenu(memberMenu?.userId == m.userId, { memberMenu = null }, containerColor = ping.elevated) {
                                DropdownMenuItem(
                                    text = { Text(if (m.role == "admin") "Remove as admin" else "Make admin", color = ping.text) },
                                    leadingIcon = { Icon(Icons.Rounded.AdminPanelSettings, null, tint = ping.muted) },
                                    onClick = { memberMenu = null; scope.launch { store.setRole(chatId, m.userId, if (m.role == "admin") "member" else "admin") } },
                                )
                                DropdownMenuItem(
                                    text = { Text("Remove from group", color = ping.danger) },
                                    leadingIcon = { Icon(Icons.Rounded.Delete, null, tint = ping.danger) },
                                    onClick = { memberMenu = null; removeMember = m },
                                )
                            }
                        }
                    }
                }
            }
        }
        item {
            Spacer(Modifier.height(8.dp))
            Hairline()
            SettingRow(Icons.Rounded.Delete, "Clear chat", danger = true, onClick = { confirmClear = true })
            if (chat.isGroup) SettingRow(Icons.AutoMirrored.Rounded.Logout, "Leave group", danger = true, onClick = { confirmLeave = true })
            else if (peer != null) {
                val blocked = peerUser?.isBlocked == true
                SettingRow(Icons.Rounded.Block, if (blocked) "Unblock ${peer.displayName}" else "Block ${peer.displayName}", danger = !blocked, onClick = {
                    if (blocked) scope.launch { store.block(peer.userId, false) } else confirmBlock = true
                })
            }
            Spacer(Modifier.height(24.dp).navigationBarsPadding())
        }
    }

    if (showTimer) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { showTimer = false }, containerColor = ping.elevated,
            title = { Text("Disappearing messages", color = ping.text, fontWeight = FontWeight.SemiBold) },
            text = {
                Column {
                    Text("New messages vanish after the time you pick.", color = ping.muted, fontSize = 13.sp, modifier = Modifier.padding(bottom = 8.dp))
                    DisappearingOptions.forEach { s ->
                        Row(Modifier.fillMaxWidth().clickable { scope.launch { store.updateChat(chatId, disappearing = s) }; showTimer = false }.padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                            androidx.compose.material3.RadioButton(
                                chat.disappearingSeconds == s, null,
                                colors = androidx.compose.material3.RadioButtonDefaults.colors(selectedColor = ping.accent, unselectedColor = ping.muted),
                            )
                            Spacer(Modifier.width(10.dp))
                            Text(disappearingLabel(s), color = ping.text)
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showTimer = false }) { Text("Close", color = ping.muted) } },
        )
    }
    if (showEdit) EditGroupDialog(chat, onDismiss = { showEdit = false }) { n, d -> scope.launch { store.updateChat(chatId, name = n, description = d) } }
    if (showAdd) AddMembersSheet(chat, onDismiss = { showAdd = false }) { ids -> scope.launch { store.addMembers(chatId, ids) } }
    if (confirmLeave) ConfirmDialog("Leave “${chat.name}”?", "You'll stop getting messages from this group.", "Leave", danger = true, onConfirm = {
        scope.launch { if (store.leaveChat(chatId)) { nav.stack.clear() } }
    }, onDismiss = { confirmLeave = false })
    if (confirmBlock && peer != null) ConfirmDialog("Block ${peer.displayName}?", "They won't be able to message you.", "Block", danger = true, onConfirm = {
        scope.launch { store.block(peer.userId, true) }
    }, onDismiss = { confirmBlock = false })
    if (confirmClear) ConfirmDialog("Clear this chat?", "Messages are removed for you only.", "Clear", danger = true, onConfirm = { store.clearChat(chatId) }, onDismiss = { confirmClear = false })
    removeMember?.let { m ->
        ConfirmDialog("Remove ${m.displayName}?", "They will no longer see this group.", "Remove", danger = true, onConfirm = {
            scope.launch { store.removeMember(chatId, m.userId) }
        }, onDismiss = { removeMember = null })
    }
}

@Composable
private fun InfoAction(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, onClick: () -> Unit) {
    Column(
        Modifier.width(88.dp).clip(RoundedCornerShape(12.dp)).background(ping.surface).clickable(onClick = onClick).padding(vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(icon, null, tint = ping.accent)
        Spacer(Modifier.height(4.dp))
        Text(label, color = ping.text, fontSize = 13.sp)
    }
}

@Composable
private fun EditGroupDialog(chat: Chat, onDismiss: () -> Unit, onSave: (String, String) -> Unit) {
    var name by remember { mutableStateOf(chat.name) }
    var desc by remember { mutableStateOf(chat.description) }
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDismiss, containerColor = ping.elevated,
        title = { Text("Edit group", color = ping.text, fontWeight = FontWeight.SemiBold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                PingField(name, { name = it }, "Name")
                PingField(desc, { desc = it }, "Description", singleLine = false)
            }
        },
        confirmButton = { TextButton(enabled = name.isNotBlank(), onClick = { onSave(name.trim(), desc.trim()); onDismiss() }) { Text("Save", color = ping.accent, fontWeight = FontWeight.SemiBold) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel", color = ping.muted) } },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AddMembersSheet(chat: Chat, onDismiss: () -> Unit, onAdd: (List<String>) -> Unit) {
    val store = LocalStore.current
    val users by store.users.collectAsState()
    val me by store.me.collectAsState()
    var picked by remember { mutableStateOf(setOf<String>()) }
    val candidates = users.filter { u -> chat.members.none { it.userId == u.id } && !u.isBlocked }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = ping.elevated) {
        Column(Modifier.navigationBarsPadding().fillMaxWidth().padding(bottom = 12.dp)) {
            Text("Add members", color = ping.text, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp))
            if (candidates.isEmpty()) Text(if (me.may(Feature.PEOPLE)) "Everyone on this server is already in the group." else "Everybody you know here is already in the group.", color = ping.muted, modifier = Modifier.padding(20.dp))
            LazyColumn(Modifier.weight(1f, fill = false)) {
                items(candidates, key = { it.id }) { u ->
                    val on = u.id in picked
                    UserRow(u, onClick = { picked = if (on) picked - u.id else picked + u.id }, trailing = {
                        Box(Modifier.size(24.dp).clip(CircleShape).background(if (on) ping.accent else ping.surface), contentAlignment = Alignment.Center) {
                            if (on) Icon(Icons.Rounded.Check, null, tint = ping.onAccent, modifier = Modifier.size(16.dp))
                        }
                    })
                }
            }
            Box(Modifier.padding(16.dp)) {
                com.openvibes.pingset.ui.PrimaryButton("Add ${picked.size.takeIf { it > 0 } ?: ""}".trim(), Modifier.fillMaxWidth(), enabled = picked.isNotEmpty()) { onAdd(picked.toList()); onDismiss() }
            }
        }
    }
}

// ----------------------------------------------------------------------------- search / starred / pinned

@Composable
private fun HitList(hits: List<Message>?, empty: String, loading: Boolean, nav: NavState, chatId: String) {
    when {
        loading && hits == null -> LoadingBox()
        hits.isNullOrEmpty() -> EmptyState(Icons.Rounded.Search, "Nothing here", empty)
        else -> LazyColumn(Modifier.fillMaxSize()) {
            items(hits, key = { it.id }) { m ->
                Column(Modifier.fillMaxWidth().clickable { nav.openChat(chatId, m.id) }.padding(horizontal = 16.dp, vertical = 10.dp)) {
                    Row {
                        Text(m.senderName, color = ping.accent, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                        Text(formatListTime(m.createdAt), color = ping.muted, fontSize = 12.sp)
                    }
                    Text(previewText(m), color = ping.text, fontSize = 15.sp, maxLines = 3, overflow = TextOverflow.Ellipsis)
                }
                Hairline()
            }
        }
    }
}

@Composable
fun ChatSearchScreen(chatId: String, nav: NavState) {
    val store = LocalStore.current
    var q by remember { mutableStateOf("") }
    var hits by remember { mutableStateOf<List<Message>?>(null) }
    var loading by remember { mutableStateOf(false) }
    LaunchedEffect(q) {
        if (q.trim().isEmpty()) { hits = null; loading = false; return@LaunchedEffect }
        loading = true
        delay(300)
        hits = try { store.api!!.messages(chatId, q = q.trim(), limit = 50).messages.reversed() } catch (_: Exception) { emptyList() }
        loading = false
    }
    Column(Modifier.fillMaxSize().background(ping.bg)) {
        TopBar("Search in chat", onBack = { nav.pop() })
        SearchBox(q, { q = it }, "Search messages")
        Box(Modifier.weight(1f)) {
            if (q.isBlank()) EmptyState(Icons.Rounded.Search, "Search this chat", "Type a word to find messages.")
            else HitList(hits, "No messages match “${q.trim()}”.", loading, nav, chatId)
        }
    }
}

@Composable
fun StarredScreen(chatId: String, pinned: Boolean, nav: NavState) {
    val store = LocalStore.current
    var hits by remember { mutableStateOf<List<Message>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(chatId) {
        try { hits = store.api!!.messages(chatId, starred = !pinned, pinned = pinned, limit = 100).messages.reversed() } catch (e: Exception) { error = e.message; hits = emptyList() }
    }
    Column(Modifier.fillMaxSize().background(ping.bg)) {
        TopBar(if (pinned) "Pinned messages" else "Starred messages", onBack = { nav.pop() })
        Box(Modifier.weight(1f)) {
            HitList(hits, error ?: if (pinned) "Pin a message from its menu to keep it handy." else "Star a message from its menu to find it here.", hits == null, nav, chatId)
        }
    }
}

@Composable
fun SharedMediaScreen(chatId: String, nav: NavState) {
    val store = LocalStore.current
    val scope = rememberCoroutineScope()
    val ctx = androidx.compose.ui.platform.LocalContext.current
    var tab by remember { mutableStateOf(0) }
    val tabs = listOf("Media" to listOf("image", "video"), "Files" to listOf("pdf", "file"), "Voice" to listOf("audio"))
    var items by remember { mutableStateOf<List<Message>?>(null) }
    LaunchedEffect(chatId, tab) {
        items = null
        val all = mutableListOf<Message>()
        for (k in tabs[tab].second) {
            try { all += store.api!!.messages(chatId, kind = k, limit = 100).messages } catch (_: Exception) {}
        }
        items = all.sortedByDescending { it.createdAt }
    }
    Column(Modifier.fillMaxSize().background(ping.bg)) {
        TopBar("Media and files", onBack = { nav.pop() })
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            tabs.forEachIndexed { i, (label, _) ->
                Text(
                    label, color = if (i == tab) ping.accent else ping.muted, fontWeight = FontWeight.SemiBold, fontSize = 14.sp,
                    modifier = Modifier.clip(RoundedCornerShape(18.dp)).background(if (i == tab) ping.accentSoft else androidx.compose.ui.graphics.Color.Transparent).clickable { tab = i }.padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
        }
        Box(Modifier.weight(1f)) {
            val list = items
            when {
                list == null -> LoadingBox()
                list.isEmpty() -> EmptyState(Icons.Rounded.Image, "Nothing shared yet", "Photos, videos, files and voice notes from this chat show up here.")
                tab == 0 -> LazyVerticalGrid(GridCells.Adaptive(110.dp), Modifier.fillMaxSize(), contentPadding = androidx.compose.foundation.layout.PaddingValues(2.dp)) {
                    items(list, key = { it.id }) { m ->
                        Box(Modifier.padding(2.dp).aspectRatio(1f).clip(RoundedCornerShape(6.dp)).background(ping.elevated).clickable { nav.push(Route.Viewer(chatId, m.media?.id.orEmpty())) }) {
                            if (m.kind == "image") AsyncImage(
                                model = rememberImageRequest(store.abs(m.media?.url), m.media?.id), contentDescription = null,
                                contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize(),
                            ) else Icon(Icons.Rounded.Videocam, "Video", tint = ping.muted, modifier = Modifier.align(Alignment.Center).size(32.dp))
                        }
                    }
                }
                else -> LazyColumn(Modifier.fillMaxSize()) {
                    items(list, key = { it.id }) { m ->
                        val media = m.media
                        Row(
                            Modifier.fillMaxWidth().clickable(enabled = media != null) {
                                if (media != null) {
                                    if (m.kind == "pdf") nav.push(Route.Document(media, chatId)) else scope.launch { downloadAndOpen(store, ctx, media, chatId, false) }
                                }
                            }.padding(horizontal = 16.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(media?.filename ?: previewText(m), color = ping.text, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text("${m.senderName} · ${formatListTime(m.createdAt)}" + (media?.sizeBytes?.takeIf { it > 0 }?.let { " · ${formatBytes(it)}" } ?: ""), color = ping.muted, fontSize = 12.sp)
                            }
                        }
                        Hairline()
                    }
                }
            }
        }
    }
}

