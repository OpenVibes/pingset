package com.openvibes.pingset.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.ZoneId
import java.util.Locale

class FormatTest {
    private val zone = ZoneId.of("UTC")
    private val uk = Locale.UK
    // Sunday 13 Dec 2026, 15:30 UTC
    private val now = Instant.parse("2026-12-13T15:30:00Z")

    private fun list(iso: String) = formatListTime(iso, now, zone, uk)
    private fun day(iso: String) = formatDayDivider(iso, now, zone, uk)

    @Test fun listTimeToday() = assertEquals("09:05", list("2026-12-13T09:05:22.123456Z"))
    @Test fun listTimeYesterday() = assertEquals("Yesterday", list("2026-12-12T23:59:00Z"))
    @Test fun listTimeWeekday() {
        assertEquals("Fri", list("2026-12-11T10:00:00Z"))
        assertEquals("Tue", list("2026-12-08T10:00:00Z"))
    }
    @Test fun listTimeOlderThisYear() = assertEquals("Dec 6", list("2026-12-06T10:00:00Z"))
    @Test fun listTimeOtherYear() = assertEquals("Mar 2, 2025", list("2025-03-02T10:00:00Z"))
    @Test fun listTimeBlank() = assertEquals("", list(""))

    @Test fun dividerTodayYesterday() {
        assertEquals("Today", day("2026-12-13T00:01:00Z"))
        assertEquals("Yesterday", day("2026-12-12T12:00:00Z"))
    }
    @Test fun dividerWeekdayAndDate() {
        assertEquals("Thursday", day("2026-12-10T12:00:00Z"))
        assertEquals("Sun, Dec 6", day("2026-12-06T12:00:00Z"))
        assertEquals("Sat, Jan 4, 2025", day("2025-01-04T12:00:00Z"))
    }

    @Test fun timezoneDecidesTheDay() {
        // 02:00 UTC on the 13th is still the 12th in Honolulu
        val honolulu = ZoneId.of("Pacific/Honolulu")
        assertEquals("Yesterday", formatDayDivider("2026-12-13T02:00:00Z", now, honolulu, uk))
        assertEquals("Today", formatDayDivider("2026-12-13T02:00:00Z", now, ZoneId.of("UTC"), uk))
    }

    @Test fun lastSeen() {
        assertEquals("online", lastSeenText(true, "2026-12-01T00:00:00Z", now, zone, uk))
        assertEquals("last seen just now", lastSeenText(false, "2026-12-13T15:29:40Z", now, zone, uk))
        assertEquals("last seen today at 11:00", lastSeenText(false, "2026-12-13T11:00:00Z", now, zone, uk))
        assertEquals("last seen yesterday at 20:12", lastSeenText(false, "2026-12-12T20:12:06.7Z", now, zone, uk))
        assertEquals("last seen Thursday", lastSeenText(false, "2026-12-10T08:00:00Z", now, zone, uk))
        assertEquals("last seen Nov 20", lastSeenText(false, "2026-11-20T08:00:00Z", now, zone, uk))
        assertEquals("offline", lastSeenText(false, null, now, zone, uk))
    }

    @Test fun durationsAndBytes() {
        assertEquals("0:05", formatDuration(5))
        assertEquals("2:03", formatDuration(123))
        assertEquals("1:01:01", formatDuration(3661))
        assertEquals("0:00", formatDuration(-4))
        assertEquals("512 B", formatBytes(512))
        assertEquals("1.50 KB", formatBytes(1536))
        assertEquals("23.5 MB", formatBytes((23.5 * 1024 * 1024).toLong()))
    }

    @Test fun initialsAndColors() {
        assertEquals("MC", initials("Maya Chen"))
        assertEquals("LP", initials("  leo   park "))
        assertEquals("SA", initials("Sara"))
        assertEquals("?", initials(""))
        assertEquals(avatarColorFor("usr_1"), avatarColorFor("usr_1"))
        assertTrue(avatarColorFor("usr_1") in AvatarPalette)
        assertTrue(avatarColorFor("") in AvatarPalette)
    }

    @Test fun mimeCategories() {
        assertEquals("pdf", categoryForMime("application/pdf", "x"))
        assertEquals("pdf", categoryForMime(null, "Plan.PDF"))
        assertEquals("image", categoryForMime("image/png", "a"))
        assertEquals("video", categoryForMime("video/mp4", "a"))
        assertEquals("audio", categoryForMime("audio/mp4", "a"))
        assertEquals("file", categoryForMime("application/zip", "a.zip"))
    }

    @Test fun disappearingLabels() {
        assertEquals("Off", disappearingLabel(0))
        assertEquals("24 hours", disappearingLabel(86400))
        assertEquals("90 days", disappearingLabel(7776000))
    }
}
