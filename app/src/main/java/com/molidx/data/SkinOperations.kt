package com.molidx.data

import com.molidx.overlay.ModelArchive
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.UUID

data class SkinMeta(
    val name: String = "",
    val author: String = "",
    val version: String = "",
    val description: String = "",
    val packageId: String = "",
)

internal const val MIB = 1024L * 1024
internal val SkinLibrary.usedBytes: Long get() = skins.sumOf { if (it.isBuiltin) 0L else it.sizeBytes }

internal fun SkinLibrary.withQuota(mib: Int): SkinLibrary? {
    if (mib !in 16..4096 || usedBytes > mib * MIB) return null
    return copy(quotaBytes = mib * MIB)
}

internal fun SkinLibrary.editEntry(id: String, transform: (SkinEntry) -> SkinEntry): SkinLibrary? {
    val entry = entry(id) ?: return null
    val edited = transform(entry)
    if (entry.isBuiltin && edited.name != entry.name) return null
    return copy(skins = skins.map { if (it.id == id) edited else it })
}

private fun isModelName(name: String) = name.startsWith("pet-") && name.endsWith(".zip") &&
    name.none { it == '/' || it == '\\' || it.isISOControl() }
private fun isStage(name: String) = isModelName(name) && name.startsWith("pet-staging-")
internal fun isInstalledName(name: String) = isModelName(name) && !isStage(name)

internal fun sha256(file: File): String {
    val digest = MessageDigest.getInstance("SHA-256")
    file.inputStream().use { input ->
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            digest.update(buffer, 0, count)
        }
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
}

internal fun SkinEntry.hasValidModel(dir: File): Boolean = runCatching {
    if (!isInstalledName(fileName) || renderModel != fileName) return false
    val file = File(dir, fileName)
    ModelArchive(file).use { contentHash.isNotBlank() && sha256(file) == contentHash }
}.getOrDefault(false)

