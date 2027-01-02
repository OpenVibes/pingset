package com.openvibes.pingset.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AccountsTest {
    private val all = listOf(Feature.CHAT, Feature.PEOPLE, Feature.GROUPS, Feature.AGENTS, Feature.SUMMARIES)
    private fun user(json: String) = PingsetJson.decodeFromString<UserEnvelope>("""{"user":$json}""").user
    private fun server(status: String, state: String = "{}") =
        ServerInfo("http://host:1", Health(app = "pingset"), PingsetJson.decodeFromString(status), PingsetJson.decodeFromString(state))

    @Test fun olderServersHideNothing() {
        val u = Fixtures.parse<AuthResponse>("login").user
        assertNull(u.features)
        assertTrue(u.isAdmin)
        assertTrue(all.all { u.may(it) })
        assertTrue(all.all { user("""{"id":"u","role":"member","status":"waiting"}""").may(it) })
        assertFalse(user("""{"id":"u","status":"waiting"}""").waits)
        assertTrue(all.all { (null as User?).may(it) })
    }

    @Test fun newcomersOnlyChat() {
        val u = user("""{"id":"u","role":"member","status":"available","admin":false,"features":["chat"],"sso":false,"has_password":true}""")
        assertEquals(listOf(Feature.CHAT), all.filter { u.may(it) })
        assertFalse(u.isAdmin)
        assertFalse(u.waits)
    }

    @Test fun adminsMayEverything() {
        val u = user("""{"id":"u","role":"admin","admin":true,"features":[]}""")
        assertTrue(all.all { u.may(it) })
        assertTrue(u.isAdmin)
        assertFalse(user("""{"id":"u","role":"admin","admin":false,"features":[],"status":"waiting"}""").isAdmin)
    }

    @Test fun waitingIsNotTheSameAsSwitchedOff() {
        val waiting = user("""{"id":"u","admin":false,"features":[],"status":"waiting"}""")
        val off = user("""{"id":"u","admin":false,"features":[],"status":"busy"}""")
        assertTrue(waiting.waits)
        assertFalse(off.waits)
        assertFalse(waiting.may(Feature.CHAT))
        assertFalse(off.may(Feature.CHAT))
        assertEquals("Waiting for an admin", noAccessText(waiting).first)
        assertEquals("Chats are switched off", noAccessText(off).first)
        // "waiting" is also something a person may write as their status line.
        assertFalse(user("""{"id":"u","features":["chat"],"status":"waiting"}""").waits)
    }

    @Test fun rightsSurviveThePhonesOwnCopy() {
        val u = user("""{"id":"u","admin":false,"features":["chat","groups"]}""")
        fun again(x: User) = PingsetJson.decodeFromString(User.serializer(), PingsetJson.encodeToString(User.serializer(), x))
        assertTrue(sameRights(u, again(u)))
        assertNull(again(User(id = "u")).features)
    }

    @Test fun onlyRightsCountAsAChange() {
        val u = User(id = "u", features = listOf("chat", "people"))
        assertTrue(sameRights(u, u.copy(about = "new", features = listOf("people", "chat"))))
        assertFalse(sameRights(u, u.copy(features = listOf("chat"))))
        assertFalse(sameRights(u, u.copy(admin = true)))
        assertFalse(sameRights(User(id = "u"), u))
    }

    @Test fun ssoButtonGoesOnlyOnceKnown() {
        val status = """{"has_users":true,"registration_open":true}"""
        assertTrue(showsSso(null))
        assertTrue(showsSso(server(status, """{"needs_owner":false,"sso":{"name":"Latchwell","start":"/api/v1/auth/sso/start"}}""")))
        assertFalse(showsSso(server(status, """{"needs_owner":false,"sso":null}""")))
        assertFalse(showsSso(server(status)))
    }

    @Test fun inviteOnlyWhenClosed() {
        assertFalse(needsInvite(null))
        assertFalse(needsInvite(server("""{"has_users":true,"registration_open":true,"invite_required":false}""")))
        assertTrue(needsInvite(server("""{"has_users":true,"registration_open":false,"invite_required":true}""")))
        assertFalse(needsInvite(server("""{"has_users":false,"registration_open":false}""")))
    }

    @Test fun whatIsMissingBeforeAsking() {
        assertNull(missingForSignIn(false, "", "maya@example.com", "short"))
        assertNotNull(missingForSignIn(false, "", "maya", "short"))
        assertNotNull(missingForSignIn(false, "", "maya@example.com", ""))
        assertNotNull(missingForSignIn(true, " ", "maya@example.com", "long enough password"))
        assertNotNull(missingForSignIn(true, "Maya", "maya@example.com", "123456789"))
        assertNull(missingForSignIn(true, "Maya", "maya@example.com", "1234567890"))
    }

    @Test fun accountPages() {
        assertEquals("http://host:1/app/#/settings/people", accountPage("http://host:1", true))
        assertEquals("http://host:1/app/#/settings/profile", accountPage("http://host:1", false))
    }
}
