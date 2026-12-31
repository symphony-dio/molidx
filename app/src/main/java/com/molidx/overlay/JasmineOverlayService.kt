package com.molidx.overlay

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.Notification
import android.app.PendingIntent
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.app.Service
import android.content.Intent
import android.graphics.PixelFormat
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color as ComposeColor
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.NotificationCompat
import com.molidx.AppBus
import com.molidx.MainActivity
import com.molidx.MainApp
import com.molidx.R
import com.molidx.a11y.MolidxAccessibilityService
import com.molidx.capture.CaptureAuthorization
import com.molidx.capture.CapturePermissionActivity
import com.molidx.capture.CaptureService
import com.molidx.data.ChatMessage
import com.molidx.data.ChatSession
import com.molidx.data.ChatStore
import com.molidx.data.SettingsStore
import com.molidx.data.selectedProfile
import com.molidx.shared.Prompts
import com.molidx.shared.SolveResultParser
import com.molidx.ui.AppLanguage
import com.molidx.ui.JasmineGreen
import com.molidx.ui.MathRichText
import com.molidx.ui.OverlaySelectionToolbar
import com.molidx.ui.OverlayTypography
import com.molidx.ui.blendColor
import com.molidx.ui.panelBackground
import com.molidx.data.Persona
import com.molidx.data.ModelProfile
import com.molidx.data.PresetPersonas
import com.molidx.data.sortedChats
import com.molidx.shared.CHAT_FORMAT_SUFFIX
import com.molidx.shared.ChatContext
import com.molidx.ui.bi
import com.molidx.ui.displayName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.IOException
import kotlin.math.roundToInt

/**
 * 茉莉花悬浮窗前台服务（全浮窗交互）：
 * - 默认态：玉瓣图标，可拖动吸边，呼吸光效 + 触感回弹
 * - 单点：变身茉莉幼女桌宠，展开可聚焦对话浮窗（DIY 人格 + 本地会话）
 * - 双击：桌宠先播放收起/变身动作，再进入截屏框选（透明授权，不跳主界面）；框选后弹出「查词」「解题」水滴
 * - 结果全在浮窗内呈现，不跳转主界面
 * - 长按：花瓣全透明仅留描边（隐形轮廓态）
 */
class JasmineOverlayService : Service() {
    private val job = SupervisorJob()
    private val scope = CoroutineScope(Dispatchers.Main + job)
    private lateinit var wm: WindowManager
    private lateinit var bus: AppBus
    private lateinit var settings: SettingsStore
    private lateinit var jasmineView: JasmineView
    private lateinit var jasmineParams: WindowManager.LayoutParams

    private var state = JasmineState.DEFAULT
    private var dropletView: DropletView? = null
    private var chatView: ComposeView? = null
    private var resultView: ComposeView? = null
    private var personaPickerView: ComposeView? = null
    private var wordView: ComposeView? = null
    private var morphing = false
    private var chatParams: WindowManager.LayoutParams? = null
    private var resultParams: WindowManager.LayoutParams? = null
    private var wordParams: WindowManager.LayoutParams? = null
    private var personaPickerParams: WindowManager.LayoutParams? = null
    private val petIdle = PetIdleController()
    private var petMotionJob: Job? = null
    /** 进入截图前的状态：关闭结果/取消框选后恢复（隐身 / 小茉莉 / 默认） */
    private var captureReturnState = JasmineState.DEFAULT
    /** 浮窗 ComposeView → 生命周期宿主（移除视图时销毁，防泄漏与组合崩溃） */
    private val overlayOwners = mutableMapOf<View, OverlayLifecycleOwner>()

    private var activePersona by mutableStateOf(PresetPersonas.all.first())
    private var loadedPersonaId by mutableStateOf<String?>(null)
    // 有条目即该会话仍在排队/生成，空串表示正在等待首个增量。
    private val chatStreams = mutableStateMapOf<String, String>()
    private val chatEdits = Mutex()
    private var pendingChatEdits by mutableStateOf(0)
    private var pickerPersonas by mutableStateOf<List<Persona>>(emptyList())
    private val resultTitle = mutableStateOf("")
    private val resultBody = mutableStateOf(OverlayResult(""))
    private val resultDark = mutableStateOf(false)
    private val wordCandidates = mutableStateListOf<String>()
    private val wordFullText = mutableStateOf("")
    private var chatSessions by mutableStateOf<List<ChatSession>>(emptyList())
    private var activeSessionId by mutableStateOf<String?>(null)
    /** 最近一次框选结果（由 RegionCaptured 事件携带，避免静态 pending 被覆盖） */
    private var currentRegionBitmap: android.graphics.Bitmap? = null
    private var currentRegionOcr: String? = null

    override fun onCreate() {
        super.onCreate()
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        val container = MainApp.container(this)
        bus = container.bus
        settings = container.settings
        MainApp.lastOverlayService = this

        startForeground(NOTIFICATION_ID, buildNotification())
        jasmineView = JasmineView(this).apply {
            themeColor = settings.current().effectiveOverlayColor
            onGesture = { gesture -> handleGesture(gesture) }
            onDrag = { dx, dy -> dragBy(dx, dy) }
            onDragEnd = { snapToEdge() }
            onFastDragEnd = petIdle::stumble
        }
        jasmineParams = overlayParams(sizeDp(58), sizeDp(58), initialX(), initialY(), focusable = false)
        wm.addView(jasmineView, jasmineParams)
        bus.setOverlayRunning(true)
        observeBus()
        observeChatChanges()
        observeSettings()
        scope.launch { container.personas.revision.collect { refreshPersonaName() } }
    }

    private fun observeSettings() {
        scope.launch {
            settings.settings.collect { s ->
                AppLanguage = s.language
                // 皮肤库与悬浮窗共享同一份持久选择；合并上游设置页后必须显式通知 JasmineView。
                jasmineView.selectSkin(s.dynamicSkin, s.petModel)
                if (state == JasmineState.PET_CHAT) startPetIdle()
                jasmineView.themeColor = s.effectiveOverlayColor
                jasmineView.alpha = s.jasmineAlpha.coerceIn(0.25f, 1f)
                resizeJasmineWindow(state == JasmineState.PET_CHAT)
                chatView?.alpha = s.panelAlpha
                resultView?.alpha = s.panelAlpha
                wordView?.alpha = s.panelAlpha
                personaPickerView?.alpha = s.panelAlpha
                dropletView?.alpha = s.panelAlpha
                resultDark.value = s.darkMode
                refreshPersonaName()
                if (resultView != null) resultView?.setContent { OverlaySelectionToolbar { resultContentFull() } }
                if (wordView != null) wordView?.setContent {
                    OverlaySelectionToolbar {
                        wordCandidateContent(
                            onMoveBy = { dx, dy -> movePanel(wordView, wordParams, dx, dy) },
                            onResizeBy = { dx, dy -> resizePanel(wordView, wordParams, dx, dy, sizeDp(220), sizeDp(180)) },
                        )
                    }
                }
            }
        }
    }

    private var personaRefresh: Job? = null

