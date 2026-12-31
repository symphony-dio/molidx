package com.molidx

import com.molidx.data.ChatMessage
import com.molidx.data.ChatSession
import com.molidx.data.ModelProfile
import com.molidx.data.Settings
import com.molidx.data.ChatStore
import com.molidx.data.PersonaStore
import com.molidx.capture.OcrEngine
import com.molidx.capture.WordSegmenter
import com.molidx.data.SettingsStore
import com.molidx.overlay.DropletMode
import com.molidx.shared.ApiProtocol
import com.molidx.shared.Card
import com.molidx.shared.ChatClient
import com.molidx.shared.CHAT_FORMAT_SUFFIX
import com.molidx.shared.ChatContext
import com.molidx.ui.bi
import com.molidx.shared.DeepSeekClient
import com.molidx.shared.Prompts
import com.molidx.shared.SolveAgent
import com.molidx.shared.Srs
import com.molidx.shared.WordRanker
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicLong

internal data class ChatRoute(val profile: ModelProfile, val effort: String)

/** Resolve exactly one saved profile. Never send an existing conversation to a replacement provider implicitly. */
internal fun resolveChatRoute(s: Settings, session: ChatSession, event: AppBus.Event.PetSend): ChatRoute? {
    if (event.sessionId != null && event.sessionId != session.id) return null
    val id = event.modelProfileId ?: session.modelProfileId ?: s.defaultProfileId
    val profile = s.modelProfiles.singleOrNull { it.id == id && id.isNotBlank() } ?: return null
    val thinking = event.thinkingMode ?: session.thinkingMode ?: s.thinkingMode
    return ChatRoute(profile, Prompts.resolveThinking(thinking, solve = false))
}

/** 查词的每个终态都要替换浮窗中的“正在识别”，不把识别器异常当成空白图片。 */
internal suspend fun wordLookupResult(
    cachedText: String?,
    recognize: suspend () -> List<String>,
    segment: (String) -> List<String> = WordSegmenter::segment,
): AppBus.Event {
    fun failure(message: String) = AppBus.Event.ExplainResult(term = "", ok = false, message = message)

    val lines = try {
        cachedText?.takeIf { it.isNotBlank() }?.lines() ?: recognize()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        return failure(bi("本地文字识别失败，请重新框选后重试", "Text recognition failed. Select the area again."))
    }
    val text = lines.joinToString("\n")
    if (text.isBlank()) return failure(bi("未识别到选区文字，试试框选更清晰的文字", "No text detected. Select a clearer area."))

    val terms = WordRanker.rankFromLines(lines, 8, lines.flatMap(segment))
    if (terms.isEmpty()) return failure(bi("已识别到文字，但没有可查询的词，请框选正文或单个词语", "No terms found. Select a word or a passage."))
    return AppBus.Event.WordCandidates(terms, text)
}

/**
 * 统一协调器：处理所有模型调用与本地落盘。
 * - 查词双读法（ExplainRequest / 查词水滴）
 * - 桌宠多轮对话（PetSend，DIY 人格 systemPrompt，落盘 ChatStore）
 * - 视觉解题（DropletChosen.SOLVE，裁剪区域图片发视觉模型，落盘 ChatStore）
 * 多协议/多服务商统一由 LlmClient 按设置里的 ApiProtocol 适配。
 */
