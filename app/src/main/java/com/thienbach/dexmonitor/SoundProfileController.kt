package com.thienbach.dexmonitor

import android.content.Context
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.os.Build
import android.media.audiofx.BassBoost
import android.media.audiofx.Equalizer
import android.media.audiofx.Virtualizer

/**
 * Best-effort device-wide audio processing.
 * YouTube does not expose its audio-session ID to ordinary third-party apps.
 * Session 0 targets the global output mix; Android deprecates this approach and
 * device vendors may deny it.
 */
object SoundProfileController {
    const val STANDARD = "standard"
    const val SURROUND = "surround"
    const val GAME = "game"
    const val CINEMA = "cinema"
    const val BALLAD = "ballad"
    const val CUSTOM = "custom"
    const val YOUTUBE_PACKAGE = "com.google.android.youtube"

    private const val PREFS = "sound_profiles"
    private const val KEY_PROFILE = "profile"
    private const val KEY_AUTO = "auto_youtube"
    private const val KEY_CUSTOM_LEVELS = "custom_levels"

    private var equalizer: Equalizer? = null
    private var bassBoost: BassBoost? = null
    private var virtualizer: Virtualizer? = null
    private var autoApplied = false
    @Volatile var lastStatus: String = "Chưa áp dụng hiệu ứng."
        private set

