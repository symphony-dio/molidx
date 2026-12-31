package com.molidx.ui

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.molidx.capture.CropMode
import com.molidx.data.ModelProfile
import com.molidx.data.Settings
import com.molidx.data.SettingsStore
import com.molidx.data.SkinLibraryStore
import com.molidx.shared.ApiProtocol
import com.molidx.shared.Card
import com.molidx.shared.LlmClient
import com.molidx.shared.Prompts
import com.molidx.shared.ProviderPresets
import com.molidx.shared.formatTokens
import java.net.URI
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 权限引导：悬浮窗 / 无障碍 / 截屏授权 / API Key */
@Composable
fun PermissionGuide(
    overlayGranted: Boolean,
    a11yGranted: Boolean,
    captureGranted: Boolean,
    apiKeySet: Boolean,
    onRequestOverlay: () -> Unit,
    onRequestA11y: () -> Unit,
    onRequestCapture: () -> Unit,
    onToggleOverlay: () -> Unit,
    overlayRunning: Boolean,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = JasmineMint),
    ) {
        Column(Modifier.padding(14.dp)) {
            Text(tr("启动准备"), fontSize = 16.sp, fontWeight = FontWeight.Bold, color = JasmineGreen)
            Spacer(Modifier.height(8.dp))
            PermissionRow(tr("悬浮窗权限"), overlayGranted, onRequestOverlay)
            PermissionRow(tr("无障碍取词"), a11yGranted, onRequestA11y)
            PermissionRow(tr("截屏授权（双击框选用）"), captureGranted, onRequestCapture)
            PermissionRow(tr("默认模型配置"), apiKeySet, null, tr("未配置"))
            Spacer(Modifier.height(10.dp))
            Button(
                onClick = onToggleOverlay,
                enabled = overlayGranted,
                modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.buttonColors(containerColor = JasmineGreen),
            ) { Text(tr(if (overlayRunning) "停止茉莉花浮窗" else "启动茉莉花浮窗")) }
        }
    }
}

@Composable
private fun PermissionRow(label: String, granted: Boolean, onClick: (() -> Unit)?, missing: String = bi("未开启", "Off")) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text("$label  ${if (granted) "✅" else missing}", modifier = Modifier.weight(1f), fontSize = 13.sp, color = Color(0xFF1B3A2F))
        if (onClick != null && !granted) {
            OutlinedButton(onClick = onClick, modifier = Modifier.height(32.dp)) { Text(tr("去开启"), fontSize = 12.sp) }
        }
    }
}

/** 卡片库：本地词汇收集册 */
@Composable
fun CardLibraryScreen(
    cards: List<Card>,
    onOpen: (Card) -> Unit,
    onDelete: (Card) -> Unit,
) {
    if (cards.isEmpty()) {
        Text(bi("还没有收藏卡片。选中任意文字或截屏，让茉莉花给你解释吧～",
            "No saved cards yet. Select text or take a screenshot to ask Jasmine for an explanation."),
            color = Color(0xFF5B776A), fontSize = 14.sp)
        return
    }
    // 外层 MainActivity 已是 verticalScroll：不能再嵌套 LazyColumn（无限高度约束会崩溃）
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        cards.forEach { card ->
            Card(
                shape = RoundedCornerShape(12.dp),
                colors = CardDefaults.cardColors(containerColor = Color.White),
                onClick = { onOpen(card) },
            ) {
                Row(
                    Modifier.fillMaxWidth().padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(card.term, fontWeight = FontWeight.Bold, color = JasmineGreen, fontSize = 16.sp)
                        Text(card.plain.take(48), fontSize = 12.sp, color = Color(0xFF5B776A), maxLines = 1)
                    }
                    OutlinedButton(onClick = { onDelete(card) }, modifier = Modifier.height(32.dp)) {
                        Text(tr("删除"), fontSize = 11.sp)
                    }
                }
            }
        }
    }
}

/** 复习页：SM-2 手动复习（7B 无定时提醒），评分防重入 */
@Composable
fun ReviewScreen(
    due: List<Card>,
    onRate: (Card, Int) -> Unit,
) {
    if (due.isEmpty()) {
        Text(bi("今天没有待复习的卡片，去发现新词吧 ✨", "Nothing to review today. Discover new words! ✨"), color = Color(0xFF5B776A), fontSize = 14.sp)
        return
    }
    val card = due.first()
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(bi("待复习 ${due.size} 张", "Due for review: ${due.size}"), fontWeight = FontWeight.Bold, color = JasmineGreen)
        ExplanationCard(card = card, isSaved = true, onSave = {}, onUnsave = {}, onAgain = {}, onQueryTerm = {}, onShare = {})
        Text(bi("回忆后在下方评分（0 忘记 · 5 很熟）", "Rate your recall below (0 = forgot · 5 = easy)"), fontSize = 12.sp, color = Color(0xFF5B776A))
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            (0..5).forEach { q ->
                Button(
                    onClick = { onRate(card, q) },
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.buttonColors(containerColor = JasmineGreen),
                ) { Text("$q", fontSize = 13.sp) }
            }
        }
    }
}

