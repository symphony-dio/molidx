package com.molidx.data

import android.content.SharedPreferences
import com.molidx.shared.Prompts
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Proxy

class ModelProfilesTest {
    private val encrypted = MemoryPrefs()
    private val fallback = MemoryPrefs()
    private val ordinary = MemoryPrefs()
    private fun open() = SettingsStore(encrypted.prefs, fallback.prefs, ordinary.prefs)
    private fun entry(model: String) = ModelProfile(
        "", "相同名称", "deepseek", "OPENAI", "https://example.test/v1", model, "",
    )

    @Test fun emptyInstallAndVisitedOnlyProvidersHaveNoImplicitModel() {
        encrypted.data["provider_profile_deepseek"] = profileJson("visited")
        encrypted.data["model"] = "old-default"
        val store = open()
        assertTrue(store.current().modelProfiles.isEmpty())
        assertEquals("", store.current().defaultProfileId)
        assertEquals("", store.profileKey(""))
        assertEquals("", store.current().model)
        assertEquals("", store.current().apiBase)
        assertFalse(store.hasApiKey.value)
        assertFalse(store.addModelProfile(entry(" "), "test-value-one"))
        assertFalse(store.addModelProfile(entry("valid"), ""))
        assertFalse(store.addModelProfile(entry("echo-test-value-one"), "test-value-one"))
        assertFalse(store.setDefaultProfile("missing"))
        assertFalse(store.deleteModelProfile("missing"))
    }

    @Test fun sameProviderProfilesKeepSeparateKeysAndDoNotExposeThemInMetadata() {
        val store = open()
        val stale = store.current()
        assertTrue(store.addModelProfile(entry("first"), "test-value-one"))
        val first = store.current().defaultProfileId
        assertTrue(first.isNotBlank())
        assertTrue(store.addModelProfile(entry("deepseek-chat").copy(id = first), "test-value-two"))
        val second = store.current().modelProfiles.last().id
        assertNotEquals(first, second)
        assertEquals(first, store.current().defaultProfileId)
        assertTrue(store.setDefaultProfile(second))
        store.update { stale.copy(thinkingMode = "high", darkMode = true) }

        val reopened = open()
        assertEquals("high", reopened.current().thinkingMode)
        assertEquals("deepseek-chat", reopened.current().model)
        assertEquals("test-value-one", reopened.profileKey(first))
        assertEquals("test-value-two", reopened.apiKey())
        assertTrue(reopened.hasApiKey.value)
        assertFalse(reopened.current().toString().contains("test-value"))
        assertFalse(encrypted.data.getValue(ModelProfiles.INDEX).toString().contains("test-value"))
        assertFalse(ordinary.data.toString().contains("test-value"))
        assertFalse(ordinary.data.toString().contains("deepseek-chat"))
        assertTrue(fallback.data.isEmpty())
        assertTrue(reopened.deleteModelProfile(second))
        assertEquals(first, reopened.current().defaultProfileId)
        assertEquals("test-value-one", reopened.apiKey())
        assertEquals("", reopened.profileKey(second))
        assertFalse(encrypted.data.containsKey(ModelProfiles.keySlot(second)))
        assertTrue(reopened.deleteModelProfile(first))
        assertFalse(reopened.hasApiKey.value)
        assertEquals("", open().current().defaultProfileId)
    }

    @Test fun migrationUsesCurrentGlobalKeyOnlyForCurrentEndpointAndImportsOtherSavedProfilesOnce() {
        encrypted.data.putAll(mapOf(
            "providerId" to "openai_compat", "apiKey" to "test-current",
            "apiBase" to "https://current.test", "model" to "current-model", "visionModel" to "vision",
            "provider_profile_openai_compat" to profileJson("stale"),
            "provider_profile_gemini" to profileJson("other-model", "GEMINI"),
            "provider_key_gemini" to "test-scoped",
            "provider_profile_anthropic" to profileJson("visited-only"),
        ))
        fallback.data["provider_profile_kimi"] = profileJson("older-device")
        fallback.data["provider_key_kimi"] = "test-legacy"
        val store = open()
        val profiles = store.current().modelProfiles
        assertEquals(listOf("openai_compat", "gemini", "kimi"), profiles.map { it.providerId })
        assertEquals("current-model", store.current().model)
        assertEquals("vision", store.current().visionModel)
        assertEquals("https://current.test", store.current().apiBase)
        assertEquals("GEMINI", profiles[1].apiProtocol)
        assertEquals(listOf("test-current", "test-scoped", "test-legacy"), profiles.map { store.profileKey(it.id) })
        assertTrue(fallback.data.isEmpty())
        assertFalse(encrypted.data.keys.any { it == "apiKey" || it.startsWith("provider_key_") })
        assertEquals(profiles, open().current().modelProfiles)
        for (p in profiles) assertTrue(store.deleteModelProfile(p.id))
        fallback.data["apiKey"] = "test-residue" // 模拟旧明文清理未成功。
        assertTrue(open().current().modelProfiles.isEmpty())
    }

