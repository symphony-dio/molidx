package com.molidx.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.molidx.data.Persona
import com.molidx.data.PersonaStore
import com.molidx.data.PresetPersonas
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

// 只翻译内置人格的展示文案，不改名称、提示词或模型请求。
internal fun Persona.displayName(): String {
    if (!builtin || name != PresetPersonas.original(id)?.name) return name
    return when (id) {
        PresetPersonas.DEFAULT_ID -> bi(name, "Jasmine · Desktop buddy")
        "preset_tutor" -> bi(name, "Problem-solving tutor")
        "preset_tsundere" -> bi(name, "Witty mentor")
        "preset_gentle" -> bi(name, "Gentle guide")
        else -> name
    }
}

private fun Persona.preview(): String {
    val original = systemPrompt
    if (!builtin || systemPrompt != PresetPersonas.original(id)?.systemPrompt) return original
    return when (id) {
        PresetPersonas.DEFAULT_ID -> bi(original, "A warm, curious friend who loves a good chat.")
        "preset_tutor" -> bi(original, "Works through each step and flags common mistakes.")
        "preset_tsundere" -> bi(original, "Opens with a joke, then gets straight to the point.")
        "preset_gentle" -> bi(original, "Starts with everyday examples and explains each new idea.")
        else -> original
    }
}

