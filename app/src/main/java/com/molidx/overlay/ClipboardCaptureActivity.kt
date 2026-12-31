package com.molidx.overlay

import com.molidx.ui.bi
import android.app.Activity
import android.content.ClipboardManager
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import com.molidx.AppBus
import com.molidx.MainApp

/**
 * 透明取词 Activity：微信等 App 的选区不暴露给无障碍节点时，
 * 通过点击选区工具条的「复制」把文字放进剪贴板，再在这里读取并发起解释。
 * Android 10+ 只有持有焦点的应用能读剪贴板，所以必须由一个短暂的 Activity 来读。
 */
class ClipboardCaptureActivity : Activity() {
    private val handler = Handler(Looper.getMainLooper())
    private var handled = false
    private var attempts = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
    }

    override fun onResume() {
        super.onResume()
        if (!handled) readClipboard()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && !handled) readClipboard()
    }

    private fun readClipboard() {
        val cm = getSystemService(ClipboardManager::class.java)
        val text = runCatching {
            val clip = cm.primaryClip
            if (clip != null && clip.itemCount > 0) {
                clip.getItemAt(0)?.text?.toString()?.trim().orEmpty()
            } else {
                ""
            }
        }.getOrDefault("")
        if (text.isNotEmpty()) {
            handled = true
            val bus = MainApp.container(this).bus
            val term = text.replace('\n', ' ').trim()
            if (term.length in 1..30) {
                bus.lastSelection = term to null
                bus.lastSelectionTime = System.currentTimeMillis()
                bus.emit(AppBus.Event.ExplainRequest(term, null))
            } else {
                bus.emit(AppBus.Event.Toast(bi("选中的文字太长，请选短一点（30 字以内）", "Select 30 characters or fewer.")))
            }
            finish()
            return
        }
        if (attempts++ < 6) {
            handler.postDelayed({ if (!isFinishing) readClipboard() }, 120)
        } else {
            handled = true
            MainApp.container(this).bus.emit(
                AppBus.Event.Toast(bi("读取剪贴板失败，请手动复制选中文字后再试", "Clipboard unavailable. Copy the text and try again.")),
            )
            finish()
        }
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }
}