/** 设置首页：五大分类入口（界面/浮窗/模型/截图/关于） */
@Composable
fun SettingsScreen(
    settingsStore: SettingsStore,
    skinLibraryStore: SkinLibraryStore,
    onOpenSystemSettings: () -> Unit,
) {
    var page by remember { mutableStateOf("home") }
    val settings by settingsStore.settings.collectAsStateWithLifecycle()
    val skinLibrary by skinLibraryStore.library.collectAsStateWithLifecycle()
    when (page) {
        "models" -> Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            ModelSettingsPage(settingsStore, settings) { page = "home" }
        }
        "capture" -> Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            SubHeader(tr("截图方式")) { page = "home" }
            CaptureSettingsPage(settingsStore)
        }
        "overlay" -> Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            SubHeader(tr("浮窗设置")) { page = "home" }
            OverlaySettingsPage(settingsStore)
        }
        "interface" -> Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            SubHeader(tr("界面设置")) { page = "home" }
            InterfaceSettingsPage(settingsStore)
        }
        "about" -> Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            SubHeader(bi("关于", "About")) { page = "home" }
            AboutPage(settingsStore, onOpenSystemSettings)
        }
        "skins" -> Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            BackHandler { page = "home" }
            SubHeader(bi("桌宠皮肤库", "Pet skins")) { page = "home" }
            SkinLibraryPage(skinLibrary, skinLibraryStore)
        }
        else -> Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            CategoryCard("🎨", tr("界面设置"), bi("颜色、字体、语言、背景、深色模式", "Color, font, language, background and dark mode")) { page = "interface" }
            CategoryCard("✨", tr("浮窗设置"), bi("小茉莉外观、字体、透明度、大小、背景", "Jasmine’s appearance, font, opacity, size and background")) { page = "overlay" }
            CategoryCard("🧠", tr("模型选择"), tr("管理模型配置、默认模型与思考强度")) { page = "models" }
            CategoryCard("✂", tr("截图方式"), tr("框选截图、磁吸选区与划词自动解释")) { page = "capture" }
            CategoryCard("🐾", bi("桌宠皮肤库", "Pet skins"),
                bi("内置皮肤、自制 Live2D 模型和导入管理", "Built-in skins, custom Live2D models and imports")) { page = "skins" }
            CategoryCard("ℹ️", bi("关于", "About"), bi("版本、交互说明、权限与诊断", "Version, gestures, permissions and diagnostics")) { page = "about" }
            ModelSummary(settings)
        }
    }
}

private fun gestureGuide() = bi(
    "单击茉莉花 → 小茉莉桌宠对话；双击 → 截屏框选查词 / 解题；长按 → 进入隐身模式。隐身模式为锁定态：单击、双击无效，只有长按才能退出。",
    "Tap Jasmine to chat. Double-tap to select an area for lookup or solving. Long-press to enter stealth mode. In stealth mode, taps and double-taps are disabled. Long-press again to exit.",
)

@Composable
private fun AboutPage(settingsStore: SettingsStore, onOpenSystemSettings: () -> Unit) {
    val ctx = LocalContext.current
    val settings by settingsStore.settings.collectAsStateWithLifecycle()
    val version = remember {
        runCatching {
            val pm = ctx.packageManager
            val info = if (android.os.Build.VERSION.SDK_INT >= 33) {
                pm.getPackageInfo(ctx.packageName, android.content.pm.PackageManager.PackageInfoFlags.of(0))
            } else {
                pm.getPackageInfo(ctx.packageName, 0)
            }
            info.versionName ?: "?"
        }.getOrDefault("?")
    }
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = JasmineMint.copy(alpha = 0.72f)),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(bi("molidx · 茉莉花", "molidx · Jasmine"), fontSize = 20.sp, fontWeight = FontWeight.Bold, color = JasmineGreen)
            Text("${bi("版本", "Version")} $version", fontSize = 13.sp, color = Color(0xFF5B776A))
            Text(bi("桌宠陪聊、浮窗查词与截图解题，全部在浮窗内完成。", "Chat with Jasmine, look up words and solve problems from screenshots, all in the overlay."), fontSize = 13.sp, color = Color(0xFF5B776A))
            Text(bi("模型由用户自行配置的第三方接口提供，解释与答案仅供参考。", "Models use third-party APIs you configure. Explanations and answers are for reference only."), fontSize = 12.sp, color = Color(0xFF8A9A93))
        }
    }
    SectionTitle(tr("交互说明"))
    Text(gestureGuide(), fontSize = 12.sp, color = Color(0xFF5B776A))
    SectionTitle(bi("诊断与权限", "Diagnostics & permissions"))
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = onOpenSystemSettings, modifier = Modifier.weight(1f)) { Text(tr("系统无障碍设置")) }
        OutlinedButton(modifier = Modifier.weight(1f), onClick = {
            val trace = com.molidx.overlay.OverlayTrace.snapshot()
            if (trace.isBlank()) {
                Toast.makeText(ctx, bi("暂无浮窗日志，请先在桌面操作茉莉花", "No overlay logs yet. Interact with Jasmine on the home screen first."), Toast.LENGTH_SHORT).show()
            } else {
                val cm = ctx.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                cm.setPrimaryClip(android.content.ClipData.newPlainText("molidx-overlay-trace", trace))
                Toast.makeText(ctx, bi("浮窗诊断日志已复制", "Overlay logs copied"), Toast.LENGTH_SHORT).show()
            }
        }) { Text(tr("复制浮窗诊断日志")) }
    }
    ModelSummary(settings)
}

