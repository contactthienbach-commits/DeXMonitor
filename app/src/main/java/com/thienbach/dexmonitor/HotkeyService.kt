package com.thienbach.dexmonitor

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent

/**
 * Listens for hardware key shortcuts only (Ctrl+Shift+Esc or Ctrl+Alt+Del) and opens the monitor window.
 * It does not read screen content and does not store or send any key.
 */
class HotkeyService : AccessibilityService() {
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val packageName = event?.packageName?.toString()
        if (packageName != null) {
            SoundProfileController.onForegroundPackage(this, packageName)
        }
    }

    override fun onInterrupt() {}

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
