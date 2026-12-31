package com.molidx.shared

import android.graphics.Bitmap
import android.util.Base64
import com.molidx.ui.bi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.ByteArrayOutputStream
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

/**
 * 多协议大模型客户端：OpenAI 兼容 / OpenAI Responses / Anthropic / Gemini。
 * 查词、桌宠对话、截图解题共享同一套请求层，按设置页里的服务商和协议自动适配。
 */
object LlmClient {
    sealed class Result {
        data class Ok(val text: String) : Result()
        data class Err(val message: String) : Result()
    }

    sealed class ModelsResult {
        data class Ok(
            val models: List<String>,
            /** 仅本次响应里明确给出输入或上下文上限的模型；值为 token 数。 */
            val limits: Map<String, Int> = emptyMap(),
        ) : ModelsResult()
        data class Err(val message: String) : ModelsResult()
    }

    data class Msg(val role: String, val content: String)

    data class Cfg(
        val protocol: ApiProtocol,
        val apiBase: String,
        val apiKey: String,
        val model: String,
        val temperature: Double = Prompts.TEMPERATURE,
        val timeoutMs: Int = Prompts.TIMEOUT_MS,
        /** 思考强度：null=不传；off/low/high/max 会按协议映射到对应接口参数 */
        val reasoningEffort: String? = null,
    )

    private fun isDeepSeek(base: String): Boolean = base.contains("deepseek", ignoreCase = true)

    /** 把思考强度写入 OpenAI Chat Completions 请求体（流式与非流式共用） */
    private fun applyOpenAIReasoning(cfg: Cfg, base: String, body: JSONObject) {
        val effort = cfg.reasoningEffort?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return
        if (isDeepSeek(base)) {
            if (effort == "off") {
                body.put("thinking", JSONObject().put("type", "disabled"))
            } else {
                body.put("thinking", JSONObject().put("type", "enabled"))
                body.put("reasoning_effort", effort)
            }
        }
        // 非 DeepSeek 的 OpenAI 兼容服务大多不认 reasoning_effort / thinking，交错会直接 400，这里只对 DeepSeek 发放。
    }

    fun normalizeKey(raw: String): String = raw.trim().filterNot { it.isWhitespace() }

    /** 不同服务商 Key 格式不同（sk-xxx、AIza... 等），只拦截明显混入中文/空格的错误粘贴 */
    fun keyError(raw: String): String? {
        val v = normalizeKey(raw)
        if (v.isEmpty()) return bi("请填写 API Key", "Enter your API key.")
        if (v.length < 8) return bi("API Key 太短，请检查是否复制完整", "API key too short. Check that you copied the entire key.")
        if (!Regex("^[A-Za-z0-9_.\\-]+$").matches(v)) {
            return bi(
                "API Key 格式不正确：只应包含英文字母、数字、-、_ 和 .",
                "Invalid API key format. Use only Latin letters, digits, hyphens, underscores and periods.",
            )
        }
        return null
    }

    suspend fun complete(
        cfg: Cfg,
        systemPrompt: String,
        history: List<Msg>,
        image: Bitmap? = null,
        onDelta: ((String) -> Unit)? = null,
    ): Result = withContext(Dispatchers.IO) {
        val keyErr = keyError(cfg.apiKey)
        if (keyErr != null) return@withContext Result.Err(keyErr)
        if (cfg.apiBase.isBlank()) return@withContext Result.Err(bi("请先填写 API Base", "Enter the API base URL first."))
        if (cfg.model.isBlank()) return@withContext Result.Err(bi(
            "请先在设置中获取模型列表并添加配置", "Fetch models and add a profile in Settings first.",
        ))
        val key = normalizeKey(cfg.apiKey)
        val base = cfg.apiBase.trim().trimEnd('/')
        try {
            when (cfg.protocol) {
                ApiProtocol.OPENAI -> if (onDelta != null) {
                    callOpenAIStream(cfg, key, base, systemPrompt, history, image, onDelta)
                } else {
                    callOpenAI(cfg, key, base, systemPrompt, history, image)
                }
                ApiProtocol.OPENAI_RESPONSES -> callResponses(cfg, key, base, systemPrompt, history, image)
                ApiProtocol.ANTHROPIC -> callAnthropic(cfg, key, base, systemPrompt, history, image)
                ApiProtocol.GEMINI -> callGemini(cfg, key, base, systemPrompt, history, image)
            }
        } catch (e: Exception) {
            Result.Err(friendlyError(e))
        }
    }

