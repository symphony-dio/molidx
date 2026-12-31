package com.molidx.data

import android.content.Context
import com.molidx.overlay.BuiltinModel
import com.molidx.overlay.CubismBackend
import com.molidx.overlay.ModelArchive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class SkinEntry(
    val id: String,
    val name: String,
    val type: String,
    val renderModel: String,
    val fileName: String = "",
    val thumbnailPath: String = "",
    val sizeBytes: Long = 0L,
    val importedAt: Long = 0L,
    val favorite: Boolean = false,
    val author: String = "",
    val version: String = "",
    val description: String = "",
    val contentHash: String = "",
    val packageId: String = "",
) {
    val isBuiltin: Boolean get() = type == TYPE_BUILTIN
    val requiresCore: Boolean get() = type == TYPE_LIVE2D

    // 内置名随版本更新，不能用旧库存中缓存的名称判断皮肤身份。
    fun displayName(coreAvailable: Boolean): String = when (id) {
        SkinLibrary.BUILTIN_JASMINE -> SkinLibrary.JASMINE_NAME
        SkinLibrary.BUILTIN_CLASSIC -> SkinLibrary.CLASSIC_NAME
        SkinLibrary.BUILTIN_DEW -> if (coreAvailable) "Live2D · 露铃" else "网格 · 露铃"
        else -> name
    }

    companion object { const val TYPE_BUILTIN = "builtin"; const val TYPE_LIVE2D = "live2d" }
}

data class SkinLibrary(
    val schemaVersion: Int = CURRENT_SCHEMA,
    val currentSkinId: String = BUILTIN_JASMINE,
    val skins: List<SkinEntry> = emptyList(),
    val quotaBytes: Long = DEFAULT_QUOTA_BYTES,
    val legacyMigrationComplete: Boolean = false,
) {
    fun entry(id: String): SkinEntry? = skins.firstOrNull { it.id == id }

    internal fun withoutImport(id: String): SkinLibrary {
        require(entry(id)?.isBuiltin == false)
        return copy(
            currentSkinId = if (currentSkinId == id) BUILTIN_JASMINE else currentSkinId,
            skins = skins.filterNot { it.id == id },
        )
    }

    internal fun applyTo(old: Settings, coreAvailable: Boolean): Settings {
        val requested = entry(currentSkinId) ?: entry(BUILTIN_JASMINE)!!
        // Only the runtime falls back. Keep the external choice for the next Core build.
        val effective = if (requested.requiresCore && !coreAvailable) entry(BUILTIN_LAYERED)!! else requested
        return old.copy(
            dynamicSkin = effective.id != BUILTIN_CLASSIC,
            petModel = effective.renderModel,
            importedPet = requested.fileName.takeIf { requested.requiresCore }
                ?: old.importedPet.takeIf { name -> skins.any { it.fileName == name } }.orEmpty(),
        )
    }

    companion object {
        const val CURRENT_SCHEMA = 3
        const val BUILTIN_JASMINE = "builtin:jasmine-model"
        const val JASMINE_NAME = "Live2D · 小茉莉"
        const val BUILTIN_CLASSIC = "builtin:classic"
        const val CLASSIC_NAME = "经典·小茉莉--初代皮肤"
        const val BUILTIN_LAYERED = "builtin:dew-layered"
        const val BUILTIN_DEW = "builtin:dew-model"
        const val DEFAULT_QUOTA_BYTES = 512L * 1024 * 1024
    }
}

internal object SkinLibraryCodec {
    fun encode(library: SkinLibrary): String {
        val skins = JSONArray()
        library.skins.forEach { skin -> skins.put(JSONObject().apply {
            put("id", skin.id); put("name", skin.name); put("type", skin.type)
            put("renderModel", skin.renderModel); put("fileName", skin.fileName)
            put("thumbnailPath", skin.thumbnailPath); put("sizeBytes", skin.sizeBytes)
            put("importedAt", skin.importedAt); put("favorite", skin.favorite)
            put("author", skin.author); put("version", skin.version)
            put("description", skin.description); put("contentHash", skin.contentHash)
            put("packageId", skin.packageId)
        }) }
        return JSONObject().apply {
            put("schemaVersion", library.schemaVersion); put("currentSkinId", library.currentSkinId)
            put("quotaBytes", library.quotaBytes); put("legacyMigrationComplete", library.legacyMigrationComplete)
            put("skins", skins)
        }.toString()
    }