class ExplainCoordinator(
    private val bus: AppBus,
    private val cardStore: com.molidx.data.CardStore,
    private val settings: SettingsStore,
    private val personas: PersonaStore,
    private val chats: ChatStore,
) {
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val chatMutex = Mutex() // 多轮对话串行，保证上下文顺序
    private val dropletGeneration = AtomicLong(0)
    private var dropletJob: Job? = null

    fun start() {
        scope.launch {
            bus.events.collect { event ->
                when (event) {
                    is AppBus.Event.ExplainRequest -> scope.launch { handleExplain(event.term, event.contextText, event.sense) }
                    is AppBus.Event.PetSend -> scope.launch { handlePetSend(event) }
                    is AppBus.Event.DropletChosen -> {
                        // 新一次框选/点选会作废上一次 OCR/解题任务，避免旧选区的候选词覆盖新选区结果
                        val generation = dropletGeneration.incrementAndGet()
                        dropletJob?.cancel()
                        dropletJob = scope.launch { handleDroplet(event, generation) }
                    }
                    is AppBus.Event.RegionCaptured, is AppBus.Event.StartCapture -> {
                        // 新一次截屏/框选开始：立即作废上一次还在跑的 OCR/解题任务
                        dropletGeneration.incrementAndGet()
                        dropletJob?.cancel()
                        dropletJob = null
                    }
                    else -> Unit
                }
            }
        }
    }

    /** 查词：双读法解释；解释结果记 currentCard，是否收藏交由用户显式触发 */
    private suspend fun handleExplain(term: String, contextText: String?, sense: String?) {
        if (term == "__REQUEST_CAPTURE_PERMISSION__" || term.isBlank()) return
        val s = settings.current()
        val result = DeepSeekClient.explain(
            apiKey = settings.profileKey(s.defaultProfileId),
            term = term,
            context = contextText,
            sense = sense,
            model = s.model,
            apiBase = s.apiBase,
            protocol = ApiProtocol.fromId(s.apiProtocol),
            reasoningEffort = Prompts.resolveThinking(s.thinkingMode, false),
        )
        when (result) {
            is DeepSeekClient.Result.Ok -> {
                val card = result.outcome.card
                bus.setCurrentCard(card)
                bus.emit(AppBus.Event.ExplainResult(term, true, "已生成：${card.term}"))
            }
            is DeepSeekClient.Result.Err -> {
                bus.emit(AppBus.Event.ExplainResult(term, false, result.message))
                bus.emit(AppBus.Event.Toast(result.message))
            }
        }
    }

    /** 桌宠多轮对话：注入当前 DIY 人格，把用户与助手消息都落盘到本地会话 */
    private suspend fun handlePetSend(event: AppBus.Event.PetSend) {
        val text = event.text
        if (text.isBlank()) return
        val mode = event.mode
        fun fail(message: String, id: String?) {
            bus.emit(AppBus.Event.PetReply(message, false, mode, id))
            bus.emit(AppBus.Event.Toast(message))
        }
        chatMutex.withLock {
            val s = settings.current()
            val session = if (event.sessionId != null) {
                chats.session(event.sessionId) ?: return@withLock fail(bi("会话已删除，请新建对话", "Chat deleted. Start a new chat."), event.sessionId)
            } else {
                chats.activeOrDefault(bus.activeSessionId.value).also { bus.setActiveSession(it.id) }
            }
            val route = resolveChatRoute(s, session, event)
                ?: return@withLock fail(bi("请为当前对话选择有效的模型配置", "Choose a valid model profile for this chat."), session.id)
            val profile = route.profile
            val key = settings.profileKey(profile.id)
            if (settings.validateApiKey(key) != null) {
                return@withLock fail(bi("此配置的密钥不可用，请在设置中重新添加", "Invalid key. Add the profile again in Settings."), session.id)
            }
            val persona = personas.find(event.personaId ?: s.activePersonaId) ?: personas.all().first()
            val system = persona.systemPrompt + CHAT_FORMAT_SUFFIX
            // Use the same budget as the composer, including the selected model and the exact prompt.
            val context = ChatContext(session.messages, system, event.contextK ?: s.contextK, profile.contextTokens, profile.allowFullContext)
            val usage = context.usage(text)
            if (usage.tooLong) return@withLock fail(bi(
                "当前输入和人格提示已超过可用上下文，请缩短输入或调整配置。",
                "The input and persona exceed the available context. Shorten the message or adjust your settings.",
            ), session.id)
            val history = context.request(text)
            chats.appendIfPresent(session.id, ChatMessage(
                role = "user", content = text, mode = mode, personaId = persona.id,
            )) ?: return@withLock fail(bi("会话已删除，请新建对话", "Chat deleted. Start a new chat."), session.id)
            if (usage.omitted > 0) bus.emit(AppBus.Event.Toast(bi(
                "本次未发送最早的 ${usage.omitted} 条消息，本地记录仍保留。",
                "${usage.omitted} earlier messages were left out of this request. Local history is unchanged.",
            )))
            bus.emit(AppBus.Event.PetReply("", true, mode, session.id, loading = true))
            val result = ChatClient.chat(
                apiKey = key,
                model = profile.model,
                systemPrompt = system,
                history = history,
                apiBase = profile.apiBase,
                protocol = ApiProtocol.fromId(profile.apiProtocol),
                reasoningEffort = route.effort,
                onDelta = { partial -> bus.emit(AppBus.Event.PetDelta(partial, mode, session.id)) },
            )
            when (result) {
                is ChatClient.Result.Ok -> {
                    chats.appendIfPresent(session.id, ChatMessage(
                        role = "assistant", content = result.text, mode = mode, personaId = persona.id,
                    ))
                    bus.emit(AppBus.Event.PetReply(result.text, true, mode, session.id))
                }
                is ChatClient.Result.Err -> fail(result.message, session.id)
            }
        }
    }

    /** 截图后的 OCR 按需执行（截完立即弹水滴，不阻塞）；失败返回空串 */
    private suspend fun ocrWords(bitmap: android.graphics.Bitmap?): String {
        if (bitmap == null) return ""
        return runCatching { OcrEngine.recognize(bitmap).joinToString(" ") }.getOrDefault("")
    }

    private suspend fun ocrFullText(bitmap: android.graphics.Bitmap?): String {
        if (bitmap == null) return ""
        return runCatching { OcrEngine.recognizeText(bitmap) }.getOrDefault("")
    }

    /** 水滴二选一：查词走双读法；解题走视觉模型，结果均在浮窗呈现并落盘 */
    private suspend fun handleDroplet(event: AppBus.Event.DropletChosen, generation: Long) {
        fun stale(): Boolean = dropletGeneration.get() != generation
        when (event.mode) {
            DropletMode.WORD -> {
                val result = wordLookupResult(event.ocrText, recognize = {
                    OcrEngine.recognizeLines(event.bitmap).map { it.text }
                })
                if (!stale()) bus.emit(result)
            }
            DropletMode.SOLVE -> {
                val s = settings.current()
                val protocol = ApiProtocol.fromId(s.apiProtocol)
                val visionModel = s.visionModel.ifBlank { s.model }
                // OCR 与视觉模型调用并行：V4.1-Flash 原生多模态通常直接出答案，
                // OCR 仅在视觉调用失败时用于纯文本回退和结果留档。
                val ocrJob = if (event.ocrText.isNullOrBlank()) {
                    scope.async(Dispatchers.IO) { ocrFullText(event.bitmap) }
                } else null
                val result = SolveAgent.solve(
                    apiKey = settings.profileKey(s.defaultProfileId),
                    model = s.model,
                    visionModel = visionModel,
                    bitmap = event.bitmap,
                    ocrText = event.ocrText,
                    apiBase = s.apiBase,
                    protocol = protocol,
                    reasoningEffort = Prompts.resolveThinking(s.thinkingMode, true),
                    onProgress = { text -> if (!stale()) bus.emit(AppBus.Event.SolveProgress(text)) },
                )
                // OCR 可能比视觉模型慢：只有真正需要留档/兜底时才等待结果
                val ocrText = event.ocrText?.takeIf { it.isNotBlank() }
                    ?: if (result is SolveAgent.Result.Err) ocrJob?.await().orEmpty() else ""
                ocrJob?.cancel()
                val session = chats.activeOrDefault(bus.activeSessionId.value)
                bus.setActiveSession(session.id)
                if (stale()) return
                when (result) {
                    is SolveAgent.Result.Ok -> {
                        chats.append(session.id, ChatMessage(role = "user", content = "[解题] ${ocrText.take(60).ifBlank { "图中题目" }}", mode = "solve"))
                        chats.append(session.id, ChatMessage(role = "assistant", content = result.text, mode = "solve"))
                        bus.emit(AppBus.Event.SolveResult(result.text, true))
                    }
                    is SolveAgent.Result.Err -> {
                        bus.emit(AppBus.Event.SolveResult(result.message, false))
                        bus.emit(AppBus.Event.Toast(result.message))
                    }
                }
            }
        }
    }

    /** 评分并写回 SM-2 复习状态 */
    suspend fun rate(card: Card, quality: Int) {
        val updated = card.copy(review = Srs.reviewCard(card.review, quality))
        cardStore.update(updated)
        if (bus.currentCard.value?.id == updated.id) bus.setCurrentCard(updated)
    }
}
