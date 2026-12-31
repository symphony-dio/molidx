package com.molidx.overlay

import com.molidx.ui.bi
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.animation.OvershootInterpolator
import com.molidx.R
import com.molidx.data.ThemeDefaults
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.min
import kotlin.math.sin

/**
 * 茉莉花「琉璃玉瓣」自绘浮窗：五片半透玉瓣 + 金珠 + 玻璃光环。
 * - 呼吸光环：常驻缓慢脉动，营造「活着」的桌宠感
 * - 绽放特效：双击进入截图 / 变身时花瓣张合 + 光环扩散
 * - 触感回弹：按下缩小、松开回弹
 * - ghostMode = true 时花瓣填充 alpha=0、仅留 1.3px 细描边，金珠降至 0.15，
 *   命中区域与触摸监听不变，仍可单击/双击/长按。
 * - petMode = true 时在同一位置直接绘制小茉莉（取代茉莉花），透明底 PNG 不显示任何方框背景，
 *   表情差分随待机动作切换，并保留呼吸、轻摆、害羞红晕、音符/zzz 等原桌宠动作。
 *
 * 性能：Path / Shader / 颜色全部在尺寸或主题变化时预建，onDraw 内零分配，
 * 避免每帧创建 6 个 Shader 与 5 个 Path 造成 GC 抖动和浮窗动画卡顿。
 */
class JasmineView(context: Context) : View(context) {
    var ghostMode: Boolean = false
        set(value) {
            field = value
            invalidate()
        }
    private var dew: DewSkin? = null
    private var modelName = ""
    private var renderer: PetRenderer? = null
    private var tracks: DewTracks? = null
    private var loading: Job? = null
    private val loads = SkinLoad()
    internal var onPreviewFailure: (() -> Unit)? = null
    private val main = Handler(Looper.getMainLooper())
    private val releaseDetached = Runnable { if (!isAttachedToWindow) releaseModel() }
    private val controls = PetParameters()
    private val modelRig = PetRig()
    var dynamicSkin = false
        private set
    internal val isJasmine: Boolean get() = dynamicSkin && modelName == BuiltinModel.JASMINE.key
    private var previewPending = false
    private var previewUntil = 0L

    /** Call from a preview button, not on every recomposition. Start on the first loaded frame. */
    fun previewMotion(motion: PetMotion) {
        if (!petMode || !isJasmine) return
        petMotion = motion
        previewPending = true
    }

    fun selectSkin(dynamic: Boolean, model: String) {
        if (dynamicSkin == dynamic && modelName == model) return
        if (isJasmine) petMotion = PetMotion.IDLE
        releaseModel()
        tracks = null
        modelRig.say("", 0)
        dynamicSkin = dynamic
        modelName = model
        petBitmaps = null
        dew = null
        if (petMode) ensureSkin()
        invalidate()
    }

    private fun releaseModel() {
        loads.invalidate()
        main.removeCallbacks(releaseDetached)
        loading?.cancel()
        loading = null
        renderer?.close()
        renderer = null
    }

    fun reply(snapshot: String) {
        if (!petMode || !dynamicSkin) return
        val rig = if (modelName.isNotEmpty()) modelRig else dew?.rig ?: return
        rig.reply(snapshot, SystemClock.uptimeMillis())
        invalidate()
    }

    fun say(text: String, withVoice: Boolean = false) {
        if (modelName.isNotEmpty()) modelRig.say(text, SystemClock.uptimeMillis(), withVoice)
        dew?.rig?.say(text, SystemClock.uptimeMillis(), withVoice)
        invalidate()
    }

