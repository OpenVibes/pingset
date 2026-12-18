package com.openvibes.pingset.ui.screens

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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.SmartToy
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.openvibes.pingset.data.AgentProfile
import com.openvibes.pingset.data.AgentStatus
import com.openvibes.pingset.data.ApiException
import com.openvibes.pingset.data.HistoryEntry
import com.openvibes.pingset.data.Message
import com.openvibes.pingset.data.ProfileEnvelope
import com.openvibes.pingset.data.User
import com.openvibes.pingset.data.WsEvent
import com.openvibes.pingset.data.agentStatusText
import com.openvibes.pingset.data.formatListTime
import com.openvibes.pingset.data.formatWhen
import com.openvibes.pingset.data.parseProfile
import com.openvibes.pingset.data.previewText
import com.openvibes.pingset.data.statusLookup
import com.openvibes.pingset.ui.Avatar
import com.openvibes.pingset.ui.ConfirmDialog
import com.openvibes.pingset.ui.EmptyState
import com.openvibes.pingset.ui.ErrorState
import com.openvibes.pingset.ui.Hairline
import com.openvibes.pingset.ui.LoadingBox
import com.openvibes.pingset.ui.LocalStore
import com.openvibes.pingset.ui.NavState
import com.openvibes.pingset.ui.Pill
import com.openvibes.pingset.ui.PrimaryButton
import com.openvibes.pingset.ui.Route
import com.openvibes.pingset.ui.SecondaryButton
import com.openvibes.pingset.ui.SectionLabel
import com.openvibes.pingset.ui.TopBar
import com.openvibes.pingset.ui.ping
import kotlinx.coroutines.launch

// ----------------------------------------------------------------------------- status dot

/** Idle grey, working teal, needs you amber, off an empty ring (as on the web). */
@Composable
fun AgentDot(state: String?, modifier: Modifier = Modifier) {
    val base = modifier.size(8.dp).clip(CircleShape)
    val idle = Color(0xFF525B66)
    Box(
        when (state) {
            "working" -> base.background(ping.accent)
            "needs_you" -> base.background(ping.warning)
            "idle" -> base.background(idle)
            else -> base.border(1.5.dp, idle, CircleShape)
        },
    )
}

