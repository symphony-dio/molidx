package com.molidx.overlay

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.molidx.shared.ContextUsage
import com.molidx.shared.formatTokens
import com.molidx.ui.bi
import com.molidx.ui.description

// used 是截去较早消息后的输入估算，不包含回复预留；分母为本次实际生效的上限。
private fun ContextUsage.summary(): String {
    val pct = used.toLong() * 100 / limit.coerceAtLeast(1)
    val percent = if (used > 0 && pct == 0L) "<1%" else "$pct%"
    return "≈${formatTokens(used)} / ${formatTokens(limit)} tokens · $percent"
}

@Composable
internal fun ChatUsageBar(
    usage: ContextUsage,
    accent: Color,
    sub: Color,
    warning: Color,
    onDetails: () -> Unit,
) {
    val n = usage.omitted
    val notice = when {
        usage.tooLong -> bi("当前输入过长，请缩短后发送", "Message too long. Shorten it to send.")
        n > 0 -> bi("已略过 $n 条历史消息", "Earlier messages omitted: $n")
        usage.window.unlocked -> bi("已突破 50% 保护", "50% context guard off")
        usage.window.reduced -> bi("50% 保护生效，低于全局设置", "50% cap applies, below setting")
        else -> null
    }
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(6.dp))
            .clickable(onClickLabel = bi("查看上下文详情", "Show context details"), onClick = onDetails)
            .padding(horizontal = 4.dp, vertical = 5.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "${bi("上下文", "Context")} ${usage.summary()}", color = sub, fontSize = 10.sp,
                modifier = Modifier.weight(1f).horizontalScroll(rememberScrollState()),
            )
            Text(" ▸", color = accent, fontSize = 12.sp)
        }
        Box(Modifier.fillMaxWidth().height(3.dp).background(sub.copy(alpha = 0.22f))) {
            val fill = (usage.used.toFloat() / usage.limit.coerceAtLeast(1)).coerceIn(0f, 1f)
            Box(Modifier.fillMaxWidth(fill).height(3.dp).background(if (notice == null) accent else warning))
        }
        if (notice != null) Text(notice, fontSize = 10.sp, lineHeight = 13.sp, color = warning)
    }
}

@Composable
internal fun ChatUsageDetails(
    usage: ContextUsage,
    ink: Color,
    sub: Color,
    warning: Color,
) {
    val configured = formatTokens(usage.window.configured)
    val reserve = formatTokens(usage.reserve)
    val total = formatTokens(usage.total)
    val n = usage.omitted
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(usage.summary(), color = ink, fontSize = 13.sp)
        if (usage.tooLong) {
            Text(
                bi(
                    "即使略过全部历史消息，系统提示和当前输入加上回复预留仍超出上限。请缩短输入或更换容量更大的模型。",
                    "Even without history, the system prompt, draft and reply reserve exceed the limit. Shorten your message or choose a larger context window.",
                ),
                fontSize = 12.sp, color = warning,
            )
        }
        Text(bi("设置上限：$configured", "Configured limit: $configured"), color = sub, fontSize = 12.sp)
        Text(usage.window.description(), fontSize = 12.sp,
            color = if (usage.window.reduced || usage.window.unlocked) warning else sub)
        Text(bi("回复预留：$reserve tokens", "Reserved for reply: $reserve tokens"), color = sub, fontSize = 12.sp)
        Text(bi("含全部历史约需 $total tokens", "With full history: ≈$total tokens"), color = sub, fontSize = 12.sp)
        if (n > 0) {
            Text(
                bi("已略过 $n 条较早的消息，本机历史不受影响。",
                    "Earlier messages omitted: $n. They remain in local history."),
                color = warning, fontSize = 12.sp,
            )
        }
        Text(
            bi("占用估算包括系统提示、保留的历史和当前输入，不含回复预留。实际用量以服务商为准。",
                "Estimates include the system prompt, retained history and draft, excluding the reply reserve. The provider’s token count may differ."),
            color = sub, fontSize = 11.sp, lineHeight = 16.sp,
        )
    }
}
