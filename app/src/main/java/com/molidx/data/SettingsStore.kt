package com.molidx.data

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.molidx.overlay.BuiltinModel
import com.molidx.shared.LlmClient
import com.molidx.shared.Prompts
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** 本地设置（与扩展 DEFAULT_SETTINGS 对齐；去掉定时提醒，按 7B 定稿） */
data class Settings(
    val domain: String = "通用百科",
    val selectionEnabled: Boolean = true,
    val autoPopupOnSelection: Boolean = false, // 默认关闭；用户在截图方式中确认后才自动解释选区。
    val darkMode: Boolean = false,
    val jasmineThemeColor: Int = ThemeDefaults.JASMINE_GREEN,
    val shareCardEnabled: Boolean = true,
    val localCollectionEnabled: Boolean = true,
    // 新交互：DIY 人格 + 视觉模型解题（解题选 B）
    val activePersonaId: String = PresetPersonas.DEFAULT_ID,
    val modelProfiles: List<ModelProfile> = emptyList(),
    val defaultProfileId: String = "",
    /** 框选截图方式：drag 拖动框选 / two 两点截图 / three 三点截图 */
    val cropMode: String = "drag",
    /** 茉莉浮窗（花 / 桌宠 / 隐身轮廓）整体不透明度，0.25~1.0 */
    val jasmineAlpha: Float = 1f,
    /** 弹出面板（对话 / 结果 / 候选词 / 人格选择）整体不透明度，0.25~1.0 */
    val panelAlpha: Float = 1f,
    /** 模型思考强度：auto / off / low / high / max */
    val thinkingMode: String = Prompts.THINKING_AUTO,
    // ---------- App 界面外观 ----------
    /** 界面主色（ARGB） */
    val uiThemeColor: Int = ThemeDefaults.JASMINE_GREEN,
    /** 浮窗主色（ARGB）；overlayFollowUiColor=true 时跟随界面 */
    val overlayThemeColor: Int = ThemeDefaults.JASMINE_GREEN,
    val overlayFollowUiColor: Boolean = true,
    val uiFontScale: Float = 1f,
    val uiFontWeight: Int = 400,
    val uiFontFamily: String = "default",
    /** 界面与浮窗共用的语言：zh / en */
    val language: String = "zh",
    /** 用户选择的 App 背景图路径（应用私有目录），空=默认 */
    val uiBackground: String = "",
    // ---------- 浮窗外观 ----------
    val overlayFontScale: Float = 1f,
    val overlayFontWeight: Int = 400,
    val overlayFontFamily: String = "default",
    /** 浮窗（对话/结果/候选/人格）背景图路径 */
    val overlayBackground: String = "",
    /** 茉莉花 / 小茉莉尺寸倍率 0.65~1.5 */
    val jasmineSize: Float = 1f,
    /** 浮窗面板尺寸倍率 0.8~1.25 */
    val panelSize: Float = 1f,
    /** 兼容字段：false=初代，true+空=分层露铃，true+jasmine/dew=内置模型，true+pet-*.zip=外部模型。 */
    val dynamicSkin: Boolean = true,
    val petModel: String = BuiltinModel.JASMINE.key,
    val importedPet: String = "",
    /** 全局对话预算，单位 K（1024 tokens）；不是服务商报告的模型上限。 */
    val contextK: Int = 256,
    val chatSort: String = "last",
    val chatAscending: Boolean = false,
) {
    /** 查词、解题从同一份默认配置派生字段，不另存一套可漂移的模型参数。 */
    val defaultProfile: ModelProfile? get() = modelProfiles.firstOrNull { it.id == defaultProfileId }
    val providerId: String get() = defaultProfile?.providerId.orEmpty()
    val apiProtocol: String get() = defaultProfile?.apiProtocol.orEmpty()
    val apiBase: String get() = defaultProfile?.apiBase.orEmpty()
    val model: String get() = defaultProfile?.model.orEmpty()
    val visionModel: String get() = defaultProfile?.visionModel.orEmpty()

    /** 实际生效的浮窗主色：默认跟随界面色，用户单独指定后以浮窗设置为准 */
    val effectiveOverlayColor: Int
        get() = if (overlayFollowUiColor) uiThemeColor else overlayThemeColor
}

