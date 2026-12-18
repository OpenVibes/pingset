package com.openvibes.pingset.data

import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import kotlin.math.abs

// ---------------------------------------------------------------- server address

/**
 * Turns whatever the user typed into a base URL: `http://` added when missing, no trailing
 * slash, pasted `/app` or `/api/v1` suffixes removed. Returns null when it cannot be a server.
 */
fun normalizeServerUrl(input: String): String? {
    var s = input.trim()
    if (s.isEmpty() || s.any { it.isWhitespace() }) return null
    val schemeIdx = s.indexOf("://")
    val scheme: String
    if (schemeIdx < 0) {
        scheme = "http"
    } else {
        scheme = s.substring(0, schemeIdx).lowercase(Locale.ROOT)
        if (scheme != "http" && scheme != "https") return null
        s = s.substring(schemeIdx + 3)
    }
    s = s.substringBefore('?').substringBefore('#')
    s = s.trimEnd('/')
    for (suffix in listOf("/api/v1", "/app")) {
        if (s.endsWith(suffix, ignoreCase = true)) s = s.dropLast(suffix.length).trimEnd('/')
    }
    if (s.isEmpty()) return null
    val host = s.substringBefore('/')
    val hostName = if (host.startsWith("[")) host.substringBefore(']') + "]" else host.substringBefore(':')
    if (hostName.isEmpty() || hostName == "[") return null
    val port = if (host.startsWith("[")) host.substringAfter("]", "").removePrefix(":") else host.substringAfter(':', "")
    if (port.isNotEmpty() && (port.toIntOrNull() ?: -1) !in 1..65535) return null
    return "$scheme://$s"
}

/** `ws(s)://host/api/v1/ws?token=…` for a normalised base URL. */
fun wsUrl(baseUrl: String, token: String): String {
    val wsBase = when {
        baseUrl.startsWith("https://", true) -> "wss://" + baseUrl.substring(8)
        baseUrl.startsWith("http://", true) -> "ws://" + baseUrl.substring(7)
        else -> baseUrl
    }
    return "$wsBase/api/v1/ws?token=" + java.net.URLEncoder.encode(token, "UTF-8")
}

/** Resolves a (possibly relative) media/avatar URL against the base URL. */
fun resolveUrl(baseUrl: String, url: String?): String? {
    if (url.isNullOrBlank()) return null
    if (url.startsWith("http://", true) || url.startsWith("https://", true)) return url
    return baseUrl.trimEnd('/') + (if (url.startsWith("/")) url else "/$url")
}

// ---------------------------------------------------------------- previews

/** Short single-line description of a message, used in lists, replies and notifications. */
fun previewText(m: Message): String {
    if (m.deletedForAll) return "🚫 This message was deleted"
    m.card?.let { c -> return c.title.ifBlank { c.text }.replace('\n', ' ').ifBlank { "Card" } }
    val body = m.body.trim().replace('\n', ' ')
    return when (m.kind) {
        "image" -> if (body.isEmpty()) "📷 Photo" else "📷 $body"
        "video" -> if (body.isEmpty()) "🎬 Video" else "🎬 $body"
        "audio" -> "🎤 Voice note"
        "pdf" -> "📄 " + (m.media?.filename?.takeIf { it.isNotBlank() } ?: "PDF")
        "file" -> "📎 " + (m.media?.filename?.takeIf { it.isNotBlank() } ?: "File")
        "sticker" -> m.sticker?.emoji?.takeIf { it.isNotBlank() } ?: "Sticker"
        "call" -> if (body.isEmpty()) "📞 Call" else "📞 $body"
        else -> body
    }
}

/** Preview of a reply target (`ReplyRef`). */
fun replyPreview(r: ReplyRef): String = previewText(
    Message(kind = r.kind, body = r.body, media = null, sticker = null)
).let {
    when (r.kind) {
        "pdf" -> if (r.body.isBlank()) "📄 PDF" else it
        "file" -> if (r.body.isBlank()) "📎 File" else it
        "sticker" -> "Sticker"
        else -> it
    }
}

/** Chat-list subtitle: "You: …" for own messages, "Name: …" in groups. */
fun chatRowPreview(chat: Chat, myId: String): String {
    val m = chat.lastMessage ?: return "No messages yet"
    val text = previewText(m)
    return when {
        m.kind == "system" || m.kind == "call" -> text
        m.senderId == myId -> "You: $text"
        chat.isGroup && m.senderName.isNotBlank() -> "${m.senderName.substringBefore(' ')}: $text"
        else -> text
    }
}

// ---------------------------------------------------------------- dates

fun parseIso(iso: String?): Instant? {
    if (iso.isNullOrBlank()) return null
    return try {
        Instant.parse(iso)
    } catch (_: Exception) {
        try {
            java.time.OffsetDateTime.parse(iso).toInstant()
        } catch (_: Exception) {
            try {
                java.time.LocalDateTime.parse(iso).atZone(ZoneId.of("UTC")).toInstant()
            } catch (_: Exception) {
                null
            }
        }
    }
}

private fun timeFormatter(locale: Locale) = DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).withLocale(locale)

fun formatClock(iso: String?, zone: ZoneId = ZoneId.systemDefault(), locale: Locale = Locale.getDefault()): String {
    val t = parseIso(iso) ?: return ""
    return timeFormatter(locale).format(t.atZone(zone))
}

