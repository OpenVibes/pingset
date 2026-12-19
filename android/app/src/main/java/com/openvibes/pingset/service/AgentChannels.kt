package com.openvibes.pingset.service

/** Naming for the per-agent notification channels (one per agent, in the "Agents" group). */
object AgentChannels {
    const val GROUP_ID = "agents"
    const val GROUP_NAME = "Agents"
    private const val PREFIX = "agent_"
    private const val MAX_NAME = 40

    fun id(agentId: String): String = PREFIX + agentId

    fun isAgentChannel(channelId: String): Boolean = channelId.startsWith(PREFIX)

    /** The agent's display name as Android shows it in the channel list; never blank. */
    fun name(displayName: String): String {
        val clean = displayName.replace(Regex("\\s+"), " ").trim()
        return if (clean.isEmpty()) "Agent" else clean.take(MAX_NAME).trimEnd()
    }

    /** Title of the notification an agent's `needs_you` status raises. */
    fun needsYouTitle(displayName: String): String = "${name(displayName)} needs you"
}