    fun decode(raw: String): SkinLibrary = decodeOrNull(raw) ?: SkinLibrary(currentSkinId = "")

    fun decodeOrNull(raw: String): SkinLibrary? = runCatching {
        val root = JSONObject(raw)
        val array = if (root.has("skins")) root.getJSONArray("skins") else {
            require(root.has("currentSkinId"))
            JSONArray()
        }
        val skins = (0 until array.length()).mapNotNull { index ->
            val o = array.optJSONObject(index) ?: return@mapNotNull null
            val id = o.optString("id", "").trim(); if (id.isBlank()) return@mapNotNull null
            SkinEntry(
                id = id, name = o.optString("name", "未命名皮肤"),
                type = o.optString("type", SkinEntry.TYPE_LIVE2D),
                renderModel = o.optString("renderModel", o.optString("fileName", "")),
                fileName = o.optString("fileName", o.optString("renderModel", "")), thumbnailPath = o.optString("thumbnailPath", ""),
                sizeBytes = o.optLong("sizeBytes", 0L).coerceAtLeast(0L),
                importedAt = o.optLong("importedAt", 0L).coerceAtLeast(0L), favorite = o.optBoolean("favorite", false),
                author = o.optString("author", ""), version = o.optString("version", ""),
                description = o.optString("description", ""), contentHash = o.optString("contentHash", ""),
                packageId = o.optString("packageId", ""),
            )
        }.distinctBy { it.id }
        SkinLibrary(
            schemaVersion = root.optInt("schemaVersion", 1).coerceAtLeast(1),
            currentSkinId = root.optString("currentSkinId", ""), skins = skins,
            quotaBytes = root.optLong("quotaBytes", SkinLibrary.DEFAULT_QUOTA_BYTES).coerceIn(16 * MIB, 4096 * MIB),
            legacyMigrationComplete = root.optBoolean("legacyMigrationComplete", false),
        )
    }.getOrNull()
}

sealed class SkinInstallResult {
    data class Added(val entry: SkinEntry) : SkinInstallResult()
    data class Duplicate(val entry: SkinEntry) : SkinInstallResult()
    data class Conflict(val entry: SkinEntry) : SkinInstallResult()
    data class Failed(val message: String) : SkinInstallResult()
}

