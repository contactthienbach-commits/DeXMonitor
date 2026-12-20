package com.thienbach.dexmonitor

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent

/**
 * Handles hardware shortcuts and observes foreground package changes for YouTube audio profiles.
 * It does not retrieve window content or record screen text.
 */
class HotkeyService : AccessibilityService() {
    private var lastForegroundPackage: String? = null

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val packageName = event?.packageName?.toString() ?: return
        if (packageName != lastForegroundPackage) {
            lastForegroundPackage = packageName
            SoundProfileController.onForegroundPackage(this, packageName)
            sendBroadcast(Intent(MonitorService.ACTION_MEDIA_APP_CHANGED).apply {
                setPackage(packageName = this@HotkeyService.packageName)
                putExtra(MonitorService.EXTRA_MEDIA_PACKAGE, packageName)
            })
        }
    }

    override fun onInterrupt() {
        lastForegroundPackage = null
        SoundProfileController.disable()
    }

    override fun onDestroy() {
        lastForegroundPackage = null
        SoundProfileController.disable()
        super.onDestroy()
    }

    override fun onKeyEvent(event: KeyEvent): Boolean {
        if (event.action != KeyEvent.ACTION_DOWN || event.repeatCount > 0) return false
        val taskManagerKeys = event.isCtrlPressed && event.isShiftPressed && event.keyCode == KeyEvent.KEYCODE_ESCAPE
        val ctrlAltDel = event.isCtrlPressed && event.isAltPressed && event.keyCode == KeyEvent.KEYCODE_FORWARD_DEL
        if (!taskManagerKeys && !ctrlAltDel) return false
        try {
            startActivity(Intent(this, MonitorActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: Exception) { }
        return true
    }
}