    private fun callOpenAI(
        cfg: Cfg, key: String, base: String, systemPrompt: String, history: List<Msg>, image: Bitmap?,
    ): Result {
        val url = if (base.endsWith("/chat/completions")) base else "$base/chat/completions"
        val img = image?.let { "data:image/jpeg;base64," + jpegBase64(it) }
        val messages = JSONArray()
        if (systemPrompt.isNotBlank()) {
            messages.put(JSONObject().put("role", "system").put("content", systemPrompt))
        }
        history.forEachIndexed { idx, m ->
            val isImageMsg = idx == history.lastIndex && m.role == "user" && img != null
            if (isImageMsg) {
                val content = JSONArray().apply {
                    put(JSONObject().put("type", "text").put("text", m.content))
                    put(JSONObject().put("type", "image_url").put("image_url", JSONObject().put("url", img)))
                }
                messages.put(JSONObject().put("role", "user").put("content", content))
            } else {
                messages.put(JSONObject().put("role", m.role).put("content", m.content))
            }
        }
        val body = JSONObject().apply {
            put("model", cfg.model)
            put("temperature", cfg.temperature)
            put("stream", false)
            put("messages", messages)
            applyOpenAIReasoning(cfg, base, this)
        }
        val (code, raw) = requestJson(url, "POST", mapOf("Authorization" to "Bearer $key"), body, cfg.timeoutMs)
        if (code !in 200..299) return httpError(code, raw)
        val j = JSONObject(raw)
        responseError(j)?.let { return it }
        val text = parseOpenAIText(j)
        return if (text.isBlank()) emptyResponse() else Result.Ok(text)
    }

