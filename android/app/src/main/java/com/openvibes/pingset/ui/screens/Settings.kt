package com.openvibes.pingset.ui.screens

import android.Manifest
import android.app.NotificationManager
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings as AndroidSettings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AdminPanelSettings
import androidx.compose.material.icons.rounded.ManageAccounts
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.rounded.CameraAlt
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.EmojiEmotions
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.automirrored.rounded.Logout
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import coil.compose.AsyncImage
import com.openvibes.pingset.BuildConfig
import com.openvibes.pingset.data.ActivityItem
import com.openvibes.pingset.data.ApiException
import com.openvibes.pingset.data.ApiKey
import com.openvibes.pingset.data.Density
import com.openvibes.pingset.data.Feature
import com.openvibes.pingset.data.Invite
import com.openvibes.pingset.data.MediaRef
import com.openvibes.pingset.data.Storage
import com.openvibes.pingset.data.TextSize
import com.openvibes.pingset.data.ThemeChoice
import com.openvibes.pingset.data.User
import com.openvibes.pingset.data.accountPage
import com.openvibes.pingset.data.formatBytes
import com.openvibes.pingset.data.formatListTime
import com.openvibes.pingset.data.may
import com.openvibes.pingset.ui.Avatar
import com.openvibes.pingset.ui.ConfirmDialog
import com.openvibes.pingset.ui.ErrorState
import com.openvibes.pingset.ui.Hairline
import com.openvibes.pingset.ui.LoadingBox
import com.openvibes.pingset.ui.LocalStore
import com.openvibes.pingset.ui.NavState
import com.openvibes.pingset.ui.PaletteSwatch
import com.openvibes.pingset.ui.PingField
import com.openvibes.pingset.ui.Pill
import com.openvibes.pingset.ui.PrimaryButton
import com.openvibes.pingset.ui.Route
import com.openvibes.pingset.ui.SecondaryButton
import com.openvibes.pingset.ui.SectionLabel
import com.openvibes.pingset.ui.SettingRow
import com.openvibes.pingset.ui.SwitchRow
import com.openvibes.pingset.ui.TopBar
import com.openvibes.pingset.ui.paletteFor
import com.openvibes.pingset.ui.ping
import com.openvibes.pingset.ui.rememberImageRequest
import kotlinx.coroutines.launch

// ----------------------------------------------------------------------------- helpers

class LoadState<T>(val value: T?, val error: String?, val loading: Boolean, val reload: () -> Unit, val set: (T) -> Unit)

@Composable
fun <T> rememberLoad(vararg keys: Any?, block: suspend () -> T): LoadState<T> {
    var value by remember(*keys) { mutableStateOf<T?>(null) }
    var error by remember(*keys) { mutableStateOf<String?>(null) }
    var loading by remember(*keys) { mutableStateOf(true) }
    var counter by remember(*keys) { mutableIntStateOf(0) }
    LaunchedEffect(*keys, counter) {
        loading = true
        try {
            value = block(); error = null
        } catch (e: ApiException) {
            error = e.message
        } catch (e: Exception) {
            error = e.message ?: "Something went wrong"
        }
        loading = false
    }
    return LoadState(value, error, loading, { counter++ }, { value = it })
}

@Composable
fun Segmented(options: List<String>, selected: Int, onSelect: (Int) -> Unit, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth().clip(RoundedCornerShape(9.dp)).background(ping.surface).padding(3.dp)) {
        options.forEachIndexed { i, label ->
            Box(
                Modifier.weight(1f).clip(RoundedCornerShape(7.dp)).background(if (i == selected) ping.accentSoft else Color.Transparent).clickable { onSelect(i) }.padding(vertical = 9.dp),
                contentAlignment = Alignment.Center,
            ) { Text(label, color = if (i == selected) ping.accent else ping.muted, fontWeight = FontWeight.SemiBold, fontSize = 14.sp) }
        }
    }
}

@Composable
private fun SettingsPage(title: String, nav: NavState, content: @Composable () -> Unit) {
    Column(Modifier.fillMaxSize().background(ping.bg)) {
        TopBar(title, onBack = { nav.pop() })
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).navigationBarsPadding()) { content(); Spacer(Modifier.height(24.dp)) }
    }
}

// ----------------------------------------------------------------------------- root