/** 模型与密钥只写入加密偏好。普通设置单独保存，Keystore 不可用时也能读写。 */
class SettingsStore internal constructor(
    private val encPrefs: SharedPreferences?,
    legacyPrefs: SharedPreferences,
    private val ordinaryPrefs: SharedPreferences,
) {
    constructor(context: Context) : this(
        kotlin.runCatching {
            val masterKey = MasterKey.Builder(context)
                .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                .build()
            EncryptedSharedPreferences.create(
                context, "molidx_secure_prefs", masterKey,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
            )
        }.getOrNull(),
        context.getSharedPreferences("molidx_secure_prefs_fallback", Context.MODE_PRIVATE),
        context.getSharedPreferences("molidx_ui_prefs", Context.MODE_PRIVATE),
    )

    private var profilesReady = false
    private val _settings = MutableStateFlow(initialize(legacyPrefs))
    val settings: StateFlow<Settings> = _settings.asStateFlow()
    private val _hasApiKey = MutableStateFlow(apiKey().isNotEmpty())
    val hasApiKey: StateFlow<Boolean> = _hasApiKey.asStateFlow()

    private fun initialize(legacy: SharedPreferences): Settings {
        // 旧版在两处都可能保存过普通设置；只读白名单字段，不复制整张偏好表。
        val ordinary = listOfNotNull(ordinaryPrefs, encPrefs, legacy).firstNotNullOfOrNull { source ->
            runCatching { if (source.contains("domain")) loadSettings(source) else null }.getOrNull()
        } ?: runCatching { loadSettings(encPrefs ?: legacy) }.getOrDefault(Settings())
        val secure = encPrefs ?: return ordinary
        val loaded = runCatching {
            val index = secure.getString(ModelProfiles.INDEX, null)
            if (index != null) {
                ModelProfiles.decode(ordinary, index)
            } else {
                val old = ModelProfiles.Legacy(secure.all)
                val fallback = ModelProfiles.Legacy(legacy.all)
                val editor = secure.edit()
                val migrated = ModelProfiles.migrate(ordinary, old, fallback) { id, key ->
                    editor.putString(ModelProfiles.keySlot(id), key)
                }
                old.migratedFields.forEach { editor.remove(it) }
                // 同一次提交写入索引与各配置的密钥，只有成功后才清理旧明文。
                check(editor.putString(ModelProfiles.INDEX, ModelProfiles.encode(migrated)).commit())
                if (fallback.migratedFields.isNotEmpty()) runCatching {
                    val cleanup = legacy.edit()
                    fallback.migratedFields.forEach { cleanup.remove(it) }
                    cleanup.commit()
                }
                migrated
            }
        }.getOrElse { return ordinary } // 打开/迁移失败时禁止覆盖原数据，下次启动重试。
        profilesReady = true
        return loaded
    }

    fun current(): Settings = _settings.value
    fun normalizeApiKey(raw: String): String = LlmClient.normalizeKey(raw)
    fun validateApiKey(raw: String): String? = LlmClient.keyError(raw)
    fun apiKey(): String = profileKey(current().defaultProfileId)

    /** 显式 ID 不存在时绝不回落到默认密钥或同一服务商的另一个密钥。 */
    @Synchronized
    fun profileKey(id: String): String {
        if (id.isBlank() || current().modelProfiles.none { it.id == id }) return ""
        return runCatching { encPrefs?.getString(ModelProfiles.keySlot(id), null) }.getOrNull().orEmpty()
    }

    @Synchronized
    fun addModelProfile(profile: ModelProfile, key: String): Boolean {
        val secret = normalizeApiKey(key)
        if (validateApiKey(secret) != null) return false
        val entry = ModelProfiles.newEntry(profile, secret) ?: return false
        val old = current()
        val next = old.copy(
            modelProfiles = old.modelProfiles + entry,
            defaultProfileId = old.defaultProfileId.ifBlank { entry.id },
        )
        return commitProfiles(next) { putString(ModelProfiles.keySlot(entry.id), secret) }
    }

    /** 成功重新获取列表后只刷新发起请求的配置；同地址、同模型也可能属于不同账号。 */
    @Synchronized
    fun refreshContextLimit(profileId: String, limits: Map<String, Int>): Boolean {
        val old = current()
        val profile = old.modelProfiles.firstOrNull { it.id == profileId } ?: return false
        val limit = limits[profile.model]?.takeIf { it > 0 }
        if (limit == profile.contextTokens) return true
        return commitProfiles(old.copy(modelProfiles = old.modelProfiles.map {
            if (it.id == profileId) it.copy(contextTokens = limit) else it
        }))
    }

    @Synchronized
    fun setFullContext(id: String, enabled: Boolean): Boolean {
        val old = current()
        val profile = old.modelProfiles.firstOrNull { it.id == id } ?: return false
        if (enabled && profile.contextTokens == null) return false
        if (profile.allowFullContext == enabled) return true
        return commitProfiles(old.copy(modelProfiles = old.modelProfiles.map {
            if (it.id == id) it.copy(allowFullContext = enabled) else it
        }))
    }

    @Synchronized
    fun setDefaultProfile(id: String): Boolean {
        val old = current()
        if (old.modelProfiles.none { it.id == id }) return false
        return commitProfiles(old.copy(defaultProfileId = id))
    }

    @Synchronized
    fun deleteModelProfile(id: String): Boolean {
        val old = current()
        val remaining = old.modelProfiles.filterNot { it.id == id }
        if (remaining.size == old.modelProfiles.size) return false
        val next = old.copy(
            modelProfiles = remaining,
            defaultProfileId = if (old.defaultProfileId == id) remaining.firstOrNull()?.id.orEmpty() else old.defaultProfileId,
        )
        return commitProfiles(next) { remove(ModelProfiles.keySlot(id)) }
    }

    private fun commitProfiles(next: Settings, change: SharedPreferences.Editor.() -> Unit = {}): Boolean {
        val secure = encPrefs ?: return false
        if (!profilesReady) return false
        val ok = runCatching {
            secure.edit().apply(change).putString(ModelProfiles.INDEX, ModelProfiles.encode(next)).commit()
        }.getOrDefault(false)
        if (!ok) return false
        _settings.value = next
        _hasApiKey.value = apiKey().isNotEmpty()
        return true
    }

    private fun validChatSort(value: String?): String =
        value?.takeIf { it == "first" || it == "name" || it == "count" } ?: "last"

    @Synchronized
    fun update(transform: (Settings) -> Settings) {
        val prev = current()
        val next0 = transform(prev)
        val next = next0.copy(
            // 普通设置不得借旧快照覆写模型库，或对用户输入的模型名套用预设迁移。
            modelProfiles = prev.modelProfiles,
            defaultProfileId = prev.defaultProfileId,
            contextK = next0.contextK.coerceIn(16, 1024),
            chatSort = validChatSort(next0.chatSort),
            jasmineAlpha = next0.jasmineAlpha.coerceIn(0.25f, 1f),
            panelAlpha = next0.panelAlpha.coerceIn(0.25f, 1f),
            thinkingMode = Prompts.normalizeThinking(next0.thinkingMode),
            uiFontScale = next0.uiFontScale.coerceIn(0.85f, 1.3f),
            overlayFontScale = next0.overlayFontScale.coerceIn(0.85f, 1.3f),
            uiFontWeight = next0.uiFontWeight.takeIf { it in listOf(400, 500, 600, 700) } ?: 400,
            overlayFontWeight = next0.overlayFontWeight.takeIf { it in listOf(400, 500, 600, 700) } ?: 400,
            uiFontFamily = next0.uiFontFamily.takeIf { it in setOf("default", "serif", "mono", "cursive") } ?: "default",
            overlayFontFamily = next0.overlayFontFamily.takeIf { it in setOf("default", "serif", "mono", "cursive") } ?: "default",
            language = if (next0.language == "en") "en" else "zh",
            jasmineSize = next0.jasmineSize.coerceIn(0.65f, 1.5f),
            panelSize = next0.panelSize.coerceIn(0.8f, 1.25f),
        )
        persist(next)
        _settings.value = next
    }

    private fun persist(next: Settings) {
        ordinaryPrefs.edit()
            .putString("domain", next.domain)
            .putBoolean("selectionEnabled", next.selectionEnabled)
            .putBoolean("autoPopupOnSelection", next.autoPopupOnSelection)
            .putBoolean("darkMode", next.darkMode)
            .putInt("jasmineThemeColor", next.jasmineThemeColor)
            .putBoolean("shareCardEnabled", next.shareCardEnabled)
            .putBoolean("localCollectionEnabled", next.localCollectionEnabled)
            .putString("activePersonaId", next.activePersonaId)
            .putString("cropMode", next.cropMode)
            .putFloat("jasmineAlpha", next.jasmineAlpha.coerceIn(0.25f, 1f))
            .putFloat("panelAlpha", next.panelAlpha.coerceIn(0.25f, 1f))
            .putString("thinkingMode", Prompts.normalizeThinking(next.thinkingMode))
            .putInt("uiThemeColor", next.uiThemeColor)
            .putInt("overlayThemeColor", next.overlayThemeColor)
            .putBoolean("overlayFollowUiColor", next.overlayFollowUiColor)
            .putFloat("uiFontScale", next.uiFontScale)
            .putInt("uiFontWeight", next.uiFontWeight)
            .putString("uiFontFamily", next.uiFontFamily)
            .putString("language", next.language)
            .putString("uiBackground", next.uiBackground)
            .putFloat("overlayFontScale", next.overlayFontScale)
            .putInt("overlayFontWeight", next.overlayFontWeight)
            .putString("overlayFontFamily", next.overlayFontFamily)
            .putString("overlayBackground", next.overlayBackground)
            .putFloat("jasmineSize", next.jasmineSize)
            .putFloat("panelSize", next.panelSize)
            .putBoolean("dynamicSkin", next.dynamicSkin)
            .putString("petModel", next.petModel)
            .putString("importedPet", next.importedPet)
            .putInt("contextK", next.contextK)
            .putString("chatSort", next.chatSort)
            .putBoolean("chatAscending", next.chatAscending)
            .apply()
    }

    private fun loadSettings(prefs: SharedPreferences): Settings {
        fun loadThemeColor(key: String) = ThemeDefaults.migrateColor(prefs.getInt(key, ThemeDefaults.JASMINE_GREEN))
        val cropMode = prefs.getString("cropMode", "drag")?.takeIf {
            it == "drag" || it == "two" || it == "three"
        } ?: "drag"
        return Settings(
            domain = prefs.getString("domain", "通用百科") ?: "通用百科",
            selectionEnabled = prefs.getBoolean("selectionEnabled", true),
            autoPopupOnSelection = prefs.getBoolean("autoPopupOnSelection", false),
            darkMode = prefs.getBoolean("darkMode", false),
            jasmineThemeColor = loadThemeColor("jasmineThemeColor"),
            shareCardEnabled = prefs.getBoolean("shareCardEnabled", true),
            localCollectionEnabled = prefs.getBoolean("localCollectionEnabled", true),
            activePersonaId = prefs.getString("activePersonaId", PresetPersonas.DEFAULT_ID)
                ?: PresetPersonas.DEFAULT_ID,
            cropMode = cropMode,
            jasmineAlpha = prefs.getFloat("jasmineAlpha", 1f).coerceIn(0.25f, 1f),
            panelAlpha = prefs.getFloat("panelAlpha", 1f).coerceIn(0.25f, 1f),
            thinkingMode = Prompts.normalizeThinking(prefs.getString("thinkingMode", Prompts.THINKING_AUTO)),
            uiThemeColor = loadThemeColor("uiThemeColor"),
            overlayThemeColor = loadThemeColor("overlayThemeColor"),
            overlayFollowUiColor = prefs.getBoolean("overlayFollowUiColor", true),
            uiFontScale = prefs.getFloat("uiFontScale", 1f).coerceIn(0.85f, 1.3f),
            uiFontWeight = prefs.getInt("uiFontWeight", 400),
            uiFontFamily = prefs.getString("uiFontFamily", "default") ?: "default",
            language = if (prefs.getString("language", "zh") == "en") "en" else "zh",
            uiBackground = prefs.getString("uiBackground", "") ?: "",
            overlayFontScale = prefs.getFloat("overlayFontScale", 1f).coerceIn(0.85f, 1.3f),
            overlayFontWeight = prefs.getInt("overlayFontWeight", 400),
            overlayFontFamily = prefs.getString("overlayFontFamily", "default") ?: "default",
            overlayBackground = prefs.getString("overlayBackground", "") ?: "",
            jasmineSize = prefs.getFloat("jasmineSize", 1f).coerceIn(0.65f, 1.5f),
            panelSize = prefs.getFloat("panelSize", 1f).coerceIn(0.8f, 1.25f),
            dynamicSkin = prefs.getBoolean("dynamicSkin", true),
            // 旧版只有 dynamicSkin=true 而没有 petModel 时使用的是分层露铃。
            petModel = prefs.getString("petModel", null)
                ?: if (prefs.contains("dynamicSkin")) "" else BuiltinModel.JASMINE.key,
            importedPet = prefs.getString("importedPet", "").orEmpty(),
            // 类型错误仅回退该项，避免影响同一份偏好中的其它设置。
            contextK = runCatching { prefs.getInt("contextK", 256) }.getOrDefault(256).coerceIn(16, 1024),
            chatSort = validChatSort(runCatching { prefs.getString("chatSort", null) }.getOrNull()),
            chatAscending = runCatching { prefs.getBoolean("chatAscending", false) }.getOrDefault(false),
        )
    }
}
