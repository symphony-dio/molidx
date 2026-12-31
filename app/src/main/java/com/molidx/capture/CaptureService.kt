package com.molidx.capture

import com.molidx.ui.bi
import android.annotation.SuppressLint
import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.graphics.RectF
import android.os.Build
import android.os.IBinder
import android.view.Gravity
import android.view.WindowManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.molidx.AppBus
import com.molidx.MainActivity
import com.molidx.MainApp
import com.molidx.R
import com.molidx.a11y.MolidxAccessibilityService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield

/** Activity 与截屏服务之间的授权结果交接通道 */
object CaptureAuthorization {
    var pending: Triple<Int, Intent, Boolean>? = null
    private val _ready = MutableStateFlow(false)

    /** 当前是否已持有可用的 MediaProjection 授权（Android 10 及以下的回退路径会常驻复用） */
    var ready: Boolean
        get() = _ready.value
        set(value) { _ready.value = value }
    val readyFlow: StateFlow<Boolean> = _ready

    fun submit(resultCode: Int, data: Intent, autoStart: Boolean = false) {
        pending = Triple(resultCode, data, autoStart)
    }

    fun consume(): Triple<Int, Intent, Boolean>? = pending.also { pending = null }
}

/**
 * 截屏框选前台服务：
 * - Android 11+ 优先使用无障碍服务的 takeScreenshot：不需要 MediaProjection 授权，不会
 *   每次弹系统录屏确认，也不会跳回主界面，截完立即停止服务；
 * - Android 10 及以下回退 MediaProjection（前台类型 mediaProjection，授权结果复用）。
 */
class CaptureService : Service() {
    private val job = SupervisorJob()
    private val scope = CoroutineScope(Dispatchers.Main + job)
    private lateinit var wm: WindowManager
    private lateinit var bus: AppBus
    private val captureManager by lazy { CaptureManager(this) }
    private var cropOverlay: CropOverlay? = null
    private var fgType = -1

    override fun onCreate() {
        super.onCreate()
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        bus = MainApp.container(this).bus
        val hasPending = CaptureAuthorization.pending != null
        ensureForeground(if (hasPending) projectionType() else specialType())
        consumePendingAuthorization()
        observeEvents()
    }

    private fun ensureForeground(type: Int) {
        if (fgType == type) return
        ServiceCompat.startForeground(this, NOTIFICATION_ID, buildNotification(), type)
        fgType = type
    }

    private fun projectionType(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
        } else 0

    private fun specialType(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        } else 0

    private fun consumePendingAuthorization() {
        val pending = CaptureAuthorization.consume()
        if (pending != null) {
            val (code, data, autoStart) = pending
            ensureForeground(projectionType())
            val projection = captureManager.attach(code, data)
            if (projection != null) {
                CaptureAuthorization.ready = true
                if (autoStart) {
                    // 用户是在双击茉莉花后授权的：直接进入框选，不用再双击一次
                    beginCrop()
                } else {
                    bus.emit(AppBus.Event.Toast(bi("截屏权限已就绪，双击茉莉花开始框选", "Ready. Double-tap Jasmine to select an area.")))
                }
            } else {
                CaptureAuthorization.ready = false
                bus.emit(AppBus.Event.Toast(bi("截屏授权失败，请重试", "Could not authorize capture. Try again.")))
                com.molidx.overlay.JasmineOverlayService.resetCaptureState()
                stopSelf()
            }
            return
        }
        // 没有授权结果时：已有投影授权或无障碍截图能力就继续服务，否则停止
        if (!captureManager.hasAuthorization() && !MolidxAccessibilityService.canTakeScreenshot()) {
            CaptureAuthorization.ready = false
            stopSelf()
        }
    }

    private fun observeEvents() {
        scope.launch {
            bus.events.collect { event ->
                when (event) {
                    is AppBus.Event.CaptureAuthorized -> consumePendingAuthorization()
                    is AppBus.Event.StartCapture -> beginCrop()
                    else -> Unit
                }
            }
        }
    }

    @SuppressLint("InflateParams")
    private fun beginCrop() {
        if (cropOverlay != null) return
        if (!captureManager.hasAuthorization() && !MolidxAccessibilityService.canTakeScreenshot()) {
            // 透明授权 Activity 直弹系统授权框，不把主界面带到前台
            CapturePermissionActivity.launch(this)
            finishCrop()
            bus.emit(AppBus.Event.CaptureCancelled)
            stopSelf()
            return
        }
        val mode = CropMode.fromId(MainApp.container(this).settings.current().cropMode)
        val overlay = CropOverlay(
            this,
            mode = mode,
            onRegionSelected = { rect -> scope.launch { processRegion(rect) } },
            onCancel = {
                finishCrop()
                bus.emit(AppBus.Event.CaptureCancelled)
            },
        )
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            else WindowManager.LayoutParams.TYPE_PHONE,
            WindowManager.LayoutParams.FLAG_FULLSCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply { gravity = Gravity.TOP or Gravity.START }
        cropOverlay = overlay
        wm.addView(overlay, params)
        // 屏幕文字边界必须无障碍服务在主线程读取；放到下一帧，不阻塞框选蒙层出现
        scope.launch {
            yield()
            val boxes = runCatching { MolidxAccessibilityService.currentTextBounds() }
                .getOrDefault(emptyList())
            cropOverlay?.updateSnapBoxes(boxes)
        }
    }

