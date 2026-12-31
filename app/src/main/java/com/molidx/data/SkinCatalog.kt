package com.molidx.data

internal enum class SkinOrder(val label: String) {
    FAVORITES("收藏优先"), RECENT("最近导入"), NAME("名称"), SIZE("体积"),
}

internal const val SKINS_PER_PAGE = 8

internal fun SkinLibrary.catalog(builtin: Boolean, order: SkinOrder): List<SkinEntry> {
    val entries = skins.filter { it.isBuiltin == builtin }
    return when (order) {
        SkinOrder.FAVORITES -> entries.sortedWith(compareByDescending<SkinEntry> { it.favorite }.thenByDescending { it.importedAt })
        SkinOrder.RECENT -> entries.sortedByDescending { it.importedAt }
        SkinOrder.NAME -> entries.sortedBy { it.name.lowercase() }
        SkinOrder.SIZE -> entries.sortedByDescending { it.sizeBytes }
    }
}
