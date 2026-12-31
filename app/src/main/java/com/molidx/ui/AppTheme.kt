package com.molidx.ui

import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Typography
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import com.molidx.data.ThemeDefaults

/** 全局可换肤的主色板：由「设置 → 界面设置 → 颜色设置」实时更新 */
var JasmineGreen by mutableStateOf(Color(ThemeDefaults.JASMINE_GREEN))
var JasmineMint by mutableStateOf(Color(0xFFE6FAF1))
var JasmineOutline by mutableStateOf(Color(0xFF8FD2B7))
var JasmineGold by mutableStateOf(Color(0xFFF8D86C))

/** 当前 App 语言：zh / en */
var AppLanguage by mutableStateOf("zh")

fun applyUiTheme(argb: Int) {
    val primary = Color(argb)
    JasmineGreen = primary
    JasmineMint = blendColor(primary, Color.White, 0.90f)
    JasmineOutline = blendColor(primary, Color.White, 0.55f)
}

fun blendColor(a: Color, b: Color, t: Float): Color = Color(
    red = a.red + (b.red - a.red) * t,
    green = a.green + (b.green - a.green) * t,
    blue = a.blue + (b.blue - a.blue) * t,
    alpha = 1f,
)

fun fontFamilyFor(id: String): FontFamily = when (id) {
    "serif" -> FontFamily.Serif
    "mono" -> FontFamily.Monospace
    "cursive" -> FontFamily.Cursive
    else -> FontFamily.Default
}

fun fontWeightFor(weight: Int): FontWeight = when (weight) {
    500 -> FontWeight.Medium
    600 -> FontWeight.SemiBold
    700 -> FontWeight.Bold
    else -> FontWeight.Normal
}

