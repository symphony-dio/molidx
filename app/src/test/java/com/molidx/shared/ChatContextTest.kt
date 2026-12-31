package com.molidx.shared

import com.molidx.data.ChatMessage
import org.junit.Assert.*
import org.junit.Test

class ChatContextTest {
    private fun user(text: String) = ChatMessage(role = "user", content = text)
    private fun reply(text: String) = ChatMessage(role = "assistant", content = text)

    @Test fun capacityIsBoundedButNeverRaisesAProviderLimit() {
        fun usage(k: Int, maximum: Int?) = ChatContext(emptyList(), "system", k, maximum).usage("hello")
        assertEquals(16 * 1024, usage(-1, null).limit)
        assertEquals(256 * 1024, usage(256, null).limit)
        assertEquals(1_048_576, usage(Int.MAX_VALUE, null).limit)
        assertEquals(16 * 1024, usage(16, 1_000_000).limit)
        assertEquals(6061, usage(256, 12_123).limit)
        assertEquals(2048, usage(16, null).reserve)
        assertEquals(128, usage(256, 1024).reserve)
        assertEquals("1M", formatTokens(1_048_576))
        assertEquals("16K", formatTokens(16_384))
        assertEquals("16000", formatTokens(16_000))
    }

    @Test fun protectionUsesHalfTheModelNotHalfTheSetting() {
        fun limit(k: Int, maximum: Int?, full: Boolean = false) =
            ChatContext(emptyList(), "", k, maximum, full).usage("").limit
        assertEquals(524288, limit(1024, 1048576))
        assertEquals(1048576, limit(1024, 1048576, true))
        assertEquals(262144, limit(256, 1048576))
        assertEquals(262144, limit(256, 1048576, true))
        assertEquals(65536, limit(256, 131072))
        assertEquals(131072, limit(256, 131072, true))
        assertEquals(16384, limit(16, null, true))
        assertEquals(8192, limit(16, 16385))
        assertTrue(ChatContext(emptyList(), "", 16, 1).usage("x").tooLong)
    }

    @Test fun changingGuardRecomputesHistoryAndDraftWithoutDeletingMessages() {
        val long = "x".repeat(32000)
        val history = listOf(user(long), reply("ok"))
        val safe = ChatContext(history, "", 256, 16384)
        val full = ChatContext(history, "", 256, 16384, true)
        assertTrue(safe.usage(long).tooLong)
        assertThrows(IllegalArgumentException::class.java) { safe.request(long) }
        assertFalse(full.usage(long).tooLong)
        assertEquals(1, safe.request("next").size)
        assertEquals(3, full.request("next").size)
        assertEquals(2, history.size)
    }

    @Test fun estimatesCodePointsNotUtf16AndIncludesPersonaFormatAndDraft() {
        assertEquals(0, estimatedTokens(""))
        assertEquals(1, estimatedTokens("abcd"))
        assertEquals(3, estimatedTokens("茉莉"))
        assertEquals(3, estimatedTokens("🌸"))
        val base = ChatContext(emptyList(), "", 256, null).usage("")
        val active = ChatContext(emptyList(), "a" + CHAT_FORMAT_SUFFIX, 256, null)
        assertTrue(active.usage("").used > base.used)
        assertEquals(6 + estimatedTokens("输入"), active.usage("输入").used - active.usage("").used)
    }

    @Test fun historyBeyondTwentyMessagesIsEligibleAndNotPermanentlyTrimmed() {
        val rows = (1..25).flatMap { listOf(user("ask $it"), reply("answer $it")) }
        val big = ChatContext(rows, "persona", 256, null)
        val small = ChatContext(rows, "persona", 256, 256)
        val selected = small.request("next")
        val meter = small.usage("next")
        assertTrue(meter.used + meter.reserve <= meter.limit)
        assertEquals(0, meter.omitted % 2)
        assertTrue(meter.omitted > 0)
        assertEquals(rows.size - meter.omitted + 1, selected.size)
        assertEquals(selected.first().content, rows[meter.omitted].content)
        assertEquals("user", selected.first().role)
        assertEquals("answer 25", selected[selected.lastIndex - 1].content)
        assertEquals("next", selected.last().content)
        assertEquals(51, big.request("next").size)
        assertEquals(big.usage("next").total, meter.total)
        assertEquals(50, rows.size)
    }

    @Test fun oldAnswerIsNeverSentAloneAndOverlongMandatoryTextIsNotTruncated() {
        val history = listOf(reply("orphan"), user("长".repeat(20000)), reply("short"))
        val ctx = ChatContext(history, "system", 16, null)
        assertEquals(listOf(ChatClient.Msg("user", "question")), ctx.request("question"))
        assertEquals(3, ctx.usage("question").omitted)
        val tooLong = "界".repeat(12000)
        assertTrue(ctx.usage(tooLong).tooLong)
        assertThrows(IllegalArgumentException::class.java) { ctx.request(tooLong) }
        assertTrue(ChatContext(history, tooLong, 16, null).usage("?").tooLong)
        assertFalse(ctx.usage("ok").tooLong)
    }

    @Test fun exactFitAndOneTokenOverHaveDistinctOutcomes() {
        // 16K minus 2K response, 4 protocol, 6 message framing tokens.
        val text = "x".repeat((16 * 1024 - 2048 - 10) * 4)
        val ctx = ChatContext(emptyList(), "", 16, null)
        assertFalse(ctx.usage(text).tooLong)
        assertTrue(ctx.usage(text + "x").tooLong)
        assertEquals(text, ctx.request(text).single().content)
    }
}
