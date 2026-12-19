package com.openvibes.pingset.ui

import android.Manifest
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.ExperimentalAnimationApi
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Call
import androidx.compose.material.icons.automirrored.rounded.Chat
import androidx.compose.material.icons.rounded.Contacts
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.SmartToy
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.openvibes.pingset.data.Phase
import com.openvibes.pingset.data.PingsetStore
import com.openvibes.pingset.data.ServerInfo
import com.openvibes.pingset.data.ThemeChoice
import com.openvibes.pingset.data.normalizeServerUrl
import com.openvibes.pingset.ui.screens.AdminScreen
import com.openvibes.pingset.ui.screens.AgentProfileScreen
import com.openvibes.pingset.ui.screens.AgentsScreen
import com.openvibes.pingset.ui.screens.AiAccessScreen
import com.openvibes.pingset.ui.screens.AppearanceScreen
import com.openvibes.pingset.ui.screens.AuthScreen
import com.openvibes.pingset.ui.screens.CallsScreen
import com.openvibes.pingset.ui.screens.ChatInfoScreen
import com.openvibes.pingset.ui.screens.ChatListScreen
import com.openvibes.pingset.ui.screens.ChatRoomScreen
import com.openvibes.pingset.ui.screens.ChatSearchScreen
import com.openvibes.pingset.ui.screens.ContactsScreen
import com.openvibes.pingset.ui.screens.DocumentScreen
import com.openvibes.pingset.ui.screens.InCallScreen
import com.openvibes.pingset.ui.screens.IncomingCallScreen
import com.openvibes.pingset.ui.screens.NewChatScreen
import com.openvibes.pingset.ui.screens.NewGroupScreen
import com.openvibes.pingset.ui.screens.NotificationsScreen
import com.openvibes.pingset.ui.screens.PrivacyScreen
import com.openvibes.pingset.ui.screens.ProfileScreen
import com.openvibes.pingset.ui.screens.ServerSetupScreen
import com.openvibes.pingset.ui.screens.ServerInfoScreen
import com.openvibes.pingset.ui.screens.SettingsScreen
import com.openvibes.pingset.ui.screens.SharedMediaScreen
import com.openvibes.pingset.ui.screens.StarredScreen
import com.openvibes.pingset.ui.screens.StickersScreen
import com.openvibes.pingset.ui.screens.StorageScreen
import com.openvibes.pingset.ui.screens.ViewerScreen
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/** Everything the activity was asked to do on launch (notification taps, call accept, debug test hooks). */
data class StartupIntent(
    val openChatId: String? = null,
    val openTab: String? = null,
    val incomingCallId: String? = null,
    val acceptCall: Boolean = false,
    val acceptVideo: Boolean = false,
    val testServer: String? = null,
    val testEmail: String? = null,
    val testPassword: String? = null,
    val testOpen: String? = null,
    val testTheme: String? = null,
) {
    fun isEmpty() = openChatId == null && openTab == null && incomingCallId == null && testServer == null && testOpen == null && testTheme == null
}

@Composable
fun PingsetRoot(store: PingsetStore, startup: StartupIntent?, onStartupConsumed: () -> Unit) {
    val prefs by store.prefsStore.prefs.collectAsState()
    val phase by store.phase.collectAsState()
    val nav = remember { NavState() }

    PingsetTheme(prefs) {
        CompositionLocalProvider(LocalStore provides store) {
            val snackbar = remember { SnackbarHostState() }
            LaunchedEffect(Unit) { store.toasts.collect { snackbar.showSnackbar(it) } }

            Box(Modifier.fillMaxSize().background(ping.bg)) {
                when (phase) {
                    Phase.Booting -> Box(Modifier.fillMaxSize().background(ping.bg))
                    Phase.SignedOut -> SignedOutFlow(store)
                    Phase.SignedIn -> MainShell(store, nav)
                }
                SnackbarHost(
                    snackbar, Modifier.align(Alignment.BottomCenter).navigationBarsPadding().imePadding(),
                ) { data ->
                    androidx.compose.material3.Snackbar(
                        data, containerColor = ping.elevated, contentColor = ping.text, shape = androidx.compose.foundation.shape.RoundedCornerShape(9.dp),
                        actionColor = ping.accent,
                    )
                }
            }

            LaunchedEffect(startup, phase) {
                if (startup != null && phase != Phase.Booting) {
                    handleStartup(store, nav, startup)
                    onStartupConsumed()
                }
            }
        }
    }
}