    private suspend fun processRegion(rect: RectF) {
        finishCrop()
        // 等遮罩从屏幕合成中消失，避免把选框/提示画进截屏结果
        delay(120)
        try {
            val bitmap = withContext(Dispatchers.IO) { captureRegionBitmap(rect) }
            if (bitmap == null) {
                bus.emit(AppBus.Event.Toast(bi("截屏失败，请重试", "Capture failed. Try again.")))
                bus.emit(AppBus.Event.CaptureCancelled)
                return
            }
            // OCR 不再阻塞截图关键路径：浮窗先弹出，查词/解题需要文字时再按需识别
            com.molidx.overlay.JasmineOverlayService.pendingBitmap = bitmap
            com.molidx.overlay.JasmineOverlayService.pendingOcr = null
            bus.emit(AppBus.Event.RegionCaptured(bitmap, null))
        } catch (e: Exception) {
            bus.emit(AppBus.Event.Toast(bi("截屏处理失败：${e.message ?: "请重试"}", "Could not process the capture. Please try again.")))
            bus.emit(AppBus.Event.CaptureCancelled)
        } finally {
            if (!captureManager.hasAuthorization()) {
                CaptureAuthorization.ready = false
                stopSelf()
            }
        }
    }

    private suspend fun captureRegionBitmap(rect: RectF): Bitmap? {
        if (!captureManager.hasAuthorization()) {
            // Android 11+ 无障碍截图：全屏图按框选区域裁剪
            val full = MolidxAccessibilityService.captureScreenBitmap() ?: return null
            return runCatching { crop(full, rect) }.getOrNull()
        }
        return captureManager.captureRegion(rect)
    }

    private fun crop(full: Bitmap, rect: RectF): Bitmap? {
        val left = rect.left.toInt().coerceIn(0, full.width - 1)
        val top = rect.top.toInt().coerceIn(0, full.height - 1)
        val right = rect.right.toInt().coerceIn(left + 1, full.width)
        val bottom = rect.bottom.toInt().coerceIn(top + 1, full.height)
        val cropped = Bitmap.createBitmap(full, left, top, right - left, bottom - top)
        if (cropped !== full) full.recycle()
        return cropped
    }

    private fun finishCrop() {
        cropOverlay?.let { runCatching { wm.removeView(it) } }
        cropOverlay = null
    }

    private fun buildNotification(): Notification {
        val pi = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(this, MainApp.CHANNEL_CAPTURE)
            .setSmallIcon(R.drawable.ic_jasmine)
            .setContentTitle(bi(getString(R.string.capture_notification_title), "Screen capture active"))
            .setContentIntent(pi)
            .setOngoing(true)
            .build()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START_CAPTURE -> if (cropOverlay == null) beginCrop()
            ACTION_AUTH_READY -> consumePendingAuthorization()
        }
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        val hadCropOverlay = cropOverlay != null
        scope.cancel()
        finishCrop()
        if (hadCropOverlay) bus.emit(AppBus.Event.CaptureCancelled)
        captureManager.release()
        CaptureAuthorization.ready = false
        fgType = -1
        super.onDestroy()
    }

    companion object {
        private const val NOTIFICATION_ID = 1002
        private const val ACTION_START_CAPTURE = "com.molidx.action.START_CAPTURE"
        private const val ACTION_AUTH_READY = "com.molidx.action.AUTH_READY"

        fun ensureIntent(context: Context): Intent =
            CaptureManager(context).permissionIntent()

        /** 直接进入框选（无障碍截图或已有投影授权时使用），不经过授权 Activity */
        fun startCrop(context: Context) {
            val intent = Intent(context, CaptureService::class.java).setAction(ACTION_START_CAPTURE)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) context.startForegroundService(intent)
            else context.startService(intent)
        }

        fun ensureStarted(context: Context) {
            val intent = Intent(context, CaptureService::class.java).setAction(ACTION_AUTH_READY)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) context.startForegroundService(intent)
            else context.startService(intent)
        }

        /** Activity 拿到 MediaProjection 授权后调用，服务已运行时也能即时生效 */
        fun submitAuthorization(context: Context, resultCode: Int, data: Intent, autoStart: Boolean = false) {
            CaptureAuthorization.submit(resultCode, data, autoStart)
            ensureStarted(context)
            MainApp.container(context).bus.emit(AppBus.Event.CaptureAuthorized)
        }
    }
}
