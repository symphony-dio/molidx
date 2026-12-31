package com.molidx.shared

import com.molidx.ui.bi
import org.json.JSONObject

/** 解释结果：规范化卡片 + 质量提示 */
data class ExplainOutcome(
    val card: Card,
    val warnings: List<String>,
)

/** 查词客户端：仅发送术语文本与上下文，不透传文档/截图；支持多协议/多模型 */
object DeepSeekClient {
    sealed class Result {
        data class Ok(val outcome: ExplainOutcome) : Result()
        data class Err(val message: String) : Result()
    }

    suspend fun explain(
        apiKey: String,
        term: String,
        context: String?,
        sense: String?,
        model: String = Prompts.DEFAULT_MODEL,
        apiBase: String = Prompts.API_BASE,
        protocol: ApiProtocol = ApiProtocol.OPENAI,
        reasoningEffort: String? = null,
    ): Result {
        val r = LlmClient.complete(
            cfg = LlmClient.Cfg(protocol, apiBase, apiKey, model, reasoningEffort = reasoningEffort),
            systemPrompt = Prompts.SYSTEM_PROMPT,
            history = listOf(LlmClient.Msg("user", Prompts.buildUserMessage(term, context, sense))),
        )
        return when (r) {
            is LlmClient.Result.Err -> Result.Err(r.message)
            is LlmClient.Result.Ok -> {
                val json = extractJsonObject(r.text)
                    ?: return Result.Err(bi("模型未返回合法 JSON：${r.text.take(120)}", "The model returned invalid JSON."))
                val (card, warnings) = normalizeCard(
                    json, term, domain = null, source = CardSource(title = "Android 划词/截屏"),
                )
                Result.Ok(ExplainOutcome(card, warnings))
            }
        }
    }

    /** 容忍模型偶尔用 ```json ... ``` 包裹或前后带说明文字 */
    private fun extractJsonObject(content: String): JSONObject? {
        val cleaned = content.trim().removePrefix("```json").removePrefix("```").removeSuffix("```").trim()
        val start = cleaned.indexOf('{')
        val end = cleaned.lastIndexOf('}')
        if (start < 0 || end <= start) return null
        return try {
            JSONObject(cleaned.substring(start, end + 1))
        } catch (_: Exception) {
            null
        }
    }
}
