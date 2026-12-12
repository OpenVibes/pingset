package com.openvibes.pingset.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class UrlTest {
    @Test fun addsHttpWhenSchemeMissing() {
        assertEquals("http://100.64.0.1:8850", normalizeServerUrl("100.64.0.1:8850"))
        assertEquals("http://pingset.local", normalizeServerUrl("pingset.local"))
    }

    @Test fun keepsHttps() {
        assertEquals("https://chat.example.com", normalizeServerUrl("https://chat.example.com"))
        assertEquals("https://chat.example.com", normalizeServerUrl("HTTPS://chat.example.com"))
    }

    @Test fun stripsTrailingSlashesAndPastedPaths() {
        assertEquals("http://100.64.0.1:8850", normalizeServerUrl("http://100.64.0.1:8850/"))
        assertEquals("http://100.64.0.1:8850", normalizeServerUrl("  http://100.64.0.1:8850///  "))
        assertEquals("http://100.64.0.1:8850", normalizeServerUrl("http://100.64.0.1:8850/app/"))
        assertEquals("http://100.64.0.1:8850", normalizeServerUrl("http://100.64.0.1:8850/api/v1"))
        assertEquals("http://100.64.0.1:8850", normalizeServerUrl("100.64.0.1:8850/app/?x=1#top"))
    }

    @Test fun keepsASubPathProxy() {
        assertEquals("https://example.com/pingset", normalizeServerUrl("https://example.com/pingset/"))
    }

    @Test fun acceptsIpv6() {
        assertEquals("http://[fd7a::1]:8850", normalizeServerUrl("[fd7a::1]:8850"))
    }

    @Test fun rejectsNonsense() {
        assertNull(normalizeServerUrl(""))
        assertNull(normalizeServerUrl("   "))
        assertNull(normalizeServerUrl("ftp://example.com"))
        assertNull(normalizeServerUrl("two words"))
        assertNull(normalizeServerUrl("http://"))
        assertNull(normalizeServerUrl("host:99999"))
        assertNull(normalizeServerUrl("host:abc"))
    }

    @Test fun buildsWebSocketUrl() {
        assertEquals("ws://100.64.0.1:8850/api/v1/ws?token=pss_abc", wsUrl("http://100.64.0.1:8850", "pss_abc"))
        assertEquals("wss://chat.example.com/api/v1/ws?token=pss_a%2Bb", wsUrl("https://chat.example.com", "pss_a+b"))
    }

    @Test fun resolvesRelativeMediaUrls() {
        assertEquals("http://h:1/api/v1/media/x?exp=1", resolveUrl("http://h:1", "/api/v1/media/x?exp=1"))
        assertEquals("http://h:1/api/v1/media/x", resolveUrl("http://h:1/", "api/v1/media/x"))
        assertEquals("https://cdn.example.com/a.png", resolveUrl("http://h:1", "https://cdn.example.com/a.png"))
        assertNull(resolveUrl("http://h:1", null))
        assertNull(resolveUrl("http://h:1", ""))
    }
}
