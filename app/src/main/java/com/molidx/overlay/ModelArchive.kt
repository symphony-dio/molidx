package com.molidx.overlay

import com.molidx.data.SkinMeta
import org.json.JSONObject
import java.io.DataInputStream
import java.io.File
import java.util.zip.CRC32
import java.util.zip.ZipFile

/** Only fixed messages are safe to show; ZIP and JSON errors can contain private paths or content. */
internal class ModelArchiveException(message: String, cause: Throwable? = null) :
    IllegalArgumentException(message, cause)

private fun checkArchive(valid: Boolean, message: String) {
    if (!valid) throw ModelArchiveException(message)
}

/** Read by name, never unpack a user archive into the filesystem. */
internal class ModelArchive(file: File) : java.io.Closeable {
    companion object {
        const val MAX_ZIP = 32L * 1024 * 1024
        const val MAX_MANIFEST = 256 * 1024
    }

    private val zip: ZipFile
    val manifest: JSONObject
    val prefix: String
    val meta: SkinMeta
    val moc: String
    val textures: List<String>

    init {
        checkArchive(file.isFile && file.length() > 0, "皮肤 ZIP 不存在或为空")
        checkArchive(file.length() <= MAX_ZIP, "皮肤 ZIP 不能超过 32 MiB")
        zip = try {
            ZipFile(file)
        } catch (e: Exception) {
            throw ModelArchiveException("无法打开皮肤，请检查 ZIP 格式或文件是否损坏", e)
        }
        try {
            checkArchive(zip.size() in 1..256, "皮肤 ZIP 必须包含 1–256 项")
            val entries = zip.entries().asSequence().toList()
            val names = entries.map { it.name }
            checkArchive(names.toSet().size == names.size, "皮肤 ZIP 含重名文件")
            var remaining = 96L * 1024 * 1024
            for (entry in entries) {
                checkArchive(safePath(entry.name.removeSuffix("/")), "皮肤 ZIP 含不安全路径")
                checkArchive(entry.size in 0..remaining, "皮肤 ZIP 展开后不能超过 96 MiB")
                remaining -= entry.size
            }
            val path = names.singleOrNull { it.endsWith(".model3.json") && !it.startsWith("__MACOSX/") }
                ?: throw ModelArchiveException("皮肤 ZIP 必须包含且仅包含一个 .model3.json 清单")
            checkArchive(safePath(path), "模型清单路径不安全")
            val filename = path.substringAfterLast('/')
            prefix = path.dropLast(filename.length)
            manifest = JSONObject(read(path, MAX_MANIFEST).toString(Charsets.UTF_8))
            checkArchive(manifest.optDouble("Version") == 3.0, "仅支持 Version 3 模型清单")
            meta = manifest.optJSONObject("Molidx").skinMeta(filename.removeSuffix(".model3.json"))
            val refs = manifest.getJSONObject("FileReferences")
            moc = resolve(refs.opt("Moc"), ".moc3")
                ?: throw ModelArchiveException("缺少 .moc3 模型文件或路径不安全")
            val files = refs.getJSONArray("Textures")
            checkArchive(files.length() in 1..4, "模型必须声明 1–4 张 PNG 纹理")
            textures = List(files.length()) {
                resolve(files.opt(it), ".png") ?: throw ModelArchiveException("缺少 PNG 纹理或路径不安全")
            }
        } catch (e: Exception) {
            close()
            if (e is ModelArchiveException) throw e
            throw ModelArchiveException("模型清单格式有误，请检查 FileReferences 和纹理列表", e)
        } catch (e: StackOverflowError) {
            close()
            throw ModelArchiveException("模型清单嵌套过深", e)
        }
    }

    private fun safePath(path: String): Boolean =
        path.none { it == '\\' || it == ':' || it.isISOControl() } &&
            path.split('/').none { it == ".." || it.isEmpty() }

    fun resolve(relative: Any?, suffix: String): String? {
        if (relative !is String || !relative.endsWith(suffix, ignoreCase = true) || !safePath(relative)) return null
        val path = prefix + relative
        val entry = zip.getEntry(path) ?: return null
        return path.takeIf { !entry.isDirectory && entry.size > 0 }
    }

    fun read(path: String, limit: Int = 12 * 1024 * 1024): ByteArray {
        val entry = zip.getEntry(path) ?: throw ModelArchiveException("皮肤 ZIP 缺少声明的资源")
        checkArchive(entry.size in 1..limit.toLong(), "皮肤资源为空或超过 ${limit / 1024} KiB 限制")
        try {
            return zip.getInputStream(entry).use { input ->
                val bytes = ByteArray(entry.size.toInt())
                DataInputStream(input).readFully(bytes)
                checkArchive(input.read() == -1 && CRC32().apply { update(bytes) }.value == entry.crc,
                    "皮肤资源校验失败，请重新获取 ZIP")
                bytes
            }
        } catch (e: java.io.IOException) {
            throw ModelArchiveException("皮肤 ZIP 资源损坏或无法读取", e)
        }
    }

    override fun close() = zip.close()
}

private fun JSONObject?.skinMeta(fallback: String): SkinMeta {
    fun text(key: String) = (this?.opt(key) as? String).orEmpty().trim().filterNot { it.isISOControl() }
    return SkinMeta(
        name = text("Name").ifBlank { fallback.trim() }.take(80),
        author = text("Author").take(80),
        version = text("Version").take(40),
        description = text("Description").take(500),
        // Never truncate an ID into a false match with another package.
        packageId = text("PackageId").takeIf { it.length <= 128 }.orEmpty(),
    )
}
