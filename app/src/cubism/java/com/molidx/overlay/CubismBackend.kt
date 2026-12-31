package com.molidx.overlay

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.graphics.Shader
import com.live2d.sdk.cubism.core.CubismMoc
import com.live2d.sdk.cubism.core.CubismModel
import com.live2d.sdk.cubism.core.Live2DCubismCore
import org.json.JSONObject
import java.io.File
import kotlin.math.min

/** Optional Cubism 5 SDK for Java Core. Normal blend, ordinary masks, no offscreen parts. */
internal object CubismBackend {
    const val available = true

    fun load(context: Context, model: String): CoreRenderer {
        val builtin = BuiltinModel.fromKey(model)
        if (builtin != null) {
            fun asset(name: String) = context.assets.open(name).use { it.readBytes() }
            val refs = JSONObject(asset(builtin.manifest).toString(Charsets.UTF_8)).getJSONObject("FileReferences")
            val textures = refs.getJSONArray("Textures")
            val names = List(textures.length()) { textures.getString(it) }
            val maxPixels = if (builtin == BuiltinModel.JASMINE) 16L * 1024 * 1024 else 8L * 1024 * 1024
            return create(asset(refs.getString("Moc")), names, maxPixels, ::asset)
        }
        checkExternalName(model)
        return skinStep("无法读取模型包，请重新选择完整的 ZIP 文件。") {
            ModelArchive(File(context.filesDir, model)).use { zip ->
                create(zip.read(zip.moc), zip.textures) { zip.read(it) }
            }
        }
    }

    private fun create(
        bytes: ByteArray, names: List<String>, maxPixels: Long = 8L * 1024 * 1024,
        read: (String) -> ByteArray,
    ): CoreRenderer {
        val moc = skinStep("MOC3 文件损坏或版本不兼容，请用兼容的 Cubism 版本重新导出。") {
            require(Live2DCubismCore.hasMocConsistency(bytes))
            requireNotNull(CubismMoc.instantiate(bytes))
        }
        var model: CubismModel? = null
        val textures = mutableListOf<Bitmap>()
        try {
            val instance = skinStep("无法实例化模型，请检查 MOC3 版本并重新导出。") {
                requireNotNull(moc.instantiateModel())
            }
            model = instance
            var pixels = 0L
            skinStep("纹理无法解码或过大，请使用边长不超过 4096 的 PNG，总像素不超过 $maxPixels。") {
                for (name in names) {
                    val data = read(name)
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeByteArray(data, 0, data.size, bounds)
                    require(bounds.outMimeType == "image/png" && bounds.outWidth in 1..4096 && bounds.outHeight in 1..4096)
                    pixels += bounds.outWidth.toLong() * bounds.outHeight
                    require(pixels <= maxPixels)
                    textures += requireNotNull(BitmapFactory.decodeByteArray(data, 0, data.size))
                }
            }
            return skinStep("模型结构不兼容，请检查默认可见网格、纹理索引与遮罩，使用普通混合并关闭离屏绘制。") {
                CorePet(moc, instance, textures)
            }
        } catch (e: Throwable) {
            textures.forEach { it.recycle() }
            try { model?.close() } finally { moc.close() }
            throw e
        }
    }
}