private suspend fun handleStartup(store: PingsetStore, nav: NavState, s: StartupIntent) {
    s.testTheme?.let { t ->
        ThemeChoice.entries.firstOrNull { it.name.equals(t, true) }?.let { choice -> store.prefsStore.update { it.copy(theme = choice) } }
    }
    if (s.testServer != null && s.testEmail != null && s.testPassword != null) {
        val url = normalizeServerUrl(s.testServer)
        val signedInAsSame = store.phase.value == Phase.SignedIn && store.serverUrl.value == url && store.me.value?.email.equals(s.testEmail, true)
        if (url != null && !signedInAsSame) {
            if (store.phase.value == Phase.SignedIn) store.signOut(false)
            try {
                store.signIn(url, s.testEmail, s.testPassword)
            } catch (e: Exception) {
                store.toast("Test sign-in failed: ${e.message}")
            }
        }
        withTimeoutOrNull(8000) { store.chatState.first { it.chats.isNotEmpty() } }
    }
    if (store.phase.value != Phase.SignedIn) return
    s.openChatId?.let { nav.openChat(it) }
    s.openTab?.let { t -> Tab.entries.firstOrNull { it.name.equals(t, true) }?.let { nav.go(it) } }
    s.incomingCallId?.let { id ->
        val call = store.incomingCall.value
        if (s.acceptCall && call != null && call.id == id) store.acceptIncoming(call, s.acceptVideo)
    }
    val open = s.testOpen ?: return
    val first = store.chatState.value.chats.firstOrNull { !it.archived }
    when {
        open == "chats" -> nav.go(Tab.Chats)
        open == "calls" -> nav.go(Tab.Calls)
        open == "contacts" -> nav.go(Tab.Contacts)
        open == "agents" -> nav.go(Tab.Agents)
        open.startsWith("agent:") || open.startsWith("agent-profile:") -> {
            store.refreshAgents()
            val want = open.substringAfter(':')
            val agent = store.agents.value.let { list -> if (want == "first") list.firstOrNull() else list.firstOrNull { it.id == want } }
            when {
                agent == null -> store.toast("No agent to open")
                open.startsWith("agent:") -> store.openAgentChat(agent.id)?.let { nav.openChat(it.id) }
                else -> { nav.go(Tab.Agents); nav.push(Route.AgentProfile(agent.id)) }
            }
        }
        open == "settings" -> nav.go(Tab.Settings)
        open == "chat:first" -> first?.let { nav.openChat(it.id) }
        open.startsWith("chat:") -> nav.openChat(open.removePrefix("chat:"))
        open == "info:first" -> first?.let { nav.openChat(it.id); nav.push(Route.ChatInfo(it.id)) }
        open == "storage" -> { nav.go(Tab.Settings); nav.push(Route.Storage) }
        open == "stickers" -> { nav.go(Tab.Settings); nav.push(Route.Stickers) }
        open == "ai" -> { nav.go(Tab.Settings); nav.push(Route.Ai) }
        open == "admin" -> { nav.go(Tab.Settings); nav.push(Route.Admin) }
        open == "profile" -> { nav.go(Tab.Settings); nav.push(Route.Profile) }
        open == "appearance" -> { nav.go(Tab.Settings); nav.push(Route.Appearance) }
        open == "privacy" -> { nav.go(Tab.Settings); nav.push(Route.Privacy) }
        open == "notifications" -> { nav.go(Tab.Settings); nav.push(Route.Notifications) }
        open == "newgroup" -> { nav.go(Tab.Chats); nav.push(Route.NewGroup) }
        open == "newchat" -> { nav.go(Tab.Chats); nav.push(Route.NewChat) }
        open == "call:demo" -> store.callManager.startDemo(true)
        open == "incoming:demo" -> store.showDemoIncoming(true)
    }
}

// ------------------------------------------------------------------------- signed out

