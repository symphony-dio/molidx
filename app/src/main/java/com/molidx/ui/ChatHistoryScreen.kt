package com.molidx.ui

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.molidx.data.ChatSession
import com.molidx.data.ChatStore
import com.molidx.data.SettingsStore
import com.molidx.data.hasPlaceholderTitle
import com.molidx.data.sortedChats
import com.molidx.data.userMessageTime
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 本地对话记录：与浮窗共享排序和会话更改，但不改变正在聊天的会话。 */
@Composable
fun ChatHistoryScreen(
    chatStore: ChatStore,
    scope: CoroutineScope,
    settingsStore: SettingsStore,
) {
    val context = LocalContext.current
    val settings by settingsStore.settings.collectAsStateWithLifecycle()
    val revision by chatStore.revision.collectAsStateWithLifecycle()
    var sessions by remember { mutableStateOf(emptyList<ChatSession>()) }
    var expanded by remember { mutableStateOf<String?>(null) }
    var renaming by remember { mutableStateOf<String?>(null) }
    val date = remember { SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.ROOT) }
    val muted = Color(0xFF5B776A)
    val ordered = remember(sessions, settings.chatSort, settings.chatAscending) {
        if (settings.chatSort == "last" && !settings.chatAscending) sessions
        else sortedChats(sessions, settings.chatSort, settings.chatAscending)
    }

    fun editChat(action: suspend () -> Unit) {
        scope.launch {
            try {
                action()
            } catch (_: IOException) {
                Toast.makeText(context, bi("保存失败，请重试", "Could not save. Please try again."), Toast.LENGTH_SHORT).show()
            }
        }
    }
    LaunchedEffect(chatStore, revision) { sessions = chatStore.sessions() }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(bi("本地对话记录", "Chat history"), fontSize = 16.sp, fontWeight = FontWeight.Bold, color = JasmineGreen)
        Text(bi("对话记录保存在本机，按时间排序只看你发送的消息。",
            "History is stored on this device. Time sorting uses only messages you sent."),
            fontSize = 12.sp, color = muted)
        ChatSortControls(settings.chatSort, settings.chatAscending) { sort, ascending ->
            settingsStore.update { it.copy(chatSort = sort, chatAscending = ascending) }
        }
        if (ordered.isEmpty()) {
            Text(bi("还没有对话。点一下桌面上的茉莉花开始聊天吧～",
                "No chats yet. Tap the Jasmine flower to start a chat."), fontSize = 13.sp, color = muted)
        }
        // 外层 MainActivity 已是 verticalScroll，不能再嵌套无限高度的 LazyColumn。
        ordered.forEach { s ->
            key(s.id) {
                Card(shape = RoundedCornerShape(12.dp), colors = CardDefaults.cardColors(containerColor = Color.White)) {
                    Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(sessionLabel(s), fontWeight = FontWeight.Bold, fontSize = 14.sp,
                            color = JasmineGreen, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        val count = s.messages.size
                        val summary = bi("$count 条", if (count == 1) "1 message" else "$count messages")
                        val sent = s.userMessageTime(settings.chatSort)?.let { date.format(Date(it)) }
                            ?: bi("尚未发送消息", "No messages sent")
                        Text("$summary · $sent", fontSize = 11.sp, color = muted)
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            val isOpen = expanded == s.id
                            HistoryAction(if (isOpen) bi("收起", "Hide") else bi("查看", "View")) {
                                expanded = if (isOpen) null else s.id
                            }
                            HistoryAction(bi("重命名", "Rename")) { renaming = s.id }
                            HistoryAction(tr("删除")) { editChat { chatStore.delete(s.id) } }
                        }
                        if (expanded == s.id) {
                            s.messages.forEach { message ->
                                val speaker = if (message.role == "user") bi("我：", "Me: ") else bi("茉莉：", "Jasmine: ")
                                Text("$speaker${message.content}", fontSize = 12.sp, color = Color(0xFF1B3A2F),
                                    modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp))
                            }
                        }
                    }
                }
                if (renaming == s.id) {
                    RenameChatDialog(s, onDismiss = { renaming = null }) { name ->
                        renaming = null
                        editChat { chatStore.rename(s.id, name) }
                    }
                }
            }
        }
    }
}

@Composable
private fun HistoryAction(label: String, onClick: () -> Unit) {
    OutlinedButton(onClick = onClick, contentPadding = PaddingValues(horizontal = 8.dp)) {
        Text(label, fontSize = 12.sp)
    }
}

@Composable
private fun RenameChatDialog(session: ChatSession, onDismiss: () -> Unit, onSave: (String) -> Unit) {
    var name by remember(session.id) { mutableStateOf(if (session.hasPlaceholderTitle) "" else session.title) }
    val count = name.codePointCount(0, name.length)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(bi("重命名会话", "Rename chat")) },
        text = {
            OutlinedTextField(
                value = name, onValueChange = { name = it }, singleLine = true,
                label = { Text(bi("会话名称", "Chat name")) },
                supportingText = { Text("$count / 100") }, isError = count > 100,
            )
        },
        confirmButton = {
            TextButton(onClick = { onSave(name) }, enabled = name.isNotBlank() && count <= 100) {
                Text(bi("保存", "Save"))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(tr("取消")) } },
    )
}