private class CorePet(
    private val moc: CubismMoc,
    private val model: CubismModel,
    private val textures: List<Bitmap>,
) : CoreRenderer {
    private val controls = model.parameterViews.mapNotNull { parameter ->
        Control.entries.find { it.name == parameter.id }?.let { it to parameter }
    }
    override val supportedControls = controls.map { it.first }.toSet()
    private val meshes = model.drawableViews
    init {
        require(meshes.size in 1..512 && model.offscreenRenderingViews.isEmpty())
        require(meshes.sumOf { it.vertexPositions.size } <= 200000)
        require(meshes.all { it.textureIndex in textures.indices })
        // Standard blend and non-inverted masks only.
        require(meshes.all { (it.constantFlag.toInt() and 11) == 0 })
    }
    private val shaders = textures.map { BitmapShader(it, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP) }
    private val viewport: CoreViewport
    private val drawOrder = IntArray(meshes.size) { it }
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    private val clip = Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC_IN) }
    private val destination = Rect()
    private val buffer = Bitmap.createBitmap(384, 384, Bitmap.Config.ARGB_8888)
    private val surface = Canvas(buffer)
    private val masks = meshes.first().drawables.masks
    private val maskCounts = meshes.first().drawables.maskCounts
    private val coords = Array(meshes.size) { i -> FloatArray(meshes[i].vertexPositions.size) }
    private val uvs = Array(meshes.size) { i ->
        val view = meshes[i]
        val tex = textures[view.textureIndex]
        val uv = view.vertexUvs
        FloatArray(uv.size) { j -> if (j % 2 == 0) uv[j] * tex.width else (1f - uv[j]) * tex.height }
    }

    init {
        require(maskCounts.size == meshes.size)
        for (i in meshes.indices) {
            if (maskCounts[i] == 0) continue
            require(maskCounts[i] in 1..meshes.size && masks[i].size >= maskCounts[i])
            require((0 until maskCounts[i]).all { masks[i][it] in meshes.indices })
        }
        // Evaluate defaults before the greeting changes the face or hides an eye.
        model.update()
        val info = model.canvasInfo
        val neutral = meshes.filter { it.opacity > 0f && (it.dynamicFlag.toInt() and 1) != 0 }
        viewport = CoreViewport(
            neutral.map { it.vertexPositions }, info.sizeInPixels[0], info.sizeInPixels[1],
            info.pixelsPerUnit, buffer.width,
        )
        model.resetDrawableDynamicFlags()
    }

    private fun drawMesh(i: Int) {
        val mesh = meshes[i]
        val xy = coords[i]
        viewport.project(mesh.vertexPositions, xy)
        paint.shader = shaders[mesh.textureIndex]
        paint.alpha = (mesh.opacity * 255).toInt().coerceIn(0, 255)
        val indices = mesh.indices
        surface.drawVertices(Canvas.VertexMode.TRIANGLES, xy.size, xy, 0, uvs[i], 0, null, 0, indices, 0, indices.size, paint)
    }

    override fun draw(canvas: Canvas, w: Int, h: Int, pressed: Float, params: PetParameters) {
        for ((id, input) in controls) {
            input.setValue(params[id].coerceIn(input.minimumValue, input.maximumValue))
        }
        model.update()
        val orders = model.renderOrders
        for (i in meshes.indices) drawOrder[orders[i]] = i
        buffer.eraseColor(Color.TRANSPARENT)
        for (i in drawOrder) {
            if (meshes[i].opacity <= 0f || (meshes[i].dynamicFlag.toInt() and 1) == 0) continue
            if (maskCounts[i] == 0) {
                drawMesh(i)
            } else {
                surface.saveLayer(0f, 0f, buffer.width.toFloat(), buffer.height.toFloat(), null)
                for (m in 0 until maskCounts[i]) drawMesh(masks[i][m])
                surface.saveLayer(0f, 0f, buffer.width.toFloat(), buffer.height.toFloat(), clip)
                drawMesh(i)
                surface.restore()
                surface.restore()
            }
        }
        model.resetDrawableDynamicFlags()
        val r = (min(w, h) * pressed / 2).toInt()
        destination.set(w / 2 - r, h / 2 - r, w / 2 + r, h / 2 + r)
        paint.shader = null
        paint.alpha = 255
        canvas.drawBitmap(buffer, null, destination, paint)
    }

    override fun close() {
        // The view may still have a display list referring to buffer. Only textures are software-only.
        textures.forEach { it.recycle() }
        try { model.close() } finally { moc.close() }
    }
}
