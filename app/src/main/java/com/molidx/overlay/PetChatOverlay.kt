package com.molidx.overlay

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.core.animateFloat
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.molidx.data.ChatMessage
import com.molidx.data.ChatSession
import com.molidx.data.ModelProfile
import com.molidx.data.ThemeDefaults
import com.molidx.data.chatTitle
import com.molidx.data.hasPlaceholderTitle
import com.molidx.data.userMessageTime
import com.molidx.shared.ContextUsage
import com.molidx.shared.ContextWindow
import com.molidx.ui.description
import com.molidx.shared.Prompts
import com.molidx.shared.formatTokens
import com.molidx.ui.ChatSortControls
import com.molidx.ui.MathRichText
import com.molidx.ui.OverlayTypography
import com.molidx.ui.bi
import com.molidx.ui.blendColor
import com.molidx.ui.panelBackground
import com.molidx.ui.sessionLabel
import com.molidx.ui.tr
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

private enum class ChatPicker { MODEL, THINKING, USAGE }

/**
 * 小茉莉的对话窗口：透明玻璃材质 + 对话消息流 + 表情包 + 圆角玻璃输入条。
 * 小茉莉本体由桌面浮窗（JasmineView）承担，不再出现在窗口标题里。
 * 顶部栏可拖动移动窗口，右下角可拖动缩放窗口。
 */
