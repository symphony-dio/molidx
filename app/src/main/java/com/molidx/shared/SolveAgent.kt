package com.molidx.shared

import com.molidx.ui.bi
import android.graphics.Bitmap

/**
 * 解题 Agent：不再是一次裸 API 调用，而是「看图/OCR → 流式作答 → 输出校验 → 必要时格式修复」。
 * 1) 优先用视觉模型直接看图 + 流式回传，首字更早出现；
 * 2) 视觉模型不可用且 OCR 有文字时，自动退化为纯文本解题；
 * 3) 校验【答案】/【解析】结构、LaTeX 定界符与环境配对、Markdown 围栏/加粗/ASCII 字符画；
 *    不合格时调用一次修复模型，修不好则做本地兜底清洗，保证界面能正常渲染。
 */
object SolveAgent {
    sealed class Result {
        data class Ok(val text: String, val repaired: Boolean = false) : Result()
        data class Err(val message: String) : Result()
    }

    suspend fun solve(
        apiKey: String,
        model: String,
        visionModel: String,
        bitmap: Bitmap,
        ocrText: String?,
        apiBase: String,
        protocol: ApiProtocol,
        reasoningEffort: String? = null,
        onProgress: ((String) -> Unit)? = null,
    ): Result {
        var sawProgress = false
        val progress: (String) -> Unit = { text ->
            sawProgress = true
            runCatching { onProgress?.invoke(text) }
        }
        val imageResult = ChatClient.solveWithImage(
            apiKey = apiKey,
            model = visionModel,
            bitmap = bitmap,
            ocrText = ocrText,
            apiBase = apiBase,
            protocol = protocol,
            reasoningEffort = reasoningEffort,
            onDelta = progress,
        )
        var result: ChatClient.Result = imageResult
        if (imageResult is ChatClient.Result.Err) {
            val ocr = ocrText?.trim().orEmpty()
            if (ocr.isNotEmpty()) {
                val fallback = ChatClient.chat(
                    apiKey = apiKey,
                    model = model,
                    systemPrompt = Prompts.SOLVE_SYSTEM_PROMPT,
                    history = listOf(ChatClient.Msg("user", "请解答下面这道题：\n$ocr")),
                    apiBase = apiBase,
                    protocol = protocol,
                    reasoningEffort = reasoningEffort,
                    onDelta = progress,
                )
                if (fallback is ChatClient.Result.Ok) result = fallback
            }
        }
        val raw = when (result) {
            is ChatClient.Result.Ok -> result.text
            is ChatClient.Result.Err -> return Result.Err(result.message)
        }
        // 视觉调用失败但 OCR 为空、或返回空内容：统一给出可读错误
        if (raw.isBlank()) return Result.Err(bi("模型没有返回内容，请重试", "The model returned no text. Please try again."))
        if (!needsRepair(raw)) {
            return Result.Ok(sanitizeFormatting(SolveResultParser.normalizeMathDelimiters(raw)), repaired = false)
        }
        // 一次性修复：只传上一次输出，避免模型重新解题引入新错误
        val repair = ChatClient.chat(
            apiKey = apiKey,
            model = model,
            systemPrompt = Prompts.SOLVE_REPAIR_PROMPT,
            history = listOf(ChatClient.Msg("user", "请修复以下解题输出，保留结论与推导：\n$raw")),
            apiBase = apiBase,
            protocol = protocol,
            // 修复阶段只需要轻量整理格式，降到低档以节省时间
            reasoningEffort = when (reasoningEffort) {
                "high", "max" -> "low"
                else -> reasoningEffort
            },
        )
        val fixed = when (repair) {
            is ChatClient.Result.Ok -> repair.text.trim()
            is ChatClient.Result.Err -> ""
        }
        val chosen = if (fixed.isNotBlank()) fixed else raw
        // 修复后再做本地兜底清洗，保证至少可渲染、可复制
        return Result.Ok(sanitizeFormatting(SolveResultParser.normalizeMathDelimiters(chosen)), repaired = fixed.isNotBlank())
    }

    /** 输出是否需要修复：结构/格式/LaTeX 环境与定界符检查 */
    internal fun needsRepair(text: String): Boolean {
        val t = text.trim()
        if (t.isEmpty()) return true
        val parsed = SolveResultParser.parse(t)
        if (parsed.solution.isNullOrBlank()) return true // 缺少【解析】分段，答案优先 UI 无法折叠
        // 代码围栏、** 加粗等本地可清洗的格式问题不触发二次模型调用，节省时间；
        // 真正需要模型修复的是结构缺失、LaTeX 不闭合和 ASCII 字符画。
        if (Regex("(?m)^\\s*\\|.*\\|\\s*$").containsMatchIn(t)) return true // ASCII 表格/字符画
        if (Regex("(?m)^\\s*[│┃|]").containsMatchIn(t)) return true
        if (count(t, "\\begin{") != count(t, "\\end{")) return true
        if (count(t, "\\left") != count(t, "\\right")) return true
        if (count(t, "$$") % 2 != 0) return true
        val openBrace = t.count { it == '{' }
        val closeBrace = t.count { it == '}' }
        if (openBrace > closeBrace + 1) return true
        // 只有一两个字或明显截断
        if (t.length < 12 && !t.contains("$$")) return true
        return false
    }

    private fun count(s: String, sub: String): Int {
        var count = 0
        var idx = 0
        while (true) {
            val i = s.indexOf(sub, idx)
            if (i < 0) break
            count++
            idx = i + sub.length
        }
        return count
    }

    /** 本地兜底：去 Markdown 围栏/加粗，处理残缺 $$ 与 \left/\right，避免 MathText 抛错 */
    internal fun sanitizeFormatting(raw: String): String {
        var t = raw.replace("\r\n", "\n")
        t = t.lines().filterNot { it.trim().startsWith("```") }.joinToString("\n")
        t = t.replace("**", "").replace("__", "")
        // 把未闭合的 $$ 配对收拢：奇数个时删掉最后一个孤立定界符
        val dd = count(t, "$$")
        if (dd % 2 != 0) {
            val last = t.lastIndexOf("$$")
            if (last >= 0) t = t.removeRange(last, last + 2)
        }
        // 去掉不成对的 \left 或 \right，避免解析器进入异常分支
        var leftCount = count(t, "\\left")
        var rightCount = count(t, "\\right")
        if (leftCount > rightCount) {
            var diff = leftCount - rightCount
            val sb = StringBuilder()
            var i = 0
            while (i < t.length && diff > 0) {
                if (t.startsWith("\\left", i) && !t.startsWith("\\leftarrow", i) && !t.startsWith("\\leftrightarrow", i)) {
                    i += 5
                    diff--
                    continue
                }
                sb.append(t[i]); i++
            }
            sb.append(t.substring(i))
            t = sb.toString()
        }
        return t.trim()
    }
}
