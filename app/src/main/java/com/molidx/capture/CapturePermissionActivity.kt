package com.molidx.capture

import com.molidx.ui.bi
import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import com.molidx.AppBus
import com.molidx.MainApp

/**
 * 透明无界面授权中转页：只负责拉起系统 MediaProjection 授权弹窗，
 * 拿到结果后立即交给 CaptureService 并 finish，全程不把 molidx 主界面带到前台，
 * 用户视觉上始终停留在当前 App，消除「双击截图跳回 App」的体验断裂。
 */
class CapturePermissionActivity : Activity() {
    private var launched = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val autoStart = intent?.getBooleanExtra(EXTRA_AUTO_START, true) != false
        autoStartOnGrant = autoStart
        if (!launched) {
            launched = true
            runCatching { startActivityForResult(CaptureService.ensureIntent(this), REQ_CAPTURE) }
                .onFailure {
                    MainApp.container(this).bus.emit(AppBus.Event.Toast(bi("无法发起截屏授权，请重试", "Could not request capture permission. Try again.")))
                    finish()
                }
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ_CAPTURE) {
            finish()
            return
        }
        if (resultCode == RESULT_OK && data != null) {
            CaptureService.submitAuthorization(this, resultCode, data, autoStartOnGrant)
        } else {
            MainApp.container(this).bus.emit(AppBus.Event.Toast(bi("已取消截屏授权", "Screen capture cancelled.")))
            com.molidx.overlay.JasmineOverlayService.resetCaptureState()
        }
        finish()
    }

    companion object {
        private const val REQ_CAPTURE = 0x4D4C
        const val EXTRA_AUTO_START = "com.molidx.extra.CAPTURE_AUTO_START"
        private var autoStartOnGrant = true

        fun launch(androidContext: android.content.Context) {
            val intent = Intent(androidContext, CapturePermissionActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
                putExtra(EXTRA_AUTO_START, true)
            }
            androidContext.startActivity(intent)
        }
    }
}