@Composable
fun PetChatPanel(
    messages: List<ChatMessage>,
    personaName: String,
    busy: Boolean,
    streaming: String = "",
    thinkingMode: String = Prompts.THINKING_AUTO,
    profiles: List<ModelProfile>,
    selectedProfile: ModelProfile?,
    contextK: Int,
    usage: (String) -> ContextUsage,
    ready: Boolean,
    darkMode: Boolean = false,
    sessions: List<ChatSession> = emptyList(),
    activeSessionId: String? = null,
    chatSort: String,
    chatAscending: Boolean,
    onSort: (String, Boolean) -> Unit,
    onRenameSession: (String, String) -> Unit,
    onSend: (String) -> Boolean,
    onPickProfile: (String) -> Unit,
    onCopyMessage: (String) -> Unit,
    onClose: () -> Unit,
    onSwitchPersona: () -> Unit,
    onPickThinking: (String) -> Unit = {},
    onNewChat: () -> Unit = {},
    onSelectSession: (String) -> Unit = {},
    onDeleteSession: (String) -> Unit = {},
    onClearMessages: () -> Unit = {},
    onMoveBy: (Int, Int) -> Unit = { _, _ -> },
    onResizeBy: (Int, Int) -> Unit = { _, _ -> },
    overlayBackground: String = "",
    overlayColor: Int = ThemeDefaults.JASMINE_GREEN,
    overlayFontScale: Float = 1f,
    overlayFontFamily: String = "default",
    overlayFontWeight: Int = 400,
) {
    val glassTop = if (darkMode) Color(0xE61D3028) else Color(0xECFFFFFF)
    val glassBottom = if (darkMode) Color(0xCC12201B) else Color(0xD8F4FBF8)
    val edge = if (darkMode) Color(0x33FFFFFF) else Color(0xB8FFFFFF)
    val ink = if (darkMode) Color(0xFFEAF6F0) else Color(0xFF1B3A2F)
    val sub = if (darkMode) Color(0xFFA6CFBD) else Color(0xFF6B877A)
    val accentBase = Color(overlayColor)
    val accent = if (darkMode) blendColor(accentBase, Color.White, 0.45f) else accentBase
    val assistantBubble = if (darkMode) Color(0x26FFFFFF) else Color(0xE6FFFFFF)
    val userTop = accentBase
    val userBottom = if (darkMode) blendColor(accentBase, Color.White, 0.28f) else blendColor(accentBase, Color.White, 0.18f)
    val inputBg = if (darkMode) Color(0x26FFFFFF) else Color(0xB3FFFFFF)
    val chipBg = if (darkMode) Color(0x1FFFFFFF) else Color(0x14000000)
    val warning = if (darkMode) Color(0xFFFFBE87) else Color(0xFF9B3E0A)

    val listState = rememberLazyListState()
    LaunchedEffect(activeSessionId, messages.size, streaming.length, busy) {
        val last = messages.size + if (busy) 1 else 0
        if (last > 0) runCatching { listState.animateScrollToItem(last - 1) }
    }

    var input by remember(activeSessionId) { mutableStateOf("") }
    var showEmoji by remember { mutableStateOf(false) }
    var showHistory by remember { mutableStateOf(false) }
    var picker by remember(activeSessionId) { mutableStateOf<ChatPicker?>(null) }
    val draft = input.trim()
    val estimate = remember(usage, draft) { usage(draft) }
    val modelLimit = estimate.window.provider
    val limited = estimate.window.reduced || estimate.window.unlocked
    val canSend = ready && draft.isNotEmpty() && !estimate.tooLong && !busy && picker == null && !showHistory
    // 键盘可能在重组前触发发送；只提交与用量估算相同的草稿。
    val submit = { if (canSend && input.trim() == draft && onSend(draft)) input = "" }
    val emojis = listOf(
        "🥰", "😴", "🌸", "💗", "😳", "🎵", "✨", "🤔",
        "😆", "🥺", "🌼", "💤", "😊", "👋", "🫶", "🍃",
    )

    OverlayTypography(overlayFontScale, overlayFontFamily, overlayFontWeight) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .pointerInput(Unit) {
                detectDragGestures { change, drag ->
                    change.consume()
                    onMoveBy(drag.x.roundToInt(), drag.y.roundToInt())
                }
            }
            .clip(RoundedCornerShape(28.dp))
            .panelBackground(overlayBackground, glassTop, glassBottom)
            .border(1.dp, edge, RoundedCornerShape(28.dp)),
    ) {
        Column(Modifier.fillMaxSize().padding(14.dp)) {
            // ---------- 顶部：标题与操作（整个窗口任意位置可拖动） ----------
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(bi("✿ 茉莉", "✿ Jasmine"), fontSize = 16.sp, fontWeight = FontWeight.Bold, color = accent, maxLines = 1)
                Spacer(Modifier.width(6.dp))
                Box(Modifier.weight(1f)) {
                    Text(
                        personaName, fontSize = 10.sp, color = sub, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.clip(RoundedCornerShape(50)).background(chipBg)
                            .clickable { onSwitchPersona() }.padding(horizontal = 7.dp, vertical = 5.dp),
                    )
                }
                Spacer(Modifier.width(4.dp))
                // 新对话
                Box(
                    modifier = Modifier
                        .size(30.dp)
                        .clip(CircleShape)
                        .background(chipBg)
                        .clickable { onNewChat() },
                    contentAlignment = Alignment.Center,
                ) {
                    Text("＋", fontSize = 17.sp, color = accent)
                }
                Spacer(Modifier.width(5.dp))
                // 历史对话
                Box(
                    modifier = Modifier
                        .size(30.dp)
                        .clip(CircleShape)
                        .background(if (showHistory) accent.copy(alpha = 0.2f) else chipBg)
                        .clickable { showHistory = !showHistory },
                    contentAlignment = Alignment.Center,
                ) {
                    Text("☰", fontSize = 15.sp, color = accent)
                }
                Spacer(Modifier.width(5.dp))
                Box(
                    modifier = Modifier
                        .size(30.dp)
                        .clip(CircleShape)
                        .background(chipBg)
                        .clickable { onClose() },
                    contentAlignment = Alignment.Center,
                ) {
                    Text("×", fontSize = 18.sp, color = sub)
                }
            }
            Spacer(Modifier.height(6.dp))
            // 独立一行，长模型名只挤占自己的宽度；完整名称在可滚动的面板中查看。
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                val label = when {
                    activeSessionId == null -> bi("载入会话…", "Loading…")
                    selectedProfile != null -> "${selectedProfile.name} · ${selectedProfile.model}"
                    profiles.isEmpty() -> bi("未添加配置", "No profiles")
                    else -> bi("重新选择配置", "Reselect profile")
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f).clip(RoundedCornerShape(50)).background(chipBg)
                        .clickable(enabled = activeSessionId != null) { picker = ChatPicker.MODEL }
                        .padding(horizontal = 9.dp, vertical = 7.dp),
                ) {
                    Text(
                        "${tr("模型")} ▾ $label", fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        color = if (selectedProfile == null) accent else ink, modifier = Modifier.weight(1f),
                    )
                    if (selectedProfile != null) {
                        Text(
                            (if (limited) "⚠ " else " ") + (modelLimit?.let(::formatTokens) ?: bi("未知", "Unknown")),
                            fontSize = 10.sp, color = if (limited) warning else sub, maxLines = 1,
                        )
                    }
                }
                Spacer(Modifier.width(6.dp))
                Text(
                    "${bi("思考", "Think")} ▾ ${tr(Prompts.thinkingLabel(thinkingMode))}", fontSize = 11.sp, color = ink, maxLines = 1,
                    modifier = Modifier.clip(RoundedCornerShape(50)).background(chipBg)
                        .clickable(enabled = activeSessionId != null) { picker = ChatPicker.THINKING }
                        .padding(horizontal = 9.dp, vertical = 7.dp),
                )
            }
            Spacer(Modifier.height(8.dp))

            // ---------- 消息流 ----------
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxWidth().weight(1f),
                verticalArrangement = Arrangement.spacedBy(9.dp),
            ) {
                if (messages.isEmpty()) {
                    item {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Start) {
                            GlassBubble(
                                text = bi(
                                    "嗨～我是茉莉，抱着花来陪你啦。想聊点什么，或让我帮你解答什么问题？",
                                    "Hi, I’m Jasmine! I brought you some flowers. Want to chat or ask me something?",
                                ),
                                color = ink,
                                background = assistantBubble,
                                edge = edge,
                                isUser = false,
                            )
                        }
                    }
                }
                items(messages, key = { it.id }) { m ->
                    val isUser = m.role == "user"
                    AnimatedVisibility(visible = true, enter = fadeIn() + slideInVertically { it / 3 }) {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalAlignment = if (isUser) Alignment.End else Alignment.Start,
                        ) {
                            if (isUser && isEmojiSticker(m.content)) {
                                // 纯表情消息按大号表情包呈现
                                SelectionContainer {
                                    Text(
                                        m.content.trim(),
                                        fontSize = 32.sp,
                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                    )
                                }
                            } else if (isUser) {
                                GlassBubble(
                                    text = m.content,
                                    color = Color.White,
                                    background = null,
                                    edge = null,
                                    isUser = true,
                                    brush = Brush.horizontalGradient(listOf(userTop, userBottom)),
                                )
                            } else {
                                GlassBubble(
                                    text = m.content,
                                    color = ink,
                                    background = assistantBubble,
                                    edge = edge,
                                    isUser = false,
                                )
                            }
                            // 独立于选区，避免把操作文字选进去；流式占位气泡不提供整条复制。
                            m.content.copyableText()?.let { original ->
                                Text(
                                    bi("复制整条", "Copy message"), color = sub, fontSize = 11.sp,
                                    modifier = Modifier.clip(RoundedCornerShape(10.dp))
                                        .clickable { onCopyMessage(original) }
                                        .padding(horizontal = 9.dp, vertical = 5.dp),
                                )
                            }
                        }
                    }
                }
                if (busy) {
                    if (streaming.isNotBlank()) {
                        item {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Start) {
                                GlassBubble(
                                    text = streaming,
                                    color = ink,
                                    background = assistantBubble,
                                    edge = edge,
                                    isUser = false,
                                )
                            }
                        }
                    } else {
                        item { ThinkingBubble(sub, edge) }
                    }
                }
            }
            if (activeSessionId != null) {
                ChatUsageBar(estimate, accent, sub, warning) { picker = ChatPicker.USAGE }
            }

            // ---------- 表情包面板 ----------
            if (showEmoji) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(18.dp))
                        .background(inputBg)
                        .border(1.dp, edge.copy(alpha = 0.5f), RoundedCornerShape(18.dp))
                        .padding(horizontal = 6.dp, vertical = 6.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        emojis.forEach { e ->
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(10.dp))
                                    .clickable {
                                        input = if (input.length < 120) input + e else input
                                    }
                                    .padding(horizontal = 6.dp, vertical = 3.dp),
                            ) {
                                Text(e, fontSize = 21.sp)
                            }
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
            }

            // ---------- 玻璃输入条 ----------
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(42.dp)
                        .clip(CircleShape)
                        .background(if (showEmoji) accent.copy(alpha = 0.18f) else inputBg)
                        .border(1.dp, edge.copy(alpha = 0.6f), CircleShape)
                        .clickable { showEmoji = !showEmoji },
                    contentAlignment = Alignment.Center,
                ) {
                    Text("☺", fontSize = 21.sp, color = accent)
                }
                Spacer(Modifier.width(8.dp))
                BasicTextField(
                    value = input,
                    onValueChange = { input = it },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                    keyboardActions = KeyboardActions(onSend = { submit() }),
                    textStyle = TextStyle(fontSize = 14.sp, color = ink),
                    cursorBrush = SolidColor(accent),
                    modifier = Modifier
                        .weight(1f)
                        .onFocusChanged { if (it.isFocused) showEmoji = false }
                        .clip(RoundedCornerShape(24.dp))
                        .background(inputBg)
                        .border(1.dp, edge.copy(alpha = 0.6f), RoundedCornerShape(24.dp))
                        .padding(horizontal = 16.dp, vertical = 13.dp),
                    decorationBox = { inner ->
                        Box(contentAlignment = Alignment.CenterStart) {
                            if (input.isEmpty()) {
                                Text(
                                    bi("和茉莉说点什么…", "Message Jasmine…"), fontSize = 13.sp,
                                    color = sub.copy(alpha = 0.85f), maxLines = 1, overflow = TextOverflow.Ellipsis,
                                )
                            }
                            inner()
                        }
                    },
                )
                Spacer(Modifier.width(8.dp))
                Box(
                    modifier = Modifier
                        .size(46.dp)
                        .alpha(if (canSend) 1f else 0.45f)
                        .clip(CircleShape)
                        .background(Brush.linearGradient(listOf(accent, userBottom)))
                        .clickable(enabled = canSend, onClick = submit),
                    contentAlignment = Alignment.Center,
                ) {
                    Text("↑", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = Color.White)
                }
            }
        }

        val panel = picker
        if (panel != null) {
            Column(
                Modifier.fillMaxSize().background(if (darkMode) Color(0xFF1A2C25) else Color.White)
                    .pointerInput(Unit) {
                        detectDragGestures { change, drag ->
                            change.consume()
                            onMoveBy(drag.x.roundToInt(), drag.y.roundToInt())
                        }
                    }.padding(14.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        when (panel) {
                            ChatPicker.MODEL -> bi("本次对话 · 模型", "Chat model")
                            ChatPicker.THINKING -> bi("本次对话 · 思考", "Chat reasoning")
                            ChatPicker.USAGE -> bi("上下文用量", "Context usage")
                        },
                        modifier = Modifier.weight(1f), color = ink, fontWeight = FontWeight.Bold, fontSize = 14.sp,
                    )
                    Text(
                        tr("返回"), fontSize = 12.sp, color = accent,
                        modifier = Modifier.clip(RoundedCornerShape(50)).background(chipBg)
                            .clickable { picker = null }.padding(horizontal = 12.dp, vertical = 7.dp),
                    )
                }
                Spacer(Modifier.height(6.dp))
                LazyColumn(Modifier.fillMaxWidth().weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (panel == ChatPicker.USAGE) {
                        item { ChatUsageDetails(estimate, ink, sub, warning) }
                        return@LazyColumn
                    }
                    val model = panel == ChatPicker.MODEL
                    item {
                        val hint = when {
                            !model -> bi("仅对当前会话生效，不更改默认档位。", "Only affects this chat. Your default stays the same.")
                            profiles.isEmpty() -> bi("尚无可选模型，请先在应用设置中添加模型配置。", "Add a model profile in the app settings first.")
                            else -> bi(
                                "下次发送时，所选模型的服务商也会收到上下文范围内的历史消息，可能超过 20 条。",
                                "Your next message will also send chat history that fits the context window to the selected provider. This may include more than 20 messages.",
                            )
                        }
                        Text(hint, color = sub, fontSize = 11.sp, lineHeight = 16.sp)
                    }
                    if (model) {
                        items(profiles, key = { it.id }) { profile ->
                            val picked = selectedProfile?.id == profile.id
                            Column(
                                Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                                    .background(if (picked) accent.copy(alpha = 0.15f) else chipBg)
                                    .clickable { onPickProfile(profile.id); picker = null }.padding(10.dp),
                            ) {
                                Text((if (picked) "✓ " else "") + profile.name, color = ink, fontSize = 13.sp)
                                Text(profile.model, color = sub, fontSize = 11.sp)
                                val window = ContextWindow(contextK, profile.contextTokens, profile.allowFullContext)
                                Text(window.description(), fontSize = 11.sp,
                                    color = if (window.reduced || window.unlocked) warning else sub)
                            }
                        }
                    } else {
                        items(Prompts.THINKING_LEVELS) { id ->
                            val picked = thinkingMode == id
                            Text(
                                (if (picked) "✓ " else "") + tr(Prompts.thinkingHint(id)),
                                color = ink, fontSize = 12.sp, lineHeight = 17.sp,
                                modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                                    .background(if (picked) accent.copy(alpha = 0.15f) else chipBg)
                                    .clickable { onPickThinking(id); picker = null }.padding(10.dp),
                            )
                        }
                    }
                }
            }
        }

        // ---------- 对话历史 / 数据管理（右上角按钮打开） ----------
        if (showHistory) {
            val historyState = rememberLazyListState()
            var editingId by remember { mutableStateOf<String?>(null) }
            var titleDraft by remember { mutableStateOf(TextFieldValue()) }
            LaunchedEffect(chatSort, chatAscending) { historyState.scrollToItem(0) }
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(Unit) {
                        detectDragGestures { change, drag ->
                            change.consume()
                            onMoveBy(drag.x.roundToInt(), drag.y.roundToInt())
                        }
                    }
                    .clip(RoundedCornerShape(28.dp))
                    .background(if (darkMode) Color(0xF21A2C25) else Color(0xF7FFFFFF))
                    .padding(12.dp),
            ) {
                Column(Modifier.fillMaxSize()) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(bi("对话历史", "History"), fontSize = 15.sp, fontWeight = FontWeight.Bold, color = accent, modifier = Modifier.weight(1f))
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(50))
                                .background(accent.copy(alpha = 0.16f))
                                .clickable {
                                    onNewChat()
                                    showHistory = false
                                }
                                .padding(horizontal = 10.dp, vertical = 5.dp),
                        ) {
                            Text(bi("＋ 新对话", "＋ New chat"), fontSize = 11.sp, color = accent, fontWeight = FontWeight.Bold)
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(bi("本机历史 · ${sessions.size} 个会话", "Local chats: ${sessions.size}"), fontSize = 10.sp, color = sub, modifier = Modifier.weight(1f))
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(50))
                                .clickable { onClearMessages() }
                                .padding(horizontal = 6.dp, vertical = 4.dp),
                        ) {
                            Text(bi("清空当前", "Clear current"), fontSize = 10.sp, color = sub)
                        }
                    }
                    ChatSortControls(chatSort, chatAscending, onSort)
                    Spacer(Modifier.height(4.dp))
                    LazyColumn(
                        state = historyState,
                        modifier = Modifier.fillMaxWidth().weight(1f),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        if (sessions.isEmpty()) {
                            item { Text(bi("还没有历史对话", "No chat history yet"), fontSize = 12.sp, color = sub) }
                        }
                        items(sessions, key = { it.id }) { s ->
                            if (editingId == s.id) {
                                RenameChatRow(
                                    draft = titleDraft,
                                    onChange = { titleDraft = it },
                                    onCancel = { editingId = null },
                                    onSave = { title -> onRenameSession(s.id, title); editingId = null },
                                    ink = ink, accent = accent, sub = sub, background = chipBg,
                                )
                                return@items
                            }
                            val active = s.id == activeSessionId
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(if (active) accent.copy(alpha = 0.14f) else chipBg)
                                    .clickable {
                                        onSelectSession(s.id)
                                        showHistory = false
                                    }
                                    .padding(horizontal = 10.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        (if (active) "● " else "") + sessionLabel(s),
                                        fontSize = 12.5.sp,
                                        color = ink,
                                        fontWeight = if (active) FontWeight.Bold else FontWeight.Normal,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    val count = s.messages.size
                                    val time = s.userMessageTime(chatSort)?.let(::formatSessionTime)
                                    val amount = bi("$count 条", if (count == 1) "1 msg" else "$count msgs")
                                    Text(
                                        if (time == null) amount else "$amount · $time",
                                        fontSize = 10.sp,
                                        color = sub,
                                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                Text(
                                    bi("改名", "Rename"), color = accent, fontSize = 10.sp,
                                    modifier = Modifier.clip(RoundedCornerShape(50)).clickable {
                                        val original = if (s.hasPlaceholderTitle) "" else s.title
                                        titleDraft = TextFieldValue(original, TextRange(0, original.length))
                                        editingId = s.id
                                    }.padding(horizontal = 6.dp, vertical = 5.dp),
                                )
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(50))
                                        .clickable { onDeleteSession(s.id) }
                                        .padding(horizontal = 7.dp, vertical = 5.dp),
                                ) {
                                    Text(tr("删除"), fontSize = 10.sp, color = sub.copy(alpha = 0.9f))
                                }
                            }
                        }
                    }
                    Spacer(Modifier.height(4.dp))
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(50))
                                .background(chipBg)
                                .clickable { showHistory = false }
                                .padding(horizontal = 14.dp, vertical = 6.dp),
                        ) {
                            Text(bi("返回对话", "Back to chat"), fontSize = 11.sp, color = accent)
                        }
                    }
                }
            }
        }

        // 右下角缩放手柄
        Box(
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .size(26.dp)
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
private fun RenameChatRow(
    draft: TextFieldValue,
    onChange: (TextFieldValue) -> Unit,
    onCancel: () -> Unit,
    onSave: (String) -> Unit,
    ink: Color,
    accent: Color,
    sub: Color,
    background: Color,
) {
    val focus = remember { FocusRequester() }
    val title = chatTitle(draft.text)
    val save = { if (title.isNotEmpty()) onSave(title) }
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(background).padding(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BasicTextField(
            value = draft,
            onValueChange = { value ->
                val text = value.text
                if (text.codePointCount(0, text.length) <= 100) onChange(value)
                else onChange(value.copy(text = text.substring(0, text.offsetByCodePoints(0, 100))))
            },
            modifier = Modifier.weight(1f).focusRequester(focus)
                .border(1.dp, accent, RoundedCornerShape(9.dp)).padding(7.dp),
            textStyle = TextStyle(fontSize = 12.sp, color = ink),
            cursorBrush = SolidColor(accent),
            singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { save() }),
            decorationBox = { field ->
                Box(contentAlignment = Alignment.CenterStart) {
                    if (draft.text.isEmpty()) Text(bi("会话名称", "Chat name"), fontSize = 11.sp, color = sub, maxLines = 1)
                    field()
                }
            },
        )
        Text(
            tr("取消"), fontSize = 11.sp, color = sub,
            modifier = Modifier.clickable(onClick = onCancel).padding(6.dp),
        )
        Text(
            bi("保存", "Save"), fontSize = 11.sp, color = if (title.isNotEmpty()) accent else sub,
            modifier = Modifier.clickable(enabled = title.isNotEmpty(), onClick = save).padding(6.dp),
        )
    }
    LaunchedEffect(focus) { focus.requestFocus() }
}