@Composable
private fun SubHeader(title: String, onBack: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        OutlinedButton(onClick = onBack, contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp)) {
            Text("‹ " + tr("返回"), fontSize = 13.sp)
        }
        Text(title, fontSize = 17.sp, fontWeight = FontWeight.Bold, color = JasmineGreen)
    }
}

@Composable
private fun CategoryCard(icon: String, title: String, subtitle: String, onClick: () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).clickable(onClick = onClick),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = JasmineMint.copy(alpha = 0.9f)),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
    ) {
        Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(icon, fontSize = 24.sp)
            Column(Modifier.weight(1f)) {
                Text(title, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = Color(0xFF1B3A2F))
                Text(subtitle, fontSize = 11.sp, color = Color(0xFF6B877A))
            }
            Text("›", fontSize = 22.sp, color = JasmineGreen)
        }
    }
}

private val ModelProfile.displayName: String get() = "$name · $model"

@Composable
private fun ModelSummary(settings: Settings) {
    val profile = settings.modelProfiles.firstOrNull { it.id == settings.defaultProfileId }
    Text(
        tr("默认模型配置") + " · " + (profile?.displayName ?: tr("未配置")),
        fontSize = 12.sp, color = Color(0xFF5B776A),
    )
    val context = formatTokens(settings.contextK * 1024)
    Text(bi("全局对话上下文 · $context", "Global chat context · $context"),
        fontSize = 12.sp, color = Color(0xFF5B776A))
    if (profile != null) ModelContextLabel(settings.contextK, profile.contextTokens, allowFull = profile.allowFullContext)
}

private fun newProfile(providerId: String? = null): ModelProfile {
    val preset = ProviderPresets.find(providerId)
    return ModelProfile("", "", preset.id, preset.protocol.name, preset.apiBase, "", "")
}

@Composable
private fun ModelSettingsPage(settingsStore: SettingsStore, settings: Settings, onBack: () -> Unit) {
    var adding by remember { mutableStateOf<ModelProfile?>(null) }
    var deleting by remember { mutableStateOf<ModelProfile?>(null) }
    var failed by remember { mutableStateOf(false) }
    val start = adding
    fun back() {
        if (start == null) onBack() else adding = null
    }
    BackHandler { back() }
    if (start != null) {
        SubHeader(tr("添加模型配置")) { back() }
        ModelProfileEditor(settingsStore, start, settings) { adding = null }
        return
    }

    SubHeader(tr("模型选择")) { back() }
    SectionTitle(tr("默认思考强度"))
    val levels = Prompts.THINKING_LEVELS.associateBy { tr(Prompts.thinkingLabel(it)) }
    ChipRow(levels.keys.toList(), tr(Prompts.thinkingLabel(settings.thinkingMode))) { label ->
        settingsStore.update { it.copy(thinkingMode = levels.getValue(label)) }
    }
    Text(
        tr(Prompts.thinkingHint(settings.thinkingMode)) + " · " + tr("实际效果取决于模型和接口协议是否支持思考强度。"),
        fontSize = 12.sp, color = Color(0xFF5B776A),
    )
    ContextSettings(settings.contextK) { k -> settingsStore.update { it.copy(contextK = k) } }
    SectionTitle(tr("模型配置"))
    Text(
        tr(if (settings.modelProfiles.isEmpty()) "尚未配置模型。首次添加的配置将自动设为默认。"
            else "默认配置用于新对话、查词和解题。已有对话可在浮窗中单独切换。"),
        fontSize = 12.sp, color = Color(0xFF5B776A),
    )
    Button(
        onClick = { failed = false; adding = newProfile() },
        modifier = Modifier.fillMaxWidth(), colors = ButtonDefaults.buttonColors(containerColor = JasmineGreen),
    ) { Text(tr("添加模型配置")) }
    if (settings.modelProfiles.isNotEmpty()) {
        Text(bi("用「以此添加」重新获取模型列表，即可刷新原配置的上下文上限，无需新增配置。",
            "Choose Reuse connection and fetch models to refresh the original profile’s context limit. No new profile is needed."),
            fontSize = 12.sp, color = Color(0xFF5B776A))
    }
    if (failed) Text(tr("更新失败，请重试"), color = Color(0xFFC0392B))
    settings.modelProfiles.forEach { profile ->
        val isDefault = profile.id == settings.defaultProfileId
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = if (isDefault) JasmineMint else Color.White),
        ) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(profile.displayName, fontWeight = FontWeight.SemiBold, color = Color(0xFF1B3A2F))
                ModelContextLabel(settings.contextK, profile.contextTokens, allowFull = profile.allowFullContext)
                ContextOverride(profile, settings.contextK) { failed = !settingsStore.setFullContext(profile.id, it) }
                Text(tr("解题视觉模型") + " · " + profile.visionModel.ifBlank { tr("同对话模型") },
                    fontSize = 12.sp, color = Color(0xFF5B776A))
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    if (isDefault) {
                        Text("✓ " + tr("默认"), color = JasmineGreen, fontSize = 13.sp, modifier = Modifier.weight(1f))
                    } else {
                        TextButton(onClick = { failed = !settingsStore.setDefaultProfile(profile.id) },
                            modifier = Modifier.weight(1f)) { Text(tr("设为默认")) }
                    }
                    TextButton(onClick = { failed = false; adding = profile }, modifier = Modifier.weight(1f)) {
                        Text(tr("以此添加"))
                    }
                    TextButton(onClick = { deleting = profile }) { Text(tr("删除"), color = Color(0xFFC0392B)) }
                }
            }
        }
    }
    deleting?.let { profile ->
        val next = settings.modelProfiles.firstOrNull { it.id != profile.id }
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text(tr("删除模型配置？")) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(profile.displayName, fontWeight = FontWeight.SemiBold)
                    Text(tr("使用此配置的对话将保留历史记录，继续发送前需要重新选择模型。"))
                    if (profile.id == settings.defaultProfileId) {
                        Text(if (next == null) tr("删除后将没有可用的模型配置。")
                            else tr("新的默认配置") + " · " + next.displayName)
                        if (next != null) ModelContextLabel(settings.contextK, next.contextTokens, allowFull = next.allowFullContext)
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    failed = !settingsStore.deleteModelProfile(profile.id)
                    deleting = null
                }) { Text(tr("删除"), color = Color(0xFFC0392B)) }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text(tr("取消")) } },
        )
    }
}