private fun daysBetween(then: Instant, now: Instant, zone: ZoneId): Long =
    java.time.temporal.ChronoUnit.DAYS.between(then.atZone(zone).toLocalDate(), now.atZone(zone).toLocalDate())

/** Chat-list timestamp: time today, "Yesterday", weekday within a week, else "Dec 3" (with year if older). */
fun formatListTime(
    iso: String?,
    now: Instant = Instant.now(),
    zone: ZoneId = ZoneId.systemDefault(),
    locale: Locale = Locale.getDefault(),
): String {
    val t = parseIso(iso) ?: return ""
    val days = daysBetween(t, now, zone)
    val local = t.atZone(zone)
    return when {
        days <= 0 -> timeFormatter(locale).format(local)
        days == 1L -> "Yesterday"
        days < 7 -> DateTimeFormatter.ofPattern("EEE", locale).format(local)
        local.year == now.atZone(zone).year -> DateTimeFormatter.ofPattern("MMM d", locale).format(local)
        else -> DateTimeFormatter.ofPattern("MMM d, yyyy", locale).format(local)
    }
}

/** Day separator in a chat: Today, Yesterday, weekday within a week, else "Mon, Dec 3". */
fun formatDayDivider(
    iso: String?,
    now: Instant = Instant.now(),
    zone: ZoneId = ZoneId.systemDefault(),
    locale: Locale = Locale.getDefault(),
): String {
    val t = parseIso(iso) ?: return ""
    val days = daysBetween(t, now, zone)
    val local = t.atZone(zone)
    return when {
        days <= 0 -> "Today"
        days == 1L -> "Yesterday"
        days < 7 -> DateTimeFormatter.ofPattern("EEEE", locale).format(local)
        local.year == now.atZone(zone).year -> DateTimeFormatter.ofPattern("EEE, MMM d", locale).format(local)
        else -> DateTimeFormatter.ofPattern("EEE, MMM d, yyyy", locale).format(local)
    }
}

/** Day key used to decide where separators go. */
fun dayKey(iso: String?, zone: ZoneId = ZoneId.systemDefault()): LocalDate? =
    parseIso(iso)?.atZone(zone)?.toLocalDate()

/** "online", "last seen today at 14:05", "last seen yesterday", "last seen Dec 3". */
fun lastSeenText(
    online: Boolean,
    lastSeen: String?,
    now: Instant = Instant.now(),
    zone: ZoneId = ZoneId.systemDefault(),
    locale: Locale = Locale.getDefault(),
): String {
    if (online) return "online"
    val t = parseIso(lastSeen) ?: return "offline"
    val days = daysBetween(t, now, zone)
    val local = t.atZone(zone)
    return when {
        Duration.between(t, now).abs().seconds < 60 && days <= 0 -> "last seen just now"
        days <= 0 -> "last seen today at ${timeFormatter(locale).format(local)}"
        days == 1L -> "last seen yesterday at ${timeFormatter(locale).format(local)}"
        days < 7 -> "last seen " + DateTimeFormatter.ofPattern("EEEE", locale).format(local)
        else -> "last seen " + DateTimeFormatter.ofPattern("MMM d", locale).format(local)
    }
}

fun formatDuration(seconds: Long): String {
    val s = seconds.coerceAtLeast(0)
    val h = s / 3600
    val m = (s % 3600) / 60
    val sec = s % 60
    return if (h > 0) "%d:%02d:%02d".format(Locale.ROOT, h, m, sec) else "%d:%02d".format(Locale.ROOT, m, sec)
}

fun formatBytes(bytes: Long): String {
    if (bytes < 1024) return "$bytes B"
    var v = bytes / 1024.0
    val units = listOf("KB", "MB", "GB", "TB")
    var i = 0
    while (v >= 1024 && i < units.size - 1) {
        v /= 1024
        i++
    }
    return String.format(Locale.ROOT, if (v >= 10) "%.1f %s" else "%.2f %s", v, units[i])
}

// ---------------------------------------------------------------- avatars

fun initials(name: String): String {
    val parts = name.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
    if (parts.isEmpty()) return "?"
    if (parts.size == 1) return parts[0].take(2).uppercase(Locale.ROOT)
    return (parts.first().first().toString() + parts.last().first()).uppercase(Locale.ROOT)
}

val AvatarPalette = longArrayOf(
    0xFF0F766E, 0xFF1D4ED8, 0xFF0369A1, 0xFF047857, 0xFFB45309, 0xFF9A3412, 0xFF4338CA, 0xFF334155,
)

fun avatarColorFor(seed: String): Long {
    var hash = 0
    for (c in seed.ifEmpty { "pingset" }) hash = hash * 31 + c.code
    return AvatarPalette[abs(hash % AvatarPalette.size)]
}

// ---------------------------------------------------------------- misc

fun categoryForMime(mime: String?, name: String?): String {
    val m = (mime ?: "").lowercase(Locale.ROOT)
    val n = (name ?: "").lowercase(Locale.ROOT)
    return when {
        m == "application/pdf" || n.endsWith(".pdf") -> "pdf"
        m.startsWith("image/") -> "image"
        m.startsWith("video/") -> "video"
        m.startsWith("audio/") -> "audio"
        else -> "file"
    }
}

fun disappearingLabel(seconds: Int): String = when (seconds) {
    0 -> "Off"
    3600 -> "1 hour"
    86400 -> "24 hours"
    604800 -> "7 days"
    7776000 -> "90 days"
    else -> "$seconds s"
}

val DisappearingOptions = listOf(0, 3600, 86400, 604800, 7776000)