/** 设置页、导航、浮窗共用的少量中英切换词典；未收录的字符串保持原文 */
private val EN = mapOf(
    "开心小跳" to "Jump",
    "双手献花" to "Offer flower",
    "挥手" to "Wave",
    "好奇歪头" to "Head tilt",
    "左右张望" to "Look around",
    "低头闻花" to "Smell flower",
    "开心摇摆" to "Sway",
    "偷偷回眸" to "Peek",
    "惊讶后仰" to "Startle",
    "拖动失衡" to "Stumble",
    "打盹惊醒" to "Doze off",
    "整理头花" to "Adjust flower",
    "收藏优先" to "Favorites first",
    "最近导入" to "Newest",
    "名称" to "Name",
    "体积" to "Size",
    "解释" to "Explain", "人格" to "Persona", "对话" to "Chat", "卡片库" to "Cards", "复习" to "Review", "设置" to "Settings",
    "桌宠陪聊 · 浮窗查词解题 · 全在浮窗内" to "Desktop pet · overlay lookup & solver",
    "模型选择" to "Models", "截图方式" to "Capture", "浮窗设置" to "Overlay", "界面设置" to "Interface",
    "模型服务商" to "Provider", "接口协议" to "API protocol", "API Base 地址" to "API Base URL",
    "API Key（仅本地加密保存）" to "API Key (encrypted locally)",
    "获取模型列表" to "Fetch models", "获取中…" to "Fetching…", "模型" to "Model",
    "对话 / 查词 / 解题模型" to "Chat / lookup / solve model",
    "思考强度" to "Reasoning effort",
    "管理模型配置、默认模型与思考强度" to "Profiles, default model and reasoning effort",
    "默认模型配置" to "Default model profile",
    "未配置" to "Not configured",
    "模型配置" to "Model profiles",
    "添加模型配置" to "Add model profile",
    "配置名称（必填）" to "Profile name (required)",
    "设为默认" to "Set default",
    "以此添加" to "Reuse connection",
    "复用连接" to "Reuse connection",
    "沿用此配置的服务商、协议、地址和密钥。请重新获取并选择模型。" to
        "This profile uses the same provider, protocol, URL and key. Fetch the model list again to make your selection.",
    "尚未配置模型。首次添加的配置将自动设为默认。" to
        "No model configured. The first profile you add becomes the default.",
    "默认配置用于新对话、查词和解题。已有对话可在浮窗中单独切换。" to
        "New chats, lookups and solutions use the default profile. Switch profiles for individual chats in the overlay.",
    "更新失败，请重试" to "Could not update. Please try again.",
    "删除" to "Delete",
    "删除模型配置？" to "Delete this profile?",
    "使用此配置的对话将保留历史记录，继续发送前需要重新选择模型。" to
        "Chat history will be kept. Choose another model before sending more messages in affected chats.",
    "新的默认配置" to "New default",
    "删除后将没有可用的模型配置。" to "No model profiles will remain.",
    "OpenAI Compatible（自定义兼容端点）" to "OpenAI Compatible (custom endpoint)",
    "智谱 GLM" to "Zhipu GLM",
    "OpenAI 兼容" to "OpenAI Compatible",
    "Anthropic 兼容" to "Anthropic Compatible",
    "Gemini 兼容" to "Gemini Compatible",
    "请填写不含凭据、查询参数或片段的 HTTPS 地址" to
        "Enter an HTTPS URL without credentials, query parameters or fragments.",
    "原配置的密钥不可用，请返回并添加新连接" to "The saved key is unavailable. Go back and add a new connection.",
    "请检查 API Key 是否完整且格式正确" to "Check that your API key is complete and correctly formatted.",
    "未获取到模型，请检查网络、协议、地址和 API Key 后重试" to
        "No models retrieved. Check the network, protocol, URL and API key, then try again.",
    "保存失败，请检查密钥和本地加密存储后重试" to "Could not save. Check your API key and local encrypted storage.",
    "解题视觉模型" to "Vision model for solving",
    "同对话模型" to "Same as chat model",
    "选择模型" to "Select model",
    "搜索模型" to "Search models",
    "没有匹配的模型" to "No matching models",
    "截图解题需要支持图片输入的模型。" to "Solving from screenshots requires a model that accepts images.",
    "默认思考强度" to "Default reasoning effort",
    "实际效果取决于模型和接口协议是否支持思考强度。" to
        "Reasoning effort only applies if the model and API protocol support it.",
    "自动" to "Auto",
    "关闭" to "Off",
    "低" to "Low",
    "高" to "High",
    "极限" to "Max",
    "自动：对话/查词用低强度提速，解题用高强度保准确" to "Auto: low effort for chat and lookup, high effort for solving.",
    "关闭思考：最快，适合闲聊或简单题目" to "Off: fastest, for casual chat and simple questions.",
    "低强度：速度优先" to "Low: prioritize speed.",
    "高强度：均衡速度与准确率" to "High: balance speed and accuracy.",
    "极限：最慢但推理最充分，适合难题" to "Max: slowest, for the most demanding questions.",
    "框选截图方式" to "Capture mode", "交互说明" to "Gestures",
    "框选截图、磁吸选区与划词自动解释" to "Capture, text snapping and automatic lookup",
    "划词自动解释" to "Look up selected text automatically",
    "需开启无障碍取词和浮窗。选中短词后会自动发送给当前模型服务商。若微信、QQ 未提供选区或文字在图片中，请双击茉莉花框选查词。" to
        "Requires Accessibility and the overlay. Short selections are sent to your model provider. For images or inaccessible selections in WeChat or QQ, double-tap the flower and crop the text instead.",
    "开启划词自动解释？" to "Enable automatic lookup?",
    "开启后，在其他应用中选中的短文本（最多 30 字）会自动发送给你配置的模型服务商，可能包含私人信息并消耗额度。仅想手动查词时请保持关闭。" to
        "Short selections (up to 30 characters) in other apps will be sent automatically to your configured model provider. This may include private data and incur charges. Leave this off for manual lookup only.",
    "确认开启" to "Enable", "取消" to "Cancel",
    "浮窗透明度" to "Overlay opacity", "颜色设置" to "Color", "字体大小与粗细" to "Font size & weight",
    "字体选择" to "Font family", "修改语言" to "Language", "背景设置" to "Background",
    "夜间深色模式" to "Dark mode", "一键分享释义卡" to "Share cards",
    "本地词汇收集册" to "Local collection", "系统无障碍设置" to "Accessibility settings",
    "复制浮窗诊断日志" to "Copy overlay logs", "返回" to "Back",
    "跟随界面颜色" to "Follow app color", "默认颜色" to "Default", "聪明蓝" to "Smart blue",
    "基佬紫" to "Violet", "春风绿" to "Spring green", "明日香橙" to "Orange", "樱花粉" to "Sakura pink",
    "中文" to "中文", "English" to "English", "默认" to "Default", "衬线" to "Serif", "等宽" to "Mono", "手写" to "Cursive",
    "常规" to "Regular", "中等" to "Medium", "半粗" to "SemiBold", "粗体" to "Bold",
    "选择照片" to "Choose photo", "恢复默认" to "Reset", "未设置背景" to "No background",
    "启动准备" to "Setup", "悬浮窗权限" to "Overlay permission", "无障碍取词" to "Accessibility",
    "截屏授权（双击框选用）" to "Screen capture", "模型 API Key" to "API Key", "去开启" to "Enable",
    "启动茉莉花浮窗" to "Start overlay", "停止茉莉花浮窗" to "Stop overlay",
)