/** 复用连接仅刷新原配置的上限；草稿需显式添加，密钥不进 ModelProfile 或 SavedState。 */
@Composable
private fun ModelProfileEditor(settingsStore: SettingsStore, start: ModelProfile, settings: Settings, onSaved: () -> Unit) {
    val contextK = settings.contextK
    val reuse = start.id.isNotEmpty()
    var draft by remember {
        mutableStateOf(start.copy(id = "", name = "", model = "", visionModel = "", contextTokens = null, allowFullContext = false))
    }
    var keyInput by remember { mutableStateOf("") }
    var fetched by remember { mutableStateOf<LlmClient.ModelsResult.Ok?>(null) }
    var refreshed by remember { mutableStateOf<Boolean?>(null) }
    val models = fetched?.models.orEmpty()
    val limits = fetched?.limits.orEmpty()
    var problem by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    var request by remember { mutableStateOf<Job?>(null) }

    fun resetConnection(next: ModelProfile, key: String = "") {
        request?.cancel()
        request = null
        fetched = null
        refreshed = null
        problem = null
        draft = next.copy(model = "", visionModel = "", contextTokens = null)
        keyInput = key
    }

    fun connectionKey(): String {
        if (!reuse) return settingsStore.normalizeApiKey(keyInput)
        // 只允许原配置的完整连接复用密钥；删除后不可回退到其他服务商或默认密钥。
        val current = settingsStore.settings.value.modelProfiles.firstOrNull { it.id == start.id } ?: return ""
        if (current.copy(contextTokens = start.contextTokens) != start || draft.providerId != start.providerId ||
            draft.apiProtocol != start.apiProtocol || draft.apiBase != start.apiBase) return ""
        return settingsStore.profileKey(start.id)
    }

    fun fetch() {
        resetConnection(draft, keyInput)
        val endpoint = draft.apiBase.trim()
        val protocol = ApiProtocol.fromId(draft.apiProtocol)
        val url = runCatching { URI(endpoint) }.getOrNull()
        if (url == null || !url.scheme.equals("https", true) || url.host.isNullOrBlank() ||
            url.userInfo != null || url.query != null || url.fragment != null) {
            problem = "请填写不含凭据、查询参数或片段的 HTTPS 地址"
            return
        }
        val key = connectionKey()
        if (settingsStore.validateApiKey(key) != null) {
            problem = if (reuse) "原配置的密钥不可用，请返回并添加新连接" else "请检查 API Key 是否完整且格式正确"
            return
        }
        request = scope.launch {
            val result = LlmClient.listModels(protocol, endpoint, key) as? LlmClient.ModelsResult.Ok
            // 即使旧网络请求未及时中断，也不能在切换连接后恢复旧结果。
            ensureActive()
            request = null
            // 不回显可能含有凭据的服务端错误、请求 URL 或异常原文。
            val candidates = result?.models.orEmpty()
                .map { it.trim() }.filter { it.isNotEmpty() && !it.contains(key) }.distinct()
            if (result == null || candidates.isEmpty()) {
                problem = "未获取到模型，请检查网络、协议、地址和 API Key 后重试"
                return@launch
            }
            if (reuse) {
                if (connectionKey() != key) {
                    problem = "原配置的密钥不可用，请返回并添加新连接"
                    return@launch
                }
                refreshed = settingsStore.refreshContextLimit(start.id, result.limits)
            }
            fetched = result.copy(models = candidates)
        }
    }

    OutlinedTextField(
        value = draft.name, onValueChange = { draft = draft.copy(name = it) },
        label = { Text(tr("配置名称（必填）")) }, modifier = Modifier.fillMaxWidth(), singleLine = true,
    )
    if (reuse) {
        SectionTitle(tr("复用连接"))
        Text(start.displayName, fontWeight = FontWeight.SemiBold)
        settings.modelProfiles.firstOrNull { it.id == start.id }?.let {
            ModelContextLabel(contextK, it.contextTokens, allowFull = it.allowFullContext)
        }
        Text(tr("沿用此配置的服务商、协议、地址和密钥。请重新获取并选择模型。"),
            color = Color(0xFF5B776A), fontSize = 12.sp)
        Text(when (refreshed) {
            true -> bi("原配置的上下文上限已刷新。", "Original profile’s context limit refreshed.")
            false -> bi("原配置的上限刷新失败，请重试。", "Could not refresh the original limit. Please retry.")
            null -> bi("获取列表也会刷新原配置的上限，未返回则标为未知。",
                "Fetching also refreshes the original limit. If the provider omits it, it becomes unknown.")
        }, fontSize = 12.sp, color = if (refreshed == false) Color(0xFFC0392B) else Color(0xFF5B776A))
    } else {
        val preset = ProviderPresets.find(draft.providerId)
        SectionTitle(tr("模型服务商"))
        ChipRow(ProviderPresets.all.map { tr(it.name) }, tr(preset.name)) { label ->
            val selected = ProviderPresets.all.first { tr(it.name) == label }
            if (selected.id != draft.providerId) resetConnection(newProfile(selected.id).copy(name = draft.name))
        }
        SectionTitle(tr("接口协议"))
        ChipRow(ApiProtocol.entries.map { tr(it.label) }, tr(ApiProtocol.fromId(draft.apiProtocol).label)) { label ->
            val protocol = ApiProtocol.entries.first { tr(it.label) == label }
            if (protocol.name != draft.apiProtocol) resetConnection(draft.copy(apiProtocol = protocol.name))
        }
        OutlinedTextField(
            value = draft.apiBase, onValueChange = { resetConnection(draft.copy(apiBase = it)) },
            label = { Text(tr("API Base 地址")) }, modifier = Modifier.fillMaxWidth(), singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
        )
        OutlinedTextField(
            value = keyInput, onValueChange = { resetConnection(draft, it) },
            label = { Text(tr("API Key（仅本地加密保存）")) },
            placeholder = { Text(preset.keyHint, fontSize = 12.sp) },
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            modifier = Modifier.fillMaxWidth(), singleLine = true,
        )
    }
    OutlinedButton(
        onClick = { fetch() }, enabled = request == null && draft.apiBase.isNotBlank() && (reuse || keyInput.isNotBlank()),
        modifier = Modifier.fillMaxWidth(),
    ) { Text(tr(if (request == null) "获取模型列表" else "获取中…")) }
    problem?.let { Text(tr(it), fontSize = 13.sp, color = Color(0xFFC0392B)) }
    if (models.isNotEmpty()) {
        ModelPicker(tr("对话 / 查词 / 解题模型"), models, draft.model, limits, contextK) { model ->
            draft = draft.copy(model = model, contextTokens = limits[model])
        }
        ModelPicker(tr("解题视觉模型"), models, draft.visionModel, limits, contextK, allowSame = true) {
            draft = draft.copy(visionModel = it)
        }
        Text(tr("截图解题需要支持图片输入的模型。"), color = Color(0xFF5B776A), fontSize = 12.sp)
        Button(
            onClick = {
                val key = connectionKey()
                val profile = draft.copy(name = draft.name.trim(), apiBase = draft.apiBase.trim())
                if (profile.name.isBlank() || profile.model !in models ||
                    (profile.visionModel.isNotEmpty() && profile.visionModel !in models)) return@Button
                if (key.isNotBlank() && settingsStore.addModelProfile(profile, key)) {
                    keyInput = ""
                    onSaved()
                } else {
                    problem = "保存失败，请检查密钥和本地加密存储后重试"
                }
            },
            enabled = draft.name.isNotBlank() && draft.model.isNotBlank(),
            modifier = Modifier.fillMaxWidth(), colors = ButtonDefaults.buttonColors(containerColor = JasmineGreen),
        ) { Text(tr("添加模型配置")) }
    }
}