@Composable
private fun SignedOutFlow(store: PingsetStore) {
    val savedServer by store.serverUrl.collectAsState()
    var info by remember { mutableStateOf<ServerInfo?>(null) }
    val showAuth = savedServer != null
    if (!showAuth) {
        ServerSetupScreen(store) { info = it; store.rememberServer(it.baseUrl) }
    } else {
        AuthScreen(store, savedServer!!, info?.takeIf { it.baseUrl == savedServer }, onChangeServer = { info = null; store.changeServer() })
    }
}

// ------------------------------------------------------------------------- signed in

@Composable
private fun MainShell(store: PingsetStore, nav: NavState) {
    val prefs by store.prefsStore.prefs.collectAsState()
    val callState by store.callManager.state.collectAsState()
    val incoming by store.incomingCall.collectAsState()

    // Ask for notification permission once.
    val notifLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    LaunchedEffect(Unit) {
        if (!prefs.askedNotifications) {
            store.prefsStore.update { it.copy(askedNotifications = true) }
            if (Build.VERSION.SDK_INT >= 33) notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    BackHandler(enabled = nav.stack.isNotEmpty() && callState.call == null && incoming == null) { nav.pop() }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val wide = maxWidth >= 840.dp
        Box(Modifier.fillMaxSize()) {
            if (wide) WideLayout(nav) else PhoneLayout(nav)
            RouteLayer(nav, wide)
            when {
                callState.call != null -> InCallScreen(store)
                incoming != null -> IncomingCallScreen(store, incoming!!)
            }
        }
    }
}

private val tabIcons: Map<Tab, ImageVector> = mapOf(
    Tab.Chats to Icons.AutoMirrored.Rounded.Chat, Tab.Calls to Icons.Rounded.Call, Tab.Agents to Icons.Rounded.SmartToy,
    Tab.Contacts to Icons.Rounded.Contacts, Tab.Settings to Icons.Rounded.Settings,
)

@Composable
private fun TabContent(nav: NavState) {
    when (nav.tab) {
        Tab.Chats -> ChatListScreen(nav)
        Tab.Calls -> CallsScreen(nav)
        Tab.Agents -> AgentsScreen(nav)
        Tab.Contacts -> ContactsScreen(nav)
        Tab.Settings -> SettingsScreen(nav)
    }
}

@Composable
private fun PhoneLayout(nav: NavState) {
    val store = LocalStore.current
    val chats by store.chatState.collectAsState()
    val unread = chats.chats.filter { !it.archived && !it.muted }.sumOf { it.unreadCount }
    Column(Modifier.fillMaxSize().background(ping.bg)) {
        Box(Modifier.weight(1f)) { TabContent(nav) }
        NavigationBar(containerColor = ping.surface, contentColor = ping.text, tonalElevation = 0.dp) {
            Tab.entries.forEach { tab ->
                NavigationBarItem(
                    selected = nav.tab == tab,
                    onClick = { nav.go(tab) },
                    icon = {
                        androidx.compose.material3.BadgedBox(badge = {
                            if (tab == Tab.Chats && unread > 0) Badge(unread)
                        }) { Icon(tabIcons.getValue(tab), tab.label) }
                    },
                    label = { Text(tab.label, fontSize = 11.sp, maxLines = 1, softWrap = false) },
                    colors = NavigationBarItemDefaults.colors(
                        selectedIconColor = ping.onAccent, selectedTextColor = ping.accent, indicatorColor = ping.accent,
                        unselectedIconColor = ping.muted, unselectedTextColor = ping.muted,
                    ),
                )
            }
        }
    }
}

@Composable
private fun WideLayout(nav: NavState) {
    Row(Modifier.fillMaxSize().background(ping.bg)) {
        NavigationRail(containerColor = ping.surface, contentColor = ping.text) {
            androidx.compose.foundation.layout.Spacer(Modifier.weight(1f))
            Tab.entries.forEach { tab ->
                NavigationRailItem(
                    selected = nav.tab == tab, onClick = { nav.go(tab) },
                    icon = { Icon(tabIcons.getValue(tab), tab.label) },
                    label = { Text(tab.label, fontSize = 11.sp) },
                    colors = NavigationRailItemDefaults.colors(
                        selectedIconColor = ping.onAccent, selectedTextColor = ping.accent, indicatorColor = ping.accent,
                        unselectedIconColor = ping.muted, unselectedTextColor = ping.muted,
                    ),
                )
            }
            androidx.compose.foundation.layout.Spacer(Modifier.weight(1f))
        }
        Box(Modifier.fillMaxHeight().width(1.dp).background(ping.border))
        if (nav.tab == Tab.Chats) {
            Box(Modifier.width(380.dp).fillMaxHeight()) { TabContent(nav) }
            Box(Modifier.fillMaxHeight().width(1.dp).background(ping.border))
            Box(Modifier.weight(1f).fillMaxHeight()) { DetailPane(nav) }
        } else {
            Box(Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.TopCenter) {
                Box(Modifier.widthIn(max = 720.dp).fillMaxHeight()) { TabContent(nav) }
            }
        }
    }
}

@Composable
private fun DetailPane(nav: NavState) {
    val route = nav.detailRoute
    androidx.compose.animation.Crossfade(targetState = route, animationSpec = tween(140), label = "detail") { r ->
        Box(Modifier.fillMaxSize().background(ping.bg)) {
            if (r == null) {
                EmptyState(Icons.AutoMirrored.Rounded.Chat, "Pick a chat", "Choose a conversation on the left to start talking.")
            } else {
                RouteScreen(r, nav)
            }
        }
    }
}

/** On phones every route is full-screen; on wide screens only the non-chat routes cover everything. */
@OptIn(ExperimentalAnimationApi::class)
@Composable
private fun RouteLayer(nav: NavState, wide: Boolean) {
    val candidates = nav.stack.filter { !wide || !it.inDetailPane }
    val top = candidates.lastOrNull()?.takeIf { it == nav.stack.lastOrNull() || !wide }
    val depth = candidates.size
    AnimatedContent(
        targetState = top to depth,
        transitionSpec = {
            val forward = targetState.second >= initialState.second
            if (targetState.first == null) {
                fadeIn(tween(1)) togetherWith slideOutHorizontally(tween(220)) { it }
            } else if (forward) {
                slideInHorizontally(tween(220)) { it } togetherWith fadeOut(tween(220))
            } else {
                fadeIn(tween(120)) togetherWith slideOutHorizontally(tween(220)) { it }
            }.also { it.targetContentZIndex = if (forward && targetState.first != null) 1f else 0f }
        },
        label = "routes",
    ) { (route, _) ->
        if (route != null) {
            Box(
                Modifier.fillMaxSize().background(ping.bg).pointerInput(Unit) { detectTapGestures { } },
            ) { RouteScreen(route, nav) }
        }
    }
}

@Composable
fun RouteScreen(route: Route, nav: NavState) {
    when (route) {
        is Route.Chat -> ChatRoomScreen(route.chatId, route.jumpTo, nav)
        is Route.ChatInfo -> ChatInfoScreen(route.chatId, nav)
        is Route.ChatSearch -> ChatSearchScreen(route.chatId, nav)
        is Route.Starred -> StarredScreen(route.chatId, route.pinned, nav)
        is Route.SharedMedia -> SharedMediaScreen(route.chatId, nav)
        is Route.AgentProfile -> AgentProfileScreen(route.agentId, nav)
        Route.NewChat -> NewChatScreen(nav)
        Route.NewGroup -> NewGroupScreen(nav)
        is Route.Viewer -> ViewerScreen(route.chatId, route.mediaId, nav)
        is Route.Document -> DocumentScreen(route.media, route.chatId, nav)
        Route.Profile -> ProfileScreen(nav)
        Route.Appearance -> AppearanceScreen(nav)
        Route.Notifications -> NotificationsScreen(nav)
        Route.Privacy -> PrivacyScreen(nav)
        Route.Storage -> StorageScreen(nav)
        Route.Stickers -> StickersScreen(nav)
        Route.Ai -> AiAccessScreen(nav)
        Route.Admin -> AdminScreen(nav)
        Route.ServerInfo -> ServerInfoScreen(nav)
    }
}
