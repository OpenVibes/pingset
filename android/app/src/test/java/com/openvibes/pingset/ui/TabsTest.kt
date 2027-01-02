package com.openvibes.pingset.ui

import com.openvibes.pingset.data.User
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TabsTest {
    private val newcomer = User(id = "u", features = listOf("chat"))

    @Test fun nothingHiddenOnOlderServersAndForAdmins() {
        assertEquals(Tab.entries.toList(), tabsFor(User(id = "u"), false))
        assertEquals(Tab.entries.toList(), tabsFor(null, false))
        assertEquals(Tab.entries.toList(), tabsFor(newcomer.copy(admin = true), false))
    }

    @Test fun agentsTabNeedsTheRightOrASharedAgent() {
        assertFalse(Tab.Agents in tabsFor(newcomer, false))
        assertTrue(Tab.Agents in tabsFor(newcomer, true))
        assertTrue(Tab.Agents in tabsFor(newcomer.copy(features = listOf("chat", "agents")), false))
        assertEquals(Tab.entries - Tab.Agents, tabsFor(newcomer, false))
    }
}