/** 大列表只在有界弹窗里懒加载；输入框只过滤选项，不能提交任意 ID。 */
@Composable
private fun ModelPicker(
    title: String, models: List<String>, selected: String, limits: Map<String, Int>, contextK: Int,
    allowSame: Boolean = false, onPick: (String) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    SectionTitle(title)
    OutlinedButton(onClick = { open = true }, modifier = Modifier.fillMaxWidth()) {
        Text(selected.ifBlank { tr(if (allowSame) "同对话模型" else "选择模型") })
    }
    if (selected.isNotBlank()) ModelContextLabel(contextK, limits[selected], forChat = !allowSame)
    if (!open) return
    var query by remember { mutableStateOf("") }
    val filtered = remember(models, query) {
        val term = query.trim()
        if (term.isEmpty()) models else models.filter { it.contains(term, ignoreCase = true) }
    }
    AlertDialog(
        onDismissRequest = { open = false },
        title = { Text(title) },
        text = {
            Column {
                OutlinedTextField(
                    value = query, onValueChange = { query = it }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                    label = { Text(tr("搜索模型") + " · ${filtered.size}/${models.size}") },
                )
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 320.dp)) {
                    if (allowSame) item {
                        TextButton(onClick = { open = false; onPick("") }, modifier = Modifier.fillMaxWidth()) {
                            Text(tr("同对话模型"))
                        }
                    }
                    if (filtered.isEmpty()) item { Text(tr("没有匹配的模型"), Modifier.padding(12.dp)) }
                    items(filtered, key = { it }) { model ->
                        Column(Modifier.fillMaxWidth().clickable { open = false; onPick(model) }
                            .padding(horizontal = 8.dp, vertical = 10.dp)) {
                            Text(
                                (if (model == selected) "✓ " else "") + model,
                                color = if (model == selected) JasmineGreen else Color(0xFF1B3A2F),
                            )
                            ModelContextLabel(contextK, limits[model], forChat = !allowSame)
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { open = false }) { Text(tr("取消")) } },
    )
}

@Composable
private fun CaptureSettingsPage(settingsStore: SettingsStore) {
    val settings by settingsStore.settings.collectAsStateWithLifecycle()
    var confirmLookup by remember { mutableStateOf(false) }
    val autoLookup = settings.selectionEnabled && settings.autoPopupOnSelection
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SectionTitle(tr("框选截图方式"))
        val mode = CropMode.fromId(settings.cropMode)
        val choices = CropMode.entries.associateBy {
            when (it) {
                CropMode.DRAG -> bi(it.label, "Drag")
                CropMode.TWO -> bi(it.label, "Two points")
                CropMode.THREE -> bi(it.label, "Three points")
            }
        }
        val selected = choices.entries.first { it.value == mode }.key
        ChipRow(choices.keys.toList(), selected) { label ->
            settingsStore.update { it.copy(cropMode = choices.getValue(label).id) }
        }
        val hint = when (mode) {
            CropMode.DRAG -> "Press and drag around the area to look up or solve."
            CropMode.TWO -> "Tap two opposite corners to select a rectangle."
            CropMode.THREE -> "Tap three points to select the smallest rectangle enclosing them."
        }
        Text(
            bi("$selected：${mode.hint}。选好区域后可拖动选区调整位置，双击选区弹出确定 / 取消，确定后选择「解题」或「查词」。",
                "$selected: $hint Drag to move the selection. Double-tap to confirm or cancel. After confirming, choose Solve or Look up."),
            fontSize = 11.sp, color = Color(0xFF6B877A),
        )
        SectionTitle(bi("磁吸选区", "Snap to text"))
        Text(
            bi("选区靠近文字行、评论气泡或明显文字边界时，边框会自动吸附并完整包住文字，不会把字词从中间切断。手动拖动或缩放后磁吸解除，再次靠近文字边界时恢复。",
                "The selection snaps to nearby lines, comment bubbles or text boundaries to avoid cutting words off. Moving or resizing it releases the snap until you approach the text again."),
            fontSize = 12.sp, color = Color(0xFF5B776A),
        )
        SwitchRow(tr("划词自动解释"), autoLookup) {
            if (autoLookup) settingsStore.update { it.copy(autoPopupOnSelection = false) }
            else confirmLookup = true
        }
        Text(
            tr("需开启无障碍取词和浮窗。选中短词后会自动发送给当前模型服务商。若微信、QQ 未提供选区或文字在图片中，请双击茉莉花框选查词。"),
            fontSize = 12.sp, color = Color(0xFF5B776A),
        )
        SectionTitle(tr("交互说明"))
        Text(gestureGuide(), fontSize = 12.sp, color = Color(0xFF5B776A))
    }
    if (confirmLookup) {
        AlertDialog(
            onDismissRequest = { confirmLookup = false },
            title = { Text(tr("开启划词自动解释？")) },
            text = { Text(tr("开启后，在其他应用中选中的短文本（最多 30 字）会自动发送给你配置的模型服务商，可能包含私人信息并消耗额度。仅想手动查词时请保持关闭。")) },
            confirmButton = {
                TextButton(onClick = {
                    settingsStore.update { it.copy(selectionEnabled = true, autoPopupOnSelection = true) }
                    confirmLookup = false
                }) { Text(tr("确认开启")) }
            },
            dismissButton = { TextButton(onClick = { confirmLookup = false }) { Text(tr("取消")) } },
        )
    }
}