    private fun refreshPersonaName() {
        personaRefresh?.cancel()
        personaRefresh = scope.launch {
            val id = settings.current().activePersonaId
            val all = MainApp.container(this@JasmineOverlayService).personas.all()
            activePersona = all.firstOrNull { it.id == id } ?: all.first()
            pickerPersonas = all
            loadedPersonaId = id
        }
    }

    /** The activity can rename or delete a chat while the overlay is open. */
    private fun observeChatChanges() {
        val chats = MainApp.container(this).chats
        scope.launch {
            chats.revision.collect {
                if (chatView == null) return@collect
                editChat {
                    val all = sessions()
                    val selected = all.firstOrNull { it.id == activeSessionId } ?: activeOrDefault(null)
                    if (selected.id != activeSessionId) {
                        activeSessionId = selected.id
                        bus.setActiveSession(selected.id)
                        jasmineView.say("")
                    }
                    // Preserve optimistic bubbles queued behind another chat until written to disk.
                    val pending = chatSessions.filter { it.id in chatStreams }.associateBy { it.id }
                    chatSessions = all.ifEmpty { listOf(selected) }.map { saved ->
                        val local = pending[saved.id]
                        if (local != null && local.messages.size > saved.messages.size) {
                            saved.copy(messages = local.messages)
                        } else saved
                    }
                }
            }
        }
    }

    private fun observeBus() {
        scope.launch {
            bus.events.collect { event ->
                when (event) {
                    is AppBus.Event.Toast -> Toast.makeText(this@JasmineOverlayService, event.message, Toast.LENGTH_SHORT).show()
                    is AppBus.Event.OpenPetChat -> {
                        if (state != JasmineState.PET_CHAT) applyState(JasmineState.PET_CHAT)
                        openPetChat()
                    }
                    is AppBus.Event.PetReply -> {
                        val id = event.sessionId ?: return@collect
                        if (id !in chatStreams) return@collect
                        val loading = event.loading
                        if (!loading) {
                            chatStreams.remove(id)
                            editChat { session(id)?.let { replaceSession(it) } }
                        }
                        if (id != activeSessionId) return@collect
                        if (!event.ok || loading) jasmineView.say("") else jasmineView.reply(event.text)
                        if (!loading) {
                            if (event.ok) Haptics.done(this@JasmineOverlayService)
                            if (state != JasmineState.PET_CHAT) showResult(bi("茉莉", "Jasmine"), event.text)
                        }
                    }
                    is AppBus.Event.PetDelta -> {
                        val id = event.sessionId ?: return@collect
                        if (id !in chatStreams) return@collect
                        chatStreams[id] = event.text
                        if (id == activeSessionId) jasmineView.reply(event.text)
                    }
                    is AppBus.Event.RegionCaptured -> {
                        // 以事件携带的图片为准，避免连续框选时静态字段被下一次截图覆盖
                        currentRegionBitmap = event.bitmap
                        currentRegionOcr = event.ocrText
                        showDroplets()
                    }
                    is AppBus.Event.DropletChosen -> {
                        hideDroplets()
                        hideWordCandidates()
                        if (event.mode == DropletMode.SOLVE) {
                            showResult(bi("茉莉", "Jasmine"), bi("正在看图解题…", "Solving from the image…"), ResultMode.SOLVING)
                        } else {
                            showResult(bi("茉莉", "Jasmine"), bi("正在识别选区文字…", "Reading the selection…"))
                        }
                    }
                    is AppBus.Event.WordCandidates -> {
                        wordCandidates.clear()
                        wordCandidates.addAll(event.terms)
                        wordFullText.value = event.fullText
                        showWordCandidates()
                    }
                    is AppBus.Event.SolveResult -> {
                        if (event.ok) Haptics.done(this@JasmineOverlayService)
                        else Haptics.error(this@JasmineOverlayService)
                        showResult(bi("解题结果", "Solution"), event.text, if (event.ok) ResultMode.SOLVED else ResultMode.PLAIN)
                    }
                    is AppBus.Event.ExplainResult -> {
                        if (event.ok) {
                            Haptics.done(this@JasmineOverlayService)
                            val card = bus.currentCard.value
                            if (card != null) showResult(bi("查词 · ${card.term}", "Lookup · ${card.term}"), buildCardText(card))
                        } else if (!event.ok) {
                            Haptics.error(this@JasmineOverlayService)
                            showResult(bi("提示", "Notice"), event.message)
                        }
                    }
                    is AppBus.Event.SolveProgress -> {
                        // 流式增量：先以纯文本实时显示已生成内容，最终 SolveResult 再用公式渲染
                        if (resultView != null && resultBody.value.mode == ResultMode.SOLVING) {
                            resultBody.value = OverlayResult(event.text, ResultMode.SOLVING)
                        }
                    }
                    is AppBus.Event.CaptureCancelled -> {
                        if (state == JasmineState.CAPTURE) {
                            val restore = captureReturnState
                            captureReturnState = JasmineState.DEFAULT
                            jasmineView.visibility = View.VISIBLE
                            applyState(if (restore == JasmineState.PET_CHAT) JasmineState.PET_CHAT else JasmineState.DEFAULT)
                        }
                    }
                    is AppBus.Event.DismissOverlayPanel -> closeAllPanels()
                    else -> Unit
                }
            }
        }
    }

    private fun buildCardText(card: com.molidx.shared.Card): String = buildString {
        append(card.term)
        if (card.termEn.isNotBlank()) append("  (${card.termEn})")
        append(bi("\n\n【大白话】${card.plain}", "\n\nIn plain words: ${card.plain}"))
        if (card.rigorous.isNotBlank()) append(bi("\n\n【严谨定义】${card.rigorous}", "\n\nDefinition: ${card.rigorous}"))
        if (card.example.isNotBlank()) append(bi("\n\n【举个栗子】${card.example}", "\n\nExample: ${card.example}"))
        append(bi("\n\n解释由模型生成，请以权威资料为准。", "\n\nAI-generated. Verify with authoritative sources."))
    }

    private fun handleGesture(gesture: Gesture) {
        when (gesture) {
            Gesture.SINGLE_TAP -> when (state) {
                // 隐身态 = 锁定态：单击、双击无效，只能长按退出
                JasmineState.GHOST -> Unit
                JasmineState.DEFAULT -> {
                    // 默认态单击：茉莉花原位变身小茉莉，并打开对话窗口
                    Haptics.tap(this)
                    jasmineView.playBloom()
                    applyState(JasmineState.PET_CHAT)
                    openPetChat()
                }
                JasmineState.PET_CHAT -> {
                    // 小茉莉形态单击：切换对话窗口显隐，小茉莉本尊始终留在桌面原位
                    Haptics.tap(this)
                    petIdle.notice()
                    if (chatView != null) hideChat() else openPetChat()
                }
                JasmineState.DROPLETS -> closeAllPanels()
                JasmineState.CAPTURE -> Unit
            }
            Gesture.DOUBLE_TAP -> {
                if (state == JasmineState.CAPTURE || state == JasmineState.GHOST) return
                Haptics.doubleTap(this)
                captureReturnState = state
                // 小茉莉形态（PET_CHAT）下双击直接截屏：不再播放收起动画，也不会先触发单击开/关对话。
                hideChat()
                applyState(JasmineState.CAPTURE)
                enterCapture()
            }
            Gesture.LONG_PRESS -> {
                Haptics.longPress(this)
                val from = state
                if (from == JasmineState.GHOST) {
                    applyState(JasmineState.DEFAULT)
                    Toast.makeText(this, bi("已恢复实心态", "Jasmine is visible again."), Toast.LENGTH_SHORT).show()
                } else {
                    // 小茉莉形态长按 = 退出小茉莉并进入隐身模式；默认态长按 = 进入隐身
                    applyState(JasmineState.GHOST)
                    Toast.makeText(
                        this,
                        if (from == JasmineState.PET_CHAT) bi("已退出小茉莉 · 隐身模式", "Chat closed · Ghost mode on") else bi("已进入隐身模式", "Ghost mode on"),
                        Toast.LENGTH_SHORT,
                    ).show()
                }
            }
            Gesture.DRAG -> Unit
        }
    }

