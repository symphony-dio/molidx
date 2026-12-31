package com.molidx.data

import com.molidx.shared.CHAT_FORMAT_SUFFIX
import com.molidx.shared.ChatContext
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

class PersonaStoreTest {
    @get:Rule val temp = TemporaryFolder()
    private fun open() = PersonaStore(temp.root)

    @Test fun editAndRestoreAllPresetsInPlaceWithoutTouchingCustomPersonas() = runBlocking {
        val store = open()
        val custom = Persona(name = "我的人格", systemPrompt = "保留这段原文")
        store.save(custom)
        val file = File(temp.root, "personas.json")
        val before = file.readBytes()
        val originals = PresetPersonas.all
        val edits = originals.map { p ->
            p.copy(name = "新名称 ${p.id}", systemPrompt = "第一行\n" + "整段🌼".repeat(240) + "\n末尾  ")
        }
        for (p in edits) store.save(p)
        assertEquals(edits + custom, open().all())
        for (p in edits) assertEquals(p, open().find(p.id))
        store.restorePreset(originals.first().id)
        assertEquals(listOf(originals.first()) + edits.drop(1) + custom, open().all())
        for (p in originals.drop(1)) store.restorePreset(p.id)
        assertEquals(originals + custom, open().all())
        assertArrayEquals(before, file.readBytes())
        assertEquals(1L + 2L * originals.size, store.revision.value)
    }

    @Test fun longEditedPromptAffectsBudgetAndRestoreReleasesIt() = runBlocking {
        val store = open()
        val preset = PresetPersonas.all.first()
        suspend fun tooLong(): Boolean {
            val prompt = requireNotNull(store.find(preset.id)).systemPrompt + CHAT_FORMAT_SUFFIX
            return ChatContext(emptyList(), prompt, 256, 16384).usage("hello").tooLong
        }
        assertFalse(tooLong())
        store.save(preset.copy(systemPrompt = "茉莉".repeat(4000)))
        assertTrue(tooLong())
        store.restorePreset(preset.id)
        assertFalse(tooLong())
    }

    @Test fun customEditsAndDeletesCannotRemoveOrImpersonatePresets() = runBlocking {
        val store = open()
        val preset = PresetPersonas.all.first()
        val custom = Persona(name = "自定义", systemPrompt = "一")
        store.save(custom)
        store.save(custom.copy(systemPrompt = "二"))
        assertEquals("二", store.find(custom.id)?.systemPrompt)
        assertTrue(runCatching { store.deleteCustom(preset.id) }.exceptionOrNull() is IllegalArgumentException)
        assertTrue(runCatching { store.save(custom.copy(id = preset.id)) }.isFailure)
        assertTrue(runCatching { store.save(preset.copy(systemPrompt = " ")) }.isFailure)
        assertTrue(runCatching { store.restorePreset(custom.id) }.isFailure)
        store.deleteCustom(custom.id)
        assertEquals(PresetPersonas.all, open().all())
    }

    @Test fun unreadableOverridesAreNotSilentlyReplacedOnSave() = runBlocking {
        val store = open()
        val broken = temp.newFile("persona-overrides.json")
        broken.writeText("[")
        val p = PresetPersonas.all.first()
        assertEquals(p, store.find(p.id))
        assertTrue(runCatching { store.save(p.copy(name = "另一名称")) }.exceptionOrNull() is IOException)
        assertEquals("[", broken.readText())
        assertEquals(0L, store.revision.value)
    }
}
