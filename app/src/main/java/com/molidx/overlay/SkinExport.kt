package com.molidx.overlay

import com.google.gson.Strictness
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import com.molidx.data.SkinEntry
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Rebuild a shareable Cubism package. Never copy the original manifest, ZIP metadata or library record. */
internal fun exportSkin(source: File, output: OutputStream, entry: SkinEntry) {
    if (!entry.requiresCore) throw ModelArchiveException("仅支持导出自制 Live2D 皮肤")
    try {
        ModelArchive(source).use { model ->
            ZipOutputStream(LimitedOutput(output).buffered()).use { zip ->
                model.writeSkin(zip, entry.name.trim().take(80).ifBlank { model.meta.name })
            }
        }
    } catch (e: IOException) {
        throw ModelArchiveException("导出皮肤失败，请检查保存权限和剩余空间", e)
    }
}

private fun ModelArchive.writeSkin(zip: ZipOutputStream, name: String) {
    fun write(path: String, bytes: ByteArray) {
        zip.putNextEntry(ZipEntry(path).apply { time = 0L })
        zip.write(bytes)
        zip.closeEntry()
    }
    val refs = manifest.getJSONObject("FileReferences")
    val files = JSONObject().apply {
        put("Moc", moc.removePrefix(prefix))
        put("Textures", JSONArray(textures.map { it.removePrefix(prefix) }))
    }
    // Recheck file signatures at share time, even for previously installed archives.
    val png = byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 13, 10, 26, 10)
    for (path in (textures + moc).distinct()) {
        val bytes = read(path)
        val signature = if (path == moc) "MOC3".toByteArray() else png
        if (!bytes.copyOf(signature.size).contentEquals(signature)) {
            throw ModelArchiveException("模型或纹理文件格式不符，已停止导出")
        }
        write(path.removePrefix(prefix), bytes)
    }

    // Older imports only require moc + textures. Ignore dangling/unsafe optional declarations,
    // and count even invalid JSON against the decompression budget. Shared motions are written once.
    var remaining = 16 * 1024 * 1024
    val checked = mutableMapOf<String, Boolean>()
    fun resource(file: Any?, suffix: String): String? {
        val path = resolve(file, suffix) ?: return null
        val relative = path.removePrefix(prefix)
        val valid = checked.getOrPut(path) {
            val bytes = read(path, minOf(remaining, 4 * 1024 * 1024))
            remaining -= bytes.size
            bytes.isJsonObject().also { if (it) write(relative, bytes) }
        }
        return relative.takeIf { valid }
    }
    for ((key, suffix) in mapOf("Physics" to ".physics3.json", "Pose" to ".pose3.json", "DisplayInfo" to ".cdi3.json")) {
        resource(refs.opt(key), suffix)?.let { files.put(key, it) }
    }
    refs.optJSONArray("Expressions")?.objects { row ->
        val label = row.opt("Name") as? String ?: return@objects null
        val file = resource(row.opt("File"), ".exp3.json") ?: return@objects null
        JSONObject().put("Name", label).put("File", file)
    }?.let { files.put("Expressions", it) }
    refs.optJSONObject("Motions")?.let { motions ->
        val groups = JSONObject()
        for (group in motions.keys()) {
            val rows = motions.optJSONArray(group)?.objects { row ->
                val file = resource(row.opt("File"), ".motion3.json") ?: return@objects null
                JSONObject().put("File", file).apply {
                    for (key in listOf("FadeInTime", "FadeOutTime")) {
                        (row.opt(key) as? Number)?.let { put(key, it) }
                    }
                }
            } ?: continue
            groups.put(group, rows)
        }
        if (groups.length() > 0) files.put("Motions", groups)
    }

    val result = JSONObject().put("Version", 3).put("FileReferences", files)
    result.put("Molidx", JSONObject().apply {
        put("Name", name)
        if (meta.author.isNotBlank()) put("Author", meta.author)
        if (meta.version.isNotBlank()) put("Version", meta.version)
        if (meta.description.isNotBlank()) put("Description", meta.description)
        if (meta.packageId.isNotBlank()) put("PackageId", meta.packageId)
    })
    manifest.optJSONArray("Groups")?.objects { row ->
        val ids = row.optJSONArray("Ids") ?: return@objects null
        if (row.opt("Name") !is String || row.opt("Target") !is String ||
            (0 until ids.length()).any { ids.opt(it) !is String }) return@objects null
        JSONObject().put("Name", row.getString("Name")).put("Target", row.getString("Target")).put("Ids", ids)
    }?.let { result.put("Groups", it) }
    manifest.optJSONArray("HitAreas")?.objects { row ->
        if (row.opt("Id") !is String || row.opt("Name") !is String) return@objects null
        JSONObject().put("Id", row.getString("Id")).put("Name", row.getString("Name"))
    }?.let { result.put("HitAreas", it) }
    manifest.optJSONObject("Layout")?.let { layout ->
        val clean = JSONObject()
        for (key in listOf("Width", "Height", "X", "Y", "CenterX", "CenterY", "Top", "Bottom", "Left", "Right")) {
            (layout.opt(key) as? Number)?.let { clean.put(key, it) }
        }
        if (clean.length() > 0) result.put("Layout", clean)
    }
    val bytes = result.toString().toByteArray()
    if (bytes.size > ModelArchive.MAX_MANIFEST) throw ModelArchiveException("导出清单超过 256 KiB 限制")
    write("model.model3.json", bytes)
}

private fun JSONArray.objects(transform: (JSONObject) -> JSONObject?): JSONArray? {
    val result = JSONArray()
    for (i in 0 until length()) optJSONObject(i)?.let(transform)?.let { result.put(it) }
    return result.takeIf { it.length() > 0 }
}

// Validate without building large motion curves in memory, and reject trailing non-JSON content.
private fun ByteArray.isJsonObject(): Boolean = try {
    JsonReader(inputStream().reader()).use { reader ->
        reader.strictness = Strictness.STRICT
        if (reader.peek() != JsonToken.BEGIN_OBJECT) false else {
            reader.skipValue()
            reader.peek() == JsonToken.END_DOCUMENT
        }
    }
} catch (_: IOException) {
    false
}

/** Enforce the import limit on the actual compressed stream (including its directory). */
private class LimitedOutput(private val target: OutputStream) : OutputStream() {
    private var remaining = ModelArchive.MAX_ZIP
    override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)
    override fun write(b: ByteArray, off: Int, len: Int) {
        if (len > remaining) throw ModelArchiveException("导出的 ZIP 超过 32 MiB，无法重新导入")
        remaining -= len
        target.write(b, off, len)
    }
    override fun close() = target.flush() // Caller owns the destination stream.
}
