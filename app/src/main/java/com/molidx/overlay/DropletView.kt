package com.molidx.overlay

import com.molidx.ui.bi
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.view.MotionEvent
import android.view.View

/**
 * 截屏框选后弹出的简约玻璃胶囊：左「查词」主按钮，右「解题」次按钮。
 * 无循环动画，轻盈跟手；点空白处取消。
 */
class DropletView(
    context: Context,
    private val onChoose: (DropletMode) -> Unit,
    private val onCancel: () -> Unit,
) : View(context) {
    private val d = context.resources.displayMetrics.density
    private val wordBounds = RectF()
    private val solveBounds = RectF()
    private val glassRect = RectF()
    private val shadowRect = RectF()
    private val sizeRect = RectF()
    private var pressedMode: DropletMode? = null

    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(38, 12, 42, 32)
        style = Paint.Style.FILL
    }
    private val glassPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val glassEdge = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = d
        color = Color.argb(190, 255, 255, 255)
    }
    private val innerEdge = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = d
        color = Color.argb(90, 130, 175, 155)
    }
    private val wordPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val solvePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val solveEdge = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.2f * d
        color = Color.argb(150, 47, 143, 106)
    }
    private val hintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        textSize = 11f * d
        color = Color.argb(190, 60, 92, 78)
        isFakeBoldText = false
    }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        textSize = 14.5f * d
        isFakeBoldText = true
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()

        val padH = 12f * d
        val top = 4f * d
        val bottom = h - 12f * d
        glassRect.set(0f, top, w, bottom)
        shadowRect.set(2f * d, top + 3f * d, w - 2f * d, bottom + 3f * d)

        // 背景：高透玻璃 + 柔和边框
        canvas.drawRoundRect(shadowRect, 26f * d, 26f * d, shadowPaint)
        glassPaint.shader = LinearGradient(
            0f, top, 0f, bottom,
            intArrayOf(0xF2FFFFFF.toInt(), 0xD9EEF8F3.toInt(), 0xC7E4F2EB.toInt()),
            floatArrayOf(0f, 0.55f, 1f),
            Shader.TileMode.CLAMP,
        )
        canvas.drawRoundRect(glassRect, 26f * d, 26f * d, glassPaint)
        glassPaint.shader = null
        canvas.drawRoundRect(glassRect, 26f * d, 26f * d, glassEdge)
        canvas.drawRoundRect(
            RectF(1.5f * d, top + 1.5f * d, w - 1.5f * d, bottom - 1.5f * d),
            24.5f * d, 24.5f * d, innerEdge,
        )

        // 顶部提示
        hintPaint.color = Color.argb(200, 64, 96, 82)
        canvas.drawText(bi("想让茉莉做什么？", "Choose an action"), w / 2f, top + 19f * d, hintPaint)

        // 双胶囊按钮
        val btnTop = top + 29f * d
        val btnBottom = bottom - 10f * d
        val gap = 10f * d
        val btnW = (w - padH * 2f - gap) / 2f
        wordBounds.set(padH, btnTop, padH + btnW, btnBottom)
        solveBounds.set(padH + btnW + gap, btnTop, w - padH, btnBottom)

        val pressWord = pressedMode == DropletMode.WORD
        val pressSolve = pressedMode == DropletMode.SOLVE
        val shrink = 1.5f * d

        val wb = if (pressWord) inset(wordBounds, shrink) else wordBounds
        val sb = if (pressSolve) inset(solveBounds, shrink) else solveBounds

        wordPaint.color = if (pressWord) Color.parseColor("#237A59") else Color.parseColor("#2F8F6A")
        canvas.drawRoundRect(wb, 19f * d, 19f * d, wordPaint)
        // 主按钮顶部高光
        wordPaint.color = Color.argb(28, 255, 255, 255)
        canvas.drawRoundRect(
            RectF(wb.left + 6f * d, wb.top + 2f * d, wb.right - 6f * d, wb.top + 12f * d),
            8f * d, 8f * d, wordPaint,
        )

        solvePaint.color = if (pressSolve) Color.argb(210, 255, 255, 255) else Color.argb(150, 255, 255, 255)
        canvas.drawRoundRect(sb, 19f * d, 19f * d, solvePaint)
        canvas.drawRoundRect(sb, 19f * d, 19f * d, solveEdge)

        labelPaint.color = Color.WHITE
        canvas.drawText(bi("查词", "Lookup"), wb.centerX(), wb.centerY() + 4.8f * d, labelPaint)
        labelPaint.color = Color.parseColor("#2F8F6A")
        canvas.drawText(bi("解题", "Solve"), sb.centerX(), sb.centerY() + 4.8f * d, labelPaint)
    }

    private fun inset(r: RectF, v: Float): RectF = RectF(r.left + v, r.top + v, r.right - v, r.bottom - v)

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                pressedMode = when {
                    wordBounds.contains(event.x, event.y) -> DropletMode.WORD
                    solveBounds.contains(event.x, event.y) -> DropletMode.SOLVE
                    else -> null
                }
                invalidate()
                return true
            }
            MotionEvent.ACTION_UP -> {
                val mode = when {
                    wordBounds.contains(event.x, event.y) -> DropletMode.WORD
                    solveBounds.contains(event.x, event.y) -> DropletMode.SOLVE
                    else -> null
                }
                pressedMode = null
                invalidate()
                if (mode != null) {
                    Haptics.droplet(context)
                    onChoose(mode)
                } else {
                    Haptics.error(context)
                    onCancel()
                }
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                pressedMode = null
                invalidate()
                return true
            }
        }
        return true
    }
}
