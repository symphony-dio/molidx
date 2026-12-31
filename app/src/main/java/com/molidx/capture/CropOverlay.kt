package com.molidx.capture

import com.molidx.ui.bi
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PointF
import android.graphics.RectF
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import com.molidx.overlay.Haptics
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** 框选截图方式：拖动框选 / 两点截图 / 三点截图 */
enum class CropMode(val id: String, val label: String, val hint: String) {
    DRAG("drag", "拖动框选", "按住并拖动，框出要查词或解题的区域"),
    TWO("two", "两点截图", "依次点击两个对角点，框出矩形选区"),
    THREE("three", "三点截图", "依次点击三个点，自动取最小包围框");

    companion object {
        fun fromId(id: String?): CropMode = entries.firstOrNull { it.id == id } ?: DRAG
    }
}

/**
 * 截屏框选蒙层：
 * - 支持拖动 / 两点 / 三点三种选区方式；
 * - 选好后可按住选区拖动调整位置，也可拖四边/四角缩放；
 * - 双击或点「确定」确认，随后进入「查词 / 解题」；
 * - 顶部「取消」随时退出本次框选。
 */
class CropOverlay(
    context: Context,
    private val mode: CropMode,
    private val onRegionSelected: (RectF) -> Unit,
    private val onCancel: () -> Unit,
) : View(context) {
    private val d = context.resources.displayMetrics.density
    private val maskPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(150, 6, 14, 11)
        style = Paint.Style.FILL
    }
    private val selectionPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.8f * d
        color = Color.WHITE
    }
    private val cornerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 4f * d
        color = Color.WHITE
        strokeCap = Paint.Cap.ROUND
    }
    private val handleFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.FILL
    }
    private val handleStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(255, 47, 143, 106)
        style = Paint.Style.STROKE
        strokeWidth = 2f * d
    }
    private val hintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(240, 255, 255, 255)
        textSize = 15f * d
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
    }
    private val subHintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(170, 255, 255, 255)
        textSize = 12f * d
        textAlign = Paint.Align.CENTER
    }
    private val pillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(210, 16, 28, 23)
        style = Paint.Style.FILL
    }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 12.5f * d
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
    }
    private val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 14f * d
        textAlign = Paint.Align.LEFT
        isFakeBoldText = true
    }
    private val subBarPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(175, 255, 255, 255)
        textSize = 11f * d
        textAlign = Paint.Align.LEFT
    }
    private val pointPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(235, 47, 143, 106)
        style = Paint.Style.FILL
    }
    private val pointRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.STROKE
        strokeWidth = 2f * d
    }
    private val confirmBtnPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(240, 47, 143, 106)
        style = Paint.Style.FILL
    }
    private val cancelBtnPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(210, 30, 42, 36)
        style = Paint.Style.FILL
    }
    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(180, 14, 24, 20)
        style = Paint.Style.FILL
    }

    private val rect = RectF()
    init {
        // 让返回键也能取消框选（CaptureService 窗口已去掉 FLAG_NOT_FOCUSABLE）
        isFocusable = true
        isFocusableInTouchMode = true
    }

    /** 返回键 = 取消框选，任何动画/选区状态下都生效 */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_UP) {
            if (!confirmed) {
                removeCallbacks(smoothRunnable)
                confirmed = true
                onCancel()
            }
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    /** 绘制用矩形：跟随目标矩形做平滑插值，避免选区跳动 */
    private val visualRect = RectF()
    private val drawOrigin = PointF()
    private val points = mutableListOf<PointF>()
    private var hasSelection = false
    private var showConfirm = false
    private var confirmed = false
    private var draggingDraw = false
    private var draggingMove = false
    private var resizeEdges = 0 // bitmask: LEFT=1, RIGHT=2, TOP=4, BOTTOM=8
    private var downX = 0f
    private var downY = 0f
    private var moveOrigin = RectF()
    private var lastTapTime = 0L
    private var activeButton = 0 // 0=无 1=顶部取消 2=弹窗取消 3=弹窗确定
    private val cancelBarRect = RectF()
    private val confirmCancelRect = RectF()
    private val confirmOkRect = RectF()
    private val sizeRect = RectF()
    /** 可供磁吸贴合的文字/气泡边界（屏幕坐标） */
    private val snapBoxes = mutableListOf<RectF>()
    private var snappedBox: RectF? = null
    private var snapActive = false
    private val snapThreshold = 14f * d

    private val touchSlop = 8f * d
    private val minSize = 24f * d
    private val edgeGrab = 18f * d
    private val handleGrab = 26f * d

    private val smoothRunnable = object : Runnable {
        override fun run() {
            if (!hasSelection) return
            if (visualRect.isEmpty) {
                visualRect.set(rect)
                invalidate()
                return
            }
            val dl = rect.left - visualRect.left
            val dt = rect.top - visualRect.top
            val dr = rect.right - visualRect.right
            val db = rect.bottom - visualRect.bottom
            if (abs(dl) < 0.4f && abs(dt) < 0.4f && abs(dr) < 0.4f && abs(db) < 0.4f) {
                visualRect.set(rect)
                invalidate()
                return
            }
            val k = 0.38f
            visualRect.set(
                visualRect.left + dl * k,
                visualRect.top + dt * k,
                visualRect.right + dr * k,
                visualRect.bottom + db * k,
            )
            invalidate()
            postOnAnimation(this)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (confirmed) return true
        val x = event.x
        val y = event.y
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = x
                downY = y
                activeButton = 0
                if (cancelBarRect.contains(x, y)) {
                    activeButton = 1
                    return true
                }
                if (hasSelection && (confirmOkRect.contains(x, y) || confirmCancelRect.contains(x, y))) {
                    activeButton = if (confirmOkRect.contains(x, y)) 3 else 2
                    return true
                }
                if (hasSelection) {
                    val base = if (!visualRect.isEmpty) visualRect else rect
                    val edges = hitResizeEdges(x, y)
                    if (edges != 0) {
                        resizeEdges = edges
                        moveOrigin.set(base)
                        return true
                    }
                    if (base.contains(x, y)) {
                        draggingMove = true
                        moveOrigin.set(base)
                        return true
                    }
                    // 选区外：拖动框选模式重新框选，其他模式清空重点
                    if (mode == CropMode.DRAG) startDragDraw(x, y) else resetSelection()
                    return true
                }
                if (mode == CropMode.DRAG) startDragDraw(x, y)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (activeButton != 0) return true
                val dx = x - downX
                val dy = y - downY
                if (draggingMove) {
                    if (abs(dx) > touchSlop || abs(dy) > touchSlop) {
                        applyMove(dx, dy)
                        animateToTarget()
                    }
                    return true
                }
                if (resizeEdges != 0) {
                    if (abs(dx) > touchSlop || abs(dy) > touchSlop) {
                        applyResize(dx, dy)
                        animateToTarget()
                    }
                    return true
                }
                if (draggingDraw) {
                    rect.set(
                        min(drawOrigin.x, x), min(drawOrigin.y, y),
                        max(drawOrigin.x, x), max(drawOrigin.y, y),
                    )
                    clampRect()
                    visualRect.set(rect)
                    invalidate()
                }
                return true
            }
            MotionEvent.ACTION_UP -> {
                if (activeButton == 1) {
                    activeButton = 0
                    Haptics.tap(context)
                    onCancel()
                    return true
                }
                if (activeButton == 2) {
                    activeButton = 0
                    Haptics.tap(context)
                    showConfirm = false
                    invalidate()
                    return true
                }
                if (activeButton == 3) {
                    activeButton = 0
                    confirmSelection()
                    return true
                }
                val dx = x - downX
                val dy = y - downY
                if (draggingMove) {
                    draggingMove = false
                    if (abs(dx) <= touchSlop && abs(dy) <= touchSlop) {
                        handleSelectionTap(x, y)
                    } else {
                        normalizeSelection()
                    }
                    animateToTarget()
                    return true
                }
                if (resizeEdges != 0) {
                    val wasTap = abs(dx) <= touchSlop && abs(dy) <= touchSlop
                    resizeEdges = 0
                    if (wasTap) handleSelectionTap(x, y) else normalizeSelection()
                    animateToTarget()
                    return true
                }
                if (draggingDraw) {
                    draggingDraw = false
                    if (rect.width() >= minSize && rect.height() >= minSize) {
                        snapNewSelection()
                        hasSelection = true
                        normalizeSelection()
                        showConfirm = true
                        visualRect.set(rect)
                        Haptics.done(context)
                    } else {
                        Haptics.tap(context)
                        resetSelection()
                    }
                    invalidate()
                    return true
                }
                // 两点 / 三点：轻点取点
                if (!hasSelection && abs(dx) <= touchSlop && abs(dy) <= touchSlop) {
                    addTapPoint(x, y)
                }
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                draggingDraw = false
                draggingMove = false
                resizeEdges = 0
                activeButton = 0
                animateToTarget()
                return true
            }
        }
        return false
    }

    /** 命中四边/四角缩放热区；返回 0 表示没命中边框 */
    private fun hitResizeEdges(x: Float, y: Float): Int {
        if (!hasSelection) return 0
        val r = if (!visualRect.isEmpty) visualRect else rect
        val withinX = x >= r.left - handleGrab && x <= r.right + handleGrab
        val withinY = y >= r.top - handleGrab && y <= r.bottom + handleGrab
        if (!withinX || !withinY) return 0
        var edges = 0
        val egX = min(edgeGrab, r.width() / 3f)
        val egY = min(edgeGrab, r.height() / 3f)
        if (x <= r.left + egX) edges = edges or EDGE_LEFT
        else if (x >= r.right - egX) edges = edges or EDGE_RIGHT
        if (y <= r.top + egY) edges = edges or EDGE_TOP
        else if (y >= r.bottom - egY) edges = edges or EDGE_BOTTOM
        return edges
    }

    private fun applyResize(dx: Float, dy: Float) {
        val w = width.toFloat()
        val h = height.toFloat()
        var l = moveOrigin.left
        var t = moveOrigin.top
        var r = moveOrigin.right
        var b = moveOrigin.bottom
        if (resizeEdges and EDGE_LEFT != 0) l = (l + dx).coerceIn(0f, r - minSize)
        if (resizeEdges and EDGE_RIGHT != 0) r = (r + dx).coerceIn(l + minSize, w)
        if (resizeEdges and EDGE_TOP != 0) t = (t + dy).coerceIn(0f, b - minSize)
        if (resizeEdges and EDGE_BOTTOM != 0) b = (b + dy).coerceIn(t + minSize, h)
        val snapped = snapEdges(RectF(l, t, r, b), resizeEdges)
        rect.set(snapped)
        clampRect()
    }

    private fun applyMove(dx: Float, dy: Float) {
        val raw = RectF(moveOrigin)
        raw.offset(dx, dy)
        clampRect(raw)
        // 整体移动时：当前吸附的框在阈值内保持贴合，拖离阈值后立刻释放，
        // 接近另一个文字/气泡边界时再重新吸附，避免移动时被“黏住”拖不动。
        val current = snappedBox
        if (current != null) {
            if (abs(raw.left - current.left) <= snapThreshold && abs(raw.top - current.top) <= snapThreshold) {
                rect.set(current)
                snapActive = true
                clampRect()
                return
            }
            snappedBox = null
        }
        val target = snapBoxes.firstOrNull { b ->
            abs(raw.left - b.left) <= snapThreshold && abs(raw.top - b.top) <= snapThreshold &&
                abs(raw.right - b.right) <= snapThreshold && abs(raw.bottom - b.bottom) <= snapThreshold
        }
        if (target != null) {
            rect.set(target)
            snappedBox = RectF(target)
            snapActive = true
        } else {
            rect.set(raw)
            snapActive = false
        }
        clampRect()
    }

    /** 新选区完成后自动贴合：优先吸附到高度重合的文字/气泡整框，其次把边缘吸到最近文字边界 */
    private fun snapNewSelection() {
        val raw = RectF(rect)
        val best = snapBoxes
            .map { b ->
                val ix = max(0f, min(raw.right, b.right) - max(raw.left, b.left))
                val iy = max(0f, min(raw.bottom, b.bottom) - max(raw.top, b.top))
                val inter = ix * iy
                val boxArea = b.width() * b.height()
                val rawArea = raw.width() * raw.height()
                var s = if (boxArea > 0f && rawArea > 0f) {
                    (inter / boxArea) * 0.55f + (inter / rawArea) * 0.45f
                } else 0f
                val near = abs(raw.left - b.left) <= snapThreshold && abs(raw.top - b.top) <= snapThreshold &&
                    abs(raw.right - b.right) <= snapThreshold && abs(raw.bottom - b.bottom) <= snapThreshold
                if (near) s = max(s, 0.9f)
                b to s
            }
            .filter { (b, s) ->
                val ix = max(0f, min(raw.right, b.right) - max(raw.left, b.left))
                val iy = max(0f, min(raw.bottom, b.bottom) - max(raw.top, b.top))
                val inter = ix * iy
                val near = abs(raw.left - b.left) <= snapThreshold && abs(raw.top - b.top) <= snapThreshold &&
                    abs(raw.right - b.right) <= snapThreshold && abs(raw.bottom - b.bottom) <= snapThreshold
                // 评论/消息容器节点往往把昵称、正文、时间整块合并成一个巨大的框；
                // 整框磁吸只接受与用户原始选区尺寸接近的框，避免把选区扩到整条评论甚至整屏。
                val sizeOk = b.width() <= raw.width() * 2.0f + 28f * d &&
                    b.height() <= raw.height() * 1.8f + 30f * d
                sizeOk && (near || (s >= 0.75f && inter >= raw.width() * raw.height() * 0.35f))
            }
            .maxByOrNull { it.second }
            ?.first
        if (best != null) {
            rect.set(best)
            snappedBox = RectF(best)
            snapActive = true
            clampRect()
            return
        }
        val edges = snapEdges(raw, EDGE_LEFT or EDGE_RIGHT or EDGE_TOP or EDGE_BOTTOM)
        rect.set(edges)
        clampRect()
    }

    /** 把指定边缘吸附到阈值内最近的文字/气泡边界；返回吸附后的矩形并更新 snip 状态 */
    private fun snapEdges(raw: RectF, edges: Int): RectF {
        var l = raw.left
        var t = raw.top
        var r = raw.right
        var b = raw.bottom
        var changed = false
        if (edges and EDGE_LEFT != 0) {
            nearestEdge(raw.left, raw.top, raw.bottom, true)?.let { l = it; changed = true }
        }
        if (edges and EDGE_RIGHT != 0) {
            nearestEdge(raw.right, raw.top, raw.bottom, false)?.let { r = it; changed = true }
        }
        if (edges and EDGE_TOP != 0) {
            nearestEdge(raw.top, raw.left, raw.right, true, horizontal = true)?.let { t = it; changed = true }
        }
        if (edges and EDGE_BOTTOM != 0) {
            nearestEdge(raw.bottom, raw.left, raw.right, false, horizontal = true)?.let { b = it; changed = true }
        }
        val out = RectF(l, t, r, b)
        val exact = snapBoxes.firstOrNull { bx ->
            abs(bx.left - out.left) <= 1.5f && abs(bx.top - out.top) <= 1.5f &&
                abs(bx.right - out.right) <= 1.5f && abs(bx.bottom - out.bottom) <= 1.5f
        }
        if (exact != null) {
            snappedBox = RectF(exact)
            snapActive = true
        } else {
            snappedBox = null
            snapActive = changed
        }
        return out
    }

    /**
     * 在垂直于该边缘的方向上寻找重叠的文字框，返回阈值内最近的边。
     * horizontal=true 时寻找文字框的 top/bottom，否则寻找 left/right。
     */
    private fun nearestEdge(
        rawEdge: Float,
        spanStart: Float,
        spanEnd: Float,
        leading: Boolean,
        horizontal: Boolean = false,
    ): Float? {
        var best: Float? = null
        var bestDist = snapThreshold
        for (b in snapBoxes) {
            val overlap = if (horizontal) {
                min(b.right, spanEnd) - max(b.left, spanStart)
            } else {
                min(b.bottom, spanEnd) - max(b.top, spanStart)
            }
            if (overlap <= 0f) continue
            val edge = if (horizontal) {
                if (leading) b.top else b.bottom
            } else {
                if (leading) b.left else b.right
            }
            val dist = abs(edge - rawEdge)
            if (dist <= bestDist) {
                bestDist = dist
                best = edge
            }
        }
        return best
    }

    /** 异步收集到文字/气泡边界后更新磁吸目标 */
    fun updateSnapBoxes(boxes: List<RectF>) {
        snapBoxes.clear()
        val vw = (if (width > 0) width else resources.displayMetrics.widthPixels).toFloat()
        val vh = (if (height > 0) height else resources.displayMetrics.heightPixels).toFloat()
        // 无障碍节点给的是屏幕坐标；框选蒙层的窗口原点可能位于状态栏下方，
        // 必须换算成蒙层视图坐标，否则磁吸会贴到错位的文字上。
        val loc = IntArray(2)
        getLocationOnScreen(loc)
        val ox = loc[0].toFloat()
        val oy = loc[1].toFloat()
        boxes.forEach { b ->
            val local = RectF(b).apply { offset(-ox, -oy) }
            if (local.width() >= minSize && local.height() >= minSize * 0.5f &&
                local.width() <= vw * 0.97f && local.height() <= vh * 0.9f &&
                local.right > 0f && local.bottom > 0f && local.left < vw && local.top < vh
            ) {
                snapBoxes.add(local)
            }
        }
    }

    /** 视图本地坐标 → 屏幕坐标（裁剪截图时使用屏幕坐标） */
    private fun viewToScreen(r: RectF): RectF {
        val loc = IntArray(2)
        getLocationOnScreen(loc)
        return RectF(r).apply { offset(loc[0].toFloat(), loc[1].toFloat()) }
    }

    /**
     * 确认当前选区：
     * - 以屏幕上实际看到的 visualRect 为准（避免平滑动画未结束时裁到旧位置）；
     * - 在发事件前把视图坐标换算成屏幕坐标，保证截图裁剪与框选所见一致。
     */
    private fun confirmSelection() {
        if (confirmed) return
        val chosen = RectF(if (!visualRect.isEmpty) visualRect else rect)
        clampRect(chosen)
        // 确认前把被选区切断的文字/气泡补全，保证不会只截到半个词
        rect.set(chosen)
        normalizeSelection()
        chosen.set(rect)
        clampRect(chosen)
        if (chosen.width() < minSize || chosen.height() < minSize) {
            Haptics.error(context)
            resetSelection()
            invalidate()
            return
        }
        rect.set(chosen)
        visualRect.set(chosen)
        confirmed = true
        removeCallbacks(smoothRunnable)
        Haptics.done(context)
        onRegionSelected(viewToScreen(chosen))
    }

    /**
     * 把被选区切到一半的文字/气泡框完整包进来：
     * - 只在移动/缩放结束或确认时执行，不打断拖动，手动调整仍然自由；
     * - 只纳入与选区明显相交且尺寸不夸张的框，避免选区一下扩到整屏；
     * - 循环至稳定，最多 5 轮，防止相邻框连锁无限扩大。
     */
    private fun normalizeSelection() {
        if (rect.isEmpty) return
        val baseArea = rect.width() * rect.height()
        val gapX = 8f * d
        val gapY = 6f * d
        var rounds = 0
        while (rounds++ < 5) {
            var grown = false
            val current = RectF(rect)
            for (b in snapBoxes) {
                if (b.left >= current.left - 0.5f && b.top >= current.top - 0.5f &&
                    b.right <= current.right + 0.5f && b.bottom <= current.bottom + 0.5f
                ) continue
                val ix = max(0f, min(current.right, b.right) - max(current.left, b.left))
                val iy = max(0f, min(current.bottom, b.bottom) - max(current.top, b.top))
                if (ix < gapX || iy < gapY) continue
                val union = RectF(
                    min(current.left, b.left), min(current.top, b.top),
                    max(current.right, b.right), max(current.bottom, b.bottom),
                )
                // 选区最多扩大 3.5 倍面积；避免把整段长文或整屏都圈进来
                if (union.width() * union.height() > baseArea * 3.5f) continue
                if (b.width() > current.width() * 2.4f + 24f * d ||
                    b.height() > current.height() * 2.0f + 32f * d
                ) continue
                clampRect(union)
                if (union.left < current.left - 0.5f || union.top < current.top - 0.5f ||
                    union.right > current.right + 0.5f || union.bottom > current.bottom + 0.5f
                ) {
                    rect.set(union)
                    current.set(union)
                    grown = true
                }
            }
            if (!grown) break
        }
        clampRect()
    }

    /** 让 visualRect 平滑追向 rect */
    private fun animateToTarget() {
        if (visualRect.isEmpty && !rect.isEmpty) visualRect.set(rect)
        removeCallbacks(smoothRunnable)
        postOnAnimation(smoothRunnable)
        invalidate()
    }

    private fun startDragDraw(x: Float, y: Float) {
        resetSelection()
        drawOrigin.set(x, y)
        rect.set(x, y, x, y)
        visualRect.set(rect)
        draggingDraw = true
        invalidate()
    }

    private fun addTapPoint(x: Float, y: Float) {
        points.add(PointF(x, y))
        Haptics.tap(context)
        val need = if (mode == CropMode.THREE) 3 else 2
        if (points.size >= need) {
            val l = points.minOf { it.x }
            val t = points.minOf { it.y }
            val r = points.maxOf { it.x }
            val b = points.maxOf { it.y }
            rect.set(l, t, max(r, l + minSize), max(b, t + minSize))
            clampRect()
            snapNewSelection()
            hasSelection = true
            showConfirm = true
            points.clear()
            visualRect.set(rect)
            Haptics.done(context)
        }
        invalidate()
    }

    private fun handleSelectionTap(x: Float, y: Float) {
        val now = System.currentTimeMillis()
        if (now - lastTapTime <= 340L) {
            lastTapTime = 0L
            confirmSelection()
        } else {
            lastTapTime = now
        }
        invalidate()
    }

    private fun resetSelection() {
        removeCallbacks(smoothRunnable)
        hasSelection = false
        draggingDraw = false
        draggingMove = false
        resizeEdges = 0
        showConfirm = false
        points.clear()
        snappedBox = null
        snapActive = false
        rect.setEmpty()
        visualRect.setEmpty()
    }

    private fun clampRect() {
        clampRect(rect)
    }

    private fun clampRect(r: RectF) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        if (r.left < 0f) r.offset(-r.left, 0f)
        if (r.top < 0f) r.offset(0f, -r.top)
        if (r.right > w) r.offset(w - r.right, 0f)
        if (r.bottom > h) r.offset(0f, h - r.bottom)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()

        val hr = if (hasSelection) visualRect else rect
        if (hasSelection && !hr.isEmpty) {
            canvas.drawRect(0f, 0f, w, hr.top, maskPaint)
            canvas.drawRect(0f, hr.bottom, w, h, maskPaint)
            canvas.drawRect(0f, hr.top, hr.left, hr.bottom, maskPaint)
            canvas.drawRect(hr.right, hr.top, w, hr.bottom, maskPaint)
        } else {
            canvas.drawRect(0f, 0f, w, h, maskPaint)
        }

        // 顶部提示条：标题在左，确认 / 取消集成在右上角（取消全程可点，动画中也不拦截）
        val barH = 52f * d
        canvas.drawRoundRect(RectF(12f * d, 12f * d, w - 12f * d, 12f * d + barH), 16f * d, 16f * d, barPaint)
        cancelBarRect.set(w - 86f * d, 18f * d, w - 20f * d, 56f * d)
        canvas.drawRoundRect(cancelBarRect, 19f * d, 19f * d, cancelBtnPaint)
        canvas.drawText(bi("取消", "Cancel"), cancelBarRect.centerX(), cancelBarRect.centerY() + 4.5f * d, labelPaint)
        if (hasSelection) {
            confirmOkRect.set(w - 156f * d, 18f * d, w - 94f * d, 56f * d)
            confirmCancelRect.setEmpty()
            canvas.drawRoundRect(confirmOkRect, 19f * d, 19f * d, confirmBtnPaint)
            canvas.drawText(bi("确定", "OK"), confirmOkRect.centerX(), confirmOkRect.centerY() + 4.5f * d, labelPaint)
        } else {
            confirmOkRect.setEmpty()
            confirmCancelRect.setEmpty()
        }
        canvas.drawText(mode.label, 28f * d, 36f * d, titlePaint)
        canvas.drawText(
            if (hasSelection) bi("拖动移动 · 边角缩放", "Drag to move · Resize at edges") else bi("截取要查词或解题的区域", "Select an area to look up or solve"),
            28f * d, 54f * d, subBarPaint,
        )

        if (hasSelection && !hr.isEmpty) {
            selectionPaint.alpha = if (draggingMove || resizeEdges != 0) 255 else 230
            selectionPaint.color = if (snapActive) Color.argb(255, 96, 232, 184) else Color.WHITE
            canvas.drawRoundRect(hr, 10f * d, 10f * d, selectionPaint)
            val arm = 22f * d
            val l = hr.left
            val t = hr.top
            val r = hr.right
            val b = hr.bottom
            drawCorners(canvas, l, t, r, b, arm)
            drawResizeHandles(canvas, l, t, r, b)

            val dw = rect.width() / d
            val dh = rect.height() / d
            val label = "${dw.toInt()} × ${dh.toInt()}" + if (snapActive) bi(" · 磁吸", " · Snap") else ""
            val tw = labelPaint.measureText(label)
            val pillW = tw + 20f * d
            val pillH = 24f * d
            val pillLeft = hr.left.coerceIn(8f * d, (w - pillW - 8f * d).coerceAtLeast(8f * d))
            var pillTop = hr.top - pillH - 8f * d
            if (pillTop < 70f * d) pillTop = hr.top + 8f * d
            sizeRect.set(pillLeft, pillTop, pillLeft + pillW, pillTop + pillH)
            canvas.drawRoundRect(sizeRect, pillH / 2f, pillH / 2f, pillPaint)
            canvas.drawText(label, sizeRect.centerX(), sizeRect.centerY() + 4.2f * d, labelPaint)

            // 确认 / 取消已集成到右上角，避免遮挡选区
        } else {
            // 空态引导 + 已取点标记
            if (points.isNotEmpty()) {
                points.forEachIndexed { idx, p ->
                    canvas.drawCircle(p.x, p.y, 12f * d, pointPaint)
                    canvas.drawCircle(p.x, p.y, 12f * d, pointRingPaint)
                    canvas.drawText("${idx + 1}", p.x, p.y + 4.5f * d, labelPaint)
                }
            }
            val cy = h * 0.48f
            hintPaint.color = Color.argb(240, 255, 255, 255)
            canvas.drawText(bi("${mode.label} · 截取要查词或解题的区域", "Select a word or problem"), w / 2f, cy, hintPaint)
            subHintPaint.color = Color.argb(180, 255, 255, 255)
            val sub = when (mode) {
                CropMode.DRAG -> bi("按住拖动生成选区，松手后可移动或拖边角缩放", "Drag to select, then move or resize")
                CropMode.TWO -> if (points.isEmpty()) bi("点击第 1 个角点", "Tap the first corner") else bi("再点击对角点 2 即可生成选区", "Tap the opposite corner")
                CropMode.THREE -> bi("已取 ${points.size}/3 个点", "${points.size}/3 points selected") + if (points.size == 2) bi("，再点 1 个点", " · Tap once more") else ""
            }
            canvas.drawText(sub, w / 2f, cy + 28f * d, subHintPaint)
        }
    }

    private fun drawCorners(canvas: Canvas, l: Float, t: Float, r: Float, b: Float, arm: Float) {
        canvas.drawLine(l, t, l + arm, t, cornerPaint)
        canvas.drawLine(l, t, l, t + arm, cornerPaint)
        canvas.drawLine(r, t, r - arm, t, cornerPaint)
        canvas.drawLine(r, t, r, t + arm, cornerPaint)
        canvas.drawLine(l, b, l + arm, b, cornerPaint)
        canvas.drawLine(l, b, l, b - arm, cornerPaint)
        canvas.drawLine(r, b, r - arm, b, cornerPaint)
        canvas.drawLine(r, b, r, b - arm, cornerPaint)
    }

    private fun drawResizeHandles(canvas: Canvas, l: Float, t: Float, r: Float, b: Float) {
        val cx = (l + r) / 2f
        val cy = (t + b) / 2f
        val cornerRadius = 5.2f * d
        val edgeRadius = 4.2f * d
        // 四角
        for (p in listOf(PointF(l, t), PointF(r, t), PointF(l, b), PointF(r, b))) {
            canvas.drawCircle(p.x, p.y, cornerRadius, handleFillPaint)
            canvas.drawCircle(p.x, p.y, cornerRadius, handleStrokePaint)
        }
        // 四边中点
        for (p in listOf(PointF(cx, t), PointF(cx, b), PointF(l, cy), PointF(r, cy))) {
            canvas.drawCircle(p.x, p.y, edgeRadius, handleFillPaint)
            canvas.drawCircle(p.x, p.y, edgeRadius, handleStrokePaint)
        }
    }

    private companion object {
        const val EDGE_LEFT = 1
        const val EDGE_RIGHT = 2
        const val EDGE_TOP = 4
        const val EDGE_BOTTOM = 8
    }
}