@Composable
private fun StatusRow(status: AgentStatus?, color: Color) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        AgentDot(status?.state)
        Spacer(Modifier.width(6.dp))
        Text(agentStatusText(status), color = color, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

// ----------------------------------------------------------------------------- Agents tab

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AgentsScreen(nav: NavState) {
    val store = LocalStore.current
    val agents by store.agents.collectAsState()
    val users by store.users.collectAsState()
    val state by store.chatState.collectAsState()
    val scope = rememberCoroutineScope()
    var loading by remember { mutableStateOf(true) }
    var refreshing by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) { store.refreshAgents(); loading = false }
    val statusOf = statusLookup(state.agentStatus, agents, users)

    Column(Modifier.fillMaxSize().background(ping.bg)) {
        TopBar("Agents")
        PullToRefreshBox(
            isRefreshing = refreshing,
            onRefresh = { scope.launch { refreshing = true; store.refreshAgents(); refreshing = false } },
            modifier = Modifier.weight(1f),
        ) {
            when {
                loading && agents.isEmpty() -> LoadingBox()
                agents.isEmpty() -> EmptyState(
                    Icons.Rounded.SmartToy, "No agents yet",
                    "Agents are made in the Pingset web app (Settings → Agents) and run by a program such as PingBuddy.",
                )
                else -> LazyColumn(Modifier.fillMaxSize()) {
                    items(agents, key = { it.id }) { a ->
                        val last = state.chats.firstOrNull { !it.isGroup && it.members.any { m -> m.userId == a.id } }?.lastMessage
                        AgentRow(
                            a, statusOf(a.id), last,
                            onClick = { scope.launch { store.openAgentChat(a.id)?.let { nav.openChat(it.id) } } },
                            onInfo = { nav.push(Route.AgentProfile(a.id)) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun AgentRow(agent: User, status: AgentStatus?, last: Message?, onClick: () -> Unit, onInfo: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(start = 16.dp, end = 4.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Avatar(agent.displayName, agent.id, agent.avatarUrl, 48.dp)
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(agent.displayName, color = ping.text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (agent.about.isNotBlank()) Text(agent.about, color = ping.muted, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(2.dp))
            StatusRow(status, ping.text)
            if (last != null) {
                Row(Modifier.padding(top = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(previewText(last), color = ping.muted, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                    Text(formatListTime(last.createdAt), color = ping.muted, fontSize = 12.sp, modifier = Modifier.padding(start = 8.dp))
                }
            }
        }
        IconButton(onClick = onInfo) { Icon(Icons.Rounded.Info, "Agent profile", tint = ping.muted) }
    }
    Hairline(Modifier.padding(start = 78.dp))
}

// ----------------------------------------------------------------------------- profile

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AgentProfileScreen(agentId: String, nav: NavState) {
    val store = LocalStore.current
    val agents by store.agents.collectAsState()
    val users by store.users.collectAsState()
    val state by store.chatState.collectAsState()
    val scope = rememberCoroutineScope()
    var envelope by remember { mutableStateOf<ProfileEnvelope?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var undoOf by remember { mutableStateOf<HistoryEntry?>(null) }
    var askNewConversation by remember { mutableStateOf(false) }

    suspend fun load() {
        try {
            envelope = store.agentProfile(agentId)
            error = null
        } catch (e: ApiException) {
            if (envelope == null) error = e.message
        }
    }
    // Live: PingBuddy pushes the profile after each turn, so refetch on its status changes and new messages.
    LaunchedEffect(agentId) {
        load()
        store.serverEvents.collect { e ->
            val fromAgent = (e is WsEvent.AgentStatusChanged && e.userId == agentId) || (e is WsEvent.MessageNew && e.message.senderId == agentId)
            if (fromAgent) load()
        }
    }

    val agent = agents.firstOrNull { it.id == agentId } ?: users.firstOrNull { it.id == agentId }
    val status = statusLookup(state.agentStatus, agents, users)(agentId) ?: envelope?.status
    val profile = envelope?.profile?.let(::parseProfile)
    val pingBuddy = profile as? AgentProfile.PingBuddy
    val name = pingBuddy?.name ?: agent?.displayName ?: "Agent"

    fun withChat(block: suspend (String) -> Unit) {
        scope.launch { store.openAgentChat(agentId)?.let { block(it.id) } }
    }

    Column(Modifier.fillMaxSize().background(ping.bg)) {
        TopBar(name, onBack = { nav.pop() })
        Box(Modifier.weight(1f)) {
            when {
                envelope == null && error != null -> ErrorState(error!!, { scope.launch { load() } })
                envelope == null -> LoadingBox()
                else -> LazyColumn(Modifier.fillMaxSize()) {
                    item(key = "head") {
                        Column(Modifier.fillMaxWidth().padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                            Avatar(agent?.displayName ?: name, agentId, agent?.avatarUrl, 72.dp)
                            Spacer(Modifier.height(10.dp))
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(name, color = ping.text, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
                                Spacer(Modifier.width(8.dp))
                                Pill("agent")
                            }
                            pingBuddy?.role?.let { Text(it, color = ping.muted, fontSize = 14.sp, modifier = Modifier.padding(top = 2.dp)) }
                            Spacer(Modifier.height(6.dp))
                            StatusRow(status, ping.muted)
                        }
                        Hairline()
                    }
                    when (profile) {
                        is AgentProfile.PingBuddy -> pingBuddySections(
                            profile,
                            onForget = { fact ->
                                withChat { chatId ->
                                    store.sendText(chatId, "Forget this: $fact", null)
                                    store.toast("Asked the agent to forget it")
                                }
                            },
                            onUndo = { undoOf = it },
                        )
                        is AgentProfile.Plain -> plainSection(profile)
                        null -> {}
                    }
                }
            }
        }
        if (envelope != null) {
            Row(
                Modifier.fillMaxWidth().background(ping.surface).navigationBarsPadding().padding(12.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                SecondaryButton("New conversation", Modifier.weight(1f)) { askNewConversation = true }
                if (pingBuddy != null) {
                    PrimaryButton("Change instructions", Modifier.weight(1f)) {
                        withChat { chatId ->
                            store.prefillDraft(chatId, "Change your instructions: ")
                            nav.openChat(chatId)
                        }
                    }
                }
            }
        }
    }

    undoOf?.let { h ->
        ConfirmDialog(
            "Undo this change?", "Undo “${h.subject.ifBlank { h.commit }}”?", "Undo",
            onConfirm = { scope.launch { store.agentAction(agentId, "undo", "Asked the agent to undo it", value = h.commit) } },
            onDismiss = { undoOf = null },
        )
    }
    if (askNewConversation) {
        ConfirmDialog(
            "Start a new conversation?", "The agent will stop using what was said so far.", "Start",
            onConfirm = { scope.launch { store.agentAction(agentId, "new_conversation", "Asked for a new conversation") } },
            onDismiss = { askNewConversation = false },
        )
    }
}

private val sectionPad = Modifier.padding(horizontal = 16.dp)

@OptIn(ExperimentalLayoutApi::class)
private fun androidx.compose.foundation.lazy.LazyListScope.pingBuddySections(
    p: AgentProfile.PingBuddy,
    onForget: (String) -> Unit,
    onUndo: (HistoryEntry) -> Unit,
) {
    p.instructions?.let { text ->
        item(key = "instructions") {
            SectionLabel("Instructions")
            // Plain text with line breaks: the Markdown is never rendered as HTML.
            Text(linkified(text, ping.accent), color = ping.text, fontSize = 14.sp, lineHeight = 20.sp, modifier = sectionPad)
        }
    }
    p.memory?.let { memory ->
        item(key = "memory") { SectionLabel("Memory") }
        when {
            p.facts.isNotEmpty() -> items(p.facts, key = { "fact-$it" }) { fact ->
                ProfileCard {
                    Text(fact, color = ping.text, fontSize = 14.sp, modifier = Modifier.weight(1f))
                    TextButton(onClick = { onForget(fact) }) { Text("Forget", color = ping.accent) }
                }
            }
            memory.isNotBlank() -> item(key = "memory-text") { Text(memory, color = ping.text, fontSize = 14.sp, modifier = sectionPad) }
            else -> item(key = "memory-empty") { Text("Nothing remembered yet.", color = ping.muted, fontSize = 13.sp, modifier = sectionPad) }
        }
    }
    if (p.skills.isNotEmpty()) item(key = "skills") {
        SectionLabel("Skills")
        FlowRow(sectionPad, horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            p.skills.forEach { Pill(it) }
        }
    }
    if (p.runsOn.isNotEmpty()) item(key = "runs-on") {
        SectionLabel("Runs on")
        Column(sectionPad) {
            p.runsOn.forEach { (label, value) ->
                Row(Modifier.padding(vertical = 2.dp)) {
                    Text(label, color = ping.muted, fontSize = 14.sp, modifier = Modifier.width(72.dp))
                    Text(value, color = ping.text, fontSize = 14.sp)
                }
            }
        }
    }
    if (p.schedules.isNotEmpty()) {
        item(key = "schedules") { SectionLabel("Schedules") }
        items(p.schedules.withIndex().toList(), key = { "schedule-${it.index}" }) { (_, s) ->
            ProfileCard {
                Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
                    Text(s.title, color = ping.text, fontSize = 14.sp)
                    val next = s.nextRunAt?.let { " · Next: ${formatWhen(it)}" }.orEmpty()
                    Text(s.scheduleText + next, color = ping.muted, fontSize = 12.sp)
                }
            }
        }
    }
    if (p.history.isNotEmpty()) {
        item(key = "history") { SectionLabel("History") }
        items(p.history.withIndex().toList(), key = { "history-${it.index}" }) { (_, h) ->
            ProfileCard {
                Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
                    Text(h.subject.ifBlank { h.commit }, color = ping.text, fontSize = 14.sp)
                    val meta = listOfNotNull(
                        h.commit.take(7).ifBlank { null }, h.at?.let(::formatWhen), h.files.joinToString(", ").ifBlank { null },
                    ).joinToString(" · ")
                    Text(meta, color = ping.muted, fontSize = 12.sp)
                }
                if (h.commit.isNotBlank()) TextButton(onClick = { onUndo(h) }) { Text("Undo", color = ping.accent) }
            }
        }
    }
    p.updatedAt?.let { at ->
        item(key = "updated") {
            Text("Updated ${formatWhen(at)}", color = ping.muted, fontSize = 12.sp, modifier = Modifier.padding(16.dp))
        }
    }
}

private fun androidx.compose.foundation.lazy.LazyListScope.plainSection(p: AgentProfile.Plain) {
    if (p.entries.isEmpty()) {
        item(key = "empty") {
            Text("This agent hasn't shared a profile yet.", color = ping.muted, fontSize = 14.sp, modifier = Modifier.padding(16.dp))
        }
        return
    }
    items(p.entries, key = { "kv-" + it.key }) { e ->
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
            Text(e.key, color = ping.muted, fontSize = 13.sp)
            Text(
                e.value, color = ping.text, fontSize = if (e.code) 13.sp else 14.sp,
                fontFamily = if (e.code) FontFamily.Monospace else FontFamily.Default,
            )
        }
    }
}

@Composable
private fun ProfileCard(content: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 3.dp).clip(RoundedCornerShape(9.dp))
            .background(ping.elevated).padding(start = 12.dp, end = 4.dp, top = 2.dp, bottom = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        content = content,
    )
}
