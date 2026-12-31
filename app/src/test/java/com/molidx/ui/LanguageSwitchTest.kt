package com.molidx.ui

import com.molidx.data.ChatSession
import com.molidx.data.Persona
import com.molidx.data.PresetPersonas
import com.molidx.shared.ApiProtocol
import com.molidx.shared.ContextWindow
import com.molidx.shared.Prompts
import com.molidx.shared.ProviderPresets
import org.junit.Assert.*
import org.junit.Test

class LanguageSwitchTest {
    @Test fun editedNamesAndEffectiveWindowAreShownInBothLanguages() {
        val previous = AppLanguage
        try {
            val edited = PresetPersonas.all.first().copy(name = "我的茉莉")
            val safe = ContextWindow(1024, 1048576)
            val full = ContextWindow(1024, 1048576, true)
            for (language in listOf("zh", "en")) {
                AppLanguage = language
                assertEquals(edited.name, edited.displayName())
                assertTrue(safe.description().contains("512K"))
                assertTrue(safe.description().contains("1M"))
                assertFalse(full.description().contains("512K"))
                assertTrue(full.description().contains("50%"))
                assertFalse(ContextWindow(256, null).description().contains("50%"))
            }
        } finally { AppLanguage = previous }
    }

    @Test fun skinLabelsAndOptionalParameterWarningsRespectLanguageAndKeepCustomNames() {
        val previous = AppLanguage
        try {
            AppLanguage = "en"
            val entry = com.molidx.data.SkinEntry("user", "收藏", "live2d", "pet-x.zip")
            assertEquals("收藏", entry.skinLabel())
            val msg = "通过：已用 Cubism Core 试绘该模型并生成缩略图。\n提示：缺少可选参数 ParamMouthOpenY、ParamAngleX，对应动作可能不生效，不影响显示。"
            assertTrue(skinStatus(msg).contains("ParamMouthOpenY, ParamAngleX"))
            assertTrue(skinStatus("超出皮肤库 128 MiB 配额，请调整配额或清理皮肤").contains("128 MiB"))
            for (motion in com.molidx.overlay.PetMotion.entries.drop(5)) assertNotEquals(motion.label, tr(motion.label))
            for (order in com.molidx.data.SkinOrder.entries) assertNotEquals(order.label, tr(order.label))
            AppLanguage = "zh"
            assertEquals(msg, skinStatus(msg))
        } finally { AppLanguage = previous }
    }

    @Test fun switchingToEnglishLocalizesBuiltinsNotUserData() {
        val previous = AppLanguage
        try {
            AppLanguage = "en"
            val options = ApiProtocol.entries.map { it.label } + ProviderPresets.all.map { it.name } +
                Prompts.THINKING_LEVELS.flatMap { listOf(Prompts.thinkingLabel(it), Prompts.thinkingHint(it)) } +
                listOf("默认思考强度", "以此添加", "模型配置", "选择模型", "设置", "对话", "截图方式")
            for (option in options) assertFalse(option, tr(option).any { it in '一'..'龥' })
            for (preset in PresetPersonas.all) assertNotEquals(preset.name, preset.displayName())
            val custom = Persona(name = "温柔讲解")
            assertEquals(custom.name, custom.displayName())
            assertEquals("Chat with Jasmine", sessionLabel(ChatSession()))
            assertEquals("和茉莉的对话", sessionLabel(ChatSession(titleEdited = true)))
            AppLanguage = "zh"
            assertEquals("模型选择", tr("模型选择"))
            assertEquals("和茉莉的对话", sessionLabel(ChatSession()))
            assertEquals("保存", bi("保存", "Save"))
        } finally { AppLanguage = previous }
    }
}