/** Same-directory atomic replacement: never unlink the last good index to retry a failed rename. */
internal fun writeSkinIndex(index: File, library: SkinLibrary): Boolean {
    val temp = File(index.parentFile, index.name + ".tmp")
    return try {
        FileOutputStream(temp).use {
            it.write(SkinLibraryCodec.encode(library).toByteArray())
            it.fd.sync()
        }
        Files.move(temp.toPath(), index.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        true
    } catch (_: Exception) {
        temp.delete()
        false
    }
}

/** The persisted index is the commit point. A marker lists only copies touched by this transaction.
 * On interruption, keep whichever files the index references, never sweep unrelated legacy ZIPs. */
internal class SkinOperations(
    private val dir: File,
    private val freeBytes: () -> Long = { dir.usableSpace },
    private val commit: (SkinLibrary) -> Boolean,
) {
    fun discardStage(name: String) {
        if (!isStage(name)) return
        File(dir, name).delete()
        File(dir, "$name.png").delete()
    }

    fun recover(library: SkinLibrary?) {
        dir.listFiles()?.forEach { file ->
            val name = file.name
            when {
                isStage(name.removeSuffix(".png")) -> file.delete()
                name.startsWith("pet-preview-") && name.endsWith(".tmp") -> file.delete()
                name == "skin-library.json.tmp" -> file.delete()
                library != null && name.startsWith("pet-staging-") && name.endsWith(".txn") ->
                    finish(file, library)
            }
        }
    }

    private fun finish(marker: File, library: SkinLibrary) {
        runCatching {
            for (name in marker.readLines().filter(::isInstalledName)) {
                if (library.skins.any { it.fileName == name }) continue
                Files.deleteIfExists(File(dir, name).toPath())
                Files.deleteIfExists(File(dir, "$name.png").toPath())
            }
            marker.delete()
        } // If cleanup fails, the marker remains for the next launch.
    }

    private fun transact(old: SkinLibrary, next: SkinLibrary, names: List<String>, prepare: () -> Unit): Boolean {
        val marker = File.createTempFile("pet-staging-", ".txn", dir)
        var committed = false
        try {
            FileOutputStream(marker).use {
                it.write(names.joinToString("\n").toByteArray())
                it.fd.sync()
            }
            prepare()
            committed = commit(next)
            return committed
        } finally {
            finish(marker, if (committed) next else old)
        }
    }

    fun remove(current: SkinLibrary, id: String): Boolean {
        val entry = current.entry(id) ?: return false
        if (entry.isBuiltin) return false
        return runCatching {
            transact(current, current.withoutImport(id), listOf(entry.fileName)) {}
        }.getOrDefault(false)
    }

    fun install(
        current: SkinLibrary, stagingFileName: String, displayName: String = "",
        replaceId: String? = null, saveAsNew: Boolean = false,
    ): SkinInstallResult {
        if (!isStage(stagingFileName)) return SkinInstallResult.Failed("无效的临时文件名")
        var pending = false
        try {
            val staging = File(dir, stagingFileName)
            val preview = File(dir, "$stagingFileName.png")
            if (!staging.isFile || !preview.isFile || preview.length() == 0L)
                return SkinInstallResult.Failed("临时模型或试绘缩略图不存在，请重新导入")
            val meta = ModelArchive(staging).use { it.meta }
            val hash = sha256(staging)
            val digestMatches = current.skins.filter { it.requiresCore && it.contentHash == hash }
            digestMatches.firstOrNull { it.hasValidModel(dir) }?.let { return SkinInstallResult.Duplicate(it) }

            // A missing/corrupt copy can be repaired. Names alone never identify a package.
            fun matches(entry: SkinEntry) = entry.requiresCore && (entry.contentHash == hash ||
                (meta.packageId.isNotBlank() && entry.packageId == meta.packageId))
            val replaced = replaceId?.let { current.entry(it) }
            if (replaceId != null && (saveAsNew || replaced == null || !matches(replaced)))
                return SkinInstallResult.Failed("待更新的皮肤已变化，请重新导入")
            if (!saveAsNew && replaced == null) {
                val conflict = digestMatches.firstOrNull() ?: current.skins.firstOrNull(::matches)
                if (conflict != null) {
                    pending = true
                    return SkinInstallResult.Conflict(conflict)
                }
            }

            val size = staging.length() + preview.length()
            if (current.usedBytes - (replaced?.sizeBytes ?: 0L) + size > current.quotaBytes)
                return SkinInstallResult.Failed("超出皮肤库 ${current.quotaBytes / MIB} MiB 配额，请调整配额或清理皮肤")
            // Both files are already staged on this volume. Reserve room for the index and system.
            if (freeBytes() < MIB + 2L * File(dir, "skin-library.json").length())
                return SkinInstallResult.Failed("设备可用空间不足，未改变现有皮肤")

            val name = "pet-${UUID.randomUUID()}.zip"
            // An updated skin can still own its first digest-derived ID, even after its bytes changed.
            val id = replaced?.id ?: "skin:$hash".takeUnless { current.entry(it) != null } ?: "skin:${UUID.randomUUID()}"
            val entry = SkinEntry(
                id = id, type = SkinEntry.TYPE_LIVE2D, renderModel = name, fileName = name,
                name = displayName.trim().ifBlank { replaced?.name ?: meta.name }.ifBlank { "导入模型" }.take(80),
                thumbnailPath = "$name.png", sizeBytes = size, importedAt = System.currentTimeMillis(),
                favorite = replaced?.favorite ?: false, contentHash = hash, packageId = meta.packageId,
                author = meta.author, version = meta.version, description = meta.description,
            )
            val skins = if (replaced == null) current.skins + entry else current.skins.map { if (it.id == id) entry else it }
            val next = current.copy(skins = skins, currentSkinId = id)
            val success = transact(current, next, listOfNotNull(name, replaced?.fileName)) {
                check(staging.renameTo(File(dir, name)))
                check(preview.renameTo(File(dir, entry.thumbnailPath)))
            }
            return if (success) SkinInstallResult.Added(entry)
            else SkinInstallResult.Failed("皮肤索引保存失败，未改变现有皮肤")
        } catch (_: Exception) {
            return SkinInstallResult.Failed("无法读取或保存模型，未改变现有皮肤")
        } finally {
            if (!pending) discardStage(stagingFileName)
        }
    }
}
