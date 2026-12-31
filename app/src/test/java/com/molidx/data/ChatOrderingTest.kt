package com.molidx.data

import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ChatOrderingTest {
    @get:Rule val temp = TemporaryFolder()

    private fun store() = ChatStore(temp.root) { Settings() }
    private fun user(time: Long, text: String = "hello") = ChatMessage(content = text, timestamp = time)
    private fun reply(time: Long) = ChatMessage(role = "assistant", content = "reply", timestamp = time)

    @Test fun firstUserTitleIsSingleLineAndCountsUnicodeCodePointsWithoutChangingMessages() = runBlocking {
        val chats = store()
        chats.append("a", reply(1))
        chats.append("a", user(2, "  \n  "))
        val message = user(3, "  A\r\n\t" + "花".repeat(97) + "🌼x")
        chats.append("a", message)
        chats.append("a", user(4, "second"))
        val saved = store().session("a")!!
        assertEquals("A " + "花".repeat(97) + "🌼", saved.title)
        assertEquals(100, saved.title.codePointCount(0, saved.title.length))
        assertEquals(message, saved.messages[2])
        assertEquals(false, saved.titleEdited)
        assertEquals("🌼".repeat(100), chatTitle("🌼".repeat(101)))
        chats.clearMessages("a")
        assertTrue(chats.session("a")!!.hasPlaceholderTitle)
        assertEquals("new", chats.append("a", user(5, "new")).title)
    }

    @Test fun placeholderTextIsNotALanguageKeyWhenWrittenByTheUser() = runBlocking {
        val chats = store()
        val same = chats.append("same", user(1, DEFAULT_CHAT_TITLE))
        assertFalse(same.hasPlaceholderTitle)
        assertEquals(DEFAULT_CHAT_TITLE, chats.append("same", user(2)).title)
        val empty = chats.create("p")
        assertTrue(empty.hasPlaceholderTitle)
        val renamed = chats.rename(empty.id, DEFAULT_CHAT_TITLE)!!
        assertFalse(renamed.hasPlaceholderTitle)
        assertEquals(empty.updatedAt, renamed.updatedAt)
        assertEquals(DEFAULT_CHAT_TITLE, chats.append(empty.id, user(3)).title)
    }

    @Test fun renameSurvivesConcurrentWritesClearAndReopenWithoutRevivingDeletedChats() = runBlocking {
        val chats = store()
        val s = chats.create("p")
        val message = user(5)
        coroutineScope {
            launch { chats.rename(s.id, "  private\nname  ") }
            launch { chats.appendIfPresent(s.id, message) }
            launch { chats.updateChoice(s.id, thinkingMode = "off") }
        }
        val saved = store().session(s.id)!!
        assertEquals("private name", saved.title)
        assertEquals(listOf(message), saved.messages)
        assertEquals("off", saved.thinkingMode)
        assertEquals(4L, chats.revision.value)
        chats.clearMessages(s.id)
        assertEquals("private name", chats.append(s.id, user(6)).title)
        assertNull(chats.rename(s.id, "  "))
        chats.delete(s.id)
        assertNull(chats.rename(s.id, "late"))
        assertEquals(7L, chats.revision.value)
        assertTrue(store().sessions().isEmpty())
    }

    @Test fun onlyLegacyAutoNamesMigrateAndMigrationIsPersistedOnce() = runBlocking {
        val old = "123456789012345678"
        val split = "12345678901234567"
        temp.newFile("chats.json").writeText(
            """[
                {"id":"auto","modelProfileId":"a","thinkingMode":"off","updatedAt":12,"title":"$old",
                 "messages":[{"role":"assistant"},{"role":"user","content":"$old followed by more"}]},
                {"id":"split","title":"$split?","messages":[{"content":"$split🌼!"}]},
                {"id":"custom","title":"Custom","messages":[{"content":"$old extended"}]},
                {"id":"edited","title":"$old","titleEdited":true,"messages":[{"content":"$old extended"}]}
            ]""",
        )
        val chats = store()
        val auto = chats.session("auto")!!
        assertEquals("$old followed by more", auto.title)
        assertEquals(12L, auto.updatedAt)
        assertEquals("a", auto.modelProfileId)
        assertEquals("off", auto.thinkingMode)
        assertEquals("$split🌼!", chats.session("split")!!.title)
        assertEquals("Custom", chats.session("custom")!!.title)
        assertEquals(true, chats.session("custom")!!.titleEdited)
        assertEquals(old, chats.session("edited")!!.title)
        assertEquals(1L, chats.revision.value)
        val reopened = store()
        assertEquals(auto, reopened.session("auto"))
        assertEquals(0L, reopened.revision.value)
    }

    @Test fun timesIgnoreRepliesAndEditsAndUntimedChatsAreAlwaysLast() {
        val a = ChatSession(id = "a", title = "Z", messages = listOf(user(10), user(50)), updatedAt = 1)
        val b = ChatSession(id = "b", title = "alpha", messages = listOf(reply(1), user(20), reply(90)), updatedAt = 100)
        val c = ChatSession(id = "c", title = "B", messages = listOf(reply(120)))
        val d = ChatSession(id = "d", title = "D")
        val input = listOf(d, b, c, a)
        fun ids(sort: String, ascending: Boolean) = sortedChats(input, sort, ascending).joinToString("") { it.id }
        assertEquals("abcd", ids("last", false))
        assertEquals("bacd", ids("last", true))
        assertEquals("bacd", ids("first", false))
        assertEquals("abcd", ids("first", true))
        assertEquals("abcd", ids("unknown", false))
        assertEquals("bacd", ids("count", false))
        assertEquals("dcab", ids("count", true))
        assertEquals("bcda", ids("name", true))
        assertEquals("adcb", ids("name", false))
        assertEquals(listOf(d, b, c, a), input)
    }

    @Test fun displayOrderDoesNotChooseTheActiveChat() = runBlocking {
        temp.newFile("chats.json").writeText(
            """[
                {"id":"a","updatedAt":20,"messages":[{"content":"A","timestamp":1}]},
                {"id":"b","updatedAt":10,"messages":[{"content":"B","timestamp":2}]}
            ]""",
        )
        val chats = ChatStore(temp.root) { Settings(chatSort = "name", chatAscending = false) }
        assertEquals("b", chats.sessions().first().id)
        assertEquals("a", chats.activeOrDefault(null).id)
        assertEquals("b", chats.activeOrDefault("b").id)
    }
}
