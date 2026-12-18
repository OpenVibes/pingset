package com.openvibes.pingset.data

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

/** An agent's live status, from `agent.status` events or the `agent` block on its user object. */
@Serializable
data class AgentStatus(
    val state: String = "idle",
    val line: String = "",
    @SerialName("chat_id") val chatId: String? = null,
)

@Serializable
data class ProfileEnvelope(
    val profile: JsonObject = JsonObject(emptyMap()),
    val status: AgentStatus? = null,
)

data class Schedule(val title: String, val scheduleText: String, val nextRunAt: String?)

data class HistoryEntry(val commit: String, val subject: String, val at: String?, val files: List<String>)

/** What an agent's profile screen shows: the PingBuddy shape, or any other object as key/value rows. */
sealed interface AgentProfile {
    data class PingBuddy(
        val name: String?,
        val role: String?,
        val instructions: String?,
        val memory: String?,
        /** One fact per "- " line of `memory`. */
        val facts: List<String>,
        val skills: List<String>,
        /** (label, value) for agent, model, effort and folder, in that order. */
        val runsOn: List<Pair<String, String>>,
        val schedules: List<Schedule>,
        val history: List<HistoryEntry>,
        val updatedAt: String?,
    ) : AgentProfile

    data class Plain(val entries: List<PlainEntry>) : AgentProfile
}

/** One key of a profile in another shape; [code] when the value isn't a string and is shown as JSON. */
data class PlainEntry(val key: String, val value: String, val code: Boolean)

private val prettyJson = Json { prettyPrint = true }

private fun JsonElement?.asString(): String? = (this as? JsonPrimitive)?.takeIf { it.isString }?.content

private fun JsonObject.string(key: String): String? = this[key].asString()

private fun JsonObject.objects(key: String): List<JsonObject> = (this[key] as? JsonArray)?.filterIsInstance<JsonObject>().orEmpty()

private fun JsonObject.strings(key: String): List<String> = (this[key] as? JsonArray)?.mapNotNull { it.asString() }.orEmpty()

/** Facts are the "- " (or "* ") lines of the memory Markdown; other lines are left out. */
fun memoryFacts(memory: String): List<String> = memory.lines()
    .filter { Regex("""^\s*[-*]\s+""").containsMatchIn(it) }
    .map { it.replace(Regex("""^\s*[-*]\s+"""), "").trim() }
    .filter { it.isNotEmpty() }

/** CONTRACT §10: the PingBuddy shape when `instructions` or `memory` is a string; anything else as key/value. */
fun parseProfile(obj: JsonObject): AgentProfile {
    val instructions = obj.string("instructions")
    val memory = obj.string("memory")
    if (instructions == null && memory == null) {
        return AgentProfile.Plain(obj.map { (k, v) ->
            v.asString()?.let { PlainEntry(k, it, code = false) } ?: PlainEntry(k, prettyJson.encodeToString(JsonElement.serializer(), v), code = true)
        })
    }
    val runsOn = (obj["runs_on"] as? JsonObject)?.let { r ->
        listOf("agent", "model", "effort", "folder").mapNotNull { k ->
            r.string(k)?.takeIf { it.isNotBlank() }?.let { k.replaceFirstChar(Char::uppercase) to it }
        }
    }.orEmpty()
    return AgentProfile.PingBuddy(
        name = obj.string("name")?.takeIf { it.isNotBlank() },
        role = obj.string("role")?.takeIf { it.isNotBlank() },
        instructions = instructions?.takeIf { it.isNotBlank() },
        memory = memory,
        facts = memory?.let(::memoryFacts).orEmpty(),
        skills = obj.strings("skills"),
        runsOn = runsOn,
        schedules = obj.objects("schedules").map { Schedule(it.string("title") ?: "Schedule", it.string("schedule_text").orEmpty(), it.string("next_run_at")) },
        history = obj.objects("history").map {
            HistoryEntry(it.string("commit").orEmpty(), it.string("subject").orEmpty(), it.string("at"), it.strings("files"))
        },
        updatedAt = obj.string("updated_at"),
    )
}

/** An agent's status: the latest `agent.status` event, else the `agent` block from the agent list or user list. */
fun statusLookup(live: Map<String, AgentStatus>, agents: List<User>, users: List<User>): (String) -> AgentStatus? = { id ->
    live[id] ?: agents.firstOrNull { it.id == id }?.agent?.status ?: users.firstOrNull { it.id == id }?.agent?.status
}

private val stateLabels = mapOf("idle" to "Idle", "working" to "Working", "needs_you" to "Needs you", "off" to "Off")

/** "Working · Checking flights", "Idle", or "Agent" when the status isn't known. */
fun agentStatusText(s: AgentStatus?): String {
    val label = s?.let { stateLabels[it.state] } ?: return "Agent"
    return if (s.line.isNotBlank()) "$label · ${s.line}" else label
}

/** Agents working in this chat right now; a direct-chat agent's status without chat_id counts too. */
fun workingAgents(chat: Chat, myId: String, statusOf: (String) -> AgentStatus?): List<Pair<Member, AgentStatus>> {
    val peerId = chat.peer(myId)?.userId
    return chat.members.filter { it.isAgent }.mapNotNull { m ->
        val s = statusOf(m.userId) ?: return@mapNotNull null
        val here = s.chatId == chat.id || (s.chatId == null && !chat.isGroup && m.userId == peerId)
        if (s.state == "working" && here) m to s else null
    }
}

/**
 * Header line for a chat with agents, or null when the chat has none worth showing. Working agents get the
 * strip under the header, so their line isn't repeated; in groups only agents that need you in this chat show.
 */
fun agentHeaderLine(chat: Chat, myId: String, statusOf: (String) -> AgentStatus?, workingCount: Int): String? {
    val peer = chat.peer(myId)
    if (peer != null && peer.isAgent) return if (workingCount > 0) "Working" else agentStatusText(statusOf(peer.userId))
    if (!chat.isGroup) return null
    return chat.members.filter { it.isAgent }.mapNotNull { m ->
        val s = statusOf(m.userId)
        if (s != null && s.chatId == chat.id && s.state == "needs_you") "${m.displayName}: ${agentStatusText(s)}" else null
    }.joinToString(" · ").ifEmpty { null }
}

/** Who pressed which button: "You chose Undo". */
fun pressedText(card: Card, chat: Chat?, myId: String): String? {
    val p = card.pressed ?: return null
    val who = if (p.userId == myId) "You" else chat?.members?.firstOrNull { it.userId == p.userId }?.displayName ?: "Someone"
    val label = card.buttons.firstOrNull { it.id == p.buttonId }?.label ?: p.buttonId
    return "$who chose $label"
}

/** "Dec 19, 08:00" in the phone's zone, for schedules and history. */
fun formatWhen(iso: String?, zone: ZoneId = ZoneId.systemDefault(), locale: Locale = Locale.getDefault()): String {
    val t = parseIso(iso) ?: return iso.orEmpty()
    val local = t.atZone(zone)
    return DateTimeFormatter.ofPattern("MMM d", locale).format(local) + ", " +
        DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).withLocale(locale).format(local)
}
