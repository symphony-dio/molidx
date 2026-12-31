package com.molidx

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.Typography
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.molidx.a11y.MolidxAccessibilityService
import com.molidx.capture.CaptureAuthorization
import com.molidx.capture.CaptureService
import com.molidx.overlay.JasmineOverlayService
import com.molidx.shared.Card
import com.molidx.ui.CardLibraryScreen
import com.molidx.ui.ChatHistoryScreen
import com.molidx.ui.ExplanationCard
import com.molidx.ui.AppLanguage
import com.molidx.ui.appTypography
import com.molidx.ui.JasmineGreen
import com.molidx.ui.JasmineMint
import com.molidx.ui.applyUiTheme
import com.molidx.ui.bi
import com.molidx.ui.fontFamilyFor
import com.molidx.ui.rememberBackgroundImage
import com.molidx.ui.tr
import com.molidx.ui.PermissionGuide
import com.molidx.ui.PersonaScreen
import com.molidx.ui.ReviewScreen
import com.molidx.ui.SettingsScreen
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private lateinit var capturePermissionLauncher: ActivityResultLauncher<Intent>
    private lateinit var notificationLauncher: ActivityResultLauncher<String>
    private var ocrTerms = mutableStateListOf<String>()
    private val resumeSignal = MutableStateFlow(0)
    private var captureAutoStartOnGrant = false
    private val ocrSignal = MutableStateFlow(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        handleOcrTermsIntent(intent)
        val container = MainApp.container(this)
        val bus = container.bus
        val store = container.cardStore
        val coordinator = (application as MainApp).coordinator

        capturePermissionLauncher =
            registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
                if (res.resultCode == RESULT_OK && res.data != null) {
                    val auto = captureAutoStartOnGrant
                    captureAutoStartOnGrant = false
                    CaptureService.submitAuthorization(this, res.resultCode, res.data!!, auto)
                }
            }
        notificationLauncher =
            registerForActivityResult(ActivityResultContracts.RequestPermission()) {}

        // 订阅跨模块事件：Toast / 截屏授权请求 / OCR 术语列表
        lifecycleScope.launch {
            bus.events.collect { event ->
                when (event) {
                    is AppBus.Event.Toast -> Toast.makeText(this@MainActivity, event.message, Toast.LENGTH_SHORT).show()
                    is AppBus.Event.OcrTerms -> {
                        ocrTerms.clear()
                        ocrTerms.addAll(event.terms)
                        val count = event.terms.size
                        Toast.makeText(
                            this@MainActivity,
                            bi("识别到 $count 个词，点下方词条解释", "Terms found: $count. Tap a term for an explanation."),
                            Toast.LENGTH_SHORT,
                        ).show()
                    }
                    else -> Unit
                }
            }
        }

        requestNotificationPermissionIfNeeded()

        setContent {
            val overlayRunning by bus.overlayRunning.collectAsStateWithLifecycle()
            val currentCard by bus.currentCard.collectAsStateWithLifecycle()
            resumeSignal.collectAsStateWithLifecycle().value // 从系统设置返回时触发权限状态刷新
            val ocrTick by ocrSignal.collectAsStateWithLifecycle()
            var cards by remember { mutableStateOf(emptyList<Card>()) }
            var due by remember { mutableStateOf(emptyList<Card>()) }
            var tab by remember { mutableIntStateOf(0) }

            fun refresh() {
                lifecycleScope.launch {
                    cards = store.all()
                    due = store.dueToday()
                }
            }
            androidx.compose.runtime.LaunchedEffect(Unit) { refresh() }
            androidx.compose.runtime.LaunchedEffect(ocrTick) { if (ocrTick > 0) tab = 0 }

            val curSettings by container.settings.settings.collectAsStateWithLifecycle()
            LaunchedEffect(curSettings.uiThemeColor) { applyUiTheme(curSettings.uiThemeColor) }
            LaunchedEffect(curSettings.language) { AppLanguage = curSettings.language }
            val bgImage = rememberBackgroundImage(curSettings.uiBackground)
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(
                    baseDensity.density,
                    baseDensity.fontScale * curSettings.uiFontScale.coerceIn(0.85f, 1.3f),
                ),
            ) {
                MaterialTheme(typography = appTypography(curSettings.uiFontFamily)) {
                    Box(Modifier.fillMaxSize()) {
                        if (bgImage != null) {
                            Image(
                                bitmap = bgImage,
                                contentDescription = null,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize(),
                            )
                            Box(
                                Modifier.fillMaxSize().background(
                                    if (curSettings.darkMode) Brush.verticalGradient(
                                        listOf(Color.Black.copy(alpha = 0.55f), Color.Black.copy(alpha = 0.72f)),
                                    ) else Brush.verticalGradient(
                                        listOf(Color.White.copy(alpha = 0.72f), Color.White.copy(alpha = 0.86f)),
                                    ),
                                ),
                            )
                        }
                        Scaffold(
                            containerColor = Color.Transparent,
                            topBar = {
                                Column(
                                    Modifier.fillMaxWidth()
                                        .background(JasmineMint.copy(alpha = if (bgImage != null) 0.84f else 1f))
                                        .padding(horizontal = 18.dp, vertical = 12.dp),
                                ) {
                                    Text(bi("molidx · 茉莉花", "molidx · Jasmine"),
                                        color = JasmineGreen, fontWeight = FontWeight.SemiBold,
                                        style = MaterialTheme.typography.titleLarge)
                                    Text(tr("桌宠陪聊 · 浮窗查词解题 · 全在浮窗内"), color = Color(0xFF5B776A),
                                        style = MaterialTheme.typography.bodySmall)
                                }
                            },
                            bottomBar = {
                                BottomNav(tab) { idx -> tab = idx; refresh() }
                            },
                        ) { pad ->
                            Column(
                                Modifier.fillMaxSize().padding(pad).padding(horizontal = 16.dp, vertical = 10.dp)
                                    .verticalScroll(rememberScrollState()),
                            ) {
                                if (tab == 0) {
                                    PermissionGuide(
                                        overlayGranted = JasmineOverlayService.hasPermission(this@MainActivity),
                                        a11yGranted = MolidxAccessibilityService.isEnabled(this@MainActivity),
                                        captureGranted = CaptureAuthorization.readyFlow.collectAsStateWithLifecycle().value,
                                        apiKeySet = container.settings.hasApiKey.collectAsStateWithLifecycle().value,
                                        onRequestOverlay = { requestOverlayPermission() },
                                        onRequestA11y = { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) },
                                        onRequestCapture = { requestCapturePermission(autoStart = false) },
                                        onToggleOverlay = {
                                            if (overlayRunning) JasmineOverlayService.stop(this@MainActivity)
                                            else JasmineOverlayService.start(this@MainActivity)
                                        },
                                        overlayRunning = overlayRunning,
                                    )
                                    Spacer(Modifier.height(14.dp))
                                }
                                when (tab) {
                                    0 -> ExplainTab(
                                        currentCard = currentCard,
                                        ocrTerms = ocrTerms,
                                        cards = cards,
                                        onSave = { c -> lifecycleScope.launch { store.add(c); bus.setCurrentCard(c); refresh() } },
                                        onUnsave = { c -> lifecycleScope.launch { store.deleteByTerm(c.term); refresh() } },
                                        onAgain = { c -> bus.emit(AppBus.Event.ExplainRequest(c.term, null)) },
                                        onQuery = { term -> bus.emit(AppBus.Event.ExplainRequest(term, null)) },
                                        onShare = { c -> shareCard(c) },
                                    )
                                    1 -> ChatHistoryScreen(
                                        chatStore = container.chats,
                                        settingsStore = container.settings,
                                        scope = lifecycleScope,
                                    )
                                    2 -> PersonaScreen(
                                        personaStore = container.personas,
                                        activePersonaId = curSettings.activePersonaId,
                                        onSelect = { id -> container.settings.update { it.copy(activePersonaId = id) } },
                                        scope = lifecycleScope,
                                    )
                                    3 -> Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                        CardLibraryScreen(
                                            cards = cards,
                                            onOpen = { c -> bus.setCurrentCard(c); tab = 0 },
                                            onDelete = { c -> lifecycleScope.launch { store.delete(c.id); refresh() } },
                                        )
                                        if (due.isNotEmpty()) {
                                            Text(
                                                bi("复习计划", "Review schedule") + " (${due.size})",
                                                color = JasmineGreen,
                                                fontWeight = FontWeight.Bold,
                                                fontSize = 18.sp,
                                            )
                                            ReviewScreen(due = due, onRate = { c, q ->
                                                lifecycleScope.launch { coordinator.rate(c, q); refresh() }
                                            })
                                        }
                                    }
                                    4 -> SettingsScreen(
                                        settingsStore = container.settings,
                                        skinLibraryStore = container.skins,
                                        onOpenSystemSettings = { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) },
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleOcrTermsIntent(intent)
    }

    /** 截屏 OCR 完成后服务会带词条列表拉起本界面 */
    private fun handleOcrTermsIntent(intent: Intent?) {
        val terms = intent?.getStringArrayExtra(EXTRA_OCR_TERMS) ?: return
        ocrTerms.clear()
        ocrTerms.addAll(terms)
        ocrSignal.value += 1
        intent.removeExtra(EXTRA_OCR_TERMS)
    }

    override fun onResume() {
        super.onResume()
        resumeSignal.value += 1 // 从系统设置页返回时刷新权限显示
    }

    private fun requestOverlayPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(this)) {
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
        }
    }

    private fun requestCapturePermission(autoStart: Boolean = false) {
        captureAutoStartOnGrant = autoStart
        val intent = CaptureService.ensureIntent(this)
        capturePermissionLauncher.launch(intent)
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    companion object {
        const val EXTRA_OCR_TERMS = "com.molidx.extra.OCR_TERMS"
    }

    private fun shareCard(card: Card) {
        val text = buildString {
            append(card.term)
            if (card.termEn.isNotBlank()) append(bi("（${card.termEn}）", " (${card.termEn})"))
            append("\n\n").append(bi("【大白话】", "In plain terms: ")).append(card.plain)
            append("\n").append(bi("【严谨定义】", "Formal definition: ")).append(card.rigorous)
            if (card.example.isNotBlank()) {
                append("\n").append(bi("【举个栗子】", "Example: ")).append(card.example)
            }
        }
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, text)
        }
        startActivity(Intent.createChooser(intent, bi("分享释义卡", "Share card")))
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ExplainTab(
    currentCard: Card?,
    ocrTerms: List<String>,
    cards: List<Card>,
    onSave: (Card) -> Unit,
    onUnsave: (Card) -> Unit,
    onAgain: (Card) -> Unit,
    onQuery: (String) -> Unit,
    onShare: (Card) -> Unit,
) {
    if (currentCard != null) {
        val saved = cards.any { it.term == currentCard.term }
        ExplanationCard(
            card = currentCard,
            isSaved = saved,
            onSave = onSave,
            onUnsave = onUnsave,
            onAgain = onAgain,
            onQueryTerm = onQuery,
            onShare = onShare,
        )
    } else {
        Text(
            bi(
                "单点茉莉花 → 幼女桌宠陪聊；双击茉莉花 → 框选后弹「查词 / 解题」水滴，全部在浮窗内完成。也可在下方试一个词：",
                "Tap Jasmine to chat. Double-tap and select an area to look up a word or solve a problem in the overlay. You can also tap a term below.",
            ),
            fontSize = 14.sp, color = Color(0xFF5B776A),
        )
    }
    if (ocrTerms.isNotEmpty()) {
        Spacer(Modifier.height(12.dp))
        Text(bi("截屏识别结果（点词解释）：", "Terms in the screenshot (tap to explain):"),
            color = JasmineGreen, fontWeight = FontWeight.Bold)
        FlowRow(horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(6.dp)) {
            ocrTerms.forEach { term ->
                androidx.compose.material3.AssistChip(onClick = { onQuery(term) }, label = { Text(term) })
            }
        }
    }
}

@Composable
private fun BottomNav(tab: Int, onSelect: (Int) -> Unit) {
    val items = listOf(
        "✎" to "解释",
        "☏" to "对话",
        "◉" to "人格",
        "▤" to "卡片库",
        "⚙" to "设置",
    )
    NavigationBar(
        containerColor = JasmineMint.copy(alpha = 0.97f),
        tonalElevation = 0.dp,
    ) {
        items.forEachIndexed { idx, (icon, title) ->
            NavigationBarItem(
                selected = tab == idx,
                onClick = { onSelect(idx) },
                icon = { Text(icon, fontSize = 17.sp) },
                label = { Text(tr(title), fontSize = 10.sp, maxLines = 1) },
                colors = NavigationBarItemDefaults.colors(
                    selectedIconColor = JasmineGreen,
                    selectedTextColor = JasmineGreen,
                    indicatorColor = JasmineGreen.copy(alpha = 0.14f),
                    unselectedIconColor = Color(0xFF6B877A),
                    unselectedTextColor = Color(0xFF6B877A),
                ),
            )
        }
    }
}