private fun isEmojiSticker(text: String): Boolean {
    val t = text.trim()
    if (t.isEmpty() || t.length > 6) return false
    if (t.length > 4) return false
    return t.none { it.isLetterOrDigit() } && t.any { it.code > 0x2000 }
}

/** 玻璃对话气泡：助手为半透明浅色玻璃，用户为绿色渐变 */
@Composable
private fun GlassBubble(
    text: String,
    color: Color,
    background: Color?,
    edge: Color?,
    isUser: Boolean,
    brush: Brush? = null,
) {
    val shape = if (isUser) {
        RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp, bottomEnd = 6.dp, bottomStart = 18.dp)
    } else {
        RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp, bottomEnd = 18.dp, bottomStart = 6.dp)
    }
    var modifier = Modifier
        .widthIn(max = if (isUser) 240.dp else 250.dp)
        .clip(shape)
    modifier = if (brush != null) {
        modifier.background(brush)
    } else {
        modifier.background(background ?: Color.Transparent)
    }
    if (edge != null) modifier = modifier.border(1.dp, edge, shape)
    Box(modifier = modifier.padding(horizontal = 13.dp, vertical = 9.dp)) {
        SelectionContainer {
            MathRichText(
                text = text,
                color = color,
                fontSize = 13.5.sp,
                lineHeight = 20.sp,
            )
        }
    }
}

