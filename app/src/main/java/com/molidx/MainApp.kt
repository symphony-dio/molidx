package com.molidx

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.graphics.Bitmap
import android.os.Build
import com.molidx.data.CardStore
import com.molidx.data.ChatStore
import com.molidx.data.PersonaStore
import com.molidx.data.SettingsStore
import com.molidx.data.SkinLibraryStore
import com.molidx.overlay.DropletMode
import com.molidx.overlay.JasmineState
import com.molidx.overlay.CubismBackend
import com.molidx.ui.bi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow

/** 应用级容器：共享存储与跨模块事件总线（各服务同进程） */
class AppContainer(context: Context) {
    val cardStore = CardStore(context)
    val settings = SettingsStore(context)
    val skins = SkinLibraryStore(context, settings, CubismBackend.available)
    val personas = PersonaStore(context)
    val chats = ChatStore(context.filesDir, settings::current)
    val bus = AppBus()
}

/** 跨模块事件与状态（无障碍 / 悬浮窗 / 截屏 / UI 共享） */
class AppBus {
    sealed class Event {
        // 查词链路（保留双读法卡片）
        data class ExplainRequest(val term: String, val contextText: String?, val sense: String? = null) : Event()
        data class SelectionCaptured(val term: String, val contextText: String?, val appName: String?) : Event()
        data class ExplainResult(val term: String, val ok: Boolean, val message: String) : Event()
        object StartCapture : Event()
        object CaptureAuthorized : Event()
        data class OcrTerms(val terms: List<String>) : Event()
        data class Toast(val message: String) : Event()

        // 新链路：全浮窗桌宠对话 + 水滴二选一
        object OpenPetChat : Event()
        data class PetSend(
            val text: String, val mode: String = "pet", val sessionId: String? = null,
            val modelProfileId: String? = null, val thinkingMode: String? = null,
            val contextK: Int? = null, val personaId: String? = null,
        ) : Event()
        data class PetReply(
            val text: String, val ok: Boolean, val mode: String = "pet", val sessionId: String? = null,
            val loading: Boolean = false,
        ) : Event()
        /** 桌宠对话流式增量（已生成全文，用于即时显示，不必等思考结束） */
        data class PetDelta(val text: String, val mode: String = "pet", val sessionId: String? = null) : Event()
        /** 框选完成：携带裁剪区域位图，交给浮窗弹水滴 */
        data class RegionCaptured(val bitmap: Bitmap, val ocrText: String?) : Event()
        /** 用户点选水滴：WORD=查词，SOLVE=解题（视觉模型） */
        data class DropletChosen(val mode: DropletMode, val bitmap: Bitmap, val ocrText: String?) : Event()
        /** 查词候选：只在框选 OCR 文本内提取，由用户点选后再解释 */
        data class WordCandidates(val terms: List<String>, val fullText: String) : Event()
        data class SolveResult(val text: String, val ok: Boolean) : Event()
        /** 解题流式进度（已生成全文），界面实时刷新“正在作答”面板 */
        data class SolveProgress(val text: String) : Event()
        /** 截屏框选被取消/失败/服务销毁：浮窗需要退出 CAPTURE 状态，恢复手势 */
        object CaptureCancelled : Event()
        object DismissOverlayPanel : Event()
    }

    private val _events = MutableSharedFlow<Event>(extraBufferCapacity = 32)
    val events: SharedFlow<Event> = _events.asSharedFlow()

    private val _jasmineState = MutableStateFlow(JasmineState.DEFAULT)
    val jasmineState: StateFlow<JasmineState> = _jasmineState.asStateFlow()

    private val _currentCard = MutableStateFlow<com.molidx.shared.Card?>(null)
    val currentCard = _currentCard.asStateFlow()

    private val _overlayRunning = MutableStateFlow(false)
    val overlayRunning = _overlayRunning.asStateFlow()

    private val _activeSessionId = MutableStateFlow<String?>(null)
    val activeSessionId = _activeSessionId.asStateFlow()

    /** 无障碍最近捕获的选区，供可选「带入对话」使用 */
    var lastSelection: Pair<String, String?>? = null
    var lastSelectionTime: Long = 0L

    fun emit(event: Event) {
        _events.tryEmit(event)
    }

    fun setState(state: JasmineState) {
        _jasmineState.value = state
    }

    fun setCurrentCard(card: com.molidx.shared.Card?) {
        _currentCard.value = card
    }

    fun setOverlayRunning(running: Boolean) {
        _overlayRunning.value = running
    }

    fun setActiveSession(id: String?) {
        _activeSessionId.value = id
    }
}

class MainApp : Application() {
    lateinit var container: AppContainer
        private set
    lateinit var coordinator: ExplainCoordinator
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        com.molidx.ui.AppLanguage = container.settings.current().language
        coordinator = ExplainCoordinator(
            container.bus, container.cardStore, container.settings,
            container.personas, container.chats,
        )
        coordinator.start()
        createChannels()
    }

    private fun createChannels() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(
                CHANNEL_OVERLAY,
                bi(getString(R.string.channel_overlay), "Jasmine overlay"),
                NotificationManager.IMPORTANCE_LOW,
            ).apply { description = bi(getString(R.string.overlay_notification_text), "Tap to open molidx settings") },
        )
        nm.createNotificationChannel(
            NotificationChannel(
                CHANNEL_CAPTURE,
                bi(getString(R.string.channel_capture), "Screen capture"),
                NotificationManager.IMPORTANCE_LOW,
            ),
        )
    }

    companion object {
        const val CHANNEL_OVERLAY = "molidx_overlay"
        const val CHANNEL_CAPTURE = "molidx_capture"
        /** 当前运行的浮窗服务实例，供截屏授权取消/撤销时复位 UI */
        @Volatile
        var lastOverlayService: com.molidx.overlay.JasmineOverlayService? = null

        fun container(context: Context): AppContainer =
            (context.applicationContext as MainApp).container
    }
}
