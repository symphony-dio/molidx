package com.molidx.shared

import com.molidx.data.ChatMessage

/** Exact units: never round a provider's limit up to the next K. */
fun formatTokens(tokens: Int): String = when {
    tokens >= 1_048_576 && tokens % 1_048_576 == 0 -> "${tokens / 1_048_576}M"
    tokens >= 1024 && tokens % 1024 == 0 -> "${tokens / 1024}K"
    else -> tokens.toString()
}

/** The configured minimum never inflates a smaller model budget. Round odd limits down. */
class ContextWindow(contextK: Int, modelTokens: Int?, allowFull: Boolean = false) {
    val configured = contextK.coerceIn(16, 1024) * 1024
    val provider = modelTokens?.takeIf { it > 0 }
    val unlocked = provider != null && allowFull
    val ceiling = provider?.let { if (unlocked) it else it / 2 }
    val limit = minOf(configured, ceiling ?: configured)
    val reduced = limit < configured
}

data class ContextUsage(
    val used: Int,    // input after dropping old turns, excluding the reply allowance
    val total: Int,   // full history + prompt + draft before trimming
    val window: ContextWindow,
    val reserve: Int,
    val omitted: Int, // messages, not turns
    val tooLong: Boolean,
) {
    val limit: Int get() = window.limit
}

internal const val CHAT_FORMAT_SUFFIX = "\n\n排版要求：数学公式统一用 $$...$$ 包裹（行内公式也用 $$...$$），不要输出 Markdown 代码块、** 加粗、ASCII 字符画或 \\begin / \\end 环境。"

/**
 * Local estimate only: no third-party tokenizer or extra requests. Count Unicode code points,
 * weighting Latin runs, digits, punctuation, CJK and supplementary characters separately.
 * Each message includes a small allowance for its role and protocol framing.
 */
internal fun estimatedTokens(text: String): Int {
    var units = 0L
    var i = 0
    while (i < text.length) {
        val c = text.codePointAt(i)
        i += Character.charCount(c)
        units += when {
            c in 65..90 || c in 97..122 || c == 32 -> 3 // ~4 Latin letters per token
            c in 48..57 -> 4
            c < 128 -> 9
            c > 0xffff -> 36
            c in 0x2e80..0x9fff || c in 0xac00..0xd7af || c in 0xf900..0xfaff -> 18
            else -> 12
        }
    }
    return ((units + 11) / 12).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
}

/** One immutable index per chat revision. Queries for a changing draft do not rescan the history. */
internal class ChatContext(
    private val messages: List<ChatMessage>,
    systemPrompt: String,
    contextK: Int,
    modelTokens: Int?,
    allowFull: Boolean = false,
) {
    private val window = ContextWindow(contextK, modelTokens, allowFull)
    private val limit = window.limit
    private val reserve = minOf(2048, limit / 4)
    private val fixed = 4L + if (systemPrompt.isBlank()) 0L else cost(systemPrompt)
    private val suffix = LongArray(messages.size + 1)
    private val starts = IntArray(messages.size + 1)
    private var turns = 0

    init {
        for (i in messages.indices.reversed()) {
            suffix[i] = suffix[i + 1] + cost(messages[i].content)
        }
        for (i in messages.indices) if (messages[i].role == "user") starts[turns++] = i
        starts[turns] = messages.size // option to send only the new message
    }

    fun usage(draft: String): ContextUsage {
        val mandatory = fixed + if (draft.isBlank()) 0L else cost(draft)
        val remaining = limit - reserve - mandatory
        // Only cut before a user message: never send half a turn or an orphaned answer.
        var lo = 0
        var hi = turns
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (suffix[starts[mid]] > remaining) lo = mid + 1 else hi = mid
        }
        val omitted = starts[lo]
        return ContextUsage(
            used = (mandatory + suffix[omitted]).bounded(),
            total = (mandatory + suffix[0]).bounded(),
            window = window, reserve = reserve, omitted = omitted, tooLong = remaining < 0,
        )
    }

    fun request(draft: String): List<ChatClient.Msg> {
        val usage = usage(draft)
        require(!usage.tooLong && draft.isNotBlank())
        return buildList {
            for (i in usage.omitted until messages.size) {
                val message = messages[i]
                add(ChatClient.Msg(message.role, message.content))
            }
            add(ChatClient.Msg("user", draft))
        }
    }

    private fun cost(text: String) = 6L + estimatedTokens(text)
    private fun Long.bounded() = coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
}