/**
 * 人格设定页：用户 DIY 自定义茉莉桌宠的身份、语气与答题风格。
 * 预设和自定义人格均可查看及编辑；仅预设可恢复默认，仅自定义人格可删除。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PersonaScreen(
    personaStore: PersonaStore,
    activePersonaId: String,
    onSelect: (String) -> Unit,
    scope: CoroutineScope,
) {
    var personas by remember { mutableStateOf(emptyList<Persona>()) }
    var editing by remember { mutableStateOf<Persona?>(null) }
    var expanded by remember { mutableStateOf<String?>(null) }
    var restoring by remember { mutableStateOf<Persona?>(null) }
    var busy by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<(() -> String)?>(null) }

    androidx.compose.runtime.LaunchedEffect(personaStore) {
        personaStore.revision.collect { personas = personaStore.all() }
    }

    fun update(action: suspend () -> Unit) {
        if (busy) return
        busy = true
        failed = false
        status = null
        scope.launch {
            try {
                action()
            } catch (_: IOException) {
                failed = true
            } finally {
                busy = false
            }
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(bi("人格设定 · DIY 你的茉莉", "Personas · Customize Jasmine"),
            fontSize = 16.sp, fontWeight = FontWeight.Bold, color = JasmineGreen)
        Text(
            bi("选定的人设决定「单点茉莉花」展开对话时的身份、语气与答题风格。",
                "The persona you choose sets Jasmine’s role, tone and style when you tap the flower to chat."),
            fontSize = 12.sp, color = Color(0xFF5B776A),
        )

        // 外层 MainActivity 已是 verticalScroll：不能再嵌套 LazyColumn（无限高度约束会崩溃）
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            personas.forEach { p ->
                val active = p.id == activePersonaId
                Card(
                    shape = RoundedCornerShape(12.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = if (active) JasmineMint else Color.White,
                    ),
                ) {
                    Column(Modifier.fillMaxWidth().padding(12.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    p.displayName() + (if (active) bi("  · 使用中", "  · In use") else ""),
                                    fontWeight = FontWeight.Bold, fontSize = 14.sp, color = JasmineGreen,
                                )
                                Text(
                                    p.preview(), overflow = TextOverflow.Ellipsis,
                                    fontSize = 11.sp, color = Color(0xFF5B776A), maxLines = 2,
                                )
                            }
                            Button(
                                onClick = { onSelect(p.id) },
                                enabled = !active && !busy,
                                modifier = Modifier.height(32.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = JasmineGreen),
                            ) { Text(if (active) bi("当前", "Active") else bi("选用", "Use"), fontSize = 11.sp) }
                        }
                        val changed = p.builtin && p != PresetPersonas.original(p.id)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            TextButton(onClick = { expanded = if (expanded == p.id) null else p.id }) {
                                Text(if (expanded == p.id) bi("收起", "Collapse") else bi("查看全文", "View full prompt"))
                            }
                            TextButton(enabled = !busy, onClick = { editing = p; failed = false }) {
                                Text(bi("编辑", "Edit"))
                            }
                            if (changed) TextButton(enabled = !busy, onClick = { restoring = p }) {
                                Text(bi("恢复默认", "Restore default"))
                            }
                            if (!p.builtin) TextButton(enabled = !busy, onClick = {
                                update {
                                    personaStore.deleteCustom(p.id)
                                    if (p.id == activePersonaId) onSelect(PresetPersonas.DEFAULT_ID)
                                }
                            }) { Text(tr("删除")) }
                        }
                        if (expanded == p.id) SelectionContainer {
                            Text(p.systemPrompt, fontSize = 14.sp, lineHeight = 21.sp, color = Color(0xFF1B3A2F))
                        }
                    }
                }
            }
        }

        OutlinedButton(
            enabled = !busy, onClick = { editing = Persona(); failed = false },
            modifier = Modifier.fillMaxWidth(),
        ) { Text(bi("+ 新建自定义人格", "+ Create a custom persona")) }

        val failure = bi("无法保存，请检查本机存储后重试。", "Could not save. Check device storage and retry.")
        if (failed && editing == null) Text(failure, color = Color(0xFFB43222))
        status?.let { Text(it(), fontSize = 12.sp, color = JasmineGreen) }

        restoring?.let { original ->
            AlertDialog(
                onDismissRequest = { restoring = null },
                title = { Text(bi("恢复默认人格？", "Restore default persona?")) },
                text = { Text(bi("「${original.displayName()}」的名称和完整设定将恢复为初始内容，当前修改将丢失。其他人格和聊天记录不变。",
                    "Reset the name and full prompt of “${original.displayName()}”? Your edits will be lost. Other personas and chat history will not change.")) },
                confirmButton = { TextButton(onClick = {
                    restoring = null
                    update {
                        val restored = personaStore.restorePreset(original.id)
                        status = { bi("已恢复「${restored.displayName()}」", "Restored “${restored.displayName()}”.") }
                    }
                }) { Text(bi("恢复默认", "Restore default")) } },
                dismissButton = { TextButton(onClick = { restoring = null }) { Text(tr("取消")) } },
            )
        }
        editing?.let { target ->
            PersonaEditor(target, busy, if (failed) failure else null,
                cancel = { editing = null; failed = false },
                save = { draft ->
                    update {
                        val saved = personaStore.save(draft)
                        onSelect(saved.id)
                        editing = null
                        status = { bi("已保存并启用「${saved.displayName()}」", "Saved and activated “${saved.displayName()}”.") }
                    }
                },
            )
        }
    }
}

/** A separate, scrollable editor opens at the prompt, not at the bottom of the persona list. */
@Composable
private fun PersonaEditor(
    target: Persona, busy: Boolean, error: String?, cancel: () -> Unit, save: (Persona) -> Unit,
) {
    var name by remember(target) { mutableStateOf(target.name) }
    var prompt by remember(target) { mutableStateOf(target.systemPrompt) }
    Dialog(onDismissRequest = { if (!busy) cancel() },
        properties = DialogProperties(usePlatformDefaultWidth = false, dismissOnClickOutside = false)) {
        Card(Modifier.fillMaxSize().imePadding().padding(12.dp),
            colors = CardDefaults.cardColors(containerColor = Color.White)) {
            Column(Modifier.fillMaxSize().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(if (target.name.isEmpty()) bi("新建人格", "New persona") else bi("编辑人格", "Edit persona"),
                    fontWeight = FontWeight.Bold, color = JasmineGreen)
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (target.builtin) Text(bi("直接修改此内置人格，保存后可恢复默认。",
                        "Edits apply to this built-in persona. You can restore its defaults after saving."), fontSize = 12.sp)
                    OutlinedTextField(value = name, onValueChange = { name = it }, enabled = !busy,
                        label = { Text(bi("人设名称", "Persona name")) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(value = prompt, onValueChange = { prompt = it }, enabled = !busy,
                        label = { Text(bi("完整人格设定", "Full persona prompt")) },
                        minLines = 8, modifier = Modifier.fillMaxWidth())
                }
                if (error != null) Text(error, color = Color(0xFFB43222), fontSize = 12.sp)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    TextButton(enabled = !busy, onClick = cancel) { Text(tr("取消")) }
                    Button(onClick = { save(target.copy(name = name.trim(), systemPrompt = prompt)) },
                        enabled = !busy && name.isNotBlank() && prompt.isNotBlank(), modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.buttonColors(containerColor = JasmineGreen)) {
                        Text(bi("保存并启用", "Save and use"))
                    }
                }
            }
        }
    }
}
