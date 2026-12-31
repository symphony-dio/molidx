package com.molidx.data

import com.molidx.shared.ApiProtocol
import com.molidx.shared.LlmClient
import com.molidx.shared.Prompts
import com.molidx.shared.ProviderPresets
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** 可展示的配置元数据。密钥既不属于此对象，也不序列化到模型列表中。 */
data class ModelProfile(
    val id: String,
    val name: String,
    val providerId: String,
    val apiProtocol: String,
    val apiBase: String,
    val model: String,
    val visionModel: String,
    /** 只对应此配置的对话模型，单位为 token；服务商未明确给出时保持未知。 */
    val contextTokens: Int? = null,
    val allowFullContext: Boolean = false,
)

internal object ModelProfiles {
    // 即使列表为空仍写入索引，防止重启时再次导入已删除的旧配置。
    const val INDEX = "model_profiles_v1"
    fun keySlot(id: String) = "model_key_$id"

    fun newEntry(profile: ModelProfile, key: String): ModelProfile? {
        if (profile.name.isBlank() || profile.providerId.isBlank() || profile.model.isBlank() ||
            profile.apiBase.isBlank() || ApiProtocol.entries.none { it.name == profile.apiProtocol }
        ) return null
        // 拦截误粘贴到名称、URL 或服务端返回的模型名中的密钥。
        val visible = listOf(profile.name, profile.providerId, profile.apiBase, profile.model, profile.visionModel)
        if (visible.any { it.contains(key) }) return null
        return profile.copy(
            id = UUID.randomUUID().toString(), name = profile.name.trim(),
            providerId = profile.providerId.trim(), apiBase = profile.apiBase.trim(),
            model = profile.model.trim(), visionModel = profile.visionModel.trim(),
            contextTokens = profile.contextTokens?.takeIf { it > 0 },
            allowFullContext = false, // Reusing a connection must not copy the original consent.
        )
    }

    fun encode(settings: Settings): String {
        val profiles = JSONArray()
        for (p in settings.modelProfiles) {
            profiles.put(JSONObject().apply {
                put("id", p.id)
                put("name", p.name)
                put("providerId", p.providerId)
                put("apiProtocol", p.apiProtocol)
                put("apiBase", p.apiBase)
                put("model", p.model)
                put("visionModel", p.visionModel)
                p.contextTokens?.takeIf { it > 0 }?.let { put("contextTokens", it) }
                if (p.allowFullContext) put("allowFullContext", true)
            })
        }
        return JSONObject().put("profiles", profiles).put("defaultProfileId", settings.defaultProfileId).toString()
    }

    fun decode(settings: Settings, raw: String): Settings {
        val index = JSONObject(raw)
        val profiles = index.getJSONArray("profiles")
        val entries = List(profiles.length()) { i ->
            val p = profiles.getJSONObject(i)
            ModelProfile(
                id = p.getString("id"), name = p.getString("name"), providerId = p.getString("providerId"),
                apiProtocol = p.getString("apiProtocol"), apiBase = p.getString("apiBase"),
                model = p.getString("model"), visionModel = p.getString("visionModel"),
                contextTokens = (p.opt("contextTokens") as? Int)?.takeIf { it > 0 },
                allowFullContext = p.opt("allowFullContext") == true,
            )
        }
        require(entries.all { it.id.isNotBlank() } && entries.distinctBy { it.id }.size == entries.size)
        val defaultId = index.getString("defaultProfileId")
        return settings.copy(
            modelProfiles = entries,
            defaultProfileId = defaultId.takeIf { id -> entries.any { it.id == id } }.orEmpty(),
        )
    }

    private const val OLD_KEY = "provider_key_"
    private const val OLD_PROFILE = "provider_profile_"
    private val oldFields = setOf(
        "apiKey", "providerId", "apiProtocol", "apiBase", "visionApiBase", "model", "visionModel", "fetchedModels",
    )

    class Legacy(val values: Map<String, *>) {
        val migratedFields = mutableSetOf<String>()
    }

    /** 旧版切换服务商/修改外观都会写档案，只有带有效密钥的才是用户配置。 */
    fun migrate(
        settings: Settings,
        encrypted: Legacy,
        fallback: Legacy,
        saveKey: (String, String) -> Unit,
    ): Settings {
        val entries = mutableListOf<ModelProfile>()
        val seen = mutableSetOf<Pair<ModelProfile, String>>()
        // 两个来源分开解析，绝不把一个来源的密钥配给另一来源的自定义端点。
        for (legacy in listOf(encrypted, fallback)) {
            val source = legacy.values
            fun string(field: String) = (source[field] as? String).orEmpty().trim()
            val current = string("providerId").ifBlank { "deepseek" }
            val providers = linkedSetOf(current)
            source.keys.filter { it.startsWith(OLD_KEY) }.sorted().forEach { providers += it.removePrefix(OLD_KEY) }
            for (provider in providers) {
                val scoped = string(OLD_KEY + provider)
                val key = LlmClient.normalizeKey(scoped.ifBlank {
                    if (provider == current) string("apiKey") else ""
                })
                if (key.isEmpty() || LlmClient.keyError(key) != null) continue
                // 切换服务商期间全局键可能仍指向上一家，不把它用于当前端点。
                if (scoped.isBlank() && providers.any { other ->
                        other != provider && LlmClient.normalizeKey(string(OLD_KEY + other)) == key
                    }) continue
                val raw = string(OLD_PROFILE + provider)
                val saved = if (raw.isBlank()) null else runCatching { JSONObject(raw) }.getOrNull()
                fun field(name: String): String {
                    val flat = if (provider == current) source[name] as? String else null
                    return (flat ?: saved?.optString(name, "")).orEmpty().trim()
                }
                val preset = ProviderPresets.all.firstOrNull { it.id == provider }
                // 最早的版本仅有全局 apiKey，没有 providerId/地址；当时只支持 DeepSeek。
                val original = provider == current && string("providerId").isBlank() && raw.isBlank()
                val base = field("apiBase").ifBlank { field("visionApiBase") }
                    .ifBlank { if (original) Prompts.API_BASE else "" }
                val model = field("model").ifBlank { if (original) Prompts.DEFAULT_MODEL else "" }
                val entry = newEntry(ModelProfile(
                    id = "", name = preset?.name ?: provider, providerId = provider,
                    apiProtocol = field("apiProtocol").ifBlank { (preset?.protocol ?: ApiProtocol.OPENAI).name },
                    apiBase = base, model = model, visionModel = field("visionModel"),
                ), key) ?: continue
                // 只清理成功配对的旧字段；残缺的来源可能是用户仅存的旧数据。
                legacy.migratedFields += OLD_KEY + provider
                legacy.migratedFields += OLD_PROFILE + provider
                if (provider == current) legacy.migratedFields += oldFields
                if (LlmClient.normalizeKey(string("apiKey")) == key) legacy.migratedFields += "apiKey"
                if (!seen.add(entry.copy(id = "") to key)) continue
                entries += entry
                saveKey(entry.id, key)
            }
        }
        return settings.copy(modelProfiles = entries, defaultProfileId = entries.firstOrNull()?.id.orEmpty())
    }
}
