package com.molidx.data

import android.content.SharedPreferences
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Proxy

class ContextSettingsTest {
    private val profile = ModelProfile("a", "one", "custom", "OPENAI", "https://example.test", "chat", "vision")
    private val encrypted = mutableMapOf<String, Any>()
    private val ordinary = mutableMapOf<String, Any>()
    private fun open() = SettingsStore(prefs(encrypted), prefs(mutableMapOf()), prefs(ordinary))

    @Test fun ordinarySettingsSurviveReopeningAndClampAtBothEnds() {
        val store = open()
        assertEquals(256, store.current().contextK)
        assertEquals("last", store.current().chatSort)
        assertFalse(store.current().chatAscending)
        for ((value, expected) in listOf(1 to 16, 16 to 16, 513 to 513, 1024 to 1024, 2048 to 1024)) {
            store.update { it.copy(contextK = value) }
            assertEquals(expected, store.current().contextK)
            assertEquals(expected, open().current().contextK)
        }
        for (sort in listOf("count", "first", "name", "last", "other")) {
            store.update { it.copy(chatSort = sort, chatAscending = true) }
            val saved = open().current()
            assertEquals(if (sort == "other") "last" else sort, saved.chatSort)
            assertTrue(saved.chatAscending)
        }
        assertFalse(encrypted.containsKey("contextK"))
    }

    @Test fun fullContextRequiresPerProfileConsentAndDoesNotTransferToCopies() {
        val store = open()
        assertTrue(store.addModelProfile(profile.copy(contextTokens = 32768), "fixture-key-one"))
        val a = store.current().modelProfiles.single()
        assertFalse(a.allowFullContext)
        assertFalse(store.setFullContext("missing", true))
        assertTrue(store.setFullContext(a.id, true))
        val allowed = open().current().modelProfiles.single()
        assertEquals(a.copy(allowFullContext = true), allowed)
        assertTrue(store.addModelProfile(allowed, "fixture-key-two"))
        val b = store.current().modelProfiles.last()
        assertFalse(b.allowFullContext)
        assertTrue(store.refreshContextLimit(a.id, mapOf("chat" to 65536)))
        assertTrue(open().current().modelProfiles.first().allowFullContext)
        assertTrue(store.refreshContextLimit(b.id, emptyMap()))
        assertFalse(store.setFullContext(b.id, true))
        assertTrue(store.setFullContext(a.id, false))
        val reopened = open()
        assertTrue(reopened.current().modelProfiles.none { it.allowFullContext })
        assertEquals(a.id, reopened.current().defaultProfileId)
        assertEquals("fixture-key-one", reopened.profileKey(a.id))
        assertEquals("fixture-key-two", reopened.profileKey(b.id))
    }

    @Test fun invalidPreferencesDoNotDiscardOtherSettings() {
        ordinary.putAll(mapOf("domain" to "test", "contextK" to "1M", "chatSort" to "bad", "chatAscending" to 1))
        val settings = open().current()
        assertEquals("test", settings.domain)
        assertEquals(256, settings.contextK)
        assertEquals("last", settings.chatSort)
        assertFalse(settings.chatAscending)
        ordinary["contextK"] = Int.MIN_VALUE
        assertEquals(16, open().current().contextK)
        ordinary["contextK"] = Int.MAX_VALUE
        assertEquals(1024, open().current().contextK)
    }

    @Test fun legacyAndMalformedMetadataStayUnknownEvenWithUserBudget() {
        encrypted["apiKey"] = "fixture-secret"
        val migrated = open().current()
        assertNull(requireNotNull(migrated.defaultProfile).contextTokens)
        val index = JSONObject(ModelProfiles.encode(migrated))
        val first = index.getJSONArray("profiles").getJSONObject(0)
        assertFalse(first.has("contextTokens"))
        val base = Settings(contextK = 512)
        assertEquals(migrated.modelProfiles, ModelProfiles.decode(base, index.toString()).modelProfiles)
        for (bad in listOf(0, -1, 12.5, 4_294_967_297L, "128K", true, JSONObject.NULL)) {
            first.put("contextTokens", bad)
            val loaded = ModelProfiles.decode(base, index.toString())
            assertEquals(migrated.modelProfiles, loaded.modelProfiles)
        }
    }

    @Test fun refreshOnlyChangesRequestedAccountAndChatModelNotDefaultOrKeys() {
        val store = open()
        assertTrue(store.addModelProfile(profile.copy(contextTokens = 2_000_001), "fixture-key-one"))
        assertTrue(store.addModelProfile(profile, "fixture-key-two"))
        val before = store.current()
        val (a, b) = before.modelProfiles
        assertFalse(store.refreshContextLimit("missing", mapOf("chat" to 99)))
        val limits = mapOf("chat" to 15_991, "vision" to 4096)
        assertTrue(store.refreshContextLimit(b.id, limits))
        assertTrue(store.refreshContextLimit(b.id, limits))
        val reopened = open()
        assertEquals(before.copy(modelProfiles = listOf(a, b.copy(contextTokens = 15_991))), reopened.current())
        assertEquals("fixture-key-one", reopened.apiKey())
        assertEquals("fixture-key-two", reopened.profileKey(b.id))
        assertTrue(reopened.refreshContextLimit(b.id, mapOf("vision" to 4096)))
        assertEquals(before, open().current())
        assertTrue(reopened.refreshContextLimit(a.id, mapOf("chat" to -1)))
        assertNull(requireNotNull(open().current().defaultProfile).contextTokens)
        assertFalse(ordinary.containsKey(ModelProfiles.INDEX))
    }

    // 本地 JVM 仅模拟偏好存储；走真实的 SettingsStore 读、写和重启逻辑。
    private fun prefs(data: MutableMap<String, Any>) = Proxy.newProxyInstance(
        javaClass.classLoader, arrayOf(SharedPreferences::class.java, SharedPreferences.Editor::class.java),
    ) { proxy, method, arguments ->
        val args = arguments.orEmpty()
        when (method.name) {
            "getAll" -> data.toMap()
            "contains" -> data.containsKey(args[0] as String)
            "getString", "getInt", "getBoolean", "getFloat" -> data[args[0] as String] ?: args[1]
            "edit" -> proxy
            "putString", "putInt", "putBoolean", "putFloat" -> {
                data[args[0] as String] = requireNotNull(args[1])
                proxy
            }
            "remove" -> { data.remove(args[0] as String); proxy }
            "commit" -> true
            "apply" -> null
            else -> error(method.name)
        }
    } as SharedPreferences
}