@Composable
fun SettingsScreen(nav: NavState) {
    val store = LocalStore.current
    val ctx = LocalContext.current
    val me by store.me.collectAsState()
    Column(Modifier.fillMaxSize().background(ping.bg)) {
        TopBar("Settings")
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
            Row(
                Modifier.fillMaxWidth().clickable { nav.push(Route.Profile) }.padding(16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Avatar(me?.displayName.orEmpty(), me?.id.orEmpty(), me?.avatarUrl, 64.dp)
                Spacer(Modifier.width(16.dp))
                Column(Modifier.weight(1f)) {
                    Text(me?.displayName.orEmpty(), color = ping.text, fontSize = 20.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(me?.email.orEmpty(), color = ping.muted, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (me?.about?.isNotBlank() == true) Text(me?.about.orEmpty(), color = ping.muted, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                if (me?.isAdmin == true) Pill(me?.role.orEmpty().replaceFirstChar { it.uppercase() })
            }
            Hairline()
            SectionLabel("Account")
            SettingRow(Icons.Rounded.Person, "Profile", "Name, about, status, photo", onClick = { nav.push(Route.Profile) })
            SettingRow(Icons.Rounded.Lock, "Privacy and security", "Blocked people, password, sign out", onClick = { nav.push(Route.Privacy) })
            // Servers from before shared accounts have no such page.
            if (me?.features != null) SettingRow(Icons.Rounded.ManageAccounts, "People and account", "Opens the web app in your browser", onClick = {
                try {
                    ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(accountPage(store.serverUrl.value.orEmpty(), me?.isAdmin == true))).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                } catch (_: ActivityNotFoundException) {
                    store.toast("This phone has no browser.")
                }
            })
            SectionLabel("App")
            SettingRow(Icons.Rounded.Notifications, "Notifications", "Stay connected, messages, calls", onClick = { nav.push(Route.Notifications) })
            SettingRow(Icons.Rounded.Palette, "Appearance", "Theme, density, text size", onClick = { nav.push(Route.Appearance) })
            SettingRow(Icons.Rounded.Storage, "Storage and data", "What your chats are using", onClick = { nav.push(Route.Storage) })
            SettingRow(Icons.Rounded.EmojiEmotions, "Stickers", "Packs and your own stickers", onClick = { nav.push(Route.Stickers) })
            if (me.may(Feature.AGENTS)) {
                SectionLabel("Connected tools")
                SettingRow(Icons.Rounded.AutoAwesome, "AI access and MCP", "Keys for assistants, activity log", onClick = { nav.push(Route.Ai) })
            }
            if (me?.isAdmin == true) {
                SectionLabel("Administration")
                SettingRow(Icons.Rounded.AdminPanelSettings, "Admin", "Users, invites, registration", onClick = { nav.push(Route.Admin) })
            }
            SectionLabel("Server")
            SettingRow(Icons.Rounded.Dns, "Server", store.serverUrl.collectAsState().value, onClick = { nav.push(Route.ServerInfo) })
            Text("Pingset ${BuildConfig.VERSION_NAME}", color = ping.muted, fontSize = 12.sp, modifier = Modifier.padding(24.dp))
        }
    }
}

// ----------------------------------------------------------------------------- profile

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ProfileScreen(nav: NavState) {
    val store = LocalStore.current
    val me by store.me.collectAsState()
    val scope = rememberCoroutineScope()
    var name by remember { mutableStateOf(me?.displayName.orEmpty()) }
    var about by remember { mutableStateOf(me?.about.orEmpty()) }
    var status by remember { mutableStateOf(me?.status.orEmpty()) }
    var busy by remember { mutableStateOf(false) }
    var uploading by remember { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) scope.launch {
            uploading = true
            val id = store.uploadAvatar(uri)
            if (id != null && store.updateProfile(name.ifBlank { me?.displayName.orEmpty() }, about, status, id)) store.toast("Photo updated")
            uploading = false
        }
    }
    SettingsPage("Profile", nav) {
        Column(Modifier.fillMaxWidth().padding(vertical = 16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Box {
                Avatar(me?.displayName.orEmpty(), me?.id.orEmpty(), me?.avatarUrl, 110.dp)
                if (uploading) Box(Modifier.size(110.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.5f)), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = Color.White) }
                Box(
                    Modifier.align(Alignment.BottomEnd).size(36.dp).clip(CircleShape).background(ping.accent).clickable { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
                    contentAlignment = Alignment.Center,
                ) { Icon(Icons.Rounded.CameraAlt, "Change photo", tint = ping.onAccent, modifier = Modifier.size(20.dp)) }
            }
        }
        Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            PingField(name, { name = it }, "Display name")
            PingField(about, { about = it }, "About", singleLine = false)
            PingField(status, { status = it }, "Status", placeholder = "available")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("available", "busy", "away").forEach { s ->
                    Text(
                        s, color = if (status == s) ping.accent else ping.muted, fontSize = 13.sp,
                        modifier = Modifier.clip(RoundedCornerShape(14.dp)).background(if (status == s) ping.accentSoft else ping.surface).clickable { status = s }.padding(horizontal = 12.dp, vertical = 6.dp),
                    )
                }
            }
            PingField(me?.email.orEmpty(), {}, "Email", enabled = false)
            PrimaryButton("Save", Modifier.fillMaxWidth(), enabled = name.isNotBlank(), loading = busy) {
                busy = true
                scope.launch { if (store.updateProfile(name, about, status)) { store.toast("Profile saved"); nav.pop() }; busy = false }
            }
        }
    }
}

// ----------------------------------------------------------------------------- appearance & notifications