    private fun ensureSkin() {
        if (!dynamicSkin) return ensurePetBitmaps()
        if (modelName.isEmpty()) {
            if (dew == null) dew = DewSkin(resources)
            return
        }
        if (!isAttachedToWindow || loading != null || renderer != null) return
        val selected = modelName
        val ticket = loads.ticket()
        val builtin = BuiltinModel.fromKey(selected)
        val previewOnly = onPreviewFailure != null
        loading = CoroutineScope(Dispatchers.Main).launch {
            var pending: PetRenderer? = null
            var animation = tracks
            try {
                withContext(Dispatchers.IO) {
                    SkinLoad.serialized {
                        if (builtin != null && animation == null) {
                            animation = try {
                                resources.assets.open(builtin.tracks).bufferedReader().use { DewTracks(it.readText()) }
                            } catch (e: Exception) {
                                android.util.Log.w("JasmineView", "Using procedural motion for $selected", e)
                                null
                            }
                        }
                        pending = try {
                            CubismBackend.load(context.applicationContext, selected)
                        } catch (e: Exception) {
                            android.util.Log.w("JasmineView", "Core model unavailable", e)
                            null
                        } catch (e: LinkageError) {
                            android.util.Log.w("JasmineView", "Core ABI unavailable", e)
                            null
                        }
                        if (pending == null) {
                            // Never substitute a different character for an external preview.
                            check(!previewOnly || builtin != null)
                            pending = MeshPet(resources.assets, builtin ?: BuiltinModel.DEW)
                        }
                    }
                }
                if (!loads.accepts(ticket)) return@launch
                renderer = pending
                tracks = animation
                pending = null
                if (CubismBackend.available && renderer is MeshPet) {
                    val name = if (builtin == BuiltinModel.JASMINE) bi("小茉莉", "Jasmine") else bi("露铃", "Dew")
                    android.widget.Toast.makeText(context, bi("模型无法载入，已回退到${name}网格", "Model unavailable. Using the $name mesh."), android.widget.Toast.LENGTH_SHORT).show()
                }
                invalidate()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.w("JasmineView", "Unable to load $selected", e)
                if (!loads.accepts(ticket)) return@launch
                onPreviewFailure?.let { it(); return@launch }
                ensurePetBitmaps()
                android.widget.Toast.makeText(context, bi("模型加载失败，暂时显示初代小茉莉", "Model unavailable. Showing classic Jasmine."), android.widget.Toast.LENGTH_SHORT).show()
                invalidate()
            } finally {
                pending?.close()
            }
        }
    }

    var petMode: Boolean = false
        set(value) {
            field = value
            if (value) ensureSkin() else {
                petMotion = PetMotion.IDLE
                releaseModel()
                tracks = null
                dew = null
                modelRig.say("", 0)
            }
            invalidate()
        }
    var petMotion: PetMotion = PetMotion.IDLE
        set(value) {
            previewPending = false
            previewUntil = 0L
            field = value
            invalidate()
        }
    var themeColor: Int = ThemeDefaults.JASMINE_GREEN
        set(value) {
            field = value
            outlinePaint.color = blend(0x8FD2B7, value, 0.55f)
            ripplePaint.color = outlinePaint.color
            rebuildGeometry()
            invalidate()
        }

    var onGesture: (Gesture) -> Unit = { _ -> }
    var onDrag: (dx: Int, dy: Int) -> Unit = { _, _ -> }
    var onDragEnd: () -> Unit = {}
    internal var onFastDragEnd: () -> Unit = {}
    private val dragRelease = DragRelease()
    private var fastRelease = false

    private val controller = GestureController(
        context,
        onGesture = { gesture ->
            if (gesture == Gesture.SINGLE_TAP && petMode && petMotion == PetMotion.IDLE) {
                tracks?.wink(SystemClock.uptimeMillis())
            }
            onGesture(gesture)
        },
        onDrag = { dx, dy ->
            dew?.rig?.drag(dx / density, dy / density)
            if (petMode && modelName.isNotEmpty()) modelRig.drag(dx / density, dy / density)
            onDrag(dx, dy)
        },
        onDragEnd = {
            if (fastRelease) onFastDragEnd()
            onDragEnd()
        },
    )

