package com.molidx.overlay

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import com.molidx.R
import com.molidx.data.SkinEntry
import com.molidx.data.SkinLibrary
import java.io.File
import java.io.OutputStream
import java.util.concurrent.CancellationException

private class ProbeFailure(message: String) : IllegalArgumentException(message)

/** Only our fixed diagnostics may reach the UI. Provider/SDK exceptions can include paths or JSON. */
internal fun <T> skinStep(message: String, block: () -> T): T = try {
    block()
} catch (e: CancellationException) {
    throw e
} catch (e: ModelArchiveException) {
    throw e
} catch (e: ProbeFailure) {
    throw e
} catch (_: LinkageError) {
    throw ProbeFailure("Cubism Core 无法启动，请安装兼容设备架构的 Core 版应用。")
} catch (_: OutOfMemoryError) {
    throw ProbeFailure("试绘内存不足，请关闭其他应用，或降低模型纹理分辨率。")
} catch (_: Exception) {
    throw ProbeFailure(message)
}

internal fun checkExternalName(name: String) {
    if (!name.startsWith("pet-") || !name.endsWith(".zip") || name.any { it == '/' || it == '\\' || it.isISOControl() }) {
        throw ProbeFailure("模型文件名无效，请重新导入原始 ZIP。")
    }
}

internal fun externalProbeName(entry: SkinEntry): String {
    if (!entry.requiresCore || entry.renderModel != entry.fileName) {
        throw ProbeFailure("皮肤记录与模型不一致，请重新导入原始 ZIP。")
    }
    checkExternalName(entry.fileName)
    return entry.fileName
}

/** Ignore nearly transparent fringes and isolated specks, without assuming a particular pose or size. */
internal fun verifyVisibleFrame(pixels: IntArray) {
    val minimum = maxOf(1, pixels.size / 1024)
    if (pixels.count { (it ushr 24) >= 16 } < minimum) {
        throw ProbeFailure("试绘画面透明或几乎不可见，请检查初始姿态、图层透明度、遮罩与纹理。")
    }
}

internal fun optionalControlHint(controls: Set<Control>): String {
    val missing = listOf(
        Control.ParamEyeLOpen, Control.ParamEyeROpen, Control.ParamMouthOpenY,
        Control.ParamAngleX, Control.ParamAngleY, Control.ParamBreath,
    ).filterNot { it in controls }
    return if (missing.isEmpty()) "" else
        "\n提示：缺少可选参数 ${missing.joinToString("、")}，对应动作可能不生效，不影响显示。"
}

/** Encode beside the target. A failed refresh must leave any previous good preview intact. */
internal fun writeSkinPreview(target: File, encode: (OutputStream) -> Boolean) {
    skinStep("无法保存缩略图，请检查设备剩余空间后重试。") {
        val tmp = File.createTempFile("pet-preview-", ".tmp", target.parentFile)
        try {
            check(tmp.outputStream().use(encode) && tmp.length() > 0)
            check(tmp.renameTo(target))
        } finally {
            tmp.delete()
        }
    }
}

private fun drawProbe(renderer: PetRenderer, bitmap: Bitmap) {
    try {
        val params = PetParameters().apply {
            values[Control.ParamEyeLOpen.ordinal] = 1f
            values[Control.ParamEyeROpen.ordinal] = 1f
            values[Control.ParamBreath.ordinal] = 0.5f
        }
        renderer.draw(Canvas(bitmap), bitmap.width, bitmap.height, 1f, params)
        verifyVisibleFrame(bitmap.probePixels())
    } finally {
        renderer.close()
    }
}

/** Import and self-check both use the exact ZIP. Never use the view’s automatic fallback. */
internal fun probeExternal(context: Context, name: String): String =
    skinStep("模型试绘失败，请检查网格、遮罩和纹理后重新导出。") {
        checkExternalName(name)
        val source = File(context.filesDir, name)
        if (!source.isFile) throw ProbeFailure("模型文件丢失，请重新导入原始 ZIP。")
        withProbeBitmap { bitmap ->
            val renderer = CubismBackend.load(context, name)
                ?: throw ProbeFailure("当前版本不含 Cubism Core，请安装 Core 版后再试。")
            val controls = renderer.supportedControls
            drawProbe(renderer, bitmap)
            writeSkinPreview(File(context.filesDir, "$name.png")) { out ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
            }
            "通过：已用 Cubism Core 试绘该模型并生成缩略图。" + optionalControlHint(controls)
        }
    }

private fun probeBuiltin(context: Context, model: BuiltinModel): String {
    if (CubismBackend.available && model == BuiltinModel.DEW) return checkDewCore(context)
    return withProbeBitmap { bitmap ->
        val renderer = if (CubismBackend.available) {
            requireNotNull(CubismBackend.load(context, model.key))
        } else {
            MeshPet(context.assets, model)
        }
        drawProbe(renderer, bitmap)
        val backend = if (CubismBackend.available) "Cubism Core" else "内置网格"
        "通过：${backend}试绘成功，画面可见。"
    }
}

/** Synchronous; callers run on Dispatchers.IO. Does not change the active skin. */
internal fun probeSkin(context: Context, entry: SkinEntry): String {
    if (!entry.isBuiltin) return probeExternal(context, externalProbeName(entry))
    return skinStep("内置皮肤资源异常，请更新或重新安装应用。") {
        when (entry.id) {
            SkinLibrary.BUILTIN_JASMINE -> probeBuiltin(context, BuiltinModel.JASMINE)
            SkinLibrary.BUILTIN_DEW -> probeBuiltin(context, BuiltinModel.DEW)
            SkinLibrary.BUILTIN_LAYERED -> withProbeBitmap { bitmap ->
                DewSkin(context.resources).draw(Canvas(bitmap), PROBE_SIZE, PROBE_SIZE, 1f, PetMotion.IDLE, 0L)
                verifyVisibleFrame(bitmap.probePixels())
                "通过：分层露铃试绘成功，画面可见。"
            }
            SkinLibrary.BUILTIN_CLASSIC -> {
                val poses = intArrayOf(R.drawable.ic_jasmine_mascot, R.drawable.ic_pet_yawn,
                    R.drawable.ic_pet_rub_eyes, R.drawable.ic_pet_humming, R.drawable.ic_pet_shy)
                for (id in poses) {
                    val pose = requireNotNull(BitmapFactory.decodeResource(context.resources, id))
                    try { verifyVisibleFrame(pose.probePixels()) } finally { pose.recycle() }
                }
                "通过：初代小茉莉的五张表情图均可解码且画面可见。"
            }
            else -> throw ProbeFailure("未识别的内置皮肤，请更新应用。")
        }
    }
}