    fun selected(context: Context): String =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_PROFILE, STANDARD) ?: STANDARD

    fun isAutoEnabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_AUTO, false)

    fun setAutoEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_AUTO, enabled).apply()
        if (!enabled && autoApplied) {
            disable()
        } else if (enabled) {
            val foreground = currentForegroundPackage(context)
            if (foreground == YOUTUBE_PACKAGE) {
                apply(context, selected(context), automatic = true)
            } else {
                lastStatus = "Tự động đã bật. Sẽ áp dụng khi YouTube được mở."
            }
        }
    }

    fun customLevels(context: Context): IntArray {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_CUSTOM_LEVELS, null)
        val parsed = raw?.split(",")?.mapNotNull { it.toIntOrNull() }?.toIntArray()
        return if (parsed?.size == 5) parsed else intArrayOf(0, 0, 0, 0, 0)
    }

    fun applyCustom(context: Context, levelsDb: IntArray, automatic: Boolean = false): Boolean {
        val safe = IntArray(5) { index -> (levelsDb.getOrElse(index) { 0 }).coerceIn(-15, 15) }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_CUSTOM_LEVELS, safe.joinToString(","))
            .putString(KEY_PROFILE, CUSTOM)
            .apply()
        return apply(context, CUSTOM, automatic)
    }

    fun select(context: Context, profile: String, automatic: Boolean = false): Boolean {
        val safe = if (profile == CUSTOM || profile in profiles) profile else STANDARD
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY_PROFILE, safe).apply()
        return apply(context, safe, automatic = automatic)
    }


    /**
     * Checks the most recent foreground transition when Auto is enabled while
     * YouTube is already open. Live app changes are driven by MediaSessionBridge,
     * so the DeX app no longer needs an Accessibility Service.
     */
    private fun currentForegroundPackage(context: Context): String? {
        return try {
            val manager = context.getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager
            val now = System.currentTimeMillis()
            val events = manager.queryEvents(now - 60_000L, now)
            val event = UsageEvents.Event()
            var latestPackage: String? = null
            var latestTime = 0L
            while (events.hasNextEvent()) {
                events.getNextEvent(event)
                val foregroundEvent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    event.eventType == UsageEvents.Event.ACTIVITY_RESUMED
                } else {
                    event.eventType == UsageEvents.Event.MOVE_TO_FOREGROUND
                }
                if (foregroundEvent && event.timeStamp >= latestTime) {
                    latestTime = event.timeStamp
                    latestPackage = event.packageName
                }
            }
            latestPackage
        } catch (_: Exception) {
            null
        }
    }

    fun onForegroundPackage(context: Context, packageName: String?) {
        if (!isAutoEnabled(context)) return
        if (packageName == YOUTUBE_PACKAGE) {
            // Do not recreate AudioEffects for every playback-state/metadata callback.
            // Apply only on the transition into automatic mode.
            if (!autoApplied) apply(context, selected(context), automatic = true)
        } else if (autoApplied) {
            disable()
        }
    }

    @Synchronized
    fun disable() {
        releaseEffects()
        autoApplied = false
        lastStatus = "Đã tắt hiệu ứng âm thanh."
    }

    @Synchronized
    private fun apply(context: Context, profile: String, automatic: Boolean): Boolean {
        releaseEffects()
        autoApplied = false
        try {
            val eq = Equalizer(0, 0)
            equalizer = eq
            if (!eq.hasControl()) throw IllegalStateException("Android không cấp quyền điều khiển Equalizer.")
            val curve = if (profile == CUSTOM) {
                customLevels(context).map { it * 100 }.toIntArray()
            } else {
                profiles[profile] ?: profiles.getValue(STANDARD)
            }
            val bands = eq.numberOfBands.toInt()
            if (bands > 0) {
                val range = eq.bandLevelRange
                for (i in 0 until bands) {
                    val x = if (bands == 1) 0.5f else i.toFloat() / (bands - 1)
                    val level = interpolate(curve, x)
                        .coerceIn(range[0].toFloat(), range[1].toFloat()).toInt()
                    eq.setBandLevel(i.toShort(), level.toShort())
                }
            }
            eq.enabled = true

            val bassAmount = when (profile) {
                GAME -> 250
                CINEMA -> 550
                BALLAD -> 350
                else -> 0
            }
            if (bassAmount > 0) {
                val bass = BassBoost(0, 0)
                bassBoost = bass
                if (bass.hasControl()) {
                    bass.setStrength(bassAmount.toShort())
                    bass.enabled = true
                }
            }

            if (profile == SURROUND || profile == CINEMA) {
                val spatial = Virtualizer(0, 0)
                virtualizer = spatial
                if (spatial.hasControl()) {
                    spatial.setStrength((if (profile == SURROUND) 850 else 550).toShort())
                    spatial.enabled = true
                }
            }

            autoApplied = automatic
            lastStatus = "Đã áp dụng " + (profileNames[profile] ?: profile) +
                if (automatic) " cho YouTube." else "."
            return true
        } catch (e: Exception) {
            releaseEffects()
            lastStatus = "Thiết bị không cho phép EQ toàn hệ thống: " +
                (e.message ?: e.javaClass.simpleName)
            return false
        }
    }

    private fun interpolate(points: IntArray, x: Float): Float {
        if (points.isEmpty()) return 0f
        val scaled = x.coerceIn(0f, 1f) * (points.size - 1)
        val left = scaled.toInt().coerceIn(0, points.lastIndex)
        val right = (left + 1).coerceAtMost(points.lastIndex)
        val fraction = scaled - left
        return points[left] + (points[right] - points[left]) * fraction
    }

    @Synchronized
    private fun releaseEffects() {
        try { equalizer?.release() } catch (_: Exception) { }
        try { bassBoost?.release() } catch (_: Exception) { }
        try { virtualizer?.release() } catch (_: Exception) { }
        equalizer = null
        bassBoost = null
        virtualizer = null
    }

    val profileNames = linkedMapOf(
        STANDARD to "Standard",
        CUSTOM to "Tùy chỉnh",
        SURROUND to "Âm thanh vòm",
        GAME to "Game",
        CINEMA to "Cinema",
        BALLAD to "Ballad"
    )

    // Approximate five-band curves in millibels, mapped to the available device bands.
    private val profiles = mapOf(
        STANDARD to intArrayOf(0, 0, 0, 0, 0),
        SURROUND to intArrayOf(-100, 0, 100, 150, 100),
        GAME to intArrayOf(100, 0, -50, 250, 350),
        CINEMA to intArrayOf(250, 100, -100, 150, 200),
        BALLAD to intArrayOf(100, 150, 250, 150, 50)
    )
}
