package com.openvibes.pingset.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentChannelsTest {
    @Test fun oneChannelPerAgentId() {
        assertEquals("agent_usr_1", AgentChannels.id("usr_1"))
        assertTrue(AgentChannels.id("usr_1") != AgentChannels.id("usr_2"))
        assertTrue(AgentChannels.isAgentChannel(AgentChannels.id("usr_1")))
        assertFalse(AgentChannels.isAgentChannel("messages"))
        assertFalse(AgentChannels.isAgentChannel("calls"))
    }

    @Test fun channelIsNamedAfterTheAgent() {
        assertEquals("Trader", AgentChannels.name("Trader"))
        assertEquals("Server Fixer", AgentChannels.name("  Server \n Fixer "))
        assertEquals("Agent", AgentChannels.name("   "))
        assertEquals(40, AgentChannels.name("x".repeat(80)).length)
    }

    @Test fun needsYouTitle() {
        assertEquals("Trader needs you", AgentChannels.needsYouTitle("Trader"))
        assertEquals("Agent needs you", AgentChannels.needsYouTitle(""))
    }
}
