package com.molidx.data

import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SessionChoiceTest {
    @get:Rule val temp = TemporaryFolder()

    private val first = ModelProfile("a", "甲", "one", "OPENAI", "https://one.example", "chat", "vision")
    private val second = first.copy(id = "b", name = "乙", providerId = "two", apiBase = "https://two.example")
    private var settings = Settings(
        modelProfiles = listOf(first, second), defaultProfileId = first.id, thinkingMode = "high",
    )
    private fun store() = ChatStore(temp.root) { settings }

    @Test fun explicitAndImplicitSessionsKeepCreationDefaultsAcrossReopen() = runBlocking {
        val chats = store()
        val implicit = chats.activeOrDefault(null)
        settings = settings.copy(defaultProfileId = second.id, thinkingMode = "off")
        val explicit = chats.create("persona")
        settings = settings.copy(defaultProfileId = first.id, thinkingMode = "max")
        val appended = chats.append("from-solve", ChatMessage(content = "问题", mode = "solve"))
        val reopened = store()
        assertEquals(implicit, reopened.activeOrDefault(implicit.id))
        assertEquals(first.id, implicit.modelProfileId)
        assertEquals("high", implicit.thinkingMode)
        assertEquals(second.id, reopened.session(explicit.id)?.modelProfileId)
        assertEquals("off", reopened.session(explicit.id)?.thinkingMode)
        assertEquals(first.id, reopened.session(appended.id)?.modelProfileId)
        assertEquals("max", reopened.session(appended.id)?.thinkingMode)
    }

    @Test fun legacyHistoryMigratesOnceAndOnlyFillsMissingFields() = runBlocking {
        temp.newFile("chats.json").writeText(
            """[
                {"id":"old","updatedAt":42,"messages":[{"content":"旧消息"}]},
                {"id":"partial","modelProfileId":"gone"},
                {"id":"partial2","thinkingMode":"off"}
            ]""",
        )
        val chats = store()
        settings = settings.copy(defaultProfileId = second.id, thinkingMode = "low")
        assertEquals(3, chats.sessions().size)
        val reopened = store()
        val old = reopened.session("old")!!
        assertEquals(first.id, old.modelProfileId)
        assertEquals("high", old.thinkingMode)
        assertEquals(42L, old.updatedAt)
        assertEquals("旧消息", old.messages.single().content)
        assertEquals("gone", reopened.session("partial")?.modelProfileId)
        assertEquals("off", reopened.session("partial2")?.thinkingMode)
    }

    @Test fun sessionEditsAndMessageAppendDoNotOverwriteOneAnother() = runBlocking {
        val chats = store()
        val a = chats.create("p")
        val b = chats.create("p")
        val message = ChatMessage(content = "保留这条消息")
        coroutineScope {
            launch { chats.updateChoice(a.id, modelProfileId = second.id) }
            launch { chats.updateChoice(a.id, thinkingMode = "max") }
            launch { chats.appendIfPresent(a.id, message) }
        }
        val saved = store().session(a.id)!!
        assertEquals(second, saved.selectedProfile(settings.modelProfiles))
        assertEquals("max", saved.thinkingMode)
        assertEquals(listOf(message), saved.messages)
        assertEquals(b, chats.session(b.id))
        assertEquals(first.id, settings.defaultProfileId)
        assertEquals("high", settings.thinkingMode)
        chats.clearMessages(a.id)
        assertEquals(second.id, chats.session(a.id)?.modelProfileId)
        assertEquals("max", chats.session(a.id)?.thinkingMode)
    }

    @Test fun missingOrDeletedProfileNeedsExplicitReselectionEvenWithAnotherDefault() = runBlocking {
        val chats = store()
        val original = chats.activeOrDefault(null)
        settings = settings.copy(modelProfiles = emptyList(), defaultProfileId = "")
        val unconfigured = chats.create("p")
        settings = settings.copy(modelProfiles = listOf(second), defaultProfileId = second.id)
        for (session in listOf(original, unconfigured)) {
            val saved = store().session(session.id)!!
            assertNull(saved.selectedProfile(settings.modelProfiles))
            assertNull(chats.updateChoice(session.id, modelProfileId = first.id))
            assertNull(chats.updateChoice(session.id, thinkingMode = "invalid"))
            assertEquals(session, chats.session(session.id))
            val fixed = chats.updateChoice(session.id, modelProfileId = second.id)!!
            assertEquals(second, fixed.selectedProfile(settings.modelProfiles))
        }
    }

    @Test fun lateReplyAndSelectionDoNotResurrectDeletedChat() = runBlocking {
        val chats = store()
        val removed = chats.create("p")
        chats.delete(removed.id)
        assertNull(chats.appendIfPresent(removed.id, ChatMessage(role = "assistant", content = "late")))
        assertNull(chats.updateChoice(removed.id, modelProfileId = second.id))
        assertTrue(store().sessions().isEmpty())
    }
}
