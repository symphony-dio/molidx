package com.molidx.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.molidx.shared.Card
import com.molidx.shared.LinkTerm
import com.molidx.shared.Prompts

/** 双读法释义卡：复用扩展的全部字段与交互（收藏 / 再查一次 / 点芯片继续查 / 分享） */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ExplanationCard(
    card: Card,
    isSaved: Boolean,
    onSave: (Card) -> Unit,
    onUnsave: (Card) -> Unit,
    onAgain: (Card) -> Unit,
    onQueryTerm: (String) -> Unit,
    onShare: (Card) -> Unit,
    modifier: Modifier = Modifier,
) {
    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = Color.White),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp),
    ) {
        Column(Modifier.padding(16.dp)) {
            Text(card.term, fontSize = 22.sp, fontWeight = FontWeight.Bold, color = JasmineGreen)
            if (card.termEn.isNotBlank()) {
                Text(card.termEn, fontSize = 13.sp, color = Color(0xFF5B776A))
            }
            Spacer(Modifier.height(10.dp))

            Section(bi("大白话", "In plain terms"), card.plain)
            Section(bi("严谨定义", "Formal definition"), card.rigorous)
            if (card.example.isNotBlank()) Section(bi("举个栗子", "Example"), card.example)

            Links(bi("相关义项", "Related meanings"), card.senses, onQueryTerm)
            Links(bi("先懂这些", "Prerequisites"), card.prereq, onQueryTerm)
            Links(bi("可以继续探索", "Explore further"), card.downstream, onQueryTerm)

            if (card.tags.isNotEmpty()) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    card.tags.forEach { AssistChip(onClick = {}, label = { Text("#$it", fontSize = 11.sp) }) }
                }
                Spacer(Modifier.height(8.dp))
            }

            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = { if (isSaved) onUnsave(card) else onSave(card) },
                    colors = ButtonDefaults.buttonColors(containerColor = JasmineGreen),
                ) { Text(if (isSaved) bi("已收藏 · 取消", "Unsave") else bi("收藏", "Save")) }
                OutlinedButton(onClick = { onAgain(card) }) { Text(bi("再查一次", "Look up again")) }
                OutlinedButton(onClick = { onShare(card) }) { Text(bi("分享卡", "Share")) }
            }
            Spacer(Modifier.height(6.dp))
            Text(
                bi(Prompts.DISCLAIMER, "AI-generated explanation. Check it against authoritative sources."),
                fontSize = 11.sp, color = Color(0xFF8A9A93),
            )
        }
    }
}

@Composable
private fun Section(title: String, body: String) {
    if (body.isBlank()) return
    Text(title, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = JasmineGreen)
    Text(body, fontSize = 14.sp, lineHeight = 21.sp, color = Color(0xFF1B3A2F))
    Spacer(Modifier.height(8.dp))
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Links(title: String, links: List<LinkTerm>, onQueryTerm: (String) -> Unit) {
    if (links.isEmpty()) return
    Text(title, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = JasmineGreen)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        links.forEach { link ->
            AssistChip(
                onClick = { onQueryTerm(link.term) },
                label = { Text(link.term, fontSize = 12.sp) },
            )
        }
    }
    Spacer(Modifier.height(8.dp))
}

@Composable
fun SectionHeader(text: String) {
    Text(text, style = MaterialTheme.typography.titleMedium, color = JasmineGreen, fontWeight = FontWeight.Bold)
}
