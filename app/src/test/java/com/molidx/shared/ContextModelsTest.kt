package com.molidx.shared

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ContextModelsTest {
    @Test fun compatibleFieldsAreExactAndPerIdAndPerResponse() {
        val data = JSONObject("""{"data":[
            {"id":"z","context_length":128001},
            {"id":"a","context_window":" 4096 "},
            {"id":"n","max_context_tokens":2000001},
            {"id":"Z","max_input_tokens":7000},
            {"id":"r","top_provider":{"context_length":32768,"max_completion_tokens":2048}},
            {"id":" a ","context_length":9000},
            {"id":"r2","context_length":120000,"top_provider":{"context_length":90000}},
            {"id":"a"},{"id":" "},{"id":2,"context_length":42},null
        ]}""")
        for (protocol in listOf(ApiProtocol.OPENAI, ApiProtocol.OPENAI_RESPONSES)) {
            val result = LlmClient.parseModels(protocol, data)
            assertEquals(listOf("Z", "a", "n", "r", "r2", "z"), result.models)
            assertEquals(mapOf(
                "Z" to 7000, "a" to 4096, "n" to 2_000_001, "r" to 32768, "r2" to 90000, "z" to 128001,
            ), result.limits)
            val other = LlmClient.parseModels(protocol, JSONObject("""{"data":[{"id":"a"}]}"""))
            assertEquals(LlmClient.ModelsResult.Ok(listOf("a")), other)
        }
    }

    @Test fun geminiAndAnthropicKeepOnlyExplicitInputLimits() {
        val gemini = LlmClient.parseModels(ApiProtocol.GEMINI, JSONObject("""{"models":[
            {"name":"models/chat","inputTokenLimit":1048576,"outputTokenLimit":1000,
             "supportedGenerationMethods":["generateContent"]},
            {"name":"models/embed","inputTokenLimit":64,"supportedGenerationMethods":["embedContent"]},
            {"name":"models/chat2","outputTokenLimit":6000}
        ]}"""))
        assertEquals(listOf("chat", "chat2"), gemini.models)
        assertEquals(mapOf("chat" to 1_048_576), gemini.limits)
        val anthropic = LlmClient.parseModels(ApiProtocol.ANTHROPIC, JSONObject("""{"data":[
            {"id":"a","max_input_tokens":200000,"max_tokens":4096},
            {"id":"b","max_output_tokens":10000,"capabilities":{"context_1m":{"supported":true}}}
        ]}"""))
        assertEquals(mapOf("a" to 200000), anthropic.limits)
    }

    @Test fun ignoresOutputBudgetsModelNamesAndInvalidOrOverflowingLimits() {
        val data = JSONObject("""{"context_length":999,"data":[
            {"id":"big-1M","max_tokens":16000,"max_output_tokens":20000,"max_completion_tokens":1234,
             "top_provider":{"max_completion_tokens":2048}},
            {"id":"invalid","context_length":0,"max_input_tokens":-2,"context_window":"64K",
             "max_context_tokens":123.4,"max_context_length":4294967297,"inputTokenLimit":true},
            {"id":"none","context_length":null,"context_window":"1e6","max_input_tokens":"+500"}
        ]}""")
        val result = LlmClient.parseModels(ApiProtocol.OPENAI, data)
        assertEquals(listOf("big-1M", "invalid", "none"), result.models)
        assertTrue(result.limits.isEmpty())
    }

    @Test fun localizedErrorsGuideWithoutEchoingCredentials() {
        val secret = "sk-private-fixture"
        for (reason in listOf(
            "context_length_exceeded", "This model’s maximum context length is 4096 tokens",
            "prompt is too long", "The input token count exceeds the maximum number of tokens allowed",
            "上下文长度超限",
        )) {
            val raw = """{"error":{"message":"$reason","detail":"?key=$secret"}}"""
            val zh = LlmClient.httpErrorText(400, raw) { chinese, _ -> chinese }
            val en = LlmClient.httpErrorText(200, raw) { _, english -> english }
            assertTrue(zh.contains("缩短") && zh.contains("新建会话"))
            assertTrue(en.contains("Shorten") && en.contains("new chat"))
            assertFalse(secret in zh || secret in en)
        }
        for (status in listOf(302, 400, 401, 403, 413, 429, 500)) {
            val text = LlmClient.httpErrorText(status, "Authorization: Bearer $secret") { _, english -> english }
            assertFalse(secret in text || "new chat" in text)
        }
    }
}