@Composable
fun AppearanceScreen(nav: NavState) {
    val store = LocalStore.current
    val prefs by store.prefsStore.prefs.collectAsState()
    SettingsPage("Appearance", nav) {
        SectionLabel("Theme")
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            ThemeChoice.entries.forEach { t ->
                val p = paletteFor(t)
                val sel = prefs.theme == t
                Column(
                    Modifier.weight(1f).clip(RoundedCornerShape(12.dp)).background(p.bg).border(2.dp, if (sel) ping.accent else p.border, RoundedCornerShape(12.dp))
                        .clickable { store.prefsStore.update { it.copy(theme = t) } }.padding(10.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    PaletteSwatch(p)
                    Spacer(Modifier.height(8.dp))
                    Text(t.label, color = if (sel) ping.accent else ping.text, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }
        SectionLabel("Density")
        Box(Modifier.padding(horizontal = 16.dp)) { Segmented(Density.entries.map { it.label }, prefs.density.ordinal, { i -> store.prefsStore.update { it.copy(density = Density.entries[i]) } }) }
        SectionLabel("Text size")
        Box(Modifier.padding(horizontal = 16.dp)) { Segmented(TextSize.entries.map { it.label }, prefs.textSize.ordinal, { i -> store.prefsStore.update { it.copy(textSize = TextSize.entries[i]) } }) }
        SectionLabel("Preview")
        Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                "Are we still on for Saturday?", color = ping.text, fontSize = 16.sp,
                modifier = Modifier.clip(RoundedCornerShape(14.dp)).background(ping.bubbleOther).padding(horizontal = 12.dp, vertical = 8.dp),
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                Text(
                    "Yes — bringing the maps.", color = ping.text, fontSize = 16.sp,
                    modifier = Modifier.clip(RoundedCornerShape(14.dp)).background(ping.bubbleOwn).border(1.dp, ping.bubbleOwnBorder, RoundedCornerShape(14.dp)).padding(horizontal = 12.dp, vertical = 8.dp),
                )
            }
        }
        Text("These choices stay on this device.", color = ping.muted, fontSize = 13.sp, modifier = Modifier.padding(16.dp))
    }
}

@Composable
fun NotificationsScreen(nav: NavState) {
    val store = LocalStore.current
    val ctx = LocalContext.current
    val prefs by store.prefsStore.prefs.collectAsState()
    var granted by remember {
        mutableStateOf(Build.VERSION.SDK_INT < 33 || ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED)
    }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted = it }
    SettingsPage("Notifications", nav) {
        if (!granted) {
            Column(Modifier.fillMaxWidth().padding(16.dp).clip(RoundedCornerShape(12.dp)).background(ping.warning.copy(alpha = 0.14f)).padding(14.dp)) {
                Text("Notifications are off for Pingset", color = ping.warning, fontWeight = FontWeight.SemiBold)
                Text("Allow them so new messages and calls can reach you.", color = ping.text, fontSize = 14.sp, modifier = Modifier.padding(vertical = 4.dp))
                SecondaryButton("Allow notifications", onClick = { if (Build.VERSION.SDK_INT >= 33) launcher.launch(Manifest.permission.POST_NOTIFICATIONS) })
            }
        }
        SectionLabel("Staying connected")
        SwitchRow("Stay connected", "Instant notifications while this is on; otherwise every 15 minutes. Keeps a connection to your server open and shows a quiet notification while on.", prefs.stayConnected) { v ->
            store.prefsStore.update { it.copy(stayConnected = v) }
        }
        SectionLabel("Alerts")
        SwitchRow("Message notifications", "A notification for each new message, with a quick reply", prefs.notifyMessages) { v -> store.prefsStore.update { it.copy(notifyMessages = v) } }
        SwitchRow("Show message text", "Turn off to show only “New message”", prefs.notifyPreview, enabled = prefs.notifyMessages) { v -> store.prefsStore.update { it.copy(notifyPreview = v) } }
        SwitchRow("Incoming calls", "Ring with a full-screen alert", prefs.notifyCalls) { v -> store.prefsStore.update { it.copy(notifyCalls = v) } }
        if (Build.VERSION.SDK_INT >= 34 && !ctx.getSystemService(NotificationManager::class.java).canUseFullScreenIntent()) {
            SettingRow(Icons.Rounded.Notifications, "Allow full-screen calls", "Android blocks the full-screen ringing alert for Pingset", onClick = {
                ctx.startActivity(Intent(AndroidSettings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, Uri.parse("package:${ctx.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            })
        }
        Text("Muted chats stay silent. You can mute a chat from its info page or by long-pressing it in the list. Each agent has its own channel under Agents in the system settings.", color = ping.muted, fontSize = 13.sp, modifier = Modifier.padding(16.dp))
        SettingRow(Icons.Rounded.Notifications, "System notification settings", "Sounds, vibration and channels", onClick = {
            ctx.startActivity(Intent(AndroidSettings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(AndroidSettings.EXTRA_APP_PACKAGE, ctx.packageName).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        })
    }
}

// ----------------------------------------------------------------------------- privacy

@Composable
fun PrivacyScreen(nav: NavState) {
    val store = LocalStore.current
    val blocked by store.blocked.collectAsState()
    val scope = rememberCoroutineScope()
    var showPassword by remember { mutableStateOf(false) }
    var confirmOut by remember { mutableStateOf(false) }
    var confirmAll by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { store.refreshBlocked() }
    SettingsPage("Privacy and security", nav) {
        SectionLabel("Blocked people")
        if (blocked.isEmpty()) Text("You haven't blocked anyone.", color = ping.muted, fontSize = 14.sp, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
        blocked.forEach { u ->
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Avatar(u.displayName, u.id, u.avatarUrl, 40.dp)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) { Text(u.displayName, color = ping.text, fontSize = 16.sp); Text(u.email, color = ping.muted, fontSize = 12.sp) }
                TextButton(onClick = { scope.launch { store.block(u.id, false) } }) { Text("Unblock", color = ping.accent) }
            }
        }
        SectionLabel("Security")
        SettingRow(Icons.Rounded.Key, "Change password", "Signs out your other devices", onClick = { showPassword = true })
        SettingRow(Icons.AutoMirrored.Rounded.Logout, "Sign out", onClick = { confirmOut = true })
        SettingRow(Icons.AutoMirrored.Rounded.Logout, "Sign out everywhere", "Ends every session and revokes API keys", danger = true, onClick = { confirmAll = true })
    }
    if (showPassword) ChangePasswordDialog { showPassword = false }
    if (confirmOut) ConfirmDialog("Sign out?", "You'll have to sign in again to come back. Your server address is kept.", "Sign out", onConfirm = { scope.launch { store.signOut(false) } }, onDismiss = { confirmOut = false })
    if (confirmAll) ConfirmDialog("Sign out everywhere?", "Every session and every AI access key stops working immediately.", "Sign out everywhere", danger = true, onConfirm = { scope.launch { store.signOut(true) } }, onDismiss = { confirmAll = false })
}

@Composable
private fun ChangePasswordDialog(onDismiss: () -> Unit) {
    val store = LocalStore.current
    val scope = rememberCoroutineScope()
    var current by remember { mutableStateOf("") }
    var next by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    androidx.compose.material3.AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() }, containerColor = ping.elevated,
        title = { Text("Change password", color = ping.text, fontWeight = FontWeight.SemiBold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                PingField(current, { current = it }, "Current password", password = true)
                PingField(next, { next = it }, "New password (8+ characters)", password = true)
                error?.let { Text(it, color = ping.danger, fontSize = 13.sp) }
            }
        },
        confirmButton = {
            TextButton(enabled = !busy && current.isNotEmpty() && next.length >= 8, onClick = {
                busy = true; error = null
                scope.launch {
                    try { store.changePassword(current, next); store.toast("Password changed"); onDismiss() } catch (e: ApiException) { error = e.message }
                    busy = false
                }
            }) { Text("Change", color = ping.accent, fontWeight = FontWeight.SemiBold) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel", color = ping.muted) } },
    )
}

// ----------------------------------------------------------------------------- storage

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StorageScreen(nav: NavState) {
    val store = LocalStore.current
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val load = rememberLoad { store.api!!.storage() }
    var deleting by remember { mutableStateOf<MediaRef?>(null) }
    Column(Modifier.fillMaxSize().background(ping.bg)) {
        TopBar("Storage and data", onBack = { nav.pop() })
        PullToRefreshBox(isRefreshing = load.loading && load.value != null, onRefresh = load.reload, modifier = Modifier.weight(1f)) {
            val s: Storage? = load.value
            when {
                s == null && load.loading -> LoadingBox()
                s == null -> ErrorState(load.error ?: "Couldn't load storage", load.reload)
                else -> LazyColumn(Modifier.fillMaxSize()) {
                    item {
                        Column(Modifier.padding(16.dp)) {
                            Text(formatBytes(s.totalBytes), color = ping.text, fontSize = 34.sp, fontWeight = FontWeight.Bold)
                            Text("used on the server by your uploads", color = ping.muted, fontSize = 14.sp)
                            Spacer(Modifier.height(14.dp))
                            val cats = listOf("image" to "Photos", "video" to "Videos", "audio" to "Voice notes", "pdf" to "PDFs", "file" to "Files", "sticker" to "Stickers")
                            val colors = listOf(Color(0xFF14B8A6), Color(0xFF1D4ED8), Color(0xFFB45309), Color(0xFF9A3412), Color(0xFF4338CA), Color(0xFF047857))
                            val total = s.totalBytes.coerceAtLeast(1)
                            Row(Modifier.fillMaxWidth().height(10.dp).clip(RoundedCornerShape(5.dp)).background(ping.surface)) {
                                cats.forEachIndexed { i, (k, _) ->
                                    val v = s.byCategory[k] ?: 0L
                                    if (v > 0) Box(Modifier.weight(v.toFloat() / total).fillMaxSize().background(colors[i]))
                                }
                                if (s.totalBytes == 0L) Spacer(Modifier.weight(1f))
                            }
                            Spacer(Modifier.height(10.dp))
                            cats.forEachIndexed { i, (k, label) ->
                                Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Box(Modifier.size(10.dp).clip(CircleShape).background(colors[i]))
                                    Spacer(Modifier.width(10.dp))
                                    Text(label, color = ping.text, fontSize = 15.sp, modifier = Modifier.weight(1f))
                                    Text(formatBytes(s.byCategory[k] ?: 0L), color = ping.muted, fontSize = 14.sp)
                                }
                            }
                        }
                    }
                    if (s.byChat.isNotEmpty()) {
                        item { SectionLabel("By chat") }
                        items(s.byChat, key = { "c-" + it.chatId }) { c ->
                            SettingRow(title = c.chatName.ifBlank { "Chat" }, subtitle = "${c.fileCount} file${if (c.fileCount == 1) "" else "s"}", trailing = { Text(formatBytes(c.totalBytes), color = ping.muted, fontSize = 14.sp) })
                        }
                    }
                    item { SectionLabel("Largest files") }
                    if (s.largestFiles.isEmpty()) item { Text("No files yet.", color = ping.muted, modifier = Modifier.padding(16.dp)) }
                    items(s.largestFiles, key = { "f-" + it.id }) { f ->
                        Row(
                            Modifier.fillMaxWidth().clickable {
                                if (f.category == "pdf") nav.push(Route.Document(f, null)) else scope.launch { com.openvibes.pingset.ui.downloadAndOpen(store, ctx, f, null, false) }
                            }.padding(start = 16.dp, top = 8.dp, bottom = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(f.filename, color = ping.text, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text("${f.category} · ${formatBytes(f.sizeBytes)}", color = ping.muted, fontSize = 12.sp)
                            }
                            IconButton(onClick = { deleting = f }) { Icon(Icons.Rounded.Delete, "Delete file", tint = ping.danger) }
                        }
                    }
                }
            }
        }
    }
    deleting?.let { f ->
        ConfirmDialog("Delete ${f.filename}?", "The file is removed from the server. Messages that show it will lose it for everyone.", "Delete", danger = true, onConfirm = {
            scope.launch {
                try { store.api!!.deleteMedia(f.id); load.reload(); store.toast("Deleted") } catch (e: ApiException) { store.toast(e.message.orEmpty()) }
            }
        }, onDismiss = { deleting = null })
    }
}

// ----------------------------------------------------------------------------- stickers

@Composable
fun StickersScreen(nav: NavState) {
    val store = LocalStore.current
    val packs by store.packs.collectAsState()
    val scope = rememberCoroutineScope()
    var newPack by remember { mutableStateOf(false) }
    var addTo by remember { mutableStateOf<String?>(null) }
    var pickedUri by remember { mutableStateOf<Uri?>(null) }
    var deleteSticker by remember { mutableStateOf<com.openvibes.pingset.data.StickerRef?>(null) }
    LaunchedEffect(Unit) { store.refreshStickers() }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri -> if (uri != null) pickedUri = uri }

    Column(Modifier.fillMaxSize().background(ping.bg)) {
        TopBar("Stickers", onBack = { nav.pop() }, actions = { TextButton(onClick = { newPack = true }) { Text("New pack", color = ping.accent) } })
        LazyColumn(Modifier.weight(1f)) {
            if (packs.isEmpty()) item { Text("No sticker packs yet.", color = ping.muted, modifier = Modifier.padding(16.dp)) }
            items(packs, key = { it.id }) { pack ->
                Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
                    Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(pack.name, color = ping.text, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                        if (pack.builtIn) Pill("Built in", color = ping.muted)
                        else TextButton(onClick = { addTo = pack.id; picker.launch("image/*") }) { Text("Add sticker", color = ping.accent) }
                    }
                    if (pack.stickers.isEmpty()) Text("Empty — add a PNG or WebP.", color = ping.muted, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 16.dp))
                    FlowRowStickers(pack.stickers, canDelete = !pack.builtIn) { deleteSticker = it }
                }
                Hairline()
            }
        }
    }
    if (newPack) {
        var name by remember { mutableStateOf("") }
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { newPack = false }, containerColor = ping.elevated,
            title = { Text("New sticker pack", color = ping.text, fontWeight = FontWeight.SemiBold) },
            text = { PingField(name, { name = it }, "Pack name") },
            confirmButton = {
                TextButton(enabled = name.isNotBlank(), onClick = {
                    newPack = false
                    scope.launch { try { store.api!!.createPack(name.trim()); store.refreshStickers() } catch (e: ApiException) { store.toast(e.message.orEmpty()) } }
                }) { Text("Create", color = ping.accent, fontWeight = FontWeight.SemiBold) }
            },
            dismissButton = { TextButton(onClick = { newPack = false }) { Text("Cancel", color = ping.muted) } },
        )
    }
    val uri = pickedUri
    val pack = addTo
    if (uri != null && pack != null) {
        var label by remember(uri) { mutableStateOf("") }
        var emoji by remember(uri) { mutableStateOf("") }
        var busy by remember(uri) { mutableStateOf(false) }
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { if (!busy) { pickedUri = null; addTo = null } }, containerColor = ping.elevated,
            title = { Text("Add sticker", color = ping.text, fontWeight = FontWeight.SemiBold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    AsyncImage(model = uri, contentDescription = null, modifier = Modifier.size(96.dp).align(Alignment.CenterHorizontally), contentScale = ContentScale.Fit)
                    PingField(label, { label = it }, "Label")
                    PingField(emoji, { emoji = it }, "Emoji (optional)")
                }
            },
            confirmButton = {
                TextButton(enabled = label.isNotBlank() && !busy, onClick = {
                    busy = true
                    scope.launch {
                        try {
                            val cr = store.app.contentResolver
                            val meta = com.openvibes.pingset.data.queryMeta(cr, uri)
                            store.api!!.uploadSticker(pack, com.openvibes.pingset.data.uriBody(cr, uri, meta.mime), meta.name, label.trim(), emoji.trim())
                            store.refreshStickers()
                        } catch (e: ApiException) { store.toast(e.message.orEmpty()) }
                        busy = false; pickedUri = null; addTo = null
                    }
                }) { Text("Add", color = ping.accent, fontWeight = FontWeight.SemiBold) }
            },
            dismissButton = { TextButton(onClick = { pickedUri = null; addTo = null }) { Text("Cancel", color = ping.muted) } },
        )
    }
    deleteSticker?.let { s ->
        ConfirmDialog("Delete “${s.label}”?", "It's removed from the pack for everyone.", "Delete", danger = true, onConfirm = {
            scope.launch { try { store.api!!.deleteSticker(s.id); store.refreshStickers() } catch (e: ApiException) { store.toast(e.message.orEmpty()) } }
        }, onDismiss = { deleteSticker = null })
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FlowRowStickers(stickers: List<com.openvibes.pingset.data.StickerRef>, canDelete: Boolean, onDelete: (com.openvibes.pingset.data.StickerRef) -> Unit) {
    val store = LocalStore.current
    FlowRow(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        stickers.forEach { s ->
            Column(Modifier.width(72.dp).clip(RoundedCornerShape(9.dp)).background(ping.surface).clickable(enabled = canDelete) { onDelete(s) }.padding(6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                AsyncImage(model = rememberImageRequest(store.abs(s.url), "stk-" + s.id), contentDescription = s.label, modifier = Modifier.size(56.dp))
                Text(s.label, color = ping.muted, fontSize = 10.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
    if (canDelete && stickers.isNotEmpty()) Text("Tap a sticker to delete it.", color = ping.muted, fontSize = 11.sp, modifier = Modifier.padding(horizontal = 16.dp))
}

// ----------------------------------------------------------------------------- AI access

@Composable
fun AiAccessScreen(nav: NavState) {
    val store = LocalStore.current
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    val server by store.serverUrl.collectAsState()
    val keys = rememberLoad { store.api!!.keys() }
    val activity = rememberLoad { store.api!!.activity() }
    var createOpen by remember { mutableStateOf(false) }
    var shownKey by remember { mutableStateOf<String?>(null) }
    var revoke by remember { mutableStateOf<ApiKey?>(null) }
    val mcpUrl = "${server.orEmpty()}/mcp"

    SettingsPage("AI access and MCP", nav) {
        Text(
            "Let an assistant (Claude, a local agent…) read your chats or send messages for you through MCP. Every action is logged below and most can be undone.",
            color = ping.muted, fontSize = 14.sp, modifier = Modifier.padding(16.dp),
        )
        SectionLabel("MCP server URL")
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp).clip(RoundedCornerShape(9.dp)).background(ping.surface).padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(mcpUrl, color = ping.text, fontFamily = FontFamily.Monospace, fontSize = 13.sp, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            IconButton(onClick = { clipboard.setText(AnnotatedString(mcpUrl)); store.toast("MCP URL copied") }) { Icon(Icons.Rounded.ContentCopy, "Copy", tint = ping.muted) }
        }
        Text("Use it with the Authorization header “Bearer psk_…” (a key from below).", color = ping.muted, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp))

        SectionLabel("Access keys")
        val list = keys.value
        when {
            list == null && keys.loading -> Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = ping.accent, modifier = Modifier.size(24.dp)) }
            list == null -> Text(keys.error ?: "Couldn't load keys", color = ping.danger, modifier = Modifier.padding(16.dp))
            list.isEmpty() -> Text("No keys yet.", color = ping.muted, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
            else -> list.forEach { k ->
                Row(Modifier.fillMaxWidth().padding(start = 16.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(k.name.ifBlank { "Unnamed key" }, color = ping.text, fontSize = 16.sp)
                            Spacer(Modifier.width(8.dp))
                            Pill(if (k.scope == "full") "Full access" else "Read only", color = if (k.scope == "full") ping.warning else ping.accent)
                        }
                        Text("${k.prefix}…  ·  " + (k.lastUsedAt?.let { "used ${formatListTime(it)}" } ?: "never used"), color = ping.muted, fontSize = 12.sp, fontFamily = FontFamily.Monospace)
                    }
                    TextButton(onClick = { revoke = k }) { Text("Revoke", color = ping.danger) }
                }
            }
        }
        Box(Modifier.padding(16.dp)) { SecondaryButton("Create a key", onClick = { createOpen = true }) }

        SectionLabel("Activity")
        val items = activity.value
        when {
            items == null && activity.loading -> Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = ping.accent, modifier = Modifier.size(24.dp)) }
            items == null -> Text(activity.error ?: "Couldn't load activity", color = ping.danger, modifier = Modifier.padding(16.dp))
            items.isEmpty() -> Text("Nothing yet. When an assistant uses a key, what it did shows up here.", color = ping.muted, fontSize = 14.sp, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
            else -> items.forEach { a -> ActivityRow(a) { id ->
                scope.launch {
                    try { store.api!!.undoActivity(id); store.toast("Undone"); activity.reload() } catch (e: ApiException) { store.toast(e.message.orEmpty()) }
                }
            } }
        }
    }

    if (createOpen) CreateKeyDialog(onDismiss = { createOpen = false }) { name, scopeValue ->
        scope.launch {
            try { shownKey = store.api!!.createKey(name, scopeValue).key; keys.reload() } catch (e: ApiException) { store.toast(e.message.orEmpty()) }
        }
    }
    shownKey?.let { key ->
        androidx.compose.material3.AlertDialog(
            onDismissRequest = {}, containerColor = ping.elevated,
            title = { Text("Copy your key now", color = ping.text, fontWeight = FontWeight.SemiBold) },
            text = {
                Column {
                    Text("This is the only time it is shown. Store it somewhere safe.", color = ping.muted, fontSize = 14.sp)
                    Spacer(Modifier.height(10.dp))
                    Text(key, color = ping.text, fontFamily = FontFamily.Monospace, fontSize = 13.sp, modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(9.dp)).background(ping.surface).padding(12.dp))
                }
            },
            confirmButton = { TextButton(onClick = { clipboard.setText(AnnotatedString(key)); store.toast("Key copied") }) { Text("Copy", color = ping.accent, fontWeight = FontWeight.SemiBold) } },
            dismissButton = { TextButton(onClick = { shownKey = null }) { Text("I saved it", color = ping.muted) } },
        )
    }
    revoke?.let { k ->
        ConfirmDialog("Revoke “${k.name}”?", "Anything using this key stops working right away.", "Revoke", danger = true, onConfirm = {
            scope.launch { try { store.api!!.deleteKey(k.id); keys.reload() } catch (e: ApiException) { store.toast(e.message.orEmpty()) } }
        }, onDismiss = { revoke = null })
    }
}

@Composable
private fun ActivityRow(a: ActivityItem, onUndo: (String) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(start = 16.dp, top = 8.dp, bottom = 8.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(a.summary.ifBlank { a.action }, color = if (a.undone) ping.muted else ping.text, fontSize = 15.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text("${a.actor.ifBlank { "agent" }} via ${a.via.ifBlank { "api" }} · ${formatListTime(a.createdAt)}", color = ping.muted, fontSize = 12.sp)
        }
        when {
            a.undone -> Pill("Undone", color = ping.muted)
            a.undoable -> TextButton(onClick = { onUndo(a.id) }) { Icon(Icons.AutoMirrored.Rounded.Undo, null, tint = ping.accent, modifier = Modifier.size(16.dp)); Spacer(Modifier.width(4.dp)); Text("Undo", color = ping.accent) }
        }
    }
}

@Composable
private fun CreateKeyDialog(onDismiss: () -> Unit, onCreate: (String, String) -> Unit) {
    var name by remember { mutableStateOf("") }
    var scope by remember { mutableStateOf(0) }
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDismiss, containerColor = ping.elevated,
        title = { Text("New access key", color = ping.text, fontWeight = FontWeight.SemiBold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                PingField(name, { name = it }, "Name", placeholder = "Claude desktop")
                Segmented(listOf("Read only", "Full access"), scope, { scope = it })
                Text(if (scope == 0) "Can read chats and search. Can't send or change anything." else "Can also send messages. Every action is logged and can be undone.", color = ping.muted, fontSize = 13.sp)
            }
        },
        confirmButton = { TextButton(enabled = name.isNotBlank(), onClick = { onCreate(name.trim(), if (scope == 0) "read" else "full"); onDismiss() }) { Text("Create", color = ping.accent, fontWeight = FontWeight.SemiBold) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel", color = ping.muted) } },
    )
}

// ----------------------------------------------------------------------------- admin

@Composable
fun AdminScreen(nav: NavState) {
    val store = LocalStore.current
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    val users = rememberLoad { store.api!!.adminUsers() }
    val invites = rememberLoad { store.api!!.adminInvites() }
    val health = rememberLoad { store.apiFor(store.serverUrl.value.orEmpty()).health() }
    var createOpen by remember { mutableStateOf(false) }
    var newCode by remember { mutableStateOf<String?>(null) }
    var openReg by remember { mutableStateOf<Boolean?>(null) }
    val regValue = openReg ?: health.value?.registrationOpen ?: false

    SettingsPage("Admin", nav) {
        SectionLabel("Registration")
        SwitchRow("Open registration", "Anyone who can reach the server can create an account. Off means invite code only.", regValue, enabled = health.value != null) { v ->
            openReg = v
            scope.launch {
                try { openReg = store.api!!.adminSetOpenRegistration(v) } catch (e: ApiException) { openReg = !v; store.toast(e.message.orEmpty()) }
            }
        }
        SectionLabel("Invites")
        val inv = invites.value
        when {
            inv == null && invites.loading -> Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = ping.accent, modifier = Modifier.size(24.dp)) }
            inv == null -> Text(invites.error ?: "Couldn't load invites", color = ping.danger, modifier = Modifier.padding(16.dp))
            inv.isEmpty() -> Text("No invites.", color = ping.muted, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
            else -> inv.forEach { i -> InviteRow(i, onCopy = { clipboard.setText(AnnotatedString(i.code)); store.toast("Code copied") }, onRevoke = {
                scope.launch { try { store.api!!.adminDeleteInvite(i.code); invites.reload() } catch (e: ApiException) { store.toast(e.message.orEmpty()) } }
            }) }
        }
        Box(Modifier.padding(16.dp)) { SecondaryButton("Create invite", onClick = { createOpen = true }) }
        SectionLabel("Users")
        val list = users.value
        when {
            list == null && users.loading -> Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = ping.accent, modifier = Modifier.size(24.dp)) }
            list == null -> Text(users.error ?: "Couldn't load users", color = ping.danger, modifier = Modifier.padding(16.dp))
            else -> list.forEach { u: User ->
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Avatar(u.displayName, u.id, u.avatarUrl, 40.dp, online = u.online)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(u.displayName, color = ping.text, fontSize = 16.sp)
                        Text(u.email, color = ping.muted, fontSize = 12.sp)
                    }
                    if (u.role != "member") Pill(u.role.replaceFirstChar { it.uppercase() })
                }
            }
        }
    }
    if (createOpen) {
        var uses by remember { mutableStateOf("1") }
        var hours by remember { mutableStateOf("") }
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { createOpen = false }, containerColor = ping.elevated,
            title = { Text("New invite", color = ping.text, fontWeight = FontWeight.SemiBold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    PingField(uses, { uses = it.filter(Char::isDigit) }, "How many people can use it", keyboard = androidx.compose.ui.text.input.KeyboardType.Number)
                    PingField(hours, { hours = it.filter(Char::isDigit) }, "Expires after (hours, optional)", keyboard = androidx.compose.ui.text.input.KeyboardType.Number)
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    createOpen = false
                    scope.launch {
                        try {
                            newCode = store.api!!.adminCreateInvite((uses.toIntOrNull() ?: 1).coerceIn(1, 1000), hours.toIntOrNull()).code
                            invites.reload()
                        } catch (e: ApiException) { store.toast(e.message.orEmpty()) }
                    }
                }) { Text("Create", color = ping.accent, fontWeight = FontWeight.SemiBold) }
            },
            dismissButton = { TextButton(onClick = { createOpen = false }) { Text("Cancel", color = ping.muted) } },
        )
    }
    newCode?.let { code ->
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { newCode = null }, containerColor = ping.elevated,
            title = { Text("Invite code", color = ping.text, fontWeight = FontWeight.SemiBold) },
            text = { Text(code, color = ping.text, fontFamily = FontFamily.Monospace, fontSize = 20.sp) },
            confirmButton = { TextButton(onClick = { clipboard.setText(AnnotatedString(code)); store.toast("Code copied"); newCode = null }) { Text("Copy", color = ping.accent, fontWeight = FontWeight.SemiBold) } },
            dismissButton = { TextButton(onClick = { newCode = null }) { Text("Close", color = ping.muted) } },
        )
    }
}

