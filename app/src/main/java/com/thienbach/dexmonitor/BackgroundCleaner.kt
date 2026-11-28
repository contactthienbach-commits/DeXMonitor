package com.thienbach.dexmonitor

import android.app.ActivityManager
import android.content.Context

/**
 * Asks Android to kill the background processes of launchable apps.
 * Apps that are visible on screen (e.g. a playing YouTube window) are not touched by this call.
 */
object BackgroundCleaner {
    private val PROTECTED = setOf(
        "android",
        "com.android.systemui",
        "com.android.settings",
        "com.android.vending",
        "com.google.android.gms",
        "com.google.android.gsf",
        "com.sec.android.app.launcher",
        "com.sec.android.app.desktoplauncher",
        "com.sec.android.desktopmode.uiservice",
        "com.sec.android.dexsystemui",
        "com.samsung.android.honeyboard",
        "com.sec.android.app.myfiles",
        "com.android.phone",
        "com.android.bluetooth",
        "com.android.nfc",
        "com.android.inputdevices"
    )

    /** Returns how many apps a kill request was sent for. */
    fun clean(context: Context): Int {
        val am = context.getSystemService(ActivityManager::class.java)
        val pm = context.packageManager
        var count = 0
        for (app in pm.getInstalledApplications(0)) {
            val pkg = app.packageName
            if (pkg == context.packageName || pkg in PROTECTED) continue
            if (pm.getLaunchIntentForPackage(pkg) == null) continue
            try {
                am.killBackgroundProcesses(pkg)
                count++
            } catch (_: Exception) { }
        }
        return count
    }
}