    private val density = resources.displayMetrics.density
    private val petalPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val outlinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.3f * density
        color = blend(0x8FD2B7, themeColor, 0.55f)
    }
    private val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val goldPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val highlightPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.argb(110, 255, 255, 255)
    }
    private val ripplePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.6f * density
        color = outlinePaint.color
    }
    private val ghostGlassPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.argb(150, 255, 255, 255)
    }

    // 小茉莉绘制资源（透明底 PNG，首次进入 petMode / 重新 attach 时加载）
    private val petPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val petEffectPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.DEFAULT_BOLD
        textAlign = Paint.Align.CENTER
    }
    private val petBlushPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val petDst = RectF()
    private var petBitmaps: Map<PetMotion, Bitmap>? = null

    // 预建几何与 Shader（onDraw 中仅做矩阵变换与 draw 调用）
    private var baseR = 0f
    private var petalPath: Path = Path()
    private val petalLenFactor = 0.9f
    private val petalHalfWFactor = 0.44f
    private var petalShader: LinearGradient? = null
    private var haloShader: RadialGradient? = null
    private var goldShader: RadialGradient? = null

    private val lightPetal = Color.parseColor("#E6FAF1")
    private val deepPetal = Color.parseColor("#C3ECDD")

    // 动画驱动量
    private var breathPhase = 0f      // 0..1 呼吸
    private var pressScale = 1f       // 触感回弹
    private var bloom = 0f            // 0..1 绽放（进入截图/变身）
    private var spin = 0f             // 花瓣微旋角度
    private var breathAnimator: ValueAnimator? = null
    private var pressAnimator: ValueAnimator? = null
    private var bloomAnimator: ValueAnimator? = null

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        main.removeCallbacks(releaseDetached)
        // raiseJasmine() 会把浮窗置于其他面板之上，重新 attach 后会回收位图，需要按当前形态重建
        if (petMode) ensureSkin()
        if (visibility == VISIBLE) startBreath()
    }

    override fun onDetachedFromWindow() {
        // Raising the overlay removes and immediately re-adds this very same view.
        // Keep its atlas, current pose and pending load across that window reorder.
        if (petMode && dynamicSkin) main.postDelayed(releaseDetached, 350L) else releaseModel()
        controller.cancelPending()
        stopBreath()
        pressAnimator?.cancel()
        pressScale = 1f
        bloomAnimator?.cancel()
        petBitmaps?.values?.forEach { if (!it.isRecycled) it.recycle() }
        petBitmaps = null
        super.onDetachedFromWindow()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        // 不可见时停止呼吸动画，避免空转耗电/掉帧
        if (visibility == VISIBLE) {
            if (isAttachedToWindow) startBreath()
        } else {
            stopBreath()
        }
    }

    private fun startBreath() {
        if (breathAnimator != null) return
        breathAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 2600L
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.RESTART
            interpolator = android.view.animation.LinearInterpolator()
            addUpdateListener {
                breathPhase = it.animatedValue as Float
                spin = breathPhase * 6f - 3f
                invalidate()
            }
            start()
        }
    }

    private fun stopBreath() {
        breathAnimator?.cancel()
        breathAnimator = null
    }

    /** 按下/抬起的触感回弹 */
    fun setPressedVisual(pressed: Boolean) {
        pressAnimator?.cancel()
        pressAnimator = ValueAnimator.ofFloat(pressScale, if (pressed) 0.88f else 1f).apply {
            duration = if (pressed) 90L else 220L
            if (!pressed) interpolator = OvershootInterpolator(2.2f)
            addUpdateListener { pressScale = it.animatedValue as Float; invalidate() }
            start()
        }
    }

    /** 绽放特效：双击进入截图 / 单点变身时播放一次花瓣张合 + 光环扩散 */
    fun playBloom() {
        bloomAnimator?.cancel()
        bloomAnimator = ValueAnimator.ofFloat(0f, 1f, 0f).apply {
            duration = 460L
            interpolator = android.view.animation.DecelerateInterpolator()
            addUpdateListener { bloom = it.animatedValue as Float; invalidate() }
            start()
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        fastRelease = false
        if (petMode && isJasmine) {
            val x = event.rawX / density
            val y = event.rawY / density
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> dragRelease.start(x, y, event.eventTime)
                MotionEvent.ACTION_MOVE -> dragRelease.move(x, y, event.eventTime)
                MotionEvent.ACTION_UP -> fastRelease = dragRelease.move(x, y, event.eventTime)
            }
        }
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (petMode && width > 0 && height > 0) {
                    controls.look(event.x * 2f / width - 1f, 1f - event.y * 2f / height, SystemClock.uptimeMillis())
                }
                setPressedVisual(true)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> setPressedVisual(false)
        }
        return controller.onTouch(event)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        rebuildGeometry()
    }

    /** 仅在尺寸/主题变化时重建，不在 onDraw 中调用 */
    private fun rebuildGeometry() {
        val r = min(width, height) / 2f
        if (r <= 0f) return
        baseR = r
        val petalLen = r * petalLenFactor
        val halfW = r * petalHalfWFactor
        // 花瓣路径以 (0,0) 为底、向上生长；绘制时 canvas 已平移到中心并按角度旋转
        petalPath = Path().apply {
            reset()
            moveTo(0f, 0f)
            cubicTo(-halfW * 1.1f, -petalLen * 0.28f, -halfW, -petalLen * 0.92f, 0f, -petalLen)
            cubicTo(halfW, -petalLen * 0.92f, halfW * 1.1f, -petalLen * 0.28f, 0f, 0f)
            close()
        }
        petalShader = LinearGradient(
            0f, -petalLen, 0f, 0f,
            intArrayOf(Color.WHITE, lightPetal, deepPetal),
            floatArrayOf(0f, 0.6f, 1f),
            Shader.TileMode.CLAMP,
        )
        val haloRgb = blend(0xBFF0DC, themeColor, 0.35f)
        val hr = Color.red(haloRgb); val hg = Color.green(haloRgb); val hb = Color.blue(haloRgb)
        haloShader = RadialGradient(
            0f, 0f, r * 1.13f,
            intArrayOf(
                Color.argb(255, hr, hg, hb),
                Color.argb(128, hr, hg, hb),
                Color.TRANSPARENT,
            ),
            floatArrayOf(0f, 0.55f, 1f),
            Shader.TileMode.CLAMP,
        )
        goldShader = RadialGradient(
            -r * 0.03f, -r * 0.03f, r * 0.16f,
            intArrayOf(
                Color.rgb(255, 249, 216),
                Color.rgb(248, 216, 108),
                Color.rgb(207, 154, 32),
            ),
            floatArrayOf(0f, 0.55f, 1f),
            Shader.TileMode.CLAMP,
        )
        haloPaint.shader = haloShader
        goldPaint.shader = goldShader
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (width == 0 || height == 0) return
        if (petMode) {
            drawPet(canvas)
            // A disabled system animator must not freeze the model on its first syllable.
            if (dynamicSkin && isShown && !ValueAnimator.areAnimatorsEnabled()) postInvalidateOnAnimation()
            return
        }
        if (baseR <= 0f) rebuildGeometry()
        if (baseR <= 0f) return

        val pulse = 1f + 0.045f * sin(breathPhase * 2f * Math.PI.toFloat())
        val rScale = pressScale * (1f - 0.06f * bloom)
        val outlineAlpha = if (ghostMode) 255 else 200
        outlinePaint.alpha = outlineAlpha

        canvas.save()
        canvas.translate(width / 2f, height / 2f)
        // 以 baseR 为基准统一缩放：呼吸、按压、绽放都不再触发 Shader/Path 重建
        canvas.scale(pulse * rScale, pulse * rScale)

        // 玻璃光环：呼吸 + 绽放扩散（固定 shader，仅改 alpha 与半径）
        if (ghostMode) {
            canvas.drawCircle(0f, 0f, baseR * 0.94f, ghostGlassPaint)
        } else {
            val haloR = baseR * (0.95f + 0.18f * bloom)
            val haloBoost = 0.12f * sin(breathPhase * 2f * Math.PI.toFloat()) + 0.12f * bloom
            haloPaint.alpha = (150 + haloBoost * 120).toInt().coerceIn(0, 255)
            canvas.drawCircle(0f, 0f, haloR, haloPaint)
        }

        // 绽放波纹环
        if (bloom > 0.02f && !ghostMode) {
            ripplePaint.alpha = (bloom * 130).toInt()
            canvas.drawCircle(0f, 0f, baseR * (0.9f + (1f - bloom) * 0.9f), ripplePaint)
        }

        // 五片玉瓣，每片旋转 72°，带轻微呼吸旋与绽放张合
        val bloomK = 0.82f + 0.16f * bloom
        for (i in 0 until 5) {
            canvas.save()
            canvas.rotate(i * 72f + spin)
            canvas.scale(bloomK, bloomK)
            if (ghostMode) {
                petalPaint.alpha = 0
                petalPaint.shader = null
            } else {
                petalPaint.alpha = 235
                petalPaint.shader = petalShader
            }
            canvas.drawPath(petalPath, petalPaint)
            canvas.drawPath(petalPath, outlinePaint)
            if (!ghostMode) {
                canvas.drawCircle(0f, -baseR * petalLenFactor * 0.52f, baseR * petalHalfWFactor * 0.16f, highlightPaint)
            }
            canvas.restore()
        }

        // 金珠：呼吸微光；ghost 态降至 0.15
        goldPaint.alpha = if (ghostMode) 200 else 255
        canvas.drawCircle(0f, 0f, baseR * 0.16f, goldPaint)
        canvas.restore()
    }

    // ==================== 小茉莉形态（取代茉莉花） ====================

    private fun ensurePetBitmaps() {
        if (petBitmaps != null) return
        petBitmaps = mapOf(
            PetMotion.IDLE to loadPetBitmap(R.drawable.ic_jasmine_mascot),
            PetMotion.YAWN to loadPetBitmap(R.drawable.ic_pet_yawn),
            PetMotion.RUB_EYES to loadPetBitmap(R.drawable.ic_pet_rub_eyes),
            PetMotion.HUMMING to loadPetBitmap(R.drawable.ic_pet_humming),
            PetMotion.SHY to loadPetBitmap(R.drawable.ic_pet_shy),
        ).mapValues { it.value ?: Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888) }
    }

    /** 素材本身就是透明底 PNG，仅缩放到 384px，浮窗背景完全透明 */
    private fun loadPetBitmap(resId: Int): Bitmap? {
        val src = BitmapFactory.decodeResource(resources, resId) ?: return null
        val out = Bitmap.createScaledBitmap(src, 384, 384, true)
        if (out !== src) src.recycle()
        return out
    }

    private fun drawPet(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val phase = breathPhase * 2f * Math.PI.toFloat()
        val side = min(w, h) * 0.98f
        val skin = dew
        val model = renderer
        if (model != null) {
            val now = SystemClock.uptimeMillis()
            val restart = previewPending
            if (restart) {
                previewPending = false
                previewUntil = now + petMotion.holdMs
            } else if (previewUntil > 0 && now >= previewUntil) {
                petMotion = PetMotion.IDLE
            }
            modelRig.update(now, petMotion)
            controls.update(modelRig, petMotion, now)
            tracks?.apply(now, controls, controls.idleWeight, petMotion, modelRig.speaking, restart)
            model.draw(canvas, width, height, pressScale, controls)
            if (modelRig.speaking) return
        } else if (skin != null) {
            skin.draw(canvas, width, height, pressScale, petMotion, SystemClock.uptimeMillis())
            if (skin.rig.speaking) return
        } else {
            drawClassic(canvas, w, h, side, phase)
        }
        drawEffects(canvas, w, h, side, phase)
    }

    private fun drawClassic(canvas: Canvas, w: Float, h: Float, side: Float, phase: Float) {
        val map = petBitmaps ?: return
        val bmp = map[petMotion] ?: map[PetMotion.IDLE] ?: return
        val baseScale = 1f + (if (petMotion == PetMotion.IDLE) 0.035f else petMotion.breath * 0.6f) * sin(phase)
        val scale = pressScale * baseScale
        val sway = petMotion.sway * sin(phase)

        canvas.save()
        canvas.translate(w / 2f, h / 2f)
        canvas.rotate(sway)
        canvas.scale(scale, scale)
        petDst.set(-side / 2f, -side / 2f, side / 2f, side / 2f)
        canvas.drawBitmap(bmp, null, petDst, petPaint)
        canvas.restore()

        // 动作特效：保持原桌宠的动作语言（哈欠 zzz / 哼歌音符 / 害羞红晕）
        if (petMotion.blush) {
            petBlushPaint.color = Color.argb(86, 255, 120, 150)
            canvas.drawCircle(w * 0.37f, h * 0.56f, side * 0.055f, petBlushPaint)
            canvas.drawCircle(w * 0.63f, h * 0.56f, side * 0.055f, petBlushPaint)
        }
    }

    private fun drawEffects(canvas: Canvas, w: Float, h: Float, side: Float, phase: Float) {
        when {
            petMotion.sleepy -> {
                val drift = (phase * 0.5f) % 1f
                drawPetEffect(canvas, "z", w * 0.76f, h * 0.30f - drift * side * 0.16f, side * 0.13f, 0.9f - drift * 0.5f, 0x7FA6CF)
                drawPetEffect(canvas, "z", w * 0.83f, h * 0.20f - ((drift + 0.5f) % 1f) * side * 0.14f, side * 0.10f, 0.7f - drift * 0.3f, 0x7FA6CF)
            }
            petMotion.notes -> {
                val drift = (phase * 0.5f) % 1f
                drawPetEffect(canvas, "♪", w * 0.80f, h * 0.34f - drift * side * 0.18f, side * 0.14f, 0.95f - drift * 0.4f, 0x2F8F6A)
                drawPetEffect(canvas, "♪", w * 0.16f, h * 0.48f + sin(phase) * side * 0.03f, side * 0.11f, 0.75f, 0x4FB58E)
            }
        }
    }

    private fun drawPetEffect(
        canvas: Canvas,
        text: String,
        x: Float,
        y: Float,
        size: Float,
        alpha: Float,
        rgb: Int,
    ) {
        petEffectPaint.textSize = size
        petEffectPaint.color = rgb
        petEffectPaint.alpha = (alpha.coerceIn(0f, 1f) * 255).toInt()
        canvas.drawText(text, x, y, petEffectPaint)
    }

    private fun blend(a: Int, b: Int, ratio: Float): Int {
        val t = ratio.coerceIn(0f, 1f)
        return Color.rgb(
            (Color.red(a) * (1 - t) + Color.red(b) * t).toInt(),
            (Color.green(a) * (1 - t) + Color.green(b) * t).toInt(),
            (Color.blue(a) * (1 - t) + Color.blue(b) * t).toInt(),
        )
    }

    fun cancelPendingGestures() = controller.cancelPending()
}