/** Persistent inventory separate from API/chat settings. */
class SkinLibraryStore(
    context: Context,
    private val settingsStore: SettingsStore,
    private val coreAvailable: Boolean = CubismBackend.available,
) {
    private val dir = context.applicationContext.filesDir
    private val lock = Any()
    private val libraryFile = File(dir, "skin-library.json")
    private val operations = SkinOperations(dir) { commit(it, updateSelection = true) }
    private val _library: MutableStateFlow<SkinLibrary>
    val library: StateFlow<SkinLibrary>
    val startupNotice: String?

    init {
        val startup = loadSkinLibrary(libraryFile, settingsStore.current(), coreAvailable)
        _library = MutableStateFlow(startup.library)
        library = _library.asStateFlow()
        startupNotice = startup.notice
        operations.recover(startup.library.takeIf { startup.saved })
        applyToSettings(startup.library)
    }

    fun current(): SkinLibrary = _library.value
    fun usedBytes(): Long = current().usedBytes
    fun displayName(entry: SkinEntry): String = entry.displayName(coreAvailable)

    fun select(id: String): Boolean = synchronized(lock) {
        val current = current()
        val entry = current.entry(id) ?: return false
        if (!entry.isBuiltin && (!coreAvailable || !entry.hasValidModel(dir))) return false
        commit(current.copy(currentSkinId = id), updateSelection = true)
    }

    fun rename(id: String, name: String): Boolean = synchronized(lock) {
        val clean = name.trim().take(80)
        if (clean.isBlank() || current().entry(id)?.isBuiltin != false) return false
        commit(current().editEntry(id) { it.copy(name = clean) } ?: return false)
    }

    fun toggleFavorite(id: String): Boolean = synchronized(lock) {
        commit(current().editEntry(id) { it.copy(favorite = !it.favorite) } ?: return false)
    }

    fun setQuotaMiB(mib: Int): Boolean = synchronized(lock) {
        commit(current().withQuota(mib) ?: return false)
    }

    fun remove(id: String): Boolean = synchronized(lock) {
        operations.remove(current(), id)
    }

    /** A self-check can finish after a delete or an update. Never attach its picture to a new ZIP. */
    internal fun refreshThumbnail(source: SkinEntry) = synchronized(lock) {
        if (!isInstalledName(source.fileName)) return@synchronized
        val library = current()
        val item = library.entry(source.id)
        if (item?.fileName != source.fileName) {
            if (library.skins.none { it.fileName == source.fileName }) File(dir, "${source.fileName}.png").delete()
            return@synchronized
        }
        val size = File(dir, item.fileName).installedBytes()
        if (size != item.sizeBytes) {
            val next = library.editEntry(item.id) { it.copy(sizeBytes = size) } ?: return@synchronized
            if (next.usedBytes > next.quotaBytes && size > item.sizeBytes) {
                File(dir, "${item.fileName}.png").delete()
                throw IllegalArgumentException("试绘成功，配额不足以缓存缩略图。请调整配额后重试。")
            }
            commit(next)
        }
    }

    fun discardStage(name: String) = synchronized(lock) { operations.discardStage(name) }

    fun installStagedModel(
        stagingFileName: String, displayName: String = "", replaceId: String? = null, saveAsNew: Boolean = false,
    ): SkinInstallResult = synchronized(lock) {
        if (!coreAvailable) {
            operations.discardStage(stagingFileName)
            return SkinInstallResult.Failed("轻量版仅保留外部皮肤，请使用 Cubism Core 版导入")
        }
        operations.install(current(), stagingFileName, displayName, replaceId, saveAsNew)
    }

    private fun commit(next: SkinLibrary, updateSelection: Boolean = false): Boolean {
        if (!writeSkinIndex(libraryFile, next)) return false
        if (updateSelection) {
            try {
                // Switch the renderer before the transaction releases the previous files.
                applyToSettings(next)
            } catch (_: Exception) {
                if (writeSkinIndex(libraryFile, current())) return false
                // If rollback itself failed, the new index is authoritative on restart.
            }
        }
        _library.value = next
        return true
    }

    private fun applyToSettings(next: SkinLibrary) {
        settingsStore.update { old -> next.applyTo(old, coreAvailable) }
    }
}

internal data class SkinStartup(val library: SkinLibrary, val notice: String?, val saved: Boolean)

internal fun loadSkinLibrary(index: File, legacy: Settings, coreAvailable: Boolean): SkinStartup {
    val dir = requireNotNull(index.parentFile)
    val loaded = if (index.isFile) runCatching { SkinLibraryCodec.decodeOrNull(index.readText()) }.getOrNull() else null
    val damaged = loaded == null && index.exists()
    // A missing or damaged index must not strand the other user-owned packages in filesDir.
    val recovered = if (loaded == null) dir.list()?.filter(::isInstalledName).orEmpty() else emptyList()
    var next = migrateSkinLibrary(loaded, legacy, dir, recovered)
    val selected = next.entry(next.currentSkinId)!!
    val missingSelection = loaded != null && loaded.currentSkinId.isNotBlank() && next.entry(loaded.currentSkinId) == null
    val missingLegacy = loaded?.legacyMigrationComplete != true && legacy.dynamicSkin &&
        isInstalledName(legacy.petModel) && selected.isBuiltin
    val broken = missingSelection || missingLegacy || (selected.requiresCore && !selected.hasValidModel(dir))
    if (broken) next = next.copy(currentSkinId = SkinLibrary.BUILTIN_JASMINE)
    val saved = loaded == next || writeSkinIndex(index, next)
    val notice = when {
        !saved -> "皮肤索引无法写入，请检查设备可用空间"
        broken -> "原皮肤缺失或损坏，已回退至小茉莉；请自检或重新导入"
        damaged -> "皮肤索引损坏，已根据本地模型重新建立库存，请核对名称和收藏"
        selected.requiresCore && !coreAvailable -> "轻量版已保留外部皮肤，暂用内置皮肤；请使用 Cubism Core 版渲染"
        loaded?.legacyMigrationComplete != true && isInstalledName(legacy.importedPet) &&
            !File(dir, legacy.importedPet).isFile -> "旧版导入文件缺失，请重新导入"
        next.skins.any { it.requiresCore && !File(dir, it.fileName).isFile } -> "部分皮肤文件缺失，请自检或重新导入"
        else -> null
    }
    return SkinStartup(next, notice, saved)
}

