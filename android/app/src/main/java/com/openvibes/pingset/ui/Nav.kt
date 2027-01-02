package com.openvibes.pingset.ui

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.openvibes.pingset.data.Feature
import com.openvibes.pingset.data.MediaRef
import com.openvibes.pingset.data.User
import com.openvibes.pingset.data.may

enum class Tab(val label: String) { Chats("Chats"), Calls("Calls"), Agents("Agents"), Contacts("Contacts"), Settings("Settings") }

/** The tabs somebody has use for. Agents others share need no right of one's own, so the tab is there as soon as there is one. */
fun tabsFor(me: User?, sharedAgents: Boolean): List<Tab> = Tab.entries.filter { it != Tab.Agents || sharedAgents || me.may(Feature.AGENTS) }

sealed interface Route {
    /** Chat-related routes live in the detail pane on wide screens. */
    val inDetailPane: Boolean get() = false

    data class Chat(val chatId: String, val jumpTo: String? = null) : Route { override val inDetailPane get() = true }
    data class ChatInfo(val chatId: String) : Route { override val inDetailPane get() = true }
    data class ChatSearch(val chatId: String) : Route { override val inDetailPane get() = true }
    data class Starred(val chatId: String, val pinned: Boolean = false) : Route { override val inDetailPane get() = true }
    data class SharedMedia(val chatId: String) : Route { override val inDetailPane get() = true }
    data class AgentProfile(val agentId: String) : Route
    data object NewChat : Route
    data object NewGroup : Route
    data class Viewer(val chatId: String, val mediaId: String) : Route
    data class Document(val media: MediaRef, val chatId: String?) : Route
    data object Profile : Route
    data object Appearance : Route
    data object Notifications : Route
    data object Privacy : Route
    data object Storage : Route
    data object Stickers : Route
    data object Ai : Route
    data object Admin : Route
    data object ServerInfo : Route
}

@Stable
class NavState {
    var tab by mutableStateOf(Tab.Chats)
    val stack = mutableStateListOf<Route>()

    fun push(r: Route) { stack.add(r) }

    fun pop(): Boolean {
        if (stack.isEmpty()) return false
        stack.removeAt(stack.lastIndex)
        return true
    }

    /** Opens a chat: replaces any chat routes already on the stack so back goes to the list. */
    fun openChat(chatId: String, jumpTo: String? = null) {
        stack.removeAll { it.inDetailPane }
        // Non-chat overlays (new chat sheet, settings pages) are closed too.
        stack.clear()
        tab = Tab.Chats
        stack.add(Route.Chat(chatId, jumpTo))
    }

    fun go(tab: Tab) {
        if (tab != this.tab) stack.clear()
        this.tab = tab
    }

    val detailRoute: Route? get() = stack.lastOrNull { it.inDetailPane }
    val top: Route? get() = stack.lastOrNull()
}