/** 三点跳动的「茉莉正在想…」玻璃气泡 */
@Composable
private fun ThinkingBubble(sub: Color, edge: Color) {
    val infinite = androidx.compose.animation.core.rememberInfiniteTransition(label = "thinking")
    val a1 by infinite.animateFloat(
        0.3f, 1f,
        androidx.compose.animation.core.infiniteRepeatable(androidx.compose.animation.core.tween(500), androidx.compose.animation.core.RepeatMode.Reverse),
        label = "a1",
    )
    val a2 by infinite.animateFloat(
        0.3f, 1f,
        androidx.compose.animation.core.infiniteRepeatable(androidx.compose.animation.core.tween(500, 120), androidx.compose.animation.core.RepeatMode.Reverse),
        label = "a2",
    )
    val a3 by infinite.animateFloat(
        0.3f, 1f,
        androidx.compose.animation.core.infiniteRepeatable(androidx.compose.animation.core.tween(500, 240), androidx.compose.animation.core.RepeatMode.Reverse),
        label = "a3",
    )
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(16.dp))
            .background(Color(0x1AFFFFFF))
            .border(1.dp, edge, RoundedCornerShape(16.dp))
            .padding(horizontal = 13.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(bi("茉莉正在想", "Jasmine is thinking"), fontSize = 12.sp, color = sub)
        Text(" ·", fontSize = 14.sp, color = sub.copy(alpha = a1))
        Text("·", fontSize = 14.sp, color = sub.copy(alpha = a2))
        Text("·", fontSize = 14.sp, color = sub.copy(alpha = a3))
    }
}

private fun formatSessionTime(ms: Long): String =
    runCatching { SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(ms)) }.getOrDefault("")
