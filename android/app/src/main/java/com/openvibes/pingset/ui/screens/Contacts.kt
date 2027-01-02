package com.openvibes.pingset.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Contacts
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.openvibes.pingset.data.Feature
import com.openvibes.pingset.data.may
import com.openvibes.pingset.ui.EmptyState
import com.openvibes.pingset.ui.LoadingBox
import com.openvibes.pingset.ui.LocalStore
import com.openvibes.pingset.ui.NavState
import com.openvibes.pingset.ui.SectionLabel
import com.openvibes.pingset.ui.TopBar
import com.openvibes.pingset.ui.ping
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ContactsScreen(nav: NavState) {
    val store = LocalStore.current
    val users by store.users.collectAsState()
    val blocked by store.blocked.collectAsState()
    val me by store.me.collectAsState()
    val scope = rememberCoroutineScope()
    var query by remember { mutableStateOf("") }
    var loading by remember { mutableStateOf(true) }
    var refreshing by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) { store.refreshUsers(); store.refreshBlocked(); loading = false }
    val people = users.filter { it.id != me?.id && !it.isBlocked && (query.isBlank() || it.displayName.contains(query.trim(), true) || it.email.contains(query.trim(), true)) }
        .sortedWith(compareByDescending<com.openvibes.pingset.data.User> { it.online }.thenBy { it.displayName.lowercase() })

    Column(Modifier.fillMaxSize().background(ping.bg)) {
        TopBar("Contacts")
        SearchBox(query, { query = it }, "Search people")
        PullToRefreshBox(
            isRefreshing = refreshing,
            onRefresh = { scope.launch { refreshing = true; store.refreshUsers(); store.refreshBlocked(); refreshing = false } },
            modifier = Modifier.weight(1f),
        ) {
            when {
                loading && users.isEmpty() -> LoadingBox()
                people.isEmpty() && blocked.isEmpty() -> EmptyState(Icons.Rounded.Contacts, if (query.isBlank()) "Just you here" else "No matches", if (query.isBlank()) (if (me.may(Feature.PEOPLE)) "People who sign up on this server appear here." else "People who write to you appear here.") else "Nobody matches “${query.trim()}”.")
                else -> LazyColumn(Modifier.fillMaxSize()) {
                    items(people, key = { it.id }) { u ->
                        UserRow(u, onClick = { scope.launch { store.openDirect(u.id)?.let { nav.openChat(it.id) } } })
                    }
                    if (blocked.isNotEmpty() && query.isBlank()) {
                        item(key = "blocked-header") { SectionLabel("Blocked") }
                        items(blocked, key = { "b-" + it.id }) { u ->
                            UserRow(u, subtitle = u.email, trailing = {
                                TextButton(onClick = { scope.launch { store.block(u.id, false) } }) { Text("Unblock", color = ping.accent) }
                            })
                        }
                    }
                }
            }
        }
    }
}
