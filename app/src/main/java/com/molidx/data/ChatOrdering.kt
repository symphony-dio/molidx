package com.molidx.data

internal const val DEFAULT_CHAT_TITLE = "和茉莉的对话"
private val titleWhitespace = Regex("[\\s\\p{Z}\u0085]+")

/** 只清理标题，不修改原消息；Kotlin 的 take 按 UTF-16 单元截取，会截断表情。 */
fun chatTitle(raw: String): String {
    val line = raw.replace(titleWhitespace, " ").trim()
    return if (line.codePointCount(0, line.length) <= 100) line
    else line.substring(0, line.offsetByCodePoints(0, 100)).trimEnd()
}

private fun ChatSession.firstPrompt() = messages.firstOrNull { it.role == "user" && it.content.isNotBlank() }

/** 不能翻译用户恰好输入的同名消息或手改名称。 */
val ChatSession.hasPlaceholderTitle: Boolean
    get() = titleEdited != true && title == DEFAULT_CHAT_TITLE && firstPrompt() == null

/** 旧版仅在首条非空用户消息上做 trim().take(18)。不匹配的旧名称一律保留。 */
internal fun ChatSession.migrateTitle(): ChatSession {
    if (titleEdited != null) return this
    val first = firstPrompt()?.content.orEmpty()
    val legacy = first.trim().take(18)
    // 旧版若正好切到高代理项，写回 UTF-8 后末位可能变成替代字符。
    val splitPair = legacy.lastOrNull()?.isHighSurrogate() == true &&
        (title == legacy.dropLast(1) + "?" || title == legacy.dropLast(1) + "\uFFFD")
    if (title != DEFAULT_CHAT_TITLE && title.isNotBlank() && title != legacy && !splitPair) {
        return copy(titleEdited = true)
    }
    return copy(title = chatTitle(first).ifEmpty { DEFAULT_CHAT_TITLE }, titleEdited = false)
}

/** 首次、最近均只取用户发言；其他排序方式的摘要展示最近发言。 */
fun ChatSession.userMessageTime(sort: String): Long? =
    if (sort == "first") messages.firstOrNull { it.role == "user" }?.timestamp
    else messages.lastOrNull { it.role == "user" }?.timestamp

/** 仅用于展示；无发言的会话在两种时间方向都置底，同值不因助手回复而交换位置。 */
fun sortedChats(sessions: List<ChatSession>, sort: String, ascending: Boolean): List<ChatSession> {
    val order = when (sort) {
        "name" -> compareBy<ChatSession, String>(String.CASE_INSENSITIVE_ORDER) { it.title }
        "count" -> compareBy<ChatSession> { it.messages.size }
        else -> {
            val times = nullsLast(if (ascending) naturalOrder<Long>() else reverseOrder<Long>())
            return sessions.sortedWith(compareBy<ChatSession, Long?>(times) { it.userMessageTime(sort) }.thenBy { it.id })
        }
    }
    return sessions.sortedWith((if (ascending) order else order.reversed()).thenBy { it.id })
}