/** If the inventory is missing, read the legacy selection before applying any defaults. */
internal fun migrateSkinLibrary(
    saved: SkinLibrary?, legacy: Settings, filesDir: File, recovered: List<String> = emptyList(),
): SkinLibrary {
    val loaded = saved ?: SkinLibrary()
    val builtins = listOf(
        SkinEntry(SkinLibrary.BUILTIN_JASMINE, SkinLibrary.JASMINE_NAME, SkinEntry.TYPE_BUILTIN, BuiltinModel.JASMINE.key),
        SkinEntry(SkinLibrary.BUILTIN_DEW, "Live2D · 露铃", SkinEntry.TYPE_BUILTIN, BuiltinModel.DEW.key),
        SkinEntry(SkinLibrary.BUILTIN_LAYERED, "动态 · 露铃", SkinEntry.TYPE_BUILTIN, ""),
        SkinEntry(SkinLibrary.BUILTIN_CLASSIC, SkinLibrary.CLASSIC_NAME, SkinEntry.TYPE_BUILTIN, ""),
    )
    val skins = builtins.map { it.copy(favorite = loaded.entry(it.id)?.favorite == true) }.toMutableList()
    for (entry in loaded.skins) {
        if (!entry.requiresCore || entry.id.startsWith("builtin:") || !isInstalledName(entry.fileName)) continue
        val file = File(filesDir, entry.fileName)
        val hash = entry.contentHash.ifBlank { file.digestOrEmpty() }
        val meta = if (loaded.schemaVersion < 3) file.readMeta() else SkinMeta()
        skins += entry.copy(
            renderModel = file.name, thumbnailPath = "${file.name}.png", sizeBytes = file.installedBytes(),
            contentHash = hash, author = entry.author.ifBlank { meta.author },
            version = entry.version.ifBlank { meta.version }, packageId = entry.packageId.ifBlank { meta.packageId },
            description = meta.description.ifBlank { entry.description },
        )
    }
    if (!loaded.legacyMigrationComplete) {
        // Prefer the active filename if both ZIPs match.
        val names = listOf(legacy.petModel, legacy.importedPet) + recovered
        for (name in names.distinct().filter(::isInstalledName)) {
            val file = File(filesDir, name)
            if (!file.isFile || skins.any { it.fileName == name }) continue
            val hash = file.digestOrEmpty()
            if (hash.isEmpty() || skins.any { it.contentHash == hash }) continue
            val meta = file.readMeta()
            skins += SkinEntry(
                id = "skin:$hash", name = meta.name.ifBlank { "导入模型" }, type = SkinEntry.TYPE_LIVE2D,
                renderModel = name, fileName = name, thumbnailPath = "$name.png", sizeBytes = file.installedBytes(),
                importedAt = file.lastModified().takeIf { it > 0 } ?: System.currentTimeMillis(),
                contentHash = hash, author = meta.author, version = meta.version, packageId = meta.packageId,
                description = meta.description.ifBlank { "从旧版本导入模型设置迁移" },
            )
        }
    }
    val selected = saved?.currentSkinId?.takeIf { id -> skins.any { it.id == id } }
    val current = when {
        // Only v1 classic was the former default. A v2 classic is an explicit choice.
        selected == SkinLibrary.BUILTIN_CLASSIC && loaded.schemaVersion < 2 -> SkinLibrary.BUILTIN_JASMINE
        selected != null -> selected
        !legacy.dynamicSkin -> SkinLibrary.BUILTIN_JASMINE
        legacy.petModel.isBlank() -> SkinLibrary.BUILTIN_LAYERED
        else -> skins.firstOrNull { it.renderModel == legacy.petModel }?.id ?: SkinLibrary.BUILTIN_JASMINE
    }
    return loaded.copy(
        schemaVersion = maxOf(loaded.schemaVersion, SkinLibrary.CURRENT_SCHEMA),
        currentSkinId = current, skins = skins, legacyMigrationComplete = true,
    )
}

private fun File.digestOrEmpty() = runCatching { sha256(this) }.getOrDefault("")
private fun File.readMeta() = runCatching { ModelArchive(this).use { it.meta } }.getOrDefault(SkinMeta())
private fun File.installedBytes() = length() + File(parentFile, "$name.png").length()
