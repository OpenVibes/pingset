package com.openvibes.pingset.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** Answers by path with a status and a body, on this computer only. */
private class TinyServer(private val answer: (String) -> Pair<Int, String>) : AutoCloseable {
    private val socket = ServerSocket(0, 10, InetAddress.getByName("127.0.0.1"))
    val url = "http://127.0.0.1:${socket.localPort}"
    val asked = CopyOnWriteArrayList<String>()

    init {
        thread(isDaemon = true) {
            while (true) {
                val s = try { socket.accept() } catch (_: Exception) { break }
                runCatching {
                    s.use {
                        val lines = it.getInputStream().bufferedReader()
                        val path = lines.readLine().split(" ")[1].substringBefore('?')
                        while (lines.readLine().isNotEmpty()) Unit
                        asked += path
                        val (code, body) = answer(path)
                        it.getOutputStream().write("HTTP/1.1 $code X\r\nContent-Length: ${body.length}\r\nConnection: close\r\n\r\n$body".toByteArray())
                    }
                }
            }
        }
    }

    override fun close() = socket.close()
}

class RefusalTest {
    @Test fun onlyRightsCodesAreRefusals() {
        assertTrue(isRefusedCode(4403))
        assertFalse(isSignedOutCode(4403))
        listOf(4401, 1000, 1006, -1).forEach { assertFalse(isRefusedCode(it)) }
        assertEquals(4401, rejectedUpgradeCode(401))
        assertEquals(4403, rejectedUpgradeCode(403))
        assertEquals(-1, rejectedUpgradeCode(502))
        assertEquals(-1, rejectedUpgradeCode(null))
    }

    private fun connectTo(code: Int): Pair<Boolean, Boolean> = TinyServer { code to "" }.use { server ->
        val scope = CoroutineScope(Dispatchers.Default)
        val told = CountDownLatch(1)
        var out = false
        var refused = false
        val ws = WsClient(newHttpClient(), scope)
        ws.onSignedOut = { out = true; told.countDown() }
        ws.onRefused = { refused = true; told.countDown() }
        ws.connect(server.url, "pss_test")
        assertTrue(told.await(10, TimeUnit.SECONDS))
        // "Stay connected" asks again at once whenever it sees the connection closed: that must not skip the wait.
        if (refused) repeat(20) { ws.connect(server.url, "pss_test") }
        Thread.sleep(200)
        assertEquals(1, server.asked.size)
        ws.disconnect()
        scope.cancel()
        out to refused
    }

    @Test fun websocket403KeepsTheSession() = assertEquals(false to true, connectTo(403))
    @Test fun websocket401SignsOut() = assertEquals(true to false, connectTo(401))

    @Test fun a403IsSaidInTheServersWordsAndAsksForTheRights() = runBlocking {
        var out = 0
        var forbidden = 0
        TinyServer { 403 to """{"detail":"You can write to somebody here once they wrote to you."}""" }.use { server ->
            val api = Api(server.url, newHttpClient(), { "pss_test" }, { out++ }, { forbidden++ })
            val e = runCatching { api.sendMessage("c", body = "hi") }.exceptionOrNull() as ApiException
            assertTrue(e.isForbidden)
            assertEquals("You can write to somebody here once they wrote to you.", e.message)
            assertEquals(1, server.asked.size)
        }
        assertEquals(0, out)
        assertEquals(1, forbidden)
    }

    @Test fun anUnclearAnswerAboutSsoBlocksNothing() = runBlocking {
        fun answer(path: String, state: Pair<Int, String>) = when {
            path.endsWith("/health") -> 200 to """{"status":"ok","app":"pingset"}"""
            path.endsWith("/auth/status") -> 200 to """{"has_users":true,"registration_open":true}"""
            else -> state
        }
        TinyServer { answer(it, 200 to "<html>") }.use { assertTrue(showsSso(probeServer(newHttpClient(), it.url))) }
        TinyServer { answer(it, 404 to """{"detail":"Not Found"}""") }.use { assertFalse(showsSso(probeServer(newHttpClient(), it.url))) }
        TinyServer { answer(it, 200 to """{"sso":{"name":"Latchwell"}}""") }.use { assertTrue(showsSso(probeServer(newHttpClient(), it.url))) }
    }
}
