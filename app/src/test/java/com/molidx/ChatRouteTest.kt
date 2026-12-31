package com.molidx

import com.molidx.data.ChatMessage
import com.molidx.data.ChatSession
import com.molidx.data.ModelProfile
import com.molidx.data.Settings
import com.molidx.shared.ApiProtocol
import com.molidx.shared.ChatClient
import com.molidx.shared.ChatContext
import com.molidx.shared.LlmClient
import com.molidx.shared.ProviderPresets
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ChatRouteTest {
    private val a = ModelProfile("a", "甲", "openai_compat", "OPENAI", "https://a.example/v1", "alpha", "")
    private val b = a.copy(id = "b", name = "乙", apiBase = "https://b.example/v1", model = "beta")
    private val s = Settings(modelProfiles = listOf(a, b), defaultProfileId = "a", thinkingMode = "low")
    private val chat = ChatSession(modelProfileId = "b", thinkingMode = "high")
    private val event = AppBus.Event.PetSend("你好", sessionId = chat.id)

    @Test fun queuedRequestKeepsItsSelectionAndNeverFallsAcrossAccounts() {
        assertEquals(ChatRoute(b, "high"), resolveChatRoute(s, chat, event))
        val queued = event.copy(modelProfileId = "a", thinkingMode = "off")
        assertEquals(ChatRoute(a, "off"), resolveChatRoute(s, chat, queued))
        assertNull(resolveChatRoute(s.copy(modelProfiles = listOf(b)), chat, queued))
        assertNull(resolveChatRoute(s.copy(modelProfiles = listOf(a)), chat, event))
        assertNull(resolveChatRoute(s, chat, event.copy(sessionId = "other")))
        assertEquals("low", resolveChatRoute(s, chat, event.copy(thinkingMode = "auto"))?.effort)
    }

    @Test fun noPresetCandidatesEvenWhenDiscoveryIsEmpty() {
        for (provider in ProviderPresets.all) {
            assertTrue(ProviderPresets.candidates(provider.id, listOf(" ", "")).isEmpty())
            assertEquals("", ProviderPresets.pickModel(provider.id, "old", emptyList()))
        }
        assertEquals("deepseek-chat", ProviderPresets.pickModel("deepseek", "deepseek-chat", listOf("deepseek-chat")))
    }

    @Test fun discoverAndSendWithASingleLocalProvider() = runBlocking {
        val server = ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"))
        val received = java.util.concurrent.LinkedBlockingQueue<JSONObject>()
        val worker = thread(isDaemon = true) {
            repeat(3) {
                server.accept().use { socket ->
                    socket.soTimeout = 3000
                    val input = socket.getInputStream().bufferedReader(Charsets.ISO_8859_1)
                    val path = input.readLine().split(" ")[1]
                    val size = generateSequence { input.readLine() }.takeWhile { it.isNotEmpty() }
                        .mapNotNull { if (it.startsWith("Content-Length:", true)) it.substringAfter(":").trim().toInt() else null }
                        .toList().firstOrNull() ?: 0
                    val body = when (path) {
                        "/deepseek/models" -> """{"data":[{"id":"server-only"},{"id":"server-only"}]}"""
                        "/deepseek/chat/completions" -> {
                            received.add(JSONObject(buildString { repeat(size) { append(input.read().toChar()) } }))
                            """{"choices":[{"message":{"content":"ok"}}]}"""
                        }
                        else -> """{"data":[]}"""
                    }
                    val headers = "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${body.length}\r\nConnection: close\r\n\r\n"
                    socket.getOutputStream().write((headers + body).toByteArray())
                }
            }
        }
        try {
            val base = "http://127.0.0.1:${server.localPort}/deepseek"
            val models = LlmClient.listModels(ApiProtocol.OPENAI, base, "local-fixture") as LlmClient.ModelsResult.Ok
            assertEquals(listOf("server-only"), models.models)
            val chosen = b.copy(apiBase = base, model = models.models.single())
            val route = requireNotNull(resolveChatRoute(s.copy(modelProfiles = listOf(a, chosen)), chat, event))
            val source = listOf(ChatMessage(role = "user", content = "old".repeat(11000)),
                ChatMessage(role = "assistant", content = "orphan-if-split")) +
                (1..15).flatMap { listOf(ChatMessage(role = "user", content = "user-$it"),
                    ChatMessage(role = "assistant", content = "reply-$it")) }
            val budget = ChatContext(source, "persona", 256, 16 * 1024)
            // The first turn fits the full provider window but not the default 50% cap.
            assertEquals(0, ChatContext(source, "persona", 256, 16 * 1024, true).usage("hello").omitted)
            assertEquals(8192, budget.usage("hello").limit)
            assertEquals(2, budget.usage("hello").omitted)
            val result = ChatClient.chat("local-fixture", route.profile.model, "persona", budget.request("hello"),
                apiBase = route.profile.apiBase, protocol = ApiProtocol.fromId(route.profile.apiProtocol),
                reasoningEffort = route.effort, onDelta = {})
            assertEquals(ChatClient.Result.Ok("ok"), result)
            val request = received.remove()
            val sent = request.getJSONArray("messages")
            assertEquals(32, sent.length()) // system, 15 complete rounds, draft
            assertEquals("persona", sent.getJSONObject(0).getString("content"))
            assertEquals("user-1", sent.getJSONObject(1).getString("content"))
            assertEquals("reply-15", sent.getJSONObject(30).getString("content"))
            assertEquals("hello", sent.getJSONObject(31).getString("content"))
            assertFalse(sent.toString().contains("orphan-if-split"))
            assertEquals("server-only", request.getString("model"))
            assertEquals("high", request.getString("reasoning_effort"))
            assertTrue(LlmClient.listModels(ApiProtocol.OPENAI, "$base/empty", "local-fixture") is LlmClient.ModelsResult.Err)
        } finally {
            server.close()
            worker.join(3000)
        }
    }
}