    /**
     * OpenAI 兼容协议流式调用（SSE）：边收边把已生成的全文回调给界面，首字等待时间大幅缩短。
     * 服务端若忽略 stream=true 直接返回 JSON，也能正确解析。
     */
    private fun callOpenAIStream(
        cfg: Cfg, key: String, base: String, systemPrompt: String, history: List<Msg>,
        image: Bitmap?, onDelta: (String) -> Unit,
    ): Result {
        val url = if (base.endsWith("/chat/completions")) base else "$base/chat/completions"
        val img = image?.let { "data:image/jpeg;base64," + jpegBase64(it) }
        val messages = JSONArray()
        if (systemPrompt.isNotBlank()) {
            messages.put(JSONObject().put("role", "system").put("content", systemPrompt))
        }
        history.forEachIndexed { idx, m ->
            val isImageMsg = idx == history.lastIndex && m.role == "user" && img != null
            if (isImageMsg) {
                val content = JSONArray().apply {
                    put(JSONObject().put("type", "text").put("text", m.content))
                    put(JSONObject().put("type", "image_url").put("image_url", JSONObject().put("url", img)))
                }
                messages.put(JSONObject().put("role", "user").put("content", content))
            } else {
                messages.put(JSONObject().put("role", m.role).put("content", m.content))
            }
        }
        val body = JSONObject().apply {
            put("model", cfg.model)
            put("temperature", cfg.temperature)
            put("stream", true)
            put("messages", messages)
            applyOpenAIReasoning(cfg, base, this)
        }
        val partial = StringBuilder()
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            instanceFollowRedirects = false
            requestMethod = "POST"
            connectTimeout = cfg.timeoutMs
            readTimeout = cfg.timeoutMs
            setRequestProperty("Authorization", "Bearer $key")
            setRequestProperty("Accept", "text/event-stream")
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
            doOutput = true
        }
        try {
            conn.outputStream.use { it.write(body.toString().toByteArray(StandardCharsets.UTF_8)) }
            val code = conn.responseCode
            if (code !in 200..299) {
                val raw = conn.errorStream?.use { s ->
                    BufferedReader(InputStreamReader(s, StandardCharsets.UTF_8)).use { it.readText() }
                } ?: ""
                return httpError(code, raw)
            }
            val contentType = conn.contentType ?: ""
            if (!contentType.contains("event-stream", ignoreCase = true)) {
                val raw = conn.inputStream.use { s ->
                    BufferedReader(InputStreamReader(s, StandardCharsets.UTF_8)).use { it.readText() }
                }
                val j = JSONObject(raw)
                responseError(j)?.let { return it }
                val text = parseOpenAIText(j)
                if (text.isBlank()) return emptyResponse()
                runCatching { onDelta(text) }
                return Result.Ok(text)
            }
            BufferedReader(InputStreamReader(conn.inputStream, StandardCharsets.UTF_8)).use { reader ->
                var lastEmit = 0L
                while (true) {
                    val line = reader.readLine() ?: break
                    if (!line.startsWith("data:")) continue
                    val data = line.removePrefix("data:").trim()
                    if (data == "[DONE]") break
                    val j = runCatching { JSONObject(data) }.getOrNull() ?: continue
                    responseError(j)?.let { return it }
                    val delta = j.optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("delta")
                    val content = delta?.opt("content")
                    when (content) {
                        is String -> partial.append(content)
                        is JSONArray -> for (i in 0 until content.length()) {
                            partial.append(content.optJSONObject(i)?.optString("text").orEmpty())
                        }
                    }
                    val now = System.currentTimeMillis()
                    if (partial.isNotEmpty() && now - lastEmit > 40L) {
                        lastEmit = now
                        val snapshot = partial.toString()
                        runCatching { onDelta(snapshot) }
                    }
                }
            }
            val text = partial.toString().trim()
            if (text.isBlank()) return emptyResponse()
            runCatching { onDelta(text) }
            return Result.Ok(text)
        } catch (e: Exception) {
            // 连接中途断开但已经收到部分内容：保留已生成的部分，避免整段白等
            val snapshot = partial.toString().trim()
            if (snapshot.isNotBlank()) {
                runCatching { onDelta(snapshot) }
                return Result.Ok(snapshot)
            }
            throw e
        } finally {
            conn.disconnect()
        }
    }

    private fun parseOpenAIText(j: JSONObject): String {
        val content = j.optJSONArray("choices")?.optJSONObject(0)
            ?.optJSONObject("message")?.opt("content")
        val text = when (content) {
            is String -> content
            is JSONArray -> buildString {
                for (i in 0 until content.length()) {
                    val part = content.optJSONObject(i) ?: continue
                    append(part.optString("text"))
                }
            }
            else -> ""
        }
        return text.trim()
    }

    private fun callResponses(
        cfg: Cfg, key: String, base: String, systemPrompt: String, history: List<Msg>, image: Bitmap?,
    ): Result {
        val url = when {
            base.endsWith("/responses") -> base
            base.endsWith("/v1") -> "$base/responses"
            else -> "$base/v1/responses"
        }
        val img = image?.let { "data:image/jpeg;base64," + jpegBase64(it) }
        val input = JSONArray()
        history.forEachIndexed { idx, m ->
            val parts = JSONArray()
            parts.put(JSONObject().put("type", "input_text").put("text", m.content))
            if (idx == history.lastIndex && m.role == "user" && img != null) {
                parts.put(JSONObject().put("type", "input_image").put("image_url", img))
            }
            input.put(
                JSONObject().put("role", if (m.role == "assistant") "assistant" else "user")
                    .put("content", parts),
            )
        }
        val body = JSONObject().apply {
            put("model", cfg.model)
            if (systemPrompt.isNotBlank()) put("instructions", systemPrompt)
            put("input", input)
            put("stream", false)
            if (isDeepSeek(base)) cfg.reasoningEffort?.let { effort ->
                val e = when {
                    effort == "off" -> "none"
                    effort == "max" -> "max"
                    else -> effort
                }
                put("reasoning", JSONObject().put("effort", e))
            }
        }
        val (code, raw) = requestJson(url, "POST", mapOf("Authorization" to "Bearer $key"), body, cfg.timeoutMs)
        if (code !in 200..299) return httpError(code, raw)
        val j = JSONObject(raw)
        responseError(j)?.let { return it }
        val direct = j.optString("output_text", "")
        val text = direct.takeIf { it.isNotBlank() } ?: buildString {
            val out = j.optJSONArray("output")
            if (out != null) {
                for (i in 0 until out.length()) {
                    val item = out.optJSONObject(i) ?: continue
                    if (item.optString("type") != "message") continue
                    val content = item.optJSONArray("content") ?: continue
                    for (k in 0 until content.length()) {
                        val c = content.optJSONObject(k) ?: continue
                        if (c.optString("type") == "output_text" || c.optString("type") == "text") {
                            append(c.optString("text"))
                        }
                    }
                }
            }
        }
        return if (text.isBlank()) emptyResponse() else Result.Ok(text.trim())
    }

    private fun callAnthropic(
        cfg: Cfg, key: String, base: String, systemPrompt: String, history: List<Msg>, image: Bitmap?,
    ): Result {
        val url = when {
            base.endsWith("/messages") -> base
            base.endsWith("/v1") -> "$base/messages"
            else -> "$base/v1/messages"
        }
        val img = image?.let { jpegBase64(it) }
        val contents = mutableListOf<Pair<String, JSONArray>>()
        history.forEachIndexed { idx, m ->
            val role = if (m.role == "assistant") "assistant" else "user"
            val blocks = JSONArray().apply {
                put(JSONObject().put("type", "text").put("text", m.content))
                if (idx == history.lastIndex && role == "user" && img != null) {
                    put(
                        JSONObject().put("type", "image").put(
                            "source",
                            JSONObject().put("type", "base64").put("media_type", "image/jpeg").put("data", img),
                        ),
                    )
                }
            }
            val last = contents.lastOrNull()
            if (last != null && last.first == role) {
                for (i in 0 until blocks.length()) last.second.put(blocks.get(i))
            } else {
                contents.add(role to blocks)
            }
        }
        val messages = JSONArray()
        contents.forEach { (role, blocks) ->
            messages.put(JSONObject().put("role", role).put("content", blocks))
        }
        val body = JSONObject().apply {
            put("model", cfg.model)
            put("max_tokens", 2048)
            put("temperature", cfg.temperature)
            if (systemPrompt.isNotBlank()) put("system", systemPrompt)
            put("messages", messages)
            cfg.reasoningEffort?.let { effort ->
                if (isDeepSeek(base)) {
                    if (effort == "off") {
                        put("thinking", JSONObject().put("type", "disabled"))
                    } else {
                        put("thinking", JSONObject().put("type", "enabled"))
                        put("output_config", JSONObject().put("effort", effort))
                    }
                }
            }
        }
        val headers = mapOf(
            "x-api-key" to key,
            "anthropic-version" to "2023-06-01",
        )
        val (code, raw) = requestJson(url, "POST", headers, body, cfg.timeoutMs)
        if (code !in 200..299) return httpError(code, raw)
        val j = JSONObject(raw)
        responseError(j)?.let { return it }
        val content = j.optJSONArray("content")
        val text = buildString {
            if (content != null) {
                for (i in 0 until content.length()) {
                    val block = content.optJSONObject(i) ?: continue
                    if (block.optString("type") == "text") append(block.optString("text"))
                }
            }
        }
        return if (text.isBlank()) emptyResponse() else Result.Ok(text.trim())
    }

    private fun callGemini(
        cfg: Cfg, key: String, base: String, systemPrompt: String, history: List<Msg>, image: Bitmap?,
    ): Result {
        val root = geminiRoot(base)
        val model = cfg.model.trim().removePrefix("models/")
        val url = "$root/models/$model:generateContent?key=" + URLEncoder.encode(key, "UTF-8")
        val contents = JSONArray()
        history.forEach { m ->
            val parts = JSONArray().put(JSONObject().put("text", m.content))
            contents.put(
                JSONObject().put("role", if (m.role == "assistant") "model" else "user").put("parts", parts),
            )
        }
        if (image != null && contents.length() > 0) {
            val last = contents.optJSONObject(contents.length() - 1)
            last?.optJSONArray("parts")?.put(
                JSONObject().put(
                    "inline_data",
                    JSONObject().put("mime_type", "image/jpeg").put("data", jpegBase64(image)),
                ),
            )
        }
        val body = JSONObject().apply {
            if (systemPrompt.isNotBlank()) {
                put(
                    "system_instruction",
                    JSONObject().put("parts", JSONArray().put(JSONObject().put("text", systemPrompt))),
                )
            }
            put("contents", contents)
            val gen = JSONObject().put("temperature", cfg.temperature)
            if (isDeepSeek(base)) cfg.reasoningEffort?.let { effort ->
                val budget = when (effort) {
                    "off" -> 0
                    "low" -> 512
                    "high" -> 4096
                    else -> 8192
                }
                gen.put("thinkingConfig", JSONObject().put("thinkingBudget", budget))
            }
            put("generationConfig", gen)
        }
        val (code, raw) = requestJson(url, "POST", emptyMap(), body, cfg.timeoutMs)
        if (code !in 200..299) return httpError(code, raw)
        val j = JSONObject(raw)
        responseError(j)?.let { return it }
        val parts = j.optJSONArray("candidates")?.optJSONObject(0)
            ?.optJSONObject("content")?.optJSONArray("parts")
        val text = buildString {
            if (parts != null) {
                for (i in 0 until parts.length()) {
                    val p = parts.optJSONObject(i) ?: continue
                    if (!p.optBoolean("thought", false)) append(p.optString("text"))
                }
            }
        }
        if (text.isBlank()) {
            val block = j.optJSONObject("promptFeedback")?.optString("blockReason")
            return if (!block.isNullOrBlank()) {
                Result.Err(bi("请求被模型安全策略拦截", "The model’s safety policy blocked this request."))
            } else emptyResponse()
        }
        return Result.Ok(text.trim())
    }

    suspend fun listModels(protocol: ApiProtocol, apiBase: String, apiKey: String): ModelsResult =
        withContext(Dispatchers.IO) {
            val keyErr = keyError(apiKey)
            if (keyErr != null) return@withContext ModelsResult.Err(keyErr)
            val key = normalizeKey(apiKey)
            val base = apiBase.trim().trimEnd('/')
            if (base.isBlank()) return@withContext ModelsResult.Err(bi("请先填写 API Base", "Enter the API base URL first."))
            try {
                val headers = mutableMapOf<String, String>()
                val url = when (protocol) {
                    ApiProtocol.OPENAI, ApiProtocol.OPENAI_RESPONSES -> {
                        headers["Authorization"] = "Bearer $key"
                        base.removeSuffix("/chat/completions").removeSuffix("/responses") + "/models"
                    }
                    ApiProtocol.ANTHROPIC -> {
                        headers["x-api-key"] = key
                        headers["anthropic-version"] = "2023-06-01"
                        val root = base.removeSuffix("/messages")
                        if (root.endsWith("/v1")) "$root/models" else "$root/v1/models"
                    }
                    ApiProtocol.GEMINI -> {
                        geminiRoot(base) + "/models?key=" + URLEncoder.encode(key, "UTF-8")
                    }
                }
                val (code, raw) = requestJson(url, "GET", headers, null, 20_000)
                if (code !in 200..299) return@withContext ModelsResult.Err(httpErrorText(code, raw))
                val j = JSONObject(raw)
                responseError(j)?.let { return@withContext ModelsResult.Err(it.message) }
                val result = parseModels(protocol, j)
                if (result.models.isEmpty()) ModelsResult.Err(bi(
                    "未获取到模型，请核对服务商、协议和地址后重试",
                    "No models found. Check the provider, protocol and URL, then try again.",
                )) else result
            } catch (e: Exception) {
                ModelsResult.Err(friendlyError(e))
            }
        }

    // 只读该模型的明确上限；max_tokens、max_output_tokens 等是输出预算，不能用于推断。
    private val limitFields = listOf(
        "context_length", "context_window", "max_context_length", "max_context_tokens",
        "max_input_tokens", "input_token_limit", "inputTokenLimit", "max_model_len",
        "contextLength", "contextWindow", "maxContextTokens", "maxInputTokens",
    )

    private fun modelLimit(item: JSONObject): Int? = limitFields.mapNotNull { field ->
        // optInt 会截断小数并可能使溢出值回绕。只接受十进制正整数和同格式字符串。
        val raw = item.opt(field) ?: return@mapNotNull null
        if (raw !is Number && raw !is String) return@mapNotNull null
        raw.toString().trim().takeIf { it.all { c -> c in '0'..'9' } }?.toIntOrNull()?.takeIf { it > 0 }
    }.minOrNull()

    internal fun parseModels(protocol: ApiProtocol, root: JSONObject): ModelsResult.Ok {
        val gemini = protocol == ApiProtocol.GEMINI
        val items = root.optJSONArray(if (gemini) "models" else "data") ?: return ModelsResult.Ok(emptyList())
        val names = mutableSetOf<String>()
        val limits = mutableMapOf<String, Int>()
        for (i in 0 until items.length()) {
            val item = items.optJSONObject(i) ?: continue
            val id = if (gemini) {
                val methods = item.optJSONArray("supportedGenerationMethods")
                if (methods != null && (0 until methods.length()).none { methods.optString(it) == "generateContent" }) continue
                (item.opt("name") as? String)?.trim()?.removePrefix("models/")?.trim()
            } else (item.opt("id") as? String)?.trim()
            if (id.isNullOrBlank()) continue
            names += id
            // OpenRouter 的 top_provider 可能额外限制输入；同一 ID 重复出现时也取更小的明确值。
            listOfNotNull(modelLimit(item), item.optJSONObject("top_provider")?.let(::modelLimit))
                .minOrNull()?.let { limit -> limits[id] = minOf(limit, limits[id] ?: limit) }
        }
        return ModelsResult.Ok(names.sorted(), limits)
    }

    private fun geminiRoot(base: String): String {
        val b = base.trimEnd('/')
        return when {
            b.endsWith("/v1beta") -> b
            b.endsWith("/v1") -> b.removeSuffix("/v1") + "/v1beta"
            else -> "$b/v1beta"
        }
    }

    private fun requestJson(
        url: String, method: String, headers: Map<String, String>, body: JSONObject?, timeoutMs: Int,
    ): Pair<Int, String> {
        var lastError: Exception? = null
        // 断连自动重试一次：移动网络偶发 reset/超时很常见，避免直接报错让用户重发
        repeat(2) { attempt ->
            val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                requestMethod = method
                connectTimeout = timeoutMs
                readTimeout = timeoutMs
                headers.forEach { (k, v) -> setRequestProperty(k, v) }
                if (body != null) {
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json; charset=utf-8")
                }
            }
            try {
                if (body != null) {
                    conn.outputStream.use { it.write(body.toString().toByteArray(StandardCharsets.UTF_8)) }
                }
                val code = conn.responseCode
                val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                val raw = stream?.use { s ->
                    BufferedReader(InputStreamReader(s, StandardCharsets.UTF_8)).use { it.readText() }
                } ?: ""
                return code to raw
            } catch (e: Exception) {
                lastError = e
                if (attempt == 0) runCatching { Thread.sleep(350) }
            } finally {
                conn.disconnect()
            }
        }
        throw lastError ?: IllegalStateException(bi("请求失败", "Request failed."))
    }

    private fun jpegBase64(bitmap: Bitmap): String {
        val maxSide = 1152
        val scale = minOf(1f, maxSide.toFloat() / maxOf(bitmap.width, bitmap.height))
        val scaled = if (scale < 1f) {
            Bitmap.createScaledBitmap(
                bitmap,
                maxOf(1, (bitmap.width * scale).toInt()),
                maxOf(1, (bitmap.height * scale).toInt()),
                true,
            )
        } else bitmap
        val bos = ByteArrayOutputStream()
        scaled.compress(Bitmap.CompressFormat.JPEG, 78, bos)
        if (scaled !== bitmap) scaled.recycle()
        return Base64.encodeToString(bos.toByteArray(), Base64.NO_WRAP)
    }

    private fun emptyResponse() = Result.Err(bi(
        "模型没有返回内容，请重试或换一个模型", "The model returned no text. Try again or choose another model.",
    ))

    // 异常可能含完整请求 URL（Gemini 的 key 在查询参数中），不能直接显示。
    private fun friendlyError(e: Exception): String {
        val msg = e.message.orEmpty()
        return when {
            msg.contains("header value", true) || msg.contains("Unexpected char", true) -> bi(
                "API Key 无效或格式不正确，请到「设置」重新粘贴完整 Key",
                "Invalid API key. Paste the full key again in Settings.",
            )
            e is java.net.SocketTimeoutException -> bi("请求超时，请重试", "Request timed out. Please try again.")
            e is java.net.MalformedURLException -> bi("请检查 API Base 地址", "Check the API base URL.")
            e is java.io.IOException -> bi(
                "网络连接失败，请检查网络或 API Base", "Connection failed. Check your network and API base URL.",
            )
            e is org.json.JSONException -> bi(
                "无法解析服务商响应，请检查接口协议和地址",
                "Could not read the provider’s response. Check the API protocol and URL.",
            )
            else -> bi("请求失败，请重试", "Request failed. Please try again.")
        }
    }

    // 也有兼容端在 HTTP 200 的 JSON 或流式数据中返回错误。
    private fun responseError(j: JSONObject): Result.Err? {
        val error = j.opt("error")
        return if (error is JSONObject || (error is String && error.isNotBlank()) ||
            error == true || j.optString("type") == "error"
        ) httpError(200, j.toString()) else null
    }

    private fun contextExceeded(raw: String): Boolean {
        val msg = raw.lowercase().replace('_', ' ').replace('-', ' ')
        return "maximum context length" in msg || "maximum context window" in msg ||
            "context length error" in msg || "context window is full" in msg || "context too long" in msg ||
            "prompt is too long" in msg || "prompt too long" in msg || "input too long" in msg ||
            "input is too long" in msg || "too many input tokens" in msg ||
            ("exceed" in msg && ("context" in msg || "input token" in msg || "input length" in msg)) ||
            ("上下文" in msg && ("超" in msg || "过长" in msg)) || "输入过长" in msg || "提示词过长" in msg
    }

    // 服务商可能回显密钥或用户输入；仅按错误类型生成提示，不拼接原始响应。
    internal fun httpErrorText(code: Int, raw: String, text: (String, String) -> String = ::bi): String = when {
        code in 300..399 -> text(
            "接口重定向，请直接填写服务商的最终 API 地址",
            "The API redirected the request. Enter the provider’s final API URL.",
        )
        code == 401 || code == 403 -> text(
            "接口拒绝访问（$code），请检查 API Key 和模型权限",
            "Access denied ($code). Check your API key and model permissions.",
        )
        code == 429 -> text(
            "请求受限（429），请稍后重试或检查额度", "Request limit reached (429). Try later or check your quota.",
        )
        contextExceeded(raw) -> text(
            "已超出模型的上下文上限，请缩短输入或新建会话后重试。",
            "Model context limit exceeded. Shorten your message or start a new chat and try again.",
        )
        code == 413 -> text(
            "请求过大，请缩短输入或减小图片后重试", "Request too large. Shorten the text or send a smaller image.",
        )
        code in 500..599 -> text(
            "服务商暂时不可用（$code），请稍后重试", "Provider unavailable ($code). Try again later.",
        )
        code in 200..299 -> text(
            "服务商返回错误，请检查模型和请求设置", "Provider error. Check the model and request settings.",
        )
        else -> text(
            "接口返回 $code，请检查地址、协议和模型设置", "API error $code. Check the URL, protocol and model settings.",
        )
    }

    private fun httpError(code: Int, raw: String): Result.Err = Result.Err(httpErrorText(code, raw))
}