@Composable
private fun OverlaySettingsPage(settingsStore: SettingsStore) {
    val settings by settingsStore.settings.collectAsStateWithLifecycle()
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SectionTitle(tr("颜色设置"))
        SwitchRow(tr("跟随界面颜色"), settings.overlayFollowUiColor) {
            settingsStore.update {
                it.copy(overlayFollowUiColor = it.overlayFollowUiColor.not(),
                    overlayThemeColor = if (it.overlayFollowUiColor) it.uiThemeColor else it.overlayThemeColor)
            }
        }
        if (settings.overlayFollowUiColor) {
            Text(bi("浮窗颜色跟随界面设置（界面设置优先）。取消跟随即可给浮窗单独配色。", "The overlay uses the app color. Turn this off to choose a separate overlay color."),
                fontSize = 11.sp, color = Color(0xFF6B877A))
        } else {
            ColorPicker(bi("浮窗颜色", "Overlay color"), settings.overlayThemeColor) { argb ->
                settingsStore.update { it.copy(overlayThemeColor = argb) }
            }
        }
        SectionTitle(tr("字体大小与粗细"))
        FontControls(
            fontScale = settings.overlayFontScale,
            fontWeight = settings.overlayFontWeight,
            fontFamily = settings.overlayFontFamily,
            language = settings.language,
            onFontScale = { v -> settingsStore.update { it.copy(overlayFontScale = v) } },
            onWeight = { v -> settingsStore.update { it.copy(overlayFontWeight = v) } },
            onFamily = { v -> settingsStore.update { it.copy(overlayFontFamily = v) } },
            onLanguage = { v -> settingsStore.update { it.copy(language = v) } },
        )
        SectionTitle(tr("浮窗透明度"))
        SliderRow(bi("茉莉浮窗（花 / 桌宠 / 隐身）", "Jasmine (flower / pet / stealth)"), settings.jasmineAlpha) { v ->
            settingsStore.update { it.copy(jasmineAlpha = v) }
        }
        SliderRow(bi("弹出界面（对话 / 结果 / 候选词）", "Panels (chat / results / suggestions)"), settings.panelAlpha) { v ->
            settingsStore.update { it.copy(panelAlpha = v) }
        }
        SectionTitle(bi("浮窗大小", "Overlay size"))
        SliderRowRange(bi("小茉莉大小", "Jasmine size"), settings.jasmineSize, 0.65f..1.5f) { v ->
            settingsStore.update { it.copy(jasmineSize = v) }
        }
        SliderRowRange(bi("弹出界面大小", "Panel size"), settings.panelSize, 0.8f..1.25f) { v ->
            settingsStore.update { it.copy(panelSize = v) }
        }
        BackgroundRow(
            title = bi("浮窗背景设置", "Overlay background"),
            path = settings.overlayBackground,
            prefix = "overlay",
        ) { newPath -> settingsStore.update { it.copy(overlayBackground = newPath) } }
    }
}

