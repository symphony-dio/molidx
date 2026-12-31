package com.molidx.overlay

import android.content.Context
import android.net.Uri
import java.io.File
import java.io.InputStream

/** Copy to a staging ZIP. The old selection is untouched if copying or validation fails. */
internal fun stageModel(context: Context, uri: Uri): String = skinStep(
    "无法复制模型，请重新选择可读取的 ZIP 并检查设备剩余空间。",
) {
    stageAndProbe(context.filesDir, { requireNotNull(context.contentResolver.openInputStream(uri)) }) { name ->
        probeExternal(context, name)
    }
}

internal fun stageAndProbe(dir: File, open: () -> InputStream, probe: (String) -> Unit): String {
    val file = File.createTempFile("pet-staging-", ".zip", dir)
    try {
        open().use { input ->
            file.outputStream().use { out ->
                val buffer = ByteArray(16 * 1024)
                var total = 0L
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    total += count
                    if (total > ModelArchive.MAX_ZIP) throw ModelArchiveException("皮肤 ZIP 不能超过 32 MiB，请压缩纹理后重试。")
                    out.write(buffer, 0, count)
                }
            }
        }
        probe(file.name)
        return file.name
    } catch (e: Throwable) {
        File(dir, "${file.name}.png").delete()
        file.delete()
        throw e
    }
}
