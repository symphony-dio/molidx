package com.molidx.ui

import com.molidx.data.SkinEntry
import com.molidx.data.SkinLibrary
import com.molidx.overlay.CubismBackend

internal fun SkinEntry.skinLabel(): String {
    if (!isBuiltin || AppLanguage != "en") return displayName(CubismBackend.available)
    return when (id) {
        SkinLibrary.BUILTIN_JASMINE -> "Live2D · Jasmine"
        SkinLibrary.BUILTIN_CLASSIC -> "Classic Jasmine"
        SkinLibrary.BUILTIN_DEW -> if (CubismBackend.available) "Live2D · Dew" else "Mesh · Dew"
        SkinLibrary.BUILTIN_LAYERED -> "Animated Dew"
        else -> name
    }
}

/** Only for diagnostics produced by the local skin loader. Never translate imported metadata. */
internal fun skinStatus(message: String): String {
    if (AppLanguage != "en") return message
    if (message.startsWith("通过：已用 Cubism Core")) {
        val missing = message.substringAfter("缺少可选参数 ", "").substringBefore("，").replace("、", ", ")
        val hint = if (missing.isEmpty()) "" else
            "\nMissing optional parameters: $missing. Some motions may be unavailable; rendering is unaffected."
        return "Passed: Core rendered this model and saved a preview.$hint"
    }
    if (message.startsWith("超出皮肤库 ")) {
        val quota = message.substringAfter("超出皮肤库 ").substringBefore(" MiB")
        return "The library exceeds $quota MiB. Raise the limit or remove unused skins."
    }
    if (message.startsWith("皮肤资源为空或超过 ")) {
        val kib = message.substringAfter("皮肤资源为空或超过 ").substringBefore(" KiB")
        return "An asset is empty or exceeds $kib KiB."
    }
    if (message.startsWith("纹理无法解码或过大")) {
        val pixels = message.substringAfter("总像素不超过 ").removeSuffix("。")
        return "Invalid or oversized textures. Use PNGs up to 4096 px per side and $pixels pixels in total."
    }
    return when (message) {
        "通过：露铃完整居中，眨眼、口型、转头和复位均有画面响应。" -> "Passed: Dew is centered. Blinking, lip sync, head turns and reset all responded."
        "通过：Cubism Core试绘成功，画面可见。" -> "Passed: Cubism Core rendered a visible image."
        "通过：内置网格试绘成功，画面可见。" -> "Passed: the built-in mesh renderer produced a visible image."
        "通过：分层露铃试绘成功，画面可见。" -> "Passed: animated Dew is visible."
        "通过：初代小茉莉的五张表情图均可解码且画面可见。" -> "Passed: all five classic Jasmine poses are visible."
        "Cubism Core 无法启动，请安装兼容设备架构的 Core 版应用。" -> "Could not start Cubism Core. Install a compatible Core build."
        "试绘内存不足，请关闭其他应用，或降低模型纹理分辨率。" -> "Insufficient memory. Close other apps or reduce the texture resolution."
        "模型文件名无效，请重新导入原始 ZIP。" -> "Invalid model filename. Import the original ZIP again."
        "皮肤记录与模型不一致，请重新导入原始 ZIP。" -> "The model does not match its record. Import the original ZIP again."
        "试绘画面透明或几乎不可见，请检查初始姿态、图层透明度、遮罩与纹理。" -> "Preview is nearly transparent. Check the starting pose, opacity, masks and textures."
        "无法保存缩略图，请检查设备剩余空间后重试。" -> "Could not save the thumbnail. Check free space."
        "模型试绘失败，请检查网格、遮罩和纹理后重新导出。" -> "Preview failed. Check the meshes, masks and textures before exporting again."
        "模型文件丢失，请重新导入原始 ZIP。" -> "Model missing. Import the original ZIP again."
        "当前版本不含 Cubism Core，请安装 Core 版后再试。" -> "Install the Core version to use this model."
        "内置皮肤资源异常，请更新或重新安装应用。" -> "Built-in assets unavailable. Update or reinstall the app."
        "未识别的内置皮肤，请更新应用。" -> "Unknown built-in skin. Please update the app."
        "皮肤 ZIP 不存在或为空" -> "The skin ZIP is missing or empty."
        "皮肤 ZIP 不能超过 32 MiB" -> "Skin ZIPs cannot exceed 32 MiB."
        "无法打开皮肤，请检查 ZIP 格式或文件是否损坏" -> "Could not open the ZIP. Check the format and file integrity."
        "皮肤 ZIP 必须包含 1–256 项" -> "The ZIP must contain 1–256 entries."
        "皮肤 ZIP 含重名文件" -> "Duplicate filenames in ZIP."
        "皮肤 ZIP 含不安全路径" -> "Unsafe ZIP path."
        "皮肤 ZIP 展开后不能超过 96 MiB" -> "Uncompressed ZIP contents cannot exceed 96 MiB."
        "皮肤 ZIP 必须包含且仅包含一个 .model3.json 清单" -> "Include exactly one .model3.json manifest."
        "模型清单路径不安全" -> "Unsafe manifest path."
        "仅支持 Version 3 模型清单" -> "Only Version 3 manifests are supported."
        "缺少 .moc3 模型文件或路径不安全" -> "Missing .moc3 model or unsafe path."
        "模型必须声明 1–4 张 PNG 纹理" -> "Declare 1–4 PNG textures."
        "缺少 PNG 纹理或路径不安全" -> "Missing PNG texture or unsafe path."
        "模型清单格式有误，请检查 FileReferences 和纹理列表" -> "Invalid manifest. Check FileReferences and the texture list."
        "模型清单嵌套过深" -> "Manifest is nested too deeply."
        "皮肤 ZIP 缺少声明的资源" -> "A declared asset is missing from the ZIP."
        "皮肤资源校验失败，请重新获取 ZIP" -> "Asset integrity check failed. Obtain a fresh ZIP."
        "皮肤 ZIP 资源损坏或无法读取" -> "A ZIP asset is corrupt or unreadable."
        "无法复制模型，请重新选择可读取的 ZIP 并检查设备剩余空间。" -> "Could not copy the model. Check ZIP permissions and free space."
        "皮肤 ZIP 不能超过 32 MiB，请压缩纹理后重试。" -> "ZIP exceeds 32 MiB. Compress the textures and try again."
        "无法读取模型包，请重新选择完整的 ZIP 文件。" -> "Could not open the model. Choose the full ZIP."
        "MOC3 文件损坏或版本不兼容，请用兼容的 Cubism 版本重新导出。" -> "Corrupt or unsupported MOC3. Export with a compatible Cubism version."
        "无法实例化模型，请检查 MOC3 版本并重新导出。" -> "Could not initialize the model. Check the MOC3 version."
        "模型结构不兼容，请检查默认可见网格、纹理索引与遮罩，使用普通混合并关闭离屏绘制。" -> "Incompatible model. Check visible meshes, texture indices and masks. Use normal blending and disable offscreen drawing."
        "无效的临时文件名" -> "Invalid temporary filename."
        "临时模型或试绘缩略图不存在，请重新导入" -> "Temporary model or thumbnail missing. Import again."
        "待更新的皮肤已变化，请重新导入" -> "This skin has changed. Import it again."
        "设备可用空间不足，未改变现有皮肤" -> "Not enough space. Your skins are unchanged."
        "皮肤索引保存失败，未改变现有皮肤" -> "Could not save the index. Your skins are unchanged."
        "无法读取或保存模型，未改变现有皮肤" -> "Could not read or save the model. Your skins are unchanged."
        "试绘成功，配额不足以缓存缩略图。请调整配额后重试。" -> "Rendered successfully. Raise the storage limit to cache the thumbnail."
        "轻量版仅保留外部皮肤，请使用 Cubism Core 版导入" -> "Install the Core build to import external skins."
        "皮肤索引无法写入，请检查设备可用空间" -> "Could not save the index. Check free space."
        "原皮肤缺失或损坏，已回退至小茉莉；请自检或重新导入" -> "Skin missing or damaged. Jasmine restored. Check the skin or import again."
        "皮肤索引损坏，已根据本地模型重新建立库存，请核对名称和收藏" -> "Library rebuilt from local models. Check names and favorites."
        "轻量版已保留外部皮肤，暂用内置皮肤；请使用 Cubism Core 版渲染" -> "External skins retained. Using a built-in skin until the Core build is installed."
        "旧版导入文件缺失，请重新导入" -> "Previous model missing. Import it again."
        "部分皮肤文件缺失，请自检或重新导入" -> "Some skins have missing files. Run a check or import again."
        else -> "Skin check failed. Verify the ZIP and try again."
    }
}
