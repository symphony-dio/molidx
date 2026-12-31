package com.molidx.overlay

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color

/** Read the controls from the actual MOC, not the optional manifest groups. */
internal interface CoreRenderer : PetRenderer {
    val supportedControls: Set<Control>
}

internal const val PROBE_SIZE = 256

internal inline fun <T> withProbeBitmap(block: (Bitmap) -> T): T {
    val bitmap = Bitmap.createBitmap(PROBE_SIZE, PROBE_SIZE, Bitmap.Config.ARGB_8888)
    return try { block(bitmap) } finally { bitmap.recycle() }
}

internal fun Bitmap.probePixels() = IntArray(width * height).also {
    getPixels(it, 0, width, 0, 0, width, height)
}

/** Run off the UI thread. Check the actual Core renderer, never the automatic mesh fallback. */
internal fun checkDewCore(context: Context): String = withProbeBitmap { bitmap ->
    val size = PROBE_SIZE
    val canvas = Canvas(bitmap)
    val params = PetParameters()
    val renderer = requireNotNull(CubismBackend.load(context, BuiltinModel.DEW.key))
    try {
        fun frame(eye: Float = 1f, mouth: Float = 0f, angle: Float = 0f): IntArray {
            params.values[Control.ParamEyeLOpen.ordinal] = eye
            params.values[Control.ParamEyeROpen.ordinal] = 1f
            params.values[Control.ParamMouthOpenY.ordinal] = mouth
            params.values[Control.ParamAngleX.ordinal] = angle
            bitmap.eraseColor(Color.TRANSPARENT)
            renderer.draw(canvas, size, size, 1f, params)
            return bitmap.probePixels()
        }
        val neutral = frame()
        verifyDewFrames(neutral, frame(eye = 0f), frame(mouth = 1f), frame(angle = 25f), frame())
        "通过：露铃完整居中，眨眼、口型、转头和复位均有画面响应。"
    } finally {
        renderer.close()
    }
}

internal fun verifyDewFrames(rest: IntArray, wink: IntArray, talk: IntArray, turn: IntArray, reset: IntArray) {
    val size = PROBE_SIZE
    val visibleRange = (size * size / 6)..(size * size * 3 / 4)
    for (frame in listOf(rest, wink, talk, turn, reset)) {
        check(frame.size == size * size)
        var count = 0
        var left = size
        var right = -1
        var top = size
        var bottom = -1
        for (i in frame.indices) {
            if ((frame[i] ushr 24) < 128) continue
            count++
            val x = i % size
            val y = i / size
            left = minOf(left, x)
            right = maxOf(right, x)
            top = minOf(top, y)
            bottom = maxOf(bottom, y)
        }
        check(count > 0) { "图层为空" }
        check(left >= 2 && top >= 2 && right < size - 2 && bottom < size - 2 &&
            right - left > size / 2 && bottom - top > size / 2 &&
            kotlin.math.abs(left + right - size) <= 42 && kotlin.math.abs(top + bottom - size) <= 42) {
            "露铃偏移或被裁切，边界：$left,$top 至 $right,$bottom（${size}×$size）"
        }
        check(count in visibleRange) { "图层覆盖范围异常" }
    }
    fun changes(pixels: IntArray, left: Int, top: Int, right: Int, bottom: Int): Int {
        var count = 0
        for (y in top until bottom) for (x in left until right) {
            val i = size * y + x
            if (pixels[i] != rest[i]) count++
        }
        return count
    }
    check(changes(wink, 66, 80, 125, 142) > 90) { "左眼未响应" }
    check(changes(wink, 131, 80, 190, 142) < 40) { "单眼动作影响另一只眼" }
    check(changes(talk, 106, 119, 150, 165) > 30) { "嘴型未响应" }
    check(changes(turn, 30, 30, 226, 195) > 500) { "转头未响应" }
    check(changes(reset, 0, 0, size, size) < 80) { "模型未回到初始姿态" }
}
