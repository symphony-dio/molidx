package com.molidx.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.molidx.data.ChatSession
import com.molidx.data.hasPlaceholderTitle

fun sessionLabel(session: ChatSession): String =
    if (session.hasPlaceholderTitle) bi("和茉莉的对话", "Chat with Jasmine") else session.title

private fun sortLabel(sort: String) = when (sort) {
    "first" -> bi("首次发送", "First sent")
    "name" -> bi("会话名称", "Name")
    "count" -> bi("消息条数", "Messages")
    else -> bi("最近发送", "Last sent")
}

private fun directionLabel(sort: String, ascending: Boolean) = when (sort) {
    "name" -> if (ascending) bi("↑ 升序", "↑ A–Z") else bi("↓ 降序", "↓ Z–A")
    "count" -> if (ascending) bi("↑ 从少到多", "↑ Fewest") else bi("↓ 从多到少", "↓ Most")
    else -> if (ascending) bi("↑ 从早到晚", "↑ Oldest") else bi("↓ 从晚到早", "↓ Newest")
}

/** 浮窗没有 Activity 的窗口令牌，选项直接展开，不使用弹出菜单。 */
@Composable
fun ChatSortControls(sort: String, ascending: Boolean, onSort: (String, Boolean) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (!expanded) {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                SortButton("${sortLabel(sort)} ▾", Modifier.weight(1f)) { expanded = true }
                SortButton(directionLabel(sort, ascending), Modifier.weight(1f)) { onSort(sort, !ascending) }
            }
        } else {
            listOf("last", "first", "name", "count").chunked(2).forEach { pair ->
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    pair.forEach { key ->
                        SortButton(sortLabel(key), Modifier.weight(1f), selected = sort == key) {
                            expanded = false
                            onSort(key, ascending)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SortButton(label: String, modifier: Modifier, selected: Boolean = false, onClick: () -> Unit) {
    Text(
        text = label, fontSize = 11.sp, lineHeight = 14.sp, textAlign = TextAlign.Center,
        color = Color(0xFF1B3A2F), fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
        maxLines = 1, overflow = TextOverflow.Ellipsis,
        modifier = modifier.clip(RoundedCornerShape(10.dp))
            .background(if (selected) JasmineOutline else JasmineMint)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 3.dp, vertical = 8.dp),
    )
}