@Composable
private fun InterfaceSettingsPage(settingsStore: SettingsStore) {
    val settings by settingsStore.settings.collectAsStateWithLifecycle()
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        ColorPicker(tr("颜色设置"), settings.uiThemeColor) { argb ->
            settingsStore.update {
                it.copy(
                    uiThemeColor = argb,
                    overlayThemeColor = if (it.overlayFollowUiColor) argb else it.overlayThemeColor,
                )
            }
        }
        SectionTitle(tr("字体大小与粗细"))
        FontControls(
            fontScale = settings.uiFontScale,
            fontWeight = settings.uiFontWeight,
            fontFamily = settings.uiFontFamily,
            language = settings.language,
            onFontScale = { v -> settingsStore.update { it.copy(uiFontScale = v) } },
            onWeight = { v -> settingsStore.update { it.copy(uiFontWeight = v) } },
            onFamily = { v -> settingsStore.update { it.copy(uiFontFamily = v) } },
            onLanguage = { v -> settingsStore.update { it.copy(language = v) } },
        )
        BackgroundRow(
            title = bi("界面背景设置", "App background"),
            path = settings.uiBackground,
            prefix = "ui",
        ) { newPath -> settingsStore.update { it.copy(uiBackground = newPath) } }
        SectionTitle(bi("其他", "Other"))
        SwitchRow(tr("夜间深色模式"), settings.darkMode) {
            settingsStore.update { it.copy(darkMode = it.darkMode.not()) }
        }
        SwitchRow(tr("一键分享释义卡"), settings.shareCardEnabled) {
            settingsStore.update { it.copy(shareCardEnabled = it.shareCardEnabled.not()) }
        }
        SwitchRow(tr("本地词汇收集册"), settings.localCollectionEnabled) {
            settingsStore.update { it.copy(localCollectionEnabled = it.localCollectionEnabled.not()) }
        }
    }
}

