package com.openvibes.pingset.service

import android.content.Context
import com.openvibes.pingset.data.FeedEvent
import com.openvibes.pingset.data.PingsetStore
import com.openvibes.pingset.data.toWsEvent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Reads the feed from the saved cursor and notifies what the live connection didn't already show.
 * The same code runs for the 15-minute background check and for Stay connected while its socket is down.
 */
class FeedSync(ctx: Context, private val store: PingsetStore, private val notifier: Notifier) {
    private val prefs = ctx.getSharedPreferences("pingset_feed", Context.MODE_PRIVATE)
    private val lock = Mutex()

    /** Number of events handed to the notifier. Throws ApiException when the server can't be read. */
    suspend fun run(): Int = lock.withLock {
        val api = store.api ?: return 0
        if (!store.mayChat) return 0
        var cursor = prefs.getLong(KEY_CURSOR, 0L)
        if (cursor == 0L) {
            // First run after sign-in: start from now rather than replaying old news.
            save(api.feed(null).seq)
            return 0
        }
        var handled = 0
        while (true) {
            val page = api.feed(cursor)
            if (page.events.isNotEmpty()) handled += deliver(page.events)
            cursor = page.seq
            save(cursor)
            if (!page.more) break
        }
        handled
    }

    /** Sets the cursor right after sign-in so the first check only reports what comes after it. */
    suspend fun prime() = lock.withLock {
        if (prefs.getLong(KEY_CURSOR, 0L) == 0L && store.mayChat) store.api?.let { save(it.feed(null).seq) }
    }

    fun reset() = prefs.edit().remove(KEY_CURSOR).apply()

    private suspend fun deliver(events: List<FeedEvent>): Int {
        // A cold start (woken by the worker) has no chat or agent list yet; names and mutes come from them.
        if (events.any { it.chatId != null && store.chatById(it.chatId) == null }) store.refreshChats()
        val agentIds = events.mapNotNull { it.agent?.userId }
        if (agentIds.any { id -> store.agents.value.none { it.id == id } }) store.refreshAgents()
        return withContext(Dispatchers.Main) {
            events.mapNotNull { it.toWsEvent() }.onEach { notifier.show(it, fromFeed = true) }.size
        }
    }

    private fun save(seq: Long) = prefs.edit().putLong(KEY_CURSOR, seq).apply()

    private companion object {
        const val KEY_CURSOR = "cursor"
    }
}