    /** 小茉莉收起动作：对话窗口缩放淡出，随后进入截图模式 */
    private fun playMorphThenCapture() {
        if (morphing) return
        morphing = true
        Haptics.morph(this)
        val view = chatView
        if (view == null) {
            morphing = false
            hideChat()
            applyState(JasmineState.CAPTURE)
            enterCapture()
            return
        }
        jasmineView.playBloom()
        ValueAnimator.ofFloat(1f, 0.62f).apply {
            duration = 200L
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                val s = it.animatedValue as Float
                view.scaleX = s; view.scaleY = s; view.alpha = s
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    morphing = false
                    view.scaleX = 1f; view.scaleY = 1f; view.alpha = 1f
                    hideChat()
                    applyState(JasmineState.CAPTURE)
                    enterCapture()
                }
            })
            start()
        }
    }

    /**
     * 进入截图模式：
     * - Android 11+ 优先用无障碍服务 takeScreenshot（不需要系统录屏授权，不会反复弹授权/跳主界面）；
     * - 没有无障碍截图能力时（Android 10 及以下）才回退到一次性 MediaProjection 授权。
     */
    private fun enterCapture() {
        // 新一次框选前清掉旧候选题/旧结果，避免旧选区文字残留在屏幕上
        hideDroplets()
        hideWordCandidates()
        hideResult()
        wordCandidates.clear()
        currentRegionBitmap = null
        currentRegionOcr = null
        if (MolidxAccessibilityService.canTakeScreenshot() || CaptureAuthorization.ready) {
            CaptureService.startCrop(this)
            Toast.makeText(this, bi("拖动框选要解释的区域", "Drag to select an area."), Toast.LENGTH_SHORT).show()
        } else {
            CapturePermissionActivity.launch(this)
            Toast.makeText(this, bi("首次需要截屏授权，授权后会自动开始框选", "Allow screen capture to start selecting an area."), Toast.LENGTH_SHORT).show()
        }
    }

    /** 授权被系统撤销/取消时复位浮窗状态 */
    fun resetCaptureStateInternal() {
        closeAllPanels()
    }

    private fun applyState(next: JasmineState) {
        val prev = state
        state = next
        OverlayTrace.log("STATE $prev -> $next (chatView=${chatView != null})")
        bus.setState(next)
        val isPet = next == JasmineState.PET_CHAT
        jasmineView.petMode = isPet
        jasmineView.ghostMode = next == JasmineState.GHOST
        resizeJasmineWindow(isPet)
        if (isPet) startPetIdle() else stopPetIdle()
        if (prev == JasmineState.PET_CHAT && !isPet) hideChat()
        if (next == JasmineState.CAPTURE) {
            hideDroplets()
            hideChat()
            hideResult()
            hidePersonaPicker()
            hideWordCandidates()
        }
        if (next == JasmineState.DROPLETS) hideResult()
        if (next == JasmineState.GHOST) {
            hideDroplets()
            hideResult()
            hidePersonaPicker()
            hideWordCandidates()
        }
        jasmineView.visibility = View.VISIBLE
        if (next == JasmineState.GHOST) raiseJasmine()
    }

    /** 小茉莉形态下窗口只比角色大一点（126dp），退出时恢复 58dp；以原窗口中心为锚点 */
    private fun resizeJasmineWindow(pet: Boolean) {
        val base = if (pet) 126 else 58
        val target = sizeDp((base * settings.current().jasmineSize).roundToInt())
        if (jasmineParams.width == target && jasmineParams.height == target) return
        val cx = jasmineParams.x + jasmineParams.width / 2
        val cy = jasmineParams.y + jasmineParams.height / 2
        jasmineParams.width = target
        jasmineParams.height = target
        jasmineParams.x = (cx - target / 2).coerceIn(0, maxOf(0, screenWidth() - target))
        jasmineParams.y = (cy - target / 2).coerceIn(safeTop(), maxOf(safeTop(), screenHeight() - target))
        runCatching { wm.updateViewLayout(jasmineView, jasmineParams) }
    }

    private fun startPetIdle() {
        petIdle.start(scope, jasmineView.isJasmine)
        if (petMotionJob?.isActive == true) return
        petMotionJob = scope.launch {
            petIdle.motion.collect { motion ->
                if (state == JasmineState.PET_CHAT) {
                    jasmineView.petMotion = motion
                    when (motion) {
                        PetMotion.IDLE -> Unit
                        PetMotion.SHY -> Haptics.shy(this@JasmineOverlayService)
                        else -> Haptics.idleMotion(this@JasmineOverlayService)
                    }
                }
            }
        }
    }

    private fun stopPetIdle() {
        petIdle.stop()
        petMotionJob?.cancel()
        petMotionJob = null
        jasmineView.petMotion = PetMotion.IDLE
    }

    /**
     * 把茉莉/小茉莉窗口重新放到所有浮窗面板最上层。
     * TYPE_APPLICATION_OVERLAY 窗口的 Z 序由 addView 顺序决定，后加入的对话/结果面板会盖住它；
     * 重新 addView 后小茉莉浮在对话/结果之上，单击、双击、长按和拖动才能继续命中。
     */
    private fun raiseJasmine() {
        if (!::jasmineView.isInitialized) return
        if (jasmineView.isAttachedToWindow) {
            runCatching { wm.removeView(jasmineView) }
        }
        runCatching { wm.addView(jasmineView, jasmineParams) }
    }

    /** 单击进入小茉莉形态：茉莉花原位变身并展开对话浮窗（窗口可拖可缩放） */
    private fun openPetChat() {
        if (state != JasmineState.PET_CHAT) applyState(JasmineState.PET_CHAT)
        hideDroplets()
        hideResult()
        hidePersonaPicker()
        reloadChatMessages()
        refreshPersonaName()
        val view = chatView ?: createOverlayComposeView().also { chatView = it }
        view.setContent { OverlaySelectionToolbar { petChatContent() } }
        if (view.parent == null) {
            val params = chatParams ?: overlayParams(petChatWidth(), petChatHeight(), petChatX(), petChatY(), focusable = true).apply {
                softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
            }
            clampPanelParams(params, sizeDp(240), sizeDp(240))
            chatParams = params
            val targetAlpha = panelAlpha()
            view.scaleX = 0.9f; view.scaleY = 0.9f; view.alpha = targetAlpha * 0.2f
            val added = runCatching { wm.addView(view, params) }.isSuccess
            if (!added) {
                removeOverlayView(view)
                chatView = null
                applyState(JasmineState.DEFAULT)
                Toast.makeText(this, bi("对话浮窗打开失败，请重试", "Could not open the chat overlay. Try again."), Toast.LENGTH_SHORT).show()
                return
            }
            ValueAnimator.ofFloat(0.9f, 1f).apply {
                duration = 240L
                interpolator = DecelerateInterpolator()
                addUpdateListener {
                    val v = it.animatedValue as Float
                    view.scaleX = v
                    view.scaleY = v
                    view.alpha = targetAlpha * v
                }
                start()
            }
        }
        raiseJasmine()
    }

    @Composable
    private fun petChatContent() {
        val s by settings.settings.collectAsState()
        val active = chatSessions.firstOrNull { it.id == activeSessionId }
        val partial = active?.let { chatStreams[it.id] }
        val persona = activePersona
        val profile = active?.selectedProfile(s.modelProfiles)
        val context = remember(active?.messages, persona.systemPrompt, s.contextK, profile) {
            ChatContext(active?.messages.orEmpty(), persona.systemPrompt + CHAT_FORMAT_SUFFIX,
                s.contextK, profile?.contextTokens, profile?.allowFullContext == true)
        }
        val ordered = remember(chatSessions, s.chatSort, s.chatAscending) {
            sortedChats(chatSessions, s.chatSort, s.chatAscending)
        }
        PetChatPanel(
            messages = active?.messages.orEmpty(),
            personaName = persona.displayName(),
            busy = partial != null,
            streaming = partial.orEmpty(),
            thinkingMode = Prompts.normalizeThinking(active?.thinkingMode),
            profiles = s.modelProfiles,
            selectedProfile = profile,
            ready = active != null && pendingChatEdits == 0 && loadedPersonaId == s.activePersonaId,
            darkMode = s.darkMode,
            overlayBackground = s.overlayBackground,
            overlayColor = s.effectiveOverlayColor,
            overlayFontScale = s.overlayFontScale,
            overlayFontFamily = s.overlayFontFamily,
            overlayFontWeight = s.overlayFontWeight,
            onCopyMessage = { text ->
                Haptics.tap(this@JasmineOverlayService)
                copyPlainText(text, bi("聊天消息", "Message"))
            },
            onSend = { text -> sendPetMessage(active, text, context, persona, profile, s.contextK) },
            sessions = ordered,
            contextK = s.contextK,
            usage = context::usage,
            chatSort = s.chatSort,
            chatAscending = s.chatAscending,
            onSort = { sort, ascending ->
                settings.update { it.copy(chatSort = sort, chatAscending = ascending) }
            },
            onRenameSession = { id, title ->
                editChat {
                    val saved = rename(id, title)
                    val shown = chatSessions.firstOrNull { it.id == id }
                    if (saved == null || shown == null) {
                        chatNotice(bi("无法重命名，请检查会话和名称", "Cannot rename this chat. Check the name and try again."))
                    } else replaceSession(shown.copy(title = saved.title, titleEdited = saved.titleEdited))
                }
            },
            activeSessionId = active?.id,
            onClose = { Haptics.tap(this); hideChat() },
            onSwitchPersona = { showPersonaPicker() },
            onPickProfile = { id -> active?.let { pickChoice(it.id, modelProfileId = id) } },
            onPickThinking = { id -> active?.let { pickChoice(it.id, thinkingMode = id) } },
            onNewChat = {
                val defaults = settings.current()
                reloadChatMessages { create(defaults.activePersonaId, defaults).id }
            },
            onSelectSession = { id -> reloadChatMessages { id } },
            onDeleteSession = { id ->
                reloadChatMessages {
                    delete(id)
                    chatStreams.remove(id)
                    activeSessionId.takeUnless { it == id }
                }
            },
            onClearMessages = {
                if (active != null && active.id !in chatStreams) {
                    reloadChatMessages { clearMessages(active.id); activeSessionId }
                } else chatNotice(bi("请等当前回复结束再清空", "Wait for the reply before clearing this chat."))
            },
            onMoveBy = { dx, dy -> movePanel(chatView, chatParams, dx, dy) },
            onResizeBy = { dx, dy -> resizePanel(chatView, chatParams, dx, dy, sizeDp(240), sizeDp(240)) },
        )
    }

    private fun sendPetMessage(
        active: ChatSession?, text: String, budget: ChatContext, shownPersona: Persona,
        shownProfile: ModelProfile?, shownContextK: Int,
    ): Boolean {
        // 键盘发送和按钮都要校验当前画面，不能把旧画面的输入交给刚切换的会话。
        if (active == null || pendingChatEdits != 0 || active.id != activeSessionId ||
            active.id in chatStreams || chatSessions.none { it == active }) return false
        val s = settings.current()
        val profile = active.selectedProfile(s.modelProfiles)
        if (profile == null) {
            chatNotice(if (s.modelProfiles.isEmpty()) bi("请先在应用设置中添加模型配置", "Add a model profile in Settings first.") else bi("请为此会话重新选择模型配置", "Choose another model profile for this chat."))
            return false
        }
        if (loadedPersonaId != s.activePersonaId || activePersona != shownPersona ||
            profile != shownProfile || s.contextK != shownContextK) return false
        if (budget.usage(text).tooLong) {
            chatNotice(bi("输入或人格提示过长，请缩短后重试", "Shorten your message or persona prompt."))
            return false
        }
        val request = AppBus.Event.PetSend(
            contextK = s.contextK, personaId = s.activePersonaId,
            text = text, sessionId = active.id, modelProfileId = profile.id,
            thinkingMode = Prompts.normalizeThinking(active.thinkingMode),
        )
        petIdle.notice()
        jasmineView.say("")
        val user = ChatMessage(content = text, personaId = s.activePersonaId)
        replaceSession(active.copy(messages = active.messages + user))
        chatStreams[active.id] = ""
        bus.emit(request)
        return true
    }

    private fun pickChoice(id: String, modelProfileId: String? = null, thinkingMode: String? = null) {
        if (id != activeSessionId) return
        editChat {
            val saved = updateChoice(id, modelProfileId, thinkingMode)
            val displayed = chatSessions.firstOrNull { it.id == id }
            if (saved == null || displayed == null) {
                chatNotice(bi("会话或配置已失效，请重新选择", "Chat or profile unavailable. Choose again."))
            } else {
                // 不覆盖还在排队、尚未落盘的本地发送气泡。
                replaceSession(displayed.copy(modelProfileId = saved.modelProfileId, thinkingMode = saved.thinkingMode))
            }
        }
    }

    private fun replaceSession(session: ChatSession) {
        chatSessions = chatSessions.map { if (it.id == session.id) session else it }
    }

    /** 所有浮窗读写按操作顺序完成，慢查询不可在用户切换后再改回原会话。 */
    private fun editChat(action: suspend ChatStore.() -> Unit) {
        pendingChatEdits++
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                chatEdits.withLock { MainApp.container(this@JasmineOverlayService).chats.action() }
            } catch (_: IOException) {
                chatNotice(bi("读写本地会话失败，请重试", "Could not access local chats. Try again."))
            } finally {
                pendingChatEdits--
            }
        }
    }

    private fun reloadChatMessages(select: suspend ChatStore.() -> String? = { bus.activeSessionId.value }) {
        editChat {
            val requested = select()
            val all = sessions()
            val selected = all.firstOrNull { it.id == requested } ?: activeOrDefault(null)
            if (activeSessionId != selected.id) jasmineView.say("")
            chatSessions = all.ifEmpty { listOf(selected) }
            activeSessionId = selected.id
            bus.setActiveSession(selected.id)
        }
    }

    private fun chatNotice(text: String) {
        Toast.makeText(this, text, Toast.LENGTH_SHORT).show()
    }

    /** 浮窗内人格快速切换（DIY 编辑在 App 内完成） */
    private fun showPersonaPicker() {
        refreshPersonaName()
        hidePersonaPicker()
        val dark = settings.current().darkMode
        val params = personaPickerParams
            ?: overlayParams(sizeDp(220), sizeDp(280), petChatX(), petChatY(), focusable = false).also {
                personaPickerParams = it
            }
        val view = createOverlayComposeView().apply {
            setContent {
                OverlaySelectionToolbar {
                val s = settings.current()
                val accent = ComposeColor(s.effectiveOverlayColor)
                OverlayTypography(s.overlayFontScale, s.overlayFontFamily, s.overlayFontWeight) {
                Card(
                    modifier = Modifier.panelDrag { dx, dy ->
                        movePanel(personaPickerView, personaPickerParams, dx, dy)
                    }.panelBackground(
                        s.overlayBackground,
                        if (dark) ComposeColor(0xE61D3028) else ComposeColor(0xEEFFFFFF),
                        if (dark) ComposeColor(0xD114221C) else ComposeColor(0xDCF3FAF6),
                    ),
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(containerColor = ComposeColor.Transparent),
                ) {
                    Column(Modifier.padding(12.dp)) {
                        SelectionContainer {
                            Column {
                                Text(bi("选择茉莉人设", "Choose a persona"), fontSize = 14.sp, fontWeight = FontWeight.Bold, color = accent)
                                Text(bi("在 App「人格设定」里可 DIY 自定义", "Customize in the Persona tab."), fontSize = 11.sp, color = ComposeColor(0xFF5B776A))
                            }
                        }
                        pickerPersonas.forEach { persona ->
                            Text(
                                persona.displayName(), fontSize = 13.sp, color = accent,
                                modifier = Modifier
                                    .padding(vertical = 6.dp)
                                    .clickable {
                                        Haptics.droplet(this@JasmineOverlayService)
                                        selectPersona(persona.id)
                                    },
                            )
                        }
                    }
                }
                }
                }
            }
        }
        personaPickerView = view
        view.alpha = panelAlpha()
        if (runCatching { wm.addView(view, params) }.isSuccess) {
            raiseJasmine()
        }
    }

    private fun selectPersona(id: String) {
        settings.update { it.copy(activePersonaId = id) }
        refreshPersonaName()
        hidePersonaPicker()
    }

    @SuppressLint("InflateParams")
    private fun showDroplets() {
        applyState(JasmineState.DROPLETS)
        hideResult()
        hideDroplets()
        hideWordCandidates()
        wordCandidates.clear()
        val view = DropletView(
            this,
            onChoose = { mode ->
                val bitmap = currentRegionBitmap
                val ocr = currentRegionOcr
                currentRegionBitmap = null
                currentRegionOcr = null
                hideDroplets()
                if (bitmap != null) {
                    bus.emit(AppBus.Event.DropletChosen(mode, bitmap, ocr))
                } else {
                    Toast.makeText(this@JasmineOverlayService, bi("截图已失效，请重新双击框选", "Capture expired. Double-tap to select again."), Toast.LENGTH_SHORT).show()
                }
            },
            onCancel = { closeAllPanels() },
        )
        dropletView = view
        view.alpha = panelAlpha()
        val params = overlayParams(sizeDp(252), sizeDp(88), dropletX(), dropletY(), focusable = false)
        if (runCatching { wm.addView(view, params) }.isSuccess) {
            raiseJasmine()
        }
    }

    @SuppressLint("InflateParams")
    private fun showResult(title: String, body: String, mode: ResultMode = ResultMode.PLAIN) {
        hideDroplets()
        hideWordCandidates()
        hideChat()
        jasmineView.visibility = View.VISIBLE
        resultTitle.value = title
        resultBody.value = OverlayResult(body, mode)
        resultDark.value = settings.current().darkMode
        val view = resultView ?: createOverlayComposeView().also { resultView = it }
        view.setContent { OverlaySelectionToolbar { resultContentFull() } }
        if (view.parent == null) {
            val params = resultParams ?: overlayParams(resultWidth(), resultHeight(), resultX(), resultY(), focusable = false)
            clampPanelParams(params, sizeDp(230), sizeDp(220))
            resultParams = params
            if (runCatching { wm.addView(view, params) }.isSuccess) {
                raiseJasmine()
            }
        }
        val targetAlpha = panelAlpha()
        view.alpha = 0f; view.translationY = 16f
        view.animate().alpha(targetAlpha).translationY(0f).setDuration(220L)
            .setInterpolator(DecelerateInterpolator()).start()
    }

    @Composable
    private fun resultContentFull() {
        resultContent(
            onMoveBy = { dx, dy -> movePanel(resultView, resultParams, dx, dy) },
            onResizeBy = { dx, dy -> resizePanel(resultView, resultParams, dx, dy, sizeDp(230), sizeDp(220)) },
        )
    }

    @Composable
    private fun resultContent(
        onMoveBy: (Int, Int) -> Unit,
        onResizeBy: (Int, Int) -> Unit,
    ) {
        val s = settings.current()
        OverlayTypography(s.overlayFontScale, s.overlayFontFamily, s.overlayFontWeight) {
        val dark = resultDark.value
        val result = resultBody.value
        val glassTop = if (dark) ComposeColor(0xE61D3028) else ComposeColor(0xEBFFFFFF)
        val glassBottom = if (dark) ComposeColor(0xD114221C) else ComposeColor(0xD9F3FAF6)
        val borderColor = if (dark) ComposeColor(0x33FFFFFF) else ComposeColor(0xB8FFFFFF)
        val fg = if (dark) ComposeColor(0xFFEAF6F0) else ComposeColor(0xFF1B3A2F)
        val sub = if (dark) ComposeColor(0xFFA6CFBD) else ComposeColor(0xFF6B877A)
        val accent = if (dark) blendColor(ComposeColor(s.effectiveOverlayColor), ComposeColor.White, 0.45f)
            else ComposeColor(s.effectiveOverlayColor)
        Box(
            Modifier.fillMaxSize()
                .panelDrag(onMoveBy)
                .clip(RoundedCornerShape(26.dp))
                .panelBackground(s.overlayBackground, glassTop, glassBottom)
                .border(1.dp, borderColor, RoundedCornerShape(26.dp))
                .padding(horizontal = 18.dp, vertical = 16.dp),
        ) {
            Column(Modifier.fillMaxSize()) {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        Modifier.size(8.dp).clip(CircleShape)
                            .background(if (dark) ComposeColor(0xFF7FE0B6) else ComposeColor(0xFF38A17D)),
                    )
                    Spacer(Modifier.size(8.dp))
                    Text(
                        resultTitle.value,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold,
                        color = accent,
                        modifier = Modifier.weight(1f),
                        maxLines = 1,
                    )
                    ResultCopyButton(
                        label = if (result.mode == ResultMode.PLAIN) bi("复制", "Copy") else bi("复制答案", "Copy answer"),
                        text = result.primaryCopy,
                        color = sub,
                    )
                    Spacer(Modifier.size(6.dp))
                    Box(
                        Modifier.size(30.dp).clip(CircleShape)
                            .background(if (dark) ComposeColor(0x22FFFFFF) else ComposeColor(0x14000000))
                            .clickable { Haptics.tap(this@JasmineOverlayService); closeAllPanels() },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text("×", fontSize = 17.sp, color = sub)
                    }
                }
                Spacer(Modifier.height(10.dp))
                Column(
                    Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()),
                ) {
                    SelectionContainer {
                        if (result.parsed != null) {
                            SolveResultContent(result, fg = fg, sub = sub, accent = accent)
                        } else {
                            Text(
                                result.text,
                                fontSize = 14.sp,
                                color = fg,
                                lineHeight = 22.sp,
                            )
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
                Text(bi("内容由 AI 生成 · 仅供参考", "AI-generated · Verify before use"), fontSize = 10.sp, color = sub)
            }
            Box(
                Modifier
                    .align(Alignment.BottomEnd)
                    .size(28.dp)
                    .pointerInput(Unit) {
                        detectDragGestures { change, drag ->
                            change.consume()
                            onResizeBy(drag.x.roundToInt(), drag.y.roundToInt())
                        }
                    },
                contentAlignment = Alignment.Center,
            ) {
                Text("◢", fontSize = 12.sp, color = sub.copy(alpha = 0.55f))
            }
        }
        }
    }

    @Composable
    private fun ResultCopyButton(label: String, text: String?, color: ComposeColor) {
        Text(
            label, fontSize = 12.sp, color = if (text == null) color.copy(alpha = 0.5f) else color,
            modifier = Modifier.clip(RoundedCornerShape(12.dp))
                .background(if (resultDark.value) ComposeColor(0x22FFFFFF) else ComposeColor(0x12000000))
                .clickable(enabled = text != null) {
                    if (text != null) {
                        Haptics.tap(this@JasmineOverlayService)
                        copyPlainText(text, bi("茉莉结果", "Jasmine result"))
                    }
                }
                .padding(horizontal = 9.dp, vertical = 5.dp),
        )
    }

    @Composable
    private fun SolveResultContent(result: OverlayResult, fg: ComposeColor, sub: ComposeColor, accent: ComposeColor) {
        val parsed = result.parsed ?: return
        var expanded by remember(result) { mutableStateOf(false) }
        val answer = remember(parsed.answer) { SolveResultParser.normalizeMathDelimiters(parsed.answer) }
        val solution = remember(parsed.solution) { SolveResultParser.normalizeMathDelimiters(parsed.solution.orEmpty()) }
        Column(Modifier.fillMaxWidth()) {
            if (answer.isNotBlank()) {
                Text(bi("答案", "Answer"), fontSize = 12.sp, fontWeight = FontWeight.Bold, color = accent)
                Spacer(Modifier.height(6.dp))
                MathRichText(text = answer, color = fg, fontSize = 16.sp, lineHeight = 26.sp)
                Spacer(Modifier.height(12.dp))
            } else {
                Text(if (solution.isBlank()) bi("暂无答案", "No answer yet") else bi("见下方解析", "See the explanation below"), fontSize = 14.sp, color = sub)
                Spacer(Modifier.height(12.dp))
            }
            if (solution.isNotBlank()) {
                Box(
                    Modifier.fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(if (resultDark.value) ComposeColor(0x22FFFFFF) else ComposeColor(0x0D2F8F6A))
                        .clickable { Haptics.tap(this@JasmineOverlayService); expanded = !expanded }
                        .padding(horizontal = 12.dp, vertical = 9.dp),
                ) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            if (expanded) bi("收起解析", "Hide explanation") else bi("展开解析", "Show explanation"),
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                            color = accent,
                            modifier = Modifier.weight(1f),
                        )
                        Text(if (expanded) "▲" else "▼", fontSize = 10.sp, color = sub)
                    }
                }
                if (expanded) {
                    Spacer(Modifier.height(8.dp))
                    DisableSelection { ResultCopyButton(bi("复制全文", "Copy all"), result.fullCopy, accent) }
                    Spacer(Modifier.height(8.dp))
                    MathRichText(text = solution, color = fg, fontSize = 14.sp, lineHeight = 23.sp)
                }
            }
        }
    }

    /** 查词候选面板：只在框选结果内挑词，用户点击后才请求解释 */
    private fun showWordCandidates() {
        // 对话/结果让位给候选面板
        hideResult()
        val view = wordView ?: createOverlayComposeView().also { wordView = it }
        view.setContent {
            OverlaySelectionToolbar {
                wordCandidateContent(
                    onMoveBy = { dx, dy -> movePanel(wordView, wordParams, dx, dy) },
                    onResizeBy = { dx, dy -> resizePanel(wordView, wordParams, dx, dy, sizeDp(220), sizeDp(180)) },
                )
            }
        }
        val rows = (wordCandidates.size + 1) / 2
        val heightDp = ((146 + rows * 52) * settings.current().panelSize).roundToInt().coerceIn(210, 520)
        val w = panelWidth(330)
        val x = (screenWidth() - w) / 2
        val y = (jasmineParams.y + sizeDp(80)).coerceIn(safeTop(), maxOf(safeTop(), screenHeight() - sizeDp(heightDp)))
        val params = wordParams ?: overlayParams(w, sizeDp(heightDp), x, y, focusable = false).also { wordParams = it }
        clampPanelParams(params, sizeDp(220), sizeDp(180))
        view.alpha = panelAlpha()
        if (view.parent != null) runCatching { wm.removeView(view) }
        if (runCatching { wm.addView(view, params) }.isSuccess) {
            raiseJasmine()
        } else {
            removeOverlayView(view)
            wordView = null
        }
    }

    @Composable
    private fun wordCandidateContent(
        onMoveBy: (Int, Int) -> Unit,
        onResizeBy: (Int, Int) -> Unit,
    ) {
        val s = settings.current()
        OverlayTypography(s.overlayFontScale, s.overlayFontFamily, s.overlayFontWeight) {
        val dark = s.darkMode
        val glassTop = if (dark) ComposeColor(0xE61D3028) else ComposeColor(0xEEFFFFFF)
        val glassBottom = if (dark) ComposeColor(0xD114221C) else ComposeColor(0xDCF3FAF6)
        val borderColor = if (dark) ComposeColor(0x33FFFFFF) else ComposeColor(0xB8FFFFFF)
        val fg = if (dark) ComposeColor(0xFFEAF6F0) else ComposeColor(0xFF1B3A2F)
        val sub = if (dark) ComposeColor(0xFFA6CFBD) else ComposeColor(0xFF6B877A)
        val accent = if (dark) blendColor(ComposeColor(s.effectiveOverlayColor), ComposeColor.White, 0.45f)
            else ComposeColor(s.effectiveOverlayColor)
        val chipBg = if (dark) ComposeColor(0x1FFFFFFF) else ComposeColor(0x14000000)
        Box(
            Modifier.fillMaxSize()
                .panelDrag(onMoveBy)
                .clip(RoundedCornerShape(26.dp))
                .panelBackground(s.overlayBackground, glassTop, glassBottom)
                .border(1.dp, borderColor, RoundedCornerShape(26.dp))
                .padding(horizontal = 16.dp, vertical = 14.dp),
        ) {
            Column(Modifier.fillMaxSize()) {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(bi("选择要查的词", "Choose a term"), fontSize = 15.sp, fontWeight = FontWeight.Bold, color = accent)
                        Text(bi("仅在选区文字内提取 · 专业 / 高频词优先", "Terms from your selection only"), fontSize = 10.sp, color = sub)
                    }
                    Box(
                        Modifier.clip(RoundedCornerShape(12.dp)).background(chipBg)
                            .clickable {
                                Haptics.tap(this@JasmineOverlayService)
                                copyPlainText(wordFullText.value, bi("选区文字", "Selected text"))
                            }
                            .padding(horizontal = 9.dp, vertical = 5.dp),
                        contentAlignment = Alignment.Center,
                    ) { Text(bi("复制", "Copy"), fontSize = 11.sp, color = sub) }
                    Spacer(Modifier.size(6.dp))
                    Box(
                        Modifier.size(28.dp).clip(CircleShape).background(chipBg)
                            .clickable { Haptics.tap(this@JasmineOverlayService); closeAllPanels() },
                        contentAlignment = Alignment.Center,
                    ) { Text("×", fontSize = 16.sp, color = sub) }
                }
                Spacer(Modifier.height(8.dp))
                Column(
                    Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()),
                ) {
                    wordCandidates.chunked(2).forEach { row ->
                        Row(
                            Modifier.fillMaxWidth().padding(vertical = 4.dp),
                            horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp),
                        ) {
                            row.forEach { term ->
                                Box(
                                    Modifier.weight(1f)
                                        .clip(RoundedCornerShape(14.dp))
                                        .background(chipBg)
                                        .border(1.dp, borderColor, RoundedCornerShape(14.dp))
                                        .clickable {
                                            Haptics.droplet(this@JasmineOverlayService)
                                            val full = wordFullText.value
                                            hideWordCandidates()
                                            showResult("茉莉", "正在查词…")
                                            bus.emit(AppBus.Event.ExplainRequest(term, full, null))
                                        }
                                        .padding(horizontal = 10.dp, vertical = 11.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(term, fontSize = 13.sp, color = fg, maxLines = 2)
                                }
                            }
                            if (row.size == 1) Spacer(Modifier.weight(1f))
                        }
                    }
                }
                Spacer(Modifier.height(6.dp))
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = androidx.compose.foundation.layout.Arrangement.End,
                ) {
                    Box(
                        Modifier.clip(RoundedCornerShape(50)).background(chipBg)
                            .clickable { closeAllPanels() }
                            .padding(horizontal = 14.dp, vertical = 6.dp),
                    ) { Text("取消", fontSize = 11.sp, color = sub) }
                    Spacer(Modifier.size(8.dp))
                    Box(
                        Modifier
                            .size(26.dp)
                            .pointerInput(Unit) {
                                detectDragGestures { change, drag ->
                                    change.consume()
                                    onResizeBy(drag.x.roundToInt(), drag.y.roundToInt())
                                }
                            },
                        contentAlignment = Alignment.Center,
                    ) { Text("◢", fontSize = 12.sp, color = sub.copy(alpha = 0.55f)) }
                }
            }
        }
        }
    }

    private fun hideWordCandidates() {
        removeOverlayView(wordView)
        wordView = null
    }

    private fun hideDroplets() {
        dropletView?.let { runCatching { wm.removeView(it) } }
        dropletView = null
    }

    private fun hideChat() {
        removeOverlayView(chatView)
        chatView = null
    }

    private fun hideResult() {
        removeOverlayView(resultView)
        resultView = null
    }

    private fun hidePersonaPicker() {
        removeOverlayView(personaPickerView)
        personaPickerView = null
    }

    /** 创建带生命周期的浮窗 ComposeView，避免 WindowManager 浮窗首帧组合崩溃 */
    private fun createOverlayComposeView(): ComposeView {
        val view = ComposeView(this)
        val owner = OverlayLifecycleOwner()
        OverlayOwnerHelper.install(view, owner)
        overlayOwners[view] = owner
        return view
    }

    private fun removeOverlayView(view: View?) {
        if (view == null) return
        runCatching { wm.removeView(view) }
        overlayOwners.remove(view)?.destroy()
    }

    private fun copyPlainText(text: String, label: String) {
        if (text.isBlank()) return
        val copied = runCatching {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText(label, text))
        }.isSuccess
        Toast.makeText(this, if (copied) "已复制" else "复制失败，请重试", Toast.LENGTH_SHORT).show()
    }

    private fun closeAllPanels() {
        hideDroplets()
        hideChat()
        hideResult()
        hidePersonaPicker()
        hideWordCandidates()
        currentRegionBitmap = null
        currentRegionOcr = null
        wordCandidates.clear()
        jasmineView.visibility = View.VISIBLE
        val restore = captureReturnState
        when {
            restore != JasmineState.DEFAULT &&
                (state == JasmineState.DROPLETS || state == JasmineState.CAPTURE) -> {
                captureReturnState = JasmineState.DEFAULT
                applyState(restore)
            }
            state == JasmineState.DROPLETS || state == JasmineState.CAPTURE -> applyState(JasmineState.DEFAULT)
            state == JasmineState.PET_CHAT -> Unit // 关闭对话但保持小茉莉形态
        }
    }

    /** 整个浮窗任意位置都可拖动（按钮/输入框仍保留点击；滚动内容优先滚动） */
    private fun Modifier.panelDrag(onMoveBy: (Int, Int) -> Unit): Modifier =
        this.pointerInput(Unit) {
            detectDragGestures { change, drag ->
                change.consume()
                onMoveBy(drag.x.roundToInt(), drag.y.roundToInt())
            }
        }

    /** 拖动浮窗：实时更新 WindowManager.LayoutParams，窗口可随意移动 */
    private fun movePanel(view: View?, params: WindowManager.LayoutParams?, dx: Int, dy: Int) {
        if (view == null || params == null) return
        params.x = (params.x + dx).coerceIn(0, maxOf(0, screenWidth() - params.width))
        params.y = (params.y + dy).coerceIn(safeTop(), maxOf(safeTop(), screenHeight() - params.height))
        runCatching { wm.updateViewLayout(view, params) }
    }

    /** 拖动右下角：实时放大/缩小窗口，实时更新位置并做边界约束 */
    private fun resizePanel(
        view: View?,
        params: WindowManager.LayoutParams?,
        dx: Int,
        dy: Int,
        minW: Int,
        minH: Int,
    ) {
        if (view == null || params == null) return
        params.width = (params.width + dx).coerceIn(minW, maxOf(minW, screenWidth()))
        params.height = (params.height + dy).coerceIn(minH, maxOf(minH, screenHeight()))
        params.x = params.x.coerceIn(0, maxOf(0, screenWidth() - params.width))
        params.y = params.y.coerceIn(safeTop(), maxOf(safeTop(), screenHeight() - params.height))
        runCatching { wm.updateViewLayout(view, params) }
    }

    private fun clampPanelParams(params: WindowManager.LayoutParams, minW: Int, minH: Int) {
        params.width = params.width.coerceIn(minW, maxOf(minW, screenWidth()))
        params.height = params.height.coerceIn(minH, maxOf(minH, screenHeight()))
        params.x = params.x.coerceIn(0, maxOf(0, screenWidth() - params.width))
        params.y = params.y.coerceIn(safeTop(), maxOf(safeTop(), screenHeight() - params.height))
    }

    private fun dragBy(dx: Int, dy: Int) {
        jasmineParams.x += dx
        jasmineParams.y += dy
        runCatching { wm.updateViewLayout(jasmineView, jasmineParams) }
    }

    private fun snapToEdge() {
        val margin = safeMargin()
        val size = jasmineParams.width
        val mid = screenWidth() / 2
        val left = jasmineParams.x + size / 2 < mid
        jasmineParams.x = if (left) margin else maxOf(margin, screenWidth() - size - margin)
        jasmineParams.y = jasmineParams.y.coerceIn(
            safeTop(),
            maxOf(safeTop(), screenHeight() - size - margin),
        )
        runCatching { wm.updateViewLayout(jasmineView, jasmineParams) }
        Haptics.snap(this)
    }

    private fun safeTop(): Int {
        val statusBar = resources.getIdentifier("status_bar_height", "dimen", "android")
            .let { if (it > 0) resources.getDimensionPixelSize(it) else sizeDp(24) }
        return statusBar + sizeDp(12)
    }
    private fun safeMargin(): Int = sizeDp(10)
    private fun panelWidth(targetDp: Int): Int {
        val scaled = (targetDp * settings.current().panelSize).roundToInt()
        return (screenWidth() * 0.88f).toInt().coerceAtMost(sizeDp(scaled))
    }

    private fun initialX(): Int = screenWidth() - sizeDp(58) - safeMargin()
    private fun initialY(): Int = (screenHeight() / 3).coerceAtLeast(safeTop())

    private fun petChatWidth(): Int = panelWidth(320)
    private fun panelAlpha(): Float = settings.current().panelAlpha.coerceIn(0.25f, 1f)
    private fun petChatHeight(): Int {
        val k = settings.current().panelSize.coerceIn(0.8f, 1.25f)
        return (screenHeight() * 0.62f * k).toInt().coerceIn(sizeDp(300), sizeDp(560))
    }
    private fun petChatX(): Int = (screenWidth() - petChatWidth()) / 2
    private fun petChatY(): Int = (screenHeight() - petChatHeight()) / 2
    private fun dropletX(): Int = (screenWidth() - sizeDp(252)) / 2
    private fun dropletY(): Int = (jasmineParams.y + sizeDp(68)).coerceIn(safeTop(), screenHeight() - sizeDp(110))
    private fun resultWidth(): Int = panelWidth(320)
    private fun resultHeight(): Int {
        val k = settings.current().panelSize.coerceIn(0.8f, 1.25f)
        return (screenHeight() * 0.66f * k).toInt().coerceIn(sizeDp(300), sizeDp(680))
    }
    private fun resultX(): Int = (screenWidth() - resultWidth()) / 2
    private fun resultY(): Int = (screenHeight() - resultHeight()) / 2

    private fun overlayParams(w: Int, h: Int, x: Int, y: Int, focusable: Boolean): WindowManager.LayoutParams =
        WindowManager.LayoutParams(
            w, h,
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            else WindowManager.LayoutParams.TYPE_PHONE,
            (if (focusable) 0 else WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE) or
                // 可聚焦的对话浮窗必须允许窗口外触摸透传，否则聊天打开时
                // 茉莉本体和其他 App 都收不到触摸事件。
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            this.x = x
            this.y = y
        }

    private fun screenWidth(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) wm.currentWindowMetrics.bounds.width()
        else resources.displayMetrics.widthPixels

    private fun screenHeight(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) wm.currentWindowMetrics.bounds.height()
        else resources.displayMetrics.heightPixels

    private fun sizeDp(dp: Int): Int = (dp * resources.displayMetrics.density).toInt()

    private fun buildNotification(): Notification {
        val pi = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(this, MainApp.CHANNEL_OVERLAY)
            .setSmallIcon(R.drawable.ic_jasmine)
            .setContentTitle(bi(getString(R.string.overlay_notification_title), "Jasmine is running"))
            .setContentText(bi(getString(R.string.overlay_notification_text), "Tap to open molidx settings"))
            .setContentIntent(pi)
            .setOngoing(true)
            .build()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        scope.cancel()
        captureReturnState = JasmineState.DEFAULT
        closeAllPanels()
        applyState(JasmineState.DEFAULT)
        jasmineView.cancelPendingGestures()
        runCatching { wm.removeView(jasmineView) }
        // 停止截屏会话，避免浮窗关闭后仍持续录屏与占用投影资源
        runCatching { stopService(Intent(this, com.molidx.capture.CaptureService::class.java)) }
        MainApp.lastOverlayService = null
        bus.setOverlayRunning(false)
        bus.setState(JasmineState.DEFAULT)
        super.onDestroy()
    }

    companion object {
        private const val NOTIFICATION_ID = 1001
        /** 框选结果暂存（位图在 CaptureService → 浮窗水滴间传递） */
        @Volatile
        var pendingBitmap: android.graphics.Bitmap? = null
        @Volatile
        var pendingOcr: String? = null

        fun resetCaptureState() {
            MainApp.lastOverlayService?.resetCaptureStateInternal()
        }

        fun hasPermission(context: Context): Boolean =
            Build.VERSION.SDK_INT < Build.VERSION_CODES.M || Settings.canDrawOverlays(context)

        fun start(context: Context) {
            if (!hasPermission(context)) return
            val intent = Intent(context, JasmineOverlayService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) context.startForegroundService(intent)
            else context.startService(intent)
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, JasmineOverlayService::class.java))
        }
    }
}