    @Test fun recoverDistinctFallbackProfilesButNeverGuessWhereAnOrphanKeyBelongs() {
        encrypted.data["provider_profile_gemini"] = profileJson("first", "GEMINI")
        encrypted.data["provider_key_gemini"] = "test-first"
        fallback.data["provider_profile_gemini"] = profileJson("second", "GEMINI")
        fallback.data["provider_key_gemini"] = "test-second"
        fallback.data["apiKey"] = "test-second"
        fallback.data["provider_key_kimi"] = "test-orphan"
        val store = open()
        val profiles = store.current().modelProfiles
        assertEquals(listOf("first", "second"), profiles.map { it.model })
        assertEquals(listOf("test-first", "test-second"), profiles.map { store.profileKey(it.id) })
        assertEquals("test-orphan", fallback.data["provider_key_kimi"])
        assertFalse(fallback.data.containsKey("apiKey"))
        assertFalse(fallback.data.containsKey("provider_key_gemini"))
    }

    @Test fun scopedKeyWinsAndFirstGenerationGlobalKeySurvivesUpgrade() {
        encrypted.data["apiKey"] = "test-global"
        encrypted.data["provider_key_deepseek"] = "test-scoped"
        assertEquals("test-scoped", open().apiKey())
        val firstGeneration = MemoryPrefs()
        firstGeneration.data["apiKey"] = "test-original"
        val store = SettingsStore(firstGeneration.prefs, fallback.prefs, ordinary.prefs)
        assertEquals("test-original", store.apiKey())
        assertEquals(Prompts.API_BASE, store.current().apiBase)
        assertEquals(Prompts.DEFAULT_MODEL, store.current().model)
    }

    @Test fun ordinarySettingsPersistWithoutKeystoreAndSurviveItsRecovery() {
        fallback.data["domain"] = "旧领域"
        fallback.data["apiKey"] = "test-old-value"
        fun offline() = SettingsStore(null, fallback.prefs, ordinary.prefs)
        val store = offline()
        assertEquals("旧领域", store.current().domain)
        store.update { it.copy(domain = "新领域", thinkingMode = "high", darkMode = true) }
        assertTrue(offline().current().darkMode)
        assertEquals("high", offline().current().thinkingMode)
        assertEquals("", offline().apiKey())
        assertFalse(ordinary.data.containsKey(ModelProfiles.INDEX))
        assertFalse(ordinary.data.containsKey("apiKey"))
        val recovered = open()
        assertEquals("新领域", recovered.current().domain)
        assertEquals("test-old-value", recovered.apiKey())
    }

    @Test fun missingKeystoreAndFailedCommitsNeverPublishChangesOrWritePlaintext() {
        fallback.data["apiKey"] = "test-old-value"
        val unavailable = SettingsStore(null, fallback.prefs, ordinary.prefs)
        assertEquals("", unavailable.apiKey())
        assertFalse(unavailable.addModelProfile(entry("new"), "test-new-value"))
        encrypted.failCommit = true
        assertTrue(open().current().modelProfiles.isEmpty())
        assertEquals(mapOf("apiKey" to "test-old-value"), fallback.data)
        encrypted.failCommit = false
        val store = open()
        assertEquals("test-old-value", store.apiKey())
        encrypted.failCommit = true
        assertFalse(store.addModelProfile(entry("new"), "test-new-value"))
        assertFalse(store.deleteModelProfile(store.current().defaultProfileId))
        assertEquals(1, store.current().modelProfiles.size)
        assertTrue(fallback.data.isEmpty())
    }

    private fun profileJson(model: String, protocol: String = "OPENAI") = JSONObject()
        .put("apiProtocol", protocol).put("apiBase", "https://saved.test").put("model", model).toString()

    /** JVM 测试仅替代 Android 偏好读写，实际执行 SettingsStore 的序列化、迁移和事务。 */
    private class MemoryPrefs {
        val data = mutableMapOf<String, Any>()
        var failCommit = false
        val prefs = Proxy.newProxyInstance(
            javaClass.classLoader, arrayOf(SharedPreferences::class.java),
        ) { _, method, parameters ->
            val args = parameters.orEmpty()
            when (method.name) {
                "edit" -> editor()
                "getAll" -> data.toMap()
                "contains" -> data.containsKey(args[0] as String)
                "getString", "getBoolean", "getInt", "getFloat" -> data[args[0] as String] ?: args[1]
                else -> error(method.name)
            }
        } as SharedPreferences

        private fun editor(): SharedPreferences.Editor {
            val pending = data.toMutableMap()
            return Proxy.newProxyInstance(
                javaClass.classLoader, arrayOf(SharedPreferences.Editor::class.java),
            ) { proxy, method, parameters ->
                val args = parameters.orEmpty()
                when (method.name) {
                    "putString", "putBoolean", "putInt", "putFloat" -> {
                        pending[args[0] as String] = requireNotNull(args[1])
                        proxy
                    }
                    "remove" -> { pending.remove(args[0] as String); proxy }
                    "commit", "apply" -> {
                        if (!failCommit) { data.clear(); data.putAll(pending) }
                        !failCommit
                    }
                    else -> error(method.name)
                }
            } as SharedPreferences.Editor
        }
    }
}