@Composable
private fun InviteRow(i: Invite, onCopy: () -> Unit, onRevoke: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(start = 16.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(i.code, color = ping.text, fontFamily = FontFamily.Monospace, fontSize = 15.sp)
            Text("${i.uses}/${i.maxUses} used" + (i.expiresAt?.let { " · expires ${formatListTime(it)}" } ?: ""), color = ping.muted, fontSize = 12.sp)
        }
        IconButton(onClick = onCopy) { Icon(Icons.Rounded.ContentCopy, "Copy", tint = ping.muted) }
        TextButton(onClick = onRevoke) { Text("Revoke", color = ping.danger) }
    }
}

// ----------------------------------------------------------------------------- server

@Composable
fun ServerInfoScreen(nav: NavState) {
    val store = LocalStore.current
    val server by store.serverUrl.collectAsState()
    val scope = rememberCoroutineScope()
    val health = rememberLoad(server) { store.apiFor(server.orEmpty()).health() }
    val wsStatus by store.ws.status.collectAsState()
    var confirm by remember { mutableStateOf(false) }
    SettingsPage("Server", nav) {
        SectionLabel("Connection")
        SettingRow(title = "Address", subtitle = server)
        SettingRow(title = "Live connection", subtitle = when (wsStatus) { com.openvibes.pingset.data.WsStatus.Open -> "Connected"; com.openvibes.pingset.data.WsStatus.Connecting -> "Connecting…"; else -> "Offline" })
        SettingRow(title = "Server version", subtitle = health.value?.version ?: if (health.loading) "Checking…" else health.error ?: "Unknown")
        health.value?.let { SettingRow(title = "People on this server", subtitle = it.users.toString()) }
        SettingRow(title = "App version", subtitle = "Pingset ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
        SectionLabel("Change server")
        SettingRow(Icons.AutoMirrored.Rounded.Logout, "Sign out and use another server", danger = true, onClick = { confirm = true })
    }
    if (confirm) ConfirmDialog("Switch server?", "You'll be signed out and asked for a new address.", "Switch", danger = true, onConfirm = { scope.launch { store.changeServer() } }, onDismiss = { confirm = false })
}
