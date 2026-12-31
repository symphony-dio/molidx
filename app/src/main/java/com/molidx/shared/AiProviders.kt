package com.molidx.shared

/** API 协议：请求/响应格式适配（参考 AstrBot 的多协议 provider 方案） */
enum class ApiProtocol(val label: String) {
    OPENAI("OpenAI 兼容"),
    OPENAI_RESPONSES("OpenAI Responses"),
    ANTHROPIC("Anthropic 兼容"),
    GEMINI("Gemini 兼容");

    companion object {
        fun fromId(id: String?): ApiProtocol = entries.firstOrNull { it.name == id } ?: OPENAI
    }
}

data class ProviderPreset(
    val id: String,
    val name: String,
    val protocol: ApiProtocol,
    val apiBase: String,
    val suggestedModels: List<String>,
    val keyHint: String,
)

object ProviderPresets {
    val all = listOf(
        ProviderPreset(
            "deepseek", "DeepSeek", ApiProtocol.OPENAI, "https://api.deepseek.com",
            listOf("deepseek-flash", "deepseek-v4-pro"), "sk-...",
        ),
        ProviderPreset(
            "openai_compat", "OpenAI Compatible（自定义兼容端点）", ApiProtocol.OPENAI,
            "https://api.openai.com/v1", listOf("gpt-4o-mini", "gpt-4o"), "sk-...",
        ),
        ProviderPreset(
            "openai_responses", "OpenAI Responses", ApiProtocol.OPENAI_RESPONSES,
            "https://api.openai.com/v1", listOf("gpt-4o-mini", "gpt-4o", "gpt-5-mini"), "sk-...",
        ),
        ProviderPreset(
            "anthropic", "Anthropic Compatible", ApiProtocol.ANTHROPIC,
            "https://api.anthropic.com", listOf("claude-sonnet-4-5", "claude-haiku-4-5"), "sk-ant-...",
        ),
        ProviderPreset(
            "gemini", "Gemini Compatible", ApiProtocol.GEMINI,
            "https://generativelanguage.googleapis.com", listOf("gemini-2.5-flash", "gemini-2.5-pro"), "AIza...",
        ),
        ProviderPreset(
            "kimi", "Kimi / Moonshot", ApiProtocol.OPENAI,
            "https://api.moonshot.cn/v1", listOf("kimi-k2-turbo-preview", "moonshot-v1-8k"), "sk-...",
        ),
        ProviderPreset(
            "zhipu", "智谱 GLM", ApiProtocol.OPENAI,
            "https://open.bigmodel.cn/api/paas/v4", listOf("glm-4-flash", "glm-4-plus"), "sk-...",
        ),
        ProviderPreset(
            "minimax", "MiniMax", ApiProtocol.OPENAI,
            "https://api.minimax.chat/v1", listOf("MiniMax-Text-01", "abab6.5s-chat"), "sk-...",
        ),
        ProviderPreset(
            "openrouter", "OpenRouter", ApiProtocol.OPENAI,
            "https://openrouter.ai/api/v1", listOf("deepseek/deepseek-chat", "openai/gpt-4o-mini"), "sk-or-...",
        ),
    )

    fun find(id: String?): ProviderPreset = all.firstOrNull { it.id == id } ?: all.first()

    /** 旧版本曾写入、但 DeepSeek 官方接口已不接受的模型名 */
    private val legacyDeepSeekModels = setOf(
        "deepseek-chat", "deepseek-reasoner", "deepseek-vl2",
        "deepseek-v4.1-flash", "deepseek-v4.0-pro",
    )

    /** 精确迁移已知失效模型名，不打断通用服务商的自定义模型 ID */
    fun normalizeModel(providerId: String, model: String): String {
        val m = model.trim()
        if (providerId == "deepseek" && m in legacyDeepSeekModels) return "deepseek-flash"
        return m
    }

    /** Presets describe endpoints only; never offer guesses when discovery fails. */
    @Suppress("UNUSED_PARAMETER")
    fun candidates(providerId: String, fetched: List<String>): List<String> {
        return fetched.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
    }

    /** 从服务商实际返回的模型列表中配对出一个可用模型（当前有效则保留） */
    fun pickModel(providerId: String, model: String, fetched: List<String>): String {
        val list = candidates(providerId, fetched)
        if (model.trim() in list) return model.trim()
        val m = normalizeModel(providerId, model)
        if (m in list) return m
        return list.firstOrNull().orEmpty()
    }
}
