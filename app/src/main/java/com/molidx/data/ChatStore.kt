package com.molidx.data

import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import com.molidx.shared.Prompts
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

/** 一条本地对话消息；mode 区分桌宠陪聊 / 查词 / 解题，便于 App 内回看 */
data class ChatMessage(
    val id: String = UUID.randomUUID().toString(),
    val role: String = "user", // user | assistant
    val content: String = "",
    val mode: String = "pet", // pet | word | solve
    val personaId: String? = null,
    val timestamp: Long = System.currentTimeMillis(),
)

/** 一个本地会话（桌宠对话与浮窗问答都落盘，关掉浮窗不丢） */
data class ChatSession(
    val id: String = UUID.randomUUID().toString(),
    val title: String = DEFAULT_CHAT_TITLE,
    val personaId: String = PresetPersonas.DEFAULT_ID,
    val messages: List<ChatMessage> = emptyList(),
    val updatedAt: Long = System.currentTimeMillis(),
    val modelProfileId: String? = null,
    val thinkingMode: String? = null,
    val titleEdited: Boolean? = null, // null 仅用于识别未迁移的旧记录
)

/** null 是旧版缺失字段；空串表示创建时未配置，已删除的非空 ID 更不能回退到另一家。 */
private fun ChatSession.withDefaults(defaults: Settings): ChatSession = copy(
    modelProfileId = modelProfileId ?: defaults.defaultProfileId,
    thinkingMode = thinkingMode ?: Prompts.normalizeThinking(defaults.thinkingMode),
).migrateTitle()

internal fun ChatSession.selectedProfile(profiles: List<ModelProfile>): ModelProfile? =
    profiles.firstOrNull { it.id.isNotBlank() && it.id == modelProfileId }

/** 本地对话存储：JSON 持久化 + Mutex 串行化，浮窗与 App 共享同一份数据 */
class ChatStore(directory: File, private val currentSettings: () -> Settings) {
    private val file = File(directory, "chats.json")
    // 升级后即使先去设置页改默认值，也不把旧历史自动切到新的服务商。
    private val legacyDefaults = currentSettings()
    private val gson = Gson()
    private val mutex = Mutex()
    private val listType = object : TypeToken<List<ChatSession>>() {}.type
    private val _revision = MutableStateFlow(0L)
    internal val revision: StateFlow<Long> = _revision.asStateFlow()

    suspend fun sessions(): List<ChatSession> = withContext(Dispatchers.IO) {
        sortedChats(mutex.withLock { loadLocked() }, "last", ascending = false)
    }

    suspend fun session(id: String): ChatSession? = withContext(Dispatchers.IO) {
        mutex.withLock { loadLocked().firstOrNull { it.id == id } }
    }

    suspend fun activeOrDefault(activeId: String?): ChatSession = withContext(Dispatchers.IO) {
        mutex.withLock {
            val list = loadLocked()
            list.firstOrNull { it.id == activeId }
                ?: list.maxByOrNull { it.updatedAt }
                ?: ChatSession().withDefaults(currentSettings()).also { saveLocked(list + it) }
        }
    }

    /** 追加一条消息并更新会话标题（首条用户消息作为标题） */
    suspend fun append(sessionId: String, message: ChatMessage): ChatSession =
        checkNotNull(appendMessage(sessionId, message, createIfMissing = true))

    /** 排队的请求或迟到的回复不能把用户已删除的会话重新创建出来。 */
    suspend fun appendIfPresent(sessionId: String, message: ChatMessage): ChatSession? =
        appendMessage(sessionId, message, createIfMissing = false)

