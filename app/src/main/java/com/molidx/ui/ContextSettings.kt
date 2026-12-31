package com.molidx.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.molidx.data.ModelProfile
import com.molidx.shared.ContextWindow
import com.molidx.shared.formatTokens

/** Presets apply directly. Editing a custom value must not commit intermediate keystrokes. */
@Composable
internal fun ContextSettings(contextK: Int, onApply: (Int) -> Unit) {
    var input by remember(contextK) { mutableStateOf(contextK.toString()) }
    val focus = LocalFocusManager.current
    fun applyK(k: Int) {
        input = k.toString()
        focus.clearFocus()
        onApply(k)
    }
    val parsed = input.takeIf { s -> s.all { it in '0'..'9' } }?.toIntOrNull()
    val valid = parsed != null && parsed in 16..1024
    val current = formatTokens(contextK * 1024)
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(bi("全局对话上下文 · $current", "Global chat context · $current"),
            fontSize = 14.sp, fontWeight = FontWeight.Bold, color = JasmineGreen)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf(16, 128, 256, 1024).forEach { k ->
                OutlinedButton(
                    onClick = { applyK(k) }, modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 2.dp),
                    colors = ButtonDefaults.outlinedButtonColors(
                        containerColor = if (contextK == k) JasmineMint else Color.Transparent,
                        contentColor = if (contextK == k) JasmineGreen else Color(0xFF5B776A),
                    ),
                ) { Text(formatTokens(k * 1024), fontSize = 13.sp) }
            }
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = input, onValueChange = { input = it }, singleLine = true,
                modifier = Modifier.weight(1f), isError = !valid,
                label = { Text(bi("自定义（单位 K）", "Custom (K)")) },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            )
            Button(onClick = { if (parsed != null && valid) applyK(parsed) },
                enabled = valid && parsed != contextK,
                colors = ButtonDefaults.buttonColors(containerColor = JasmineGreen),
            ) { Text(bi("应用", "Apply")) }
        }
        if (!valid) {
            Text(bi("请输入 16 到 1024 之间的整数，不含单位。", "Enter a whole number from 16 to 1024 without a unit."),
                color = Color(0xFFC0392B), fontSize = 12.sp)
        }
        Text(bi("16K–1M，默认 256K。1K = 1024 tokens，1M = 1024K。已知模型默认最多用其上限的 50%，且不超过全局设置。未知模型按设置估算，无法提供减半保护。",
            "16K–1M, default 256K. 1K = 1024 tokens; 1M = 1024K. Chats use at most 50% of a known model limit by default, never more than your setting. Unknown limits use your setting without this protection."),
            fontSize = 12.sp, color = Color(0xFF5B776A))
        Text(bi("设置立即适用于新旧会话。容量过小易略去早期对话；容量过大时，发给当前服务商的历史消息可能超过原版的 20 条，增加费用。请勤换会话。用量估算仅供参考，以服务商实际统计为准。",
            "Changes apply immediately to new and existing chats. Small windows can omit earlier messages. Large ones may send more history to your current provider than the old 20-message limit, increasing costs. Start new chats regularly. Usage is estimated; your provider’s count applies."),
            fontSize = 12.sp, color = Color(0xFF5B776A))
    }
}

internal fun ContextWindow.description(): String {
    val actual = formatTokens(limit)
    val raw = provider?.let(::formatTokens) ?: return bi(
        "模型上限未知 · 按 $actual 估算，实际可用容量可能更小。",
        "Model limit unknown · Estimating with $actual. Actual capacity may be lower.",
    )
    val mode = if (unlocked) bi("已突破 50% 保护", "50% guard off") else {
        val safe = formatTokens(checkNotNull(ceiling))
        bi("50% 保护上限 $safe", "50% cap $safe")
    }
    val hint = if (reduced) bi("（低于全局设置）", " (below setting)") else ""
    return bi("模型上限 $raw · $mode · 生效 $actual$hint",
        "Model limit $raw · $mode · Effective $actual$hint")
}

@Composable
internal fun ModelContextLabel(contextK: Int, tokens: Int?, forChat: Boolean = true, allowFull: Boolean = false) {
    val window = ContextWindow(contextK, tokens, allowFull)
    val warn = if (forChat) window.reduced || window.unlocked else tokens != null && tokens < window.configured
    val value = window.provider?.let(::formatTokens) ?: bi("未知", "unknown")
    val text = when {
        forChat -> window.description()
        warn -> bi("视觉模型上限 $value，低于对话设置。", "Vision limit $value, below chat setting.")
        else -> bi("视觉模型上限：$value", "Vision limit: $value")
    }
    Text(if (warn) "⚠ $text" else text, fontSize = 12.sp,
        color = if (warn) Color(0xFFC0392B) else Color(0xFF5B776A))
}

@Composable
internal fun ContextOverride(profile: ModelProfile, contextK: Int, onChange: (Boolean) -> Unit) {
    var confirming by remember(profile.id, profile.contextTokens, profile.allowFullContext) { mutableStateOf(false) }
    if (profile.contextTokens == null && !profile.allowFullContext) return
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(bi("突破 50% 上下文限制", "Bypass 50% context cap"),
            modifier = Modifier.weight(1f), fontSize = 13.sp, color = Color(0xFF1B3A2F))
        Switch(checked = profile.allowFullContext, onCheckedChange = { enable ->
            if (enable) confirming = true else onChange(false)
        })
    }
    if (!confirming || profile.contextTokens == null) return
    val safe = formatTokens(ContextWindow(contextK, profile.contextTokens).limit)
    val full = formatTokens(ContextWindow(contextK, profile.contextTokens, true).limit)
    val risk = Color(0xFFB43222)
    AlertDialog(
        onDismissRequest = { confirming = false },
        title = { Text(bi("突破 50% 保护？", "Bypass the 50% cap?"), color = risk) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("${profile.name} · ${profile.model}", fontWeight = FontWeight.SemiBold)
                if (safe == full) {
                    Text(bi("全局设置较低，当前仍按 $safe 生效。以后调高全局设置时，此配置将不再受 50% 保护。",
                        "Your setting keeps the budget at $safe. Raising it later will not restore the 50% cap."))
                } else {
                    Text(bi("当前生效容量：$safe → $full。", "Effective budget: $safe → $full."))
                }
                Text(bi("仅对使用此配置的对话生效，重启后保留，仍受全局设置和模型原上限约束。",
                    "Applies to all chats using this profile, including after restart. The global setting and provider limit still apply."))
                Text(bi("本地估算可能与实际用量相差很大。开启后可能发生上下文溢出、请求失败、回复截断或异常，也可能发送更多历史消息并增加费用。由此造成的后果由你自行承担。",
                    "Local estimates may be far off. Bypassing the cap can cause context overflow, failed requests, truncated or unexpected replies, more history being sent and higher charges. You accept responsibility for these consequences."), color = risk)
            }
        },
        confirmButton = { TextButton(onClick = { confirming = false; onChange(true) }) {
            Text(bi("我接受风险，开启", "Accept risks and enable"), color = risk)
        } },
        dismissButton = { TextButton(onClick = { confirming = false }) { Text(tr("取消")) } },
    )
}