/** Keep translated labels separate from stable stored values and user content. */
fun bi(zh: String, en: String): String = if (AppLanguage == "en") en else zh

fun tr(zh: String): String = if (AppLanguage == "en") EN[zh] ?: zh else zh

/** 按设置里的字体族生成全局 Typography（逐项继承 Material3 默认字号） */
fun appTypography(familyName: String): Typography {
    val family = fontFamilyFor(familyName)
    val base = Typography()
    return Typography(
        displayLarge = base.displayLarge.copy(fontFamily = family),
        displayMedium = base.displayMedium.copy(fontFamily = family),
        displaySmall = base.displaySmall.copy(fontFamily = family),
        headlineLarge = base.headlineLarge.copy(fontFamily = family),
        headlineMedium = base.headlineMedium.copy(fontFamily = family),
        headlineSmall = base.headlineSmall.copy(fontFamily = family),
        titleLarge = base.titleLarge.copy(fontFamily = family),
        titleMedium = base.titleMedium.copy(fontFamily = family),
        titleSmall = base.titleSmall.copy(fontFamily = family),
        bodyLarge = base.bodyLarge.copy(fontFamily = family),
        bodyMedium = base.bodyMedium.copy(fontFamily = family),
        bodySmall = base.bodySmall.copy(fontFamily = family),
        labelLarge = base.labelLarge.copy(fontFamily = family),
        labelMedium = base.labelMedium.copy(fontFamily = family),
        labelSmall = base.labelSmall.copy(fontFamily = family),
    )
}

/** 给浮窗 Compose 内容套上独立的字号倍率 / 字体 / 粗细，不影响 App 界面 */
@Composable
fun OverlayTypography(
    fontScale: Float,
    fontFamily: String,
    fontWeight: Int,
    content: @Composable () -> Unit,
) {
    val base = LocalDensity.current
    CompositionLocalProvider(
        LocalDensity provides Density(base.density, base.fontScale * fontScale.coerceIn(0.85f, 1.3f)),
        LocalTextStyle provides TextStyle(
            fontFamily = fontFamilyFor(fontFamily),
            fontWeight = fontWeightFor(fontWeight),
        ),
    ) { content() }
}

/** 常用外观色预设（ARGB） */
val ThemePresets: List<Pair<String, Int>> = listOf(
    "默认颜色" to ThemeDefaults.JASMINE_GREEN,
    "聪明蓝" to 0xFF1565C0.toInt(),
    "基佬紫" to 0xFF6A1B9A.toInt(),
    "春风绿" to 0xFF2E7D32.toInt(),
    "明日香橙" to 0xFFE65100.toInt(),
    "樱花粉" to 0xFFAD1457.toInt(),
)

val FontWeightOptions: List<Pair<String, Int>> = listOf(
    "常规" to 400, "中等" to 500, "半粗" to 600, "粗体" to 700,
)

val FontFamilyOptions: List<Pair<String, String>> = listOf(
    "默认" to "default", "衬线" to "serif", "等宽" to "mono", "手写" to "cursive",
)