@Composable
private fun ColorPicker(label: String, current: Int, onPick: (Int) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        SectionTitle(label)
        ThemePresets.forEach { (name, argb) ->
            Row(
                Modifier.fillMaxWidth().clickable { onPick(argb) }.padding(vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Box(
                    Modifier.size(22.dp).border(
                        2.dp,
                        if (current == argb) Color(argb) else Color(0xFFB8C7C0),
                        CircleShape,
                    ),
                    contentAlignment = Alignment.Center,
                ) {
                    if (current == argb) Box(Modifier.size(10.dp).background(Color(argb), CircleShape))
                }
                Text(tr(name), fontSize = 15.sp, color = Color(0xFF1B3A2F), modifier = Modifier.weight(1f))
                Box(Modifier.size(12.dp).background(Color(argb), CircleShape))
            }
        }
    }
}

@Composable
private fun FontControls(
    fontScale: Float,
    fontWeight: Int,
    fontFamily: String,
    language: String,
    onFontScale: (Float) -> Unit,
    onWeight: (Int) -> Unit,
    onFamily: (String) -> Unit,
    onLanguage: (String) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        SliderRowRange(bi("字体大小", "Font size"), fontScale, 0.85f..1.3f, onChange = onFontScale)
        Text(bi("粗细", "Weight"), fontSize = 12.sp, color = Color(0xFF5B776A))
        ChipRow(
            labels = FontWeightOptions.map { tr(it.first) },
            selected = FontWeightOptions.firstOrNull { it.second == fontWeight }?.first?.let { tr(it) },
            onPick = { label ->
                FontWeightOptions.firstOrNull { tr(it.first) == label }?.let { onWeight(it.second) }
            },
        )
        Text(tr("字体选择"), fontSize = 12.sp, color = Color(0xFF5B776A))
        ChipRow(
            labels = FontFamilyOptions.map { tr(it.first) },
            selected = FontFamilyOptions.firstOrNull { it.second == fontFamily }?.first?.let { tr(it) },
            onPick = { label ->
                FontFamilyOptions.firstOrNull { tr(it.first) == label }?.let { onFamily(it.second) }
            },
        )
        Text(tr("修改语言"), fontSize = 12.sp, color = Color(0xFF5B776A))
        ChipRow(
            labels = listOf("中文", "English"),
            selected = if (language == "en") "English" else "中文",
            onPick = { label -> onLanguage(if (label == "English") "en" else "zh") },
        )
    }
}

@Composable
private fun BackgroundRow(
    title: String,
    path: String,
    prefix: String,
    onPath: (String) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            scope.launch {
                val saved = withContext(Dispatchers.IO) { saveBackgroundImage(context, uri, prefix) }
                if (saved != null) {
                    onPath(saved)
                } else {
                    Toast.makeText(context, bi("图片读取失败，请换一张试试", "Could not load the image. Try another one."), Toast.LENGTH_SHORT).show()
                }
            }
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SectionTitle(title)
        val img = rememberBackgroundImage(path)
        if (img != null) {
            Image(
                bitmap = img,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxWidth().height(120.dp).clip(RoundedCornerShape(14.dp)),
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { launcher.launch("image/*") }) { Text(tr("选择照片")) }
            if (path.isNotBlank()) {
                OutlinedButton(onClick = { onPath("") }) { Text(tr("恢复默认")) }
            }
        }
        Text(if (path.isBlank()) tr("未设置背景") else bi("已设置背景：", "Background: ") + java.io.File(path).name,
            fontSize = 11.sp, color = Color(0xFF6B877A))
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(text, fontSize = 14.sp, fontWeight = FontWeight.Bold, color = JasmineGreen)
}

@Composable
private fun ChipRow(labels: List<String>, selected: String?, onPick: (String) -> Unit) {
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        labels.forEach { label ->
            val sel = label == selected
            OutlinedButton(
                onClick = { onPick(label) },
                modifier = Modifier.height(34.dp),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                colors = ButtonDefaults.outlinedButtonColors(
                    containerColor = if (sel) JasmineMint else Color.Transparent,
                    contentColor = if (sel) JasmineGreen else Color(0xFF5B776A),
                ),
            ) { Text(label, fontSize = 11.sp, maxLines = 1) }
        }
    }
}

@Composable
private fun SliderRow(label: String, value: Float, onChange: (Float) -> Unit) {
    SliderRowRange(label, value, 0.25f..1f, onChange = onChange)
}

@Composable
private fun SliderRowRange(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    onChange: (Float) -> Unit,
) {
    Column(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(label, fontSize = 13.sp, color = Color(0xFF1B3A2F), modifier = Modifier.weight(1f))
            Text("${(value * 100).toInt()}%", fontSize = 12.sp, color = Color(0xFF5B776A))
        }
        Slider(
            value = value.coerceIn(range.start, range.endInclusive),
            onValueChange = { onChange(it.coerceIn(range.start, range.endInclusive)) },
            valueRange = range,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun SwitchRow(label: String, checked: Boolean, onChange: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(label, fontSize = 13.sp, color = Color(0xFF1B3A2F), modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = { onChange() })
    }
}