    private suspend fun appendMessage(
        sessionId: String, message: ChatMessage, createIfMissing: Boolean,
    ): ChatSession? = withContext(Dispatchers.IO) {
        mutex.withLock {
            val list = loadLocked().toMutableList()
            val idx = list.indexOfFirst { it.id == sessionId }
            if (idx < 0 && !createIfMissing) return@withLock null
            val base = if (idx >= 0) list[idx] else ChatSession(id = sessionId).withDefaults(currentSettings())
            val msgs = base.messages + message
            val title = if (message.role == "user" && message.content.isNotBlank() && base.hasPlaceholderTitle) {
                chatTitle(message.content).ifEmpty { DEFAULT_CHAT_TITLE }
            } else base.title
            val updated = base.copy(title = title, messages = msgs, updatedAt = System.currentTimeMillis())
            if (idx >= 0) list[idx] = updated else list.add(updated)
            saveLocked(list)
            updated
        }
    }

    suspend fun create(personaId: String, defaults: Settings = currentSettings()): ChatSession = withContext(Dispatchers.IO) {
        mutex.withLock {
            val s = ChatSession(personaId = personaId).withDefaults(defaults)
            saveLocked(loadLocked() + s)
            s
        }
    }

    /** 只写标题，保留并发追加的消息及活动时间；不复活已删除的会话。 */
    suspend fun rename(id: String, title: String): ChatSession? = withContext(Dispatchers.IO) {
        val name = chatTitle(title).ifEmpty { return@withContext null }
        mutex.withLock {
            val list = loadLocked().toMutableList()
            val idx = list.indexOfFirst { it.id == id }
            if (idx < 0) return@withLock null
            val updated = list[idx].copy(title = name, titleEdited = true)
            list[idx] = updated
            saveLocked(list)
            updated
        }
    }

    /** 只覆盖本次选中的字段，保留并发追加的消息、另一项选择和历史排序。 */
    suspend fun updateChoice(
        sessionId: String,
        modelProfileId: String? = null,
        thinkingMode: String? = null,
    ): ChatSession? = withContext(Dispatchers.IO) {
        mutex.withLock {
            val list = loadLocked().toMutableList()
            val idx = list.indexOfFirst { it.id == sessionId }
            if (idx < 0) return@withLock null
            if (modelProfileId != null && (modelProfileId.isBlank() ||
                currentSettings().modelProfiles.none { it.id == modelProfileId })) return@withLock null
            if (thinkingMode != null && thinkingMode !in Prompts.THINKING_LEVELS) return@withLock null
            val session = list[idx]
            val updated = session.copy(
                modelProfileId = modelProfileId ?: session.modelProfileId,
                thinkingMode = thinkingMode ?: session.thinkingMode,
            )
            list[idx] = updated
            saveLocked(list)
            updated
        }
    }

    suspend fun delete(sessionId: String) = withContext(Dispatchers.IO) {
        mutex.withLock { saveLocked(loadLocked().filterNot { it.id == sessionId }) }
    }

    suspend fun clearMessages(sessionId: String) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val list = loadLocked().toMutableList()
            val idx = list.indexOfFirst { it.id == sessionId }
            if (idx >= 0) {
                val session = list[idx]
                list[idx] = session.copy(
                    title = if (session.titleEdited == true) session.title else DEFAULT_CHAT_TITLE,
                    messages = emptyList(), updatedAt = System.currentTimeMillis(),
                )
                saveLocked(list)
            }
        }
    }

    private fun loadLocked(): List<ChatSession> {
        if (!file.exists()) return emptyList()
        val sessions = try {
            gson.fromJson<List<ChatSession>>(file.readText(Charsets.UTF_8), listType) ?: emptyList()
        } catch (_: Exception) {
            emptyList()
        }
        if (sessions.none { it.modelProfileId == null || it.thinkingMode == null || it.titleEdited == null }) return sessions
        return sessions.map { it.withDefaults(legacyDefaults) }.also { saveLocked(it) }
    }

    private fun saveLocked(sessions: List<ChatSession>) {
        val tmp = File(file.parentFile, "chats.json.tmp")
        tmp.writeText(gson.toJson(sessions), Charsets.UTF_8)
        if (!tmp.renameTo(file)) {
            tmp.copyTo(file, overwrite = true)
            tmp.delete()
        }
        _revision.value++
    }
}
