package com.thienbach.dexmonitor

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Presentation
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.util.DisplayMetrics
import android.view.Display
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.Toast
import android.widget.TextView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt

/** Draggable performance strip for Samsung DeX. Shown on the external (DeX) display when one is active. */
class MonitorService : Service() {
    private var wm: WindowManager? = null
    private lateinit var statsReader: StatsReader
    private lateinit var appUsageReader: AppUsageReader
    private val handler = Handler(Looper.getMainLooper())
    private val prefs by lazy { getSharedPreferences("monitor", MODE_PRIVATE) }

    private var panel: LinearLayout? = null
    private var detailRow: LinearLayout? = null
    private var mediaControls: LinearLayout? = null
    private var mediaAppLabel: TextView? = null
    private var mediaAutoLabel: TextView? = null
    private var mediaStatus: TextView? = null
    private var mediaTitle: TextView? = null
    private var mediaArtist: TextView? = null
    private var mediaPlayButton: TextView? = null
    private var mediaPreviousButton: TextView? = null
    private var mediaNextButton: TextView? = null
    private var mediaProgress: SeekBar? = null
    private var mediaTime: TextView? = null
    private var mediaDurationMs = 0L
    private var userSeeking = false
    private var mediaProfileRow: LinearLayout? = null
    private var eqPanel: LinearLayout? = null
    private var eqToggle: TextView? = null
    private val eqSeekBars = ArrayList<SeekBar>()
    private val eqValueLabels = ArrayList<TextView>()
    private var mediaPlaying = false
    private var activeMediaPackage: String? = null
    private var params: WindowManager.LayoutParams? = null
    private var expanded = false
    private var collapseTask: Runnable? = null
    private var density = 1f

    private lateinit var cpuValue: TextView
    private lateinit var ramValue: TextView
    private lateinit var tempValue: TextView
    private lateinit var batteryValue: TextView
    private lateinit var networkValue: TextView
    private lateinit var detailValue: TextView
    private lateinit var historyChart: MiniHistoryView
    private lateinit var appUsageValue: TextView
    private var lastUsageRefresh = 0L
    private var overlayAttached = false
    private var overlayDisplayId = -1
    private var overlayDisplaySignature: String? = null
    private var presentation: Presentation? = null
    private val diagLines = ArrayList<String>()
    private var displayListenerRegistered = false

    private val displayManager by lazy {
        getSystemService(DISPLAY_SERVICE) as DisplayManager
    }

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = scheduleDisplayStateCheck()
        override fun onDisplayRemoved(displayId: Int) = scheduleDisplayStateCheck()
        override fun onDisplayChanged(displayId: Int) {
            // Android may report display changes for reasons unrelated to geometry.
            // Rebuild only when the attached display's actual configuration changed.
            if (overlayAttached && overlayDisplayId == displayId) {
                val changed = try {
                    overlayDisplaySignature != displaySignature(displayManager.getDisplay(displayId))
                } catch (_: Exception) {
                    true
                }
                if (changed) removeOverlay()
            }
            scheduleDisplayStateCheck()
        }
    }

    private val mediaReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val packageName = intent?.getStringExtra(EXTRA_MEDIA_PACKAGE)
            if (intent?.action == ACTION_MEDIA_SESSION_CHANGED) {
                mediaTitle?.text = intent.getStringExtra(EXTRA_MEDIA_TITLE).orEmpty().ifBlank { "Chưa có thông tin bài hát" }
                mediaArtist?.text = intent.getStringExtra(EXTRA_MEDIA_ARTIST).orEmpty()
                mediaPlaying = intent.getBooleanExtra(EXTRA_MEDIA_PLAYING, false)
                mediaDurationMs = intent.getLongExtra(EXTRA_MEDIA_DURATION, 0L).coerceAtLeast(0L)
                mediaPlayButton?.text = if (mediaPlaying) "Ⅱ" else "▶"
                updateMediaProgress(intent.getLongExtra(EXTRA_MEDIA_POSITION, 0L))
                if (!packageName.isNullOrBlank()) {
                    activeMediaPackage = packageName
                    showMediaControls(packageName)
                } else {
                    activeMediaPackage = null
                    showMediaControls(null)
                }
                refreshMediaControls()
            } else {
                showMediaControls(packageName)
            }
        }
    }

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            scheduleDisplayStateCheck()
        }
    }

    private val ticker = object : Runnable {
        override fun run() {
            if (!overlayAttached) return
            val s = try { statsReader.read() } catch (_: Exception) { null }
            if (s == null) {
                handler.postDelayed(this, 1500L)
                return
            }
            updateMediaProgress(MediaSessionBridge.currentPosition())
            val approx = if (s.cpuEstimated) "~" else ""
            cpuValue.text = s.cpuPercent?.let { if (s.cpuIsAppUsage) "APP $it%" else "$approx$it%" } ?: "—"
            ramValue.text = String.format(Locale.US, "%.1f / %.1f GB", s.ramUsedMb / 1024.0, s.ramTotalMb / 1024.0)
            tempValue.text = s.socTempC?.let { "${StatsReader.fmt(it)}°C" }
                ?: s.batteryTempC?.let { "${StatsReader.fmt(it)}°C" } ?: "N/A"
            val ramPercent = if (s.ramTotalMb > 0) ((s.ramUsedMb * 100) / s.ramTotalMb).toInt() else null
            if (expanded) historyChart.addSample(s.cpuPercent, ramPercent)
            batteryValue.text = s.batteryPercent?.let { "$it%" } ?: "N/A"
            val down = s.downMbps?.let { String.format(Locale.US, "%.1f", it) } ?: "N/A"
            val up = s.upMbps?.let { String.format(Locale.US, "%.1f", it) } ?: "N/A"
            networkValue.text = "↓ $down Mbps     ↑ $up Mbps"
            val freq = s.cpuMhz?.let { "$it MHz" } ?: "N/A"
            val current = s.currentMa?.let { "$it mA" } ?: "N/A"
            val power = s.powerW?.let { "${StatsReader.fmt(it)} W" } ?: "N/A"
            val soc = s.socTempC?.let { "${StatsReader.fmt(it)}°C" } ?: "N/A"
            val batt = s.batteryTempC?.let { "${StatsReader.fmt(it)}°C" } ?: "N/A"
            val gpuFreq = s.gpuMhz?.let { "$it MHz" } ?: "N/A"
            val gpuLoad = s.gpuLoadPercent?.let { "$it%" } ?: "N/A"
            detailValue.text = "CPU cores  ${s.cpuCoreClocks}  (core 0: $freq)\n" +
                "SoC temp  $soc   Battery temp  $batt   Thermal  ${s.thermal}\n" +
                "Battery current  $current   Power  $power\n" +
                "GPU  ${s.gpu}   Clock  $gpuFreq   Load  $gpuLoad\n" +
                (if (s.cpuIsAppUsage) "CPU shown is DeX Monitor app usage only; system CPU counters are blocked.\n" else if (s.cpuEstimated) "CPU % is estimated from clock speed (marked ~).\n" else "") +
                "Network figures are device-wide; GPU/SoC values depend on kernel access."
            val now = System.currentTimeMillis()
            if (expanded && now - lastUsageRefresh >= 15_000L) {
                lastUsageRefresh = now
                appUsageValue.text = if (appUsageReader.hasPermission()) {
                    "ỨNG DỤNG DÙNG NHIỀU NHẤT · 24 GIỜ\n" + AppUsageReader.format(appUsageReader.topRecentApps())
                } else {
                    "ỨNG DỤNG · cần cấp Usage Access trong màn hình chính."
                }
            }
            handler.postDelayed(this, if (expanded) 1000L else 2500L)
        }
    }

    override fun onCreate() {
        super.onCreate()
        statsReader = StatsReader(this)
        appUsageReader = AppUsageReader(this)
        createNotificationChannel()
        startForeground(41, buildNotification())
        registerDisplayMonitoring()
        val mediaFilter = IntentFilter().apply {
            addAction(ACTION_MEDIA_APP_CHANGED)
            addAction(ACTION_MEDIA_SESSION_CHANGED)
        }
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(mediaReceiver, mediaFilter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("DEPRECATION")
            registerReceiver(mediaReceiver, mediaFilter)
        }
        if (!Settings.canDrawOverlays(this)) {
            stopSelf()
            return
        }
        scheduleDisplayStateCheck()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_CLEAN) {
            BackgroundCleaner.clean(this)
            Toast.makeText(this, "Đã gửi lệnh dọn app chạy nền", Toast.LENGTH_SHORT).show()
            return START_STICKY
        }
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_REFRESH) {
            removeOverlay()
            scheduleDisplayStateCheck()
        }
        return START_STICKY
    }

    private fun allDisplays(): List<Display> = try {
        displayManager.displays.toList()
    } catch (_: Exception) {
        emptyList()
    }

    /** Prefer an external (DeX) display; otherwise the phone screen. Displays that are OFF or private are ignored. */
    private fun pickTargetDisplay(): Display? {
        val usable = allDisplays().filter {
            it.state != Display.STATE_OFF && (it.flags and Display.FLAG_PRIVATE) == 0
        }
        val external = usable.filter { it.displayId != Display.DEFAULT_DISPLAY }
        val preferred = external.firstOrNull { (it.flags and Display.FLAG_PRESENTATION) != 0 } ?: external.firstOrNull()
        return preferred ?: usable.firstOrNull { it.displayId == Display.DEFAULT_DISPLAY }
    }

    private fun displaySignature(display: Display): String {
        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION")
        display.getRealMetrics(metrics)
        return "${display.displayId}:${display.state}:${display.rotation}:${metrics.widthPixels}x${metrics.heightPixels}:${metrics.densityDpi}"
    }

    private fun displaysReport(): String {
        val all = allDisplays().joinToString(" | ") {
            "id=${it.displayId} \"${it.name}\" state=${it.state} flags=0x${Integer.toHexString(it.flags)}"
        }
        val presentationIds = try {
            displayManager.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION).joinToString(",") { it.displayId.toString() }
        } catch (_: Exception) {
            "?"
        }
        return "$all  [presentation ids: ${if (presentationIds.isEmpty()) "none" else presentationIds}]"
    }

    private fun saveDiag() {
        val text = diagLines.joinToString("\n")
        prefs.edit().putString("diag", text).apply()
        Log.i("DeXMonitor", text)
    }

    private fun createOverlay() {
        val target = pickTargetDisplay() ?: return
        diagLines.clear()
        diagLines.add("Giờ: " + SimpleDateFormat("HH:mm:ss", Locale.US).format(Date()) + "   Android " + Build.VERSION.SDK_INT)
        diagLines.add("Các màn hình: " + displaysReport())
        diagLines.add("Màn hình được chọn: id=${target.displayId} \"${target.name}\"")
        val strategies = if (target.displayId != Display.DEFAULT_DISPLAY) {
            listOf("window", "presentation", "display", "default")
        } else {
            listOf("default")
        }
        var ok = false
        for (s in strategies) {
            try {
                attach(s, target)
                diagLines.add("THÀNH CÔNG: cách '$s'")
                ok = true
                break
            } catch (e: Exception) {
                diagLines.add("LỖI cách '$s': ${e.javaClass.simpleName}: ${e.message}")
                detachViews()
            }
        }
        overlayAttached = ok
        overlayDisplayId = if (ok) target.displayId else -1
        overlayDisplaySignature = if (ok) displaySignature(target) else null
        if (!ok) diagLines.add("Không cách nào gắn được thanh lên màn hình.")
        saveDiag()
    }

    private fun attach(strategy: String, target: Display) {
        when (strategy) {
            "presentation" -> attachPresentation(target)
            "window" -> attachWithContext(buildWindowContext(target))
            "display" -> attachWithContext(createDisplayContext(target))
            else -> attachWithContext(this)
        }
    }

    private fun buildWindowContext(display: Display): Context {
        val displayContext = createDisplayContext(display)
        return if (Build.VERSION.SDK_INT >= 30) {
            displayContext.createWindowContext(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null)
        } else {
            displayContext
        }
    }

    // Persist drag offsets in dp so the position survives display/DPI changes.
    // Fall back to legacy pixel values once for users upgrading from older builds.
    private fun initialX(): Int = if (prefs.contains("pos_x_dp")) {
        dp(prefs.getInt("pos_x_dp", 0))
    } else {
        prefs.getInt("pos_x", 0)
    }

    private fun initialY(): Int = if (prefs.contains("pos_y_dp")) {
        dp(prefs.getInt("pos_y_dp", 0))
    } else if (prefs.contains("pos_y")) {
        prefs.getInt("pos_y", 0)
    } else {
        dp(prefs.getInt("bottom_offset", 58).coerceIn(32, 120))
    }

    private fun attachWithContext(ctx: Context) {
        val windowManager = ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        density = ctx.resources.displayMetrics.density
        val root = buildPanel(ctx)
        val screenWidth = ctx.resources.displayMetrics.widthPixels
        val lp = WindowManager.LayoutParams(
            min(dp(640), screenWidth - dp(32)),
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        )
        lp.gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
        lp.x = initialX()
        lp.y = initialY()
        windowManager.addView(root, lp)
        wm = windowManager
        panel = root
        params = lp
    }

    /** Fallback: a Presentation window with overlay type, which can target a secondary display from a service. */
    private fun attachPresentation(target: Display) {
        val pres = Presentation(this, target)
        val w = pres.window ?: throw IllegalStateException("Presentation window is null")
        w.setType(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY)
        w.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        w.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        w.addFlags(
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
        )
        val ctx = pres.context
        density = ctx.resources.displayMetrics.density
        val root = buildPanel(ctx)
        pres.setContentView(root)
        val lp = w.attributes
        lp.width = min(dp(640), ctx.resources.displayMetrics.widthPixels - dp(32))
        lp.height = WindowManager.LayoutParams.WRAP_CONTENT
        lp.gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
        lp.x = initialX()
        lp.y = initialY()
        w.attributes = lp
        presentation = pres
        panel = root
        params = lp
        pres.show()
    }

    private fun buildPanel(ctx: Context): LinearLayout {
        val opacity = prefs.getInt("opacity", 94).coerceIn(55, 100)
        val bg = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(
                Color.argb(opacity * 255 / 100, 25, 35, 52),
                Color.argb(opacity * 255 / 100, 13, 20, 33)
            )
        ).apply {
            cornerRadius = dp(24).toFloat()
            setStroke(dp(1), Color.argb(150, 86, 116, 151))
        }
        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = bg
            elevation = dp(14).toFloat()
        }

        val brandRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(2), 0, dp(2), dp(10))
        }
        val brand = TextView(ctx).apply {
            text = "DEX MONITOR"
            textSize = 11f
            letterSpacing = 0.12f
            setTextColor(Color.rgb(231, 241, 252))
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        }
        brandRow.addView(brand, LinearLayout.LayoutParams(0, -2, 1f))
        val live = TextView(ctx).apply {
            text = "●  SYSTEM LIVE"
            textSize = 9f
            letterSpacing = 0.06f
            setTextColor(Color.rgb(115, 225, 204))
            setPadding(dp(9), dp(5), dp(9), dp(5))
            background = pill(Color.argb(48, 75, 220, 190), Color.argb(100, 75, 220, 190))
        }
        brandRow.addView(live)
        root.addView(brandRow, LinearLayout.LayoutParams(-1, -2))

        val metrics = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        cpuValue = addMetric(ctx, metrics, "CPU", "N/A", Color.rgb(105, 180, 255))
        ramValue = addMetric(ctx, metrics, "RAM", "N/A", Color.rgb(190, 160, 255))
        tempValue = addMetric(ctx, metrics, "TEMP", "N/A", Color.rgb(255, 190, 90))
        batteryValue = addMetric(ctx, metrics, "BATTERY", "N/A", Color.rgb(110, 220, 150))
        root.addView(metrics, LinearLayout.LayoutParams(-1, dp(56)))

        networkValue = TextView(ctx).apply {
            text = "↓  N/A Mbps      ↑  N/A Mbps"
            textSize = 11f
            setTextColor(Color.rgb(220, 225, 235))
            setPadding(dp(11), dp(8), dp(11), dp(8))
            background = pill(Color.argb(55, 102, 151, 201), Color.argb(70, 110, 155, 205))
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }
        root.addView(networkValue, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })

        val media = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(11), dp(10), dp(11), dp(8))
            background = pill(Color.argb(38, 78, 111, 151), Color.argb(85, 102, 145, 190))
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(9) }
            visibility = View.GONE
        }
        val mediaHeader = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        mediaAppLabel = TextView(ctx).apply {
            text = "ĐANG PHÁT"
            textSize = 11f
            setTextColor(Color.rgb(120, 220, 200))
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        }
        mediaHeader.addView(mediaAppLabel, LinearLayout.LayoutParams(0, -2, 1f))
        mediaAutoLabel = TextView(ctx).apply {
            textSize = 11f
            setTextColor(Color.rgb(255, 214, 102))
            gravity = Gravity.CENTER
            setPadding(dp(10), dp(6), dp(10), dp(6))
            background = GradientDrawable().apply {
                cornerRadius = dp(9).toFloat()
                setColor(Color.rgb(43, 49, 61))
            }
            isClickable = true
            setOnClickListener {
                val enabled = !SoundProfileController.isAutoEnabled(this@MonitorService)
                SoundProfileController.setAutoEnabled(this@MonitorService, enabled)
                refreshMediaControls()
            }
        }
        mediaHeader.addView(mediaAutoLabel)
        media.addView(mediaHeader, LinearLayout.LayoutParams(-1, -2))

        val trackRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(7), 0, dp(2))
        }
        val trackInfo = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        mediaTitle = TextView(ctx).apply {
            text = "Chưa có thông tin bài hát"
            textSize = 13f
            maxLines = 1
            setTextColor(Color.WHITE)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        }
        mediaArtist = TextView(ctx).apply {
            textSize = 10f
            maxLines = 1
            setTextColor(Color.rgb(155, 165, 180))
        }
        trackInfo.addView(mediaTitle)
        trackInfo.addView(mediaArtist)
        trackRow.addView(trackInfo, LinearLayout.LayoutParams(0, -2, 1f))
        fun transportButton(label: String, action: () -> Boolean): TextView =
            TextView(ctx).apply {
                text = label
                textSize = 17f
                gravity = Gravity.CENTER
                setTextColor(Color.WHITE)
                setPadding(dp(10), dp(7), dp(10), dp(7))
                background = pill(Color.argb(65, 96, 137, 184), Color.argb(105, 124, 169, 216))
                isClickable = true
                isFocusable = true
                setOnClickListener {
                    if (!action()) Toast.makeText(this@MonitorService, "Ứng dụng phát nhạc không hỗ trợ thao tác này.", Toast.LENGTH_SHORT).show()
                }
            }
        mediaPreviousButton = transportButton("|◀") { MediaSessionBridge.previous() }
        trackRow.addView(mediaPreviousButton)
        mediaPlayButton = transportButton("▶") { MediaSessionBridge.playPause() }
        trackRow.addView(mediaPlayButton)
        mediaNextButton = transportButton("▶|") { MediaSessionBridge.next() }
        trackRow.addView(mediaNextButton)
        media.addView(trackRow, LinearLayout.LayoutParams(-1, -2))

        val timelineRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        mediaProgress = SeekBar(ctx).apply {
            max = 1000
            progress = 0
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar?, progress: Int, fromUser: Boolean) {
                    if (fromUser) userSeeking = true
                }
                override fun onStartTrackingTouch(bar: SeekBar?) { userSeeking = true }
                override fun onStopTrackingTouch(bar: SeekBar?) {
                    userSeeking = false
                    if (mediaDurationMs > 0L) {
                        if (!MediaSessionBridge.seekTo(mediaDurationMs * (bar?.progress ?: 0) / 1000L)) {
                            Toast.makeText(this@MonitorService, "Trình phát không hỗ trợ tua.", Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            })
        }
        timelineRow.addView(mediaProgress, LinearLayout.LayoutParams(0, dp(25), 1f))
        mediaTime = TextView(ctx).apply {
            text = "0:00 / 0:00"
            textSize = 9f
            setTextColor(Color.rgb(155, 165, 180))
            setPadding(dp(5), 0, 0, 0)
        }
        timelineRow.addView(mediaTime)
        media.addView(timelineRow, LinearLayout.LayoutParams(-1, -2))

        val profileRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(7), 0, 0)
        }
        val shortNames = mapOf(
            SoundProfileController.STANDARD to "Standard",
            SoundProfileController.CUSTOM to "EQ",
            SoundProfileController.SURROUND to "Vòm",
            SoundProfileController.GAME to "Game",
            SoundProfileController.CINEMA to "Cinema",
            SoundProfileController.BALLAD to "Ballad"
        )
        SoundProfileController.profileNames.forEach { (key, _) ->
            val chip = TextView(ctx).apply {
                text = shortNames[key] ?: key
                textSize = 10f
                gravity = Gravity.CENTER
                maxLines = 1
                setTextColor(Color.rgb(225, 232, 244))
                setPadding(dp(5), dp(8), dp(5), dp(8))
                isClickable = true
                setOnClickListener {
                    SoundProfileController.select(
                        this@MonitorService,
                        key,
                        automatic = SoundProfileController.isAutoEnabled(this@MonitorService) &&
                            activeMediaPackage == SoundProfileController.YOUTUBE_PACKAGE
                    )
                    refreshMediaControls()
                }
            }
            profileRow.addView(chip, LinearLayout.LayoutParams(0, -2, 1f).apply {
                if (key != SoundProfileController.STANDARD) leftMargin = dp(4)
            })
        }
        media.addView(profileRow, LinearLayout.LayoutParams(-1, -2))
        mediaProfileRow = profileRow

        eqToggle = TextView(ctx).apply {
            text = "♫  MỞ BỘ CHỈNH EQ TÙY CHỈNH  ▾"
            textSize = 10f
            setTextColor(Color.rgb(120, 190, 255))
            setPadding(0, dp(8), 0, dp(4))
            isClickable = true
            setOnClickListener {
                val show = eqPanel?.visibility != View.VISIBLE
                eqPanel?.visibility = if (show) View.VISIBLE else View.GONE
                this.text = if (show) "♫  ĐÓNG BỘ CHỈNH EQ  ▴" else "♫  MỞ BỘ CHỈNH EQ TÙY CHỈNH  ▾"
                if (show) loadEqSliders()
            }
        }
        media.addView(eqToggle)

        val equalizerPanel = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(dp(9), dp(6), dp(9), dp(6))
            background = GradientDrawable().apply {
                cornerRadius = dp(9).toFloat()
                setColor(Color.rgb(25, 33, 47))
            }
        }
        val eqNames = listOf("Bass · 60 Hz", "Low Mid · 230 Hz", "Mid · 910 Hz", "High Mid · 3.6 kHz", "Treble · 14 kHz")
        eqSeekBars.clear()
        eqNames.forEach { label ->
            val line = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, dp(2), 0, dp(2))
            }
            val eqLabelRow = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            eqLabelRow.addView(TextView(ctx).apply {
                text = label
                textSize = 10f
                setTextColor(Color.rgb(190, 202, 220))
            }, LinearLayout.LayoutParams(0, -2, 1f))
            val valueLabel = TextView(ctx).apply {
                text = "0 dB"
                textSize = 10f
                setTextColor(Color.rgb(120, 190, 255))
            }
            eqLabelRow.addView(valueLabel)
            eqValueLabels.add(valueLabel)
            line.addView(eqLabelRow)
            val seek = SeekBar(ctx).apply {
                max = 30
                progress = 15
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(bar: SeekBar?, progress: Int, fromUser: Boolean) {
                    bar?.let { eqValueLabels.getOrNull(eqSeekBars.indexOf(it))?.text = "${progress - 15} dB" }
                }
                    override fun onStartTrackingTouch(bar: SeekBar?) { }
                    override fun onStopTrackingTouch(bar: SeekBar?) {
                        val levels = eqSeekBars.map { it.progress - 15 }.toIntArray()
                        val automatic = SoundProfileController.isAutoEnabled(this@MonitorService) &&
                            activeMediaPackage == SoundProfileController.YOUTUBE_PACKAGE
                        SoundProfileController.applyCustom(this@MonitorService, levels, automatic)
                        refreshMediaControls()
                    }
                })
            }
            eqSeekBars.add(seek)
            line.addView(seek, LinearLayout.LayoutParams(-1, dp(30)))
            equalizerPanel.addView(line)
        }
        equalizerPanel.addView(TextView(ctx).apply {
            text = "−15 dB                         0 dB                         +15 dB"
            textSize = 9f
            setTextColor(Color.rgb(130, 145, 165))
        })
        equalizerPanel.addView(TextView(ctx).apply {
            text = "ĐẶT LẠI EQ"
            textSize = 10f
            gravity = Gravity.CENTER
            setTextColor(Color.rgb(255, 190, 120))
            setPadding(0, dp(8), 0, dp(5))
            isClickable = true
            setOnClickListener {
                eqSeekBars.forEach { it.progress = 15 }
                val automatic = SoundProfileController.isAutoEnabled(this@MonitorService) &&
                    activeMediaPackage == SoundProfileController.YOUTUBE_PACKAGE
                SoundProfileController.applyCustom(this@MonitorService, IntArray(5), automatic)
                refreshMediaControls()
            }
        })
        media.addView(equalizerPanel, LinearLayout.LayoutParams(-1, -2))
        eqPanel = equalizerPanel

        mediaStatus = TextView(ctx).apply {
            textSize = 9f
            letterSpacing = 0.06f
            setTextColor(Color.rgb(166, 184, 204))
            setPadding(0, dp(4), 0, 0)
            maxLines = 2
            isClickable = true
            setOnClickListener {
                try {
                    startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                } catch (_: Exception) {
                    Toast.makeText(this@MonitorService, "Không mở được cài đặt quyền thông báo", Toast.LENGTH_SHORT).show()
                }
            }
        }
        media.addView(mediaStatus)
        root.addView(media, LinearLayout.LayoutParams(-1, -2))
        mediaControls = media

        val details = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(0, dp(7), 0, 0)
        }
        val divider = View(ctx).apply { setBackgroundColor(Color.rgb(65, 72, 84)) }
        details.addView(divider, LinearLayout.LayoutParams(-1, dp(1)))
        detailValue = TextView(ctx).apply {
            textSize = 11f
            setTextColor(Color.LTGRAY)
            setPadding(0, dp(7), 0, 0)
        }
        details.addView(detailValue)
        historyChart = MiniHistoryView(ctx)
        details.addView(historyChart, LinearLayout.LayoutParams(-1, dp(92)))
        appUsageValue = TextView(ctx).apply {
            textSize = 11f
            setTextColor(Color.LTGRAY)
            setPadding(0, dp(8), 0, dp(2))
            text = "ỨNG DỤNG · cấp Usage Access trong màn hình chính để xem thống kê 24 giờ."
        }
        details.addView(appUsageValue)
        root.addView(details)
        detailRow = details
        val existingController = MediaSessionBridge.activeController
        if (existingController != null) {
            val metadata = existingController.metadata
            mediaTitle?.text = metadata?.getString(android.media.MediaMetadata.METADATA_KEY_TITLE)
                .orEmpty().ifBlank { "Đang phát" }
            mediaArtist?.text = metadata?.getString(android.media.MediaMetadata.METADATA_KEY_ARTIST)
                ?: metadata?.getString(android.media.MediaMetadata.METADATA_KEY_ALBUM_ARTIST).orEmpty()
            mediaPlaying = existingController.playbackState?.state == android.media.session.PlaybackState.STATE_PLAYING
            mediaPlayButton?.text = if (mediaPlaying) "Ⅱ" else "▶"
            mediaDurationMs = metadata?.getLong(android.media.MediaMetadata.METADATA_KEY_DURATION) ?: 0L
            updateMediaProgress(MediaSessionBridge.currentPosition())
            showMediaControls(existingController.packageName)
        }
        refreshMediaControls()

        root.setOnTouchListener { _, event -> handleDrag(event) }
        return root
    }

    private fun pill(fill: Int, stroke: Int): GradientDrawable = GradientDrawable().apply {
        cornerRadius = dp(15).toFloat()
        setColor(fill)
        setStroke(dp(1), stroke)
    }

    private fun addMetric(ctx: Context, parent: LinearLayout, label: String, initial: String, valueColor: Int): TextView {
        val cell = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(9), dp(5), dp(5), dp(5))
            background = pill(Color.argb(54, 85, 122, 166), Color.argb(90, 105, 151, 202))
        }
        val labelView = TextView(ctx).apply {
            text = label
            textSize = 10f
            setTextColor(Color.rgb(155, 165, 180))
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }
        val valueView = TextView(ctx).apply {
            text = initial
            textSize = 17f
            setTextColor(valueColor)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            maxLines = 1
        }
        cell.addView(labelView)
        cell.addView(valueView)
        parent.addView(cell, LinearLayout.LayoutParams(0, dp(52), 1f).apply {
            if (parent.childCount > 0) leftMargin = dp(6)
        })
        return valueView
    }

    private fun detachViews() {
        try { presentation?.dismiss() } catch (_: Exception) { }
        try { if (presentation == null) panel?.let { wm?.removeView(it) } } catch (_: Exception) { }
        presentation = null
        panel = null
        detailRow = null
        mediaControls = null
        mediaAppLabel = null
        mediaAutoLabel = null
        mediaStatus = null
        mediaPreviousButton = null
        mediaNextButton = null
        mediaPlayButton = null
        params = null
        wm = null
    }

    private fun removeOverlay() {
        handler.removeCallbacks(ticker)
        collapseTask?.let { handler.removeCallbacks(it) }
        expanded = false
        detachViews()
        overlayAttached = false
        overlayDisplayId = -1
        overlayDisplaySignature = null
    }

    private fun applyParams() {
        val p = params ?: return
        try {
            val pres = presentation
            if (pres != null) {
                pres.window?.attributes = p
            } else {
                panel?.let { wm?.updateViewLayout(it, p) }
            }
        } catch (_: Exception) { }
    }

    private fun toggleExpanded() {
        expanded = !expanded
        detailRow?.visibility = if (expanded) View.VISIBLE else View.GONE
        if (expanded) scheduleCollapse() else collapseTask?.let { handler.removeCallbacks(it) }
    }

    private fun scheduleCollapse() {
        collapseTask?.let { handler.removeCallbacks(it) }
        val task = Runnable {
            expanded = false
            detailRow?.visibility = View.GONE
        }
        collapseTask = task
        handler.postDelayed(task, 10_000L)
    }

    private var downRawX = 0f
    private var downRawY = 0f
    private var startX = 0
    private var startY = 0
    private var dragged = false

    private fun handleDrag(event: MotionEvent): Boolean {
        val p = params ?: return false
        when (event.action) {
            MotionEvent.ACTION_DOWN -> {
                downRawX = event.rawX
                downRawY = event.rawY
                startX = p.x
                startY = p.y
                dragged = false
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = event.rawX - downRawX
                val dy = event.rawY - downRawY
                if (abs(dx) > dp(5) || abs(dy) > dp(5)) dragged = true
                if (dragged) {
                    p.x = startX + dx.roundToInt()
                    p.y = startY - dy.roundToInt()
                    applyParams()
                }
                return true
            }
            MotionEvent.ACTION_UP -> {
                if (dragged) {
                    prefs.edit()
                        .putInt("pos_x_dp", (p.x / density).roundToInt())
                        .putInt("pos_y_dp", (p.y / density).roundToInt())
                        .remove("pos_x")
                        .remove("pos_y")
                        .apply()
                } else {
                    toggleExpanded()
                }
                return true
            }
        }
        return false
    }

    private fun registerDisplayMonitoring() {
        try {
            displayManager.registerDisplayListener(displayListener, handler)
            displayListenerRegistered = true
        } catch (_: Exception) { }

        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_USER_PRESENT)
        }
        try {
            if (Build.VERSION.SDK_INT >= 33) {
                registerReceiver(screenReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                @Suppress("DEPRECATION")
                registerReceiver(screenReceiver, filter)
            }
        } catch (_: Exception) { }
    }

    private fun scheduleDisplayStateCheck() {
        handler.removeCallbacks(displayStateCheck)
        handler.postDelayed(displayStateCheck, 500L)
    }

    private fun scheduleDisplayRetry() {
        handler.removeCallbacks(displayStateCheck)
        handler.postDelayed(displayStateCheck, 5_000L)
    }

    private val displayStateCheck = Runnable {
        val target = pickTargetDisplay()
        if (target == null) {
            if (overlayAttached) removeOverlay()
            // A display can temporarily disappear while DeX is switching modes.
            // Keep checking so the overlay can recover even if no later callback arrives.
            scheduleDisplayRetry()
        } else {
            if (overlayAttached && overlayDisplayId != target.displayId) removeOverlay()
            if (!overlayAttached && Settings.canDrawOverlays(this)) {
                createOverlay()
                if (overlayAttached) {
                    handler.removeCallbacks(ticker)
                    handler.post(ticker)
                } else {
                    // Display enumeration can settle shortly after DeX connects.
                    // Retry a failed attach instead of waiting for another display event.
                    scheduleDisplayRetry()
                }
            }
        }
    }

    private fun createNotificationChannel() {
        val channel = NotificationChannel("dex_monitor", "DeX Monitor", NotificationManager.IMPORTANCE_LOW)
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    private fun buildNotification(): Notification {
        val stopIntent = Intent(this, MonitorService::class.java).setAction(ACTION_STOP)
        val stopPending = PendingIntent.getService(
            this, 42, stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val openPending = PendingIntent.getActivity(
            this, 40,
            Intent(this, MonitorActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val cleanPending = PendingIntent.getService(
            this, 43,
            Intent(this, MonitorService::class.java).setAction(ACTION_CLEAN),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return Notification.Builder(this, "dex_monitor")
            .setContentTitle("DeX Monitor đang chạy")
            .setContentText("Chạm để mở cửa sổ giám sát")
            .setSmallIcon(android.R.drawable.ic_menu_info_details)
            .setContentIntent(openPending)
            .addAction(android.R.drawable.ic_menu_view, "Mở giám sát", openPending)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Dọn app nền", cleanPending)
            .addAction(android.R.drawable.ic_media_pause, "Dừng", stopPending)
            .setOngoing(true)
            .build()
    }

    private fun dp(v: Int) = (v * density).roundToInt()

    private fun showMediaControls(packageName: String?) {
        activeMediaPackage = packageName
        val supported = packageName != null &&
            (packageName in MEDIA_PACKAGES || MediaSessionBridge.activeController?.packageName == packageName)
        mediaControls?.visibility = if (supported) View.VISIBLE else View.GONE
        if (supported) refreshMediaControls()
    }

    private fun refreshMediaControls() {
        val packageName = activeMediaPackage
        val appName = when (packageName) {
            SoundProfileController.YOUTUBE_PACKAGE -> "YOUTUBE"
            "com.spotify.music" -> "SPOTIFY"
            "com.sec.android.app.music" -> "SAMSUNG MUSIC"
            "com.google.android.apps.youtube.music" -> "YOUTUBE MUSIC"
            "com.google.android.youtube music" -> "YOUTUBE MUSIC"
            "com.vanced.android.youtube", "app.revanced.android.youtube" -> "YOUTUBE"
            "org.videolan.vlc" -> "VLC"
            "com.soundcloud.android" -> "SOUNDCLOUD"
            "com.apple.android.music" -> "APPLE MUSIC"
            "deezer.android.app" -> "DEEZER"
            "com.amazon.mp3" -> "AMAZON MUSIC"
            else -> "TRÌNH PHÁT NHẠC"
        }
        mediaAppLabel?.text = "♫  $appName"
        mediaStatus?.let { it.setTextColor(if (MediaSessionBridge.activeController != null) Color.rgb(116, 222, 200) else Color.rgb(255, 192, 112)) }
        val selected = SoundProfileController.selected(this)
        val labels = mapOf(
            SoundProfileController.STANDARD to "Standard",
            SoundProfileController.CUSTOM to "EQ",
            SoundProfileController.SURROUND to "Vòm",
            SoundProfileController.GAME to "Game",
            SoundProfileController.CINEMA to "Cinema",
            SoundProfileController.BALLAD to "Ballad"
        )
        val keys = SoundProfileController.profileNames.keys.toList()
        val row = mediaProfileRow
        if (row != null) {
            keys.forEachIndexed { index, key ->
                val chip = row.getChildAt(index) as? TextView ?: return@forEachIndexed
                val active = key == selected
                chip.text = (if (active) "✓ " else "") + (labels[key] ?: key)
                chip.setTextColor(if (active) Color.WHITE else Color.rgb(190, 200, 216))
                chip.background = GradientDrawable().apply {
                    cornerRadius = dp(8).toFloat()
                    setColor(if (active) Color.rgb(43, 91, 126) else Color.rgb(30, 39, 54))
                    setStroke(dp(1), if (active) Color.rgb(86, 166, 220) else Color.rgb(57, 68, 86))
                }
            }
        }
        val auto = SoundProfileController.isAutoEnabled(this)
        mediaAutoLabel?.text = if (auto) "TỰ ĐỘNG: BẬT" else "TỰ ĐỘNG: TẮT"
        val hasSession = MediaSessionBridge.activeController != null
        mediaPlayButton?.isEnabled = MediaSessionBridge.canPlayPause()
        mediaPreviousButton?.isEnabled = MediaSessionBridge.canSkipPrevious()
        mediaNextButton?.isEnabled = MediaSessionBridge.canSkipNext()
        mediaPlayButton?.alpha = if (MediaSessionBridge.canPlayPause()) 1f else 0.35f
        mediaPreviousButton?.alpha = if (MediaSessionBridge.canSkipPrevious()) 1f else 0.35f
        mediaNextButton?.alpha = if (MediaSessionBridge.canSkipNext()) 1f else 0.35f
        mediaProgress?.isEnabled = hasSession && MediaSessionBridge.canSeek()
        val enabledListeners = Settings.Secure.getString(contentResolver, "enabled_notification_listeners").orEmpty()
        val listenerAccess = packageName?.let { enabledListeners.contains(it) } ?: false
        mediaStatus?.text = when {
            !listenerAccess -> "CẦN CẤP QUYỀN · Chạm để bật Truy cập thông báo."
            !hasSession -> "Đang chờ YouTube hoặc ứng dụng nhạc mở MediaSession."
            else -> "ĐÃ KẾT NỐI · Play ${if (MediaSessionBridge.canPlayPause()) "✓" else "—"}  |  Lùi ${if (MediaSessionBridge.canSkipPrevious()) "✓" else "—"}  |  Tiếp ${if (MediaSessionBridge.canSkipNext()) "✓" else "—"}  |  Tua ${if (MediaSessionBridge.canSeek()) "✓" else "—"}"
        }
    }

    private fun loadEqSliders() {
        val levels = SoundProfileController.customLevels(this)
        eqSeekBars.forEachIndexed { index, seek ->
            seek.progress = levels.getOrElse(index) { 0 } + 15
            eqValueLabels.getOrNull(index)?.text = "${seek.progress - 15} dB"
        }
    }

    private fun updateMediaProgress(positionMs: Long) {
        val duration = mediaDurationMs
        if (duration <= 0L) {
            mediaProgress?.isEnabled = false
            mediaTime?.text = "0:00 / --:--"
            return
        }
        mediaProgress?.isEnabled = MediaSessionBridge.activeController != null && MediaSessionBridge.canSeek()
        if (!userSeeking) mediaProgress?.progress = (positionMs.coerceIn(0L, duration) * 1000L / duration).toInt()
        fun time(ms: Long): String {
            val total = (ms / 1000L).toInt()
            return String.format(Locale.US, "%d:%02d", total / 60, total % 60)
        }
        mediaTime?.text = time(positionMs) + " / " + time(duration)
    }

    override fun onDestroy() {
        handler.removeCallbacks(displayStateCheck)
        removeOverlay()
        if (displayListenerRegistered) {
            try { displayManager.unregisterDisplayListener(displayListener) } catch (_: Exception) { }
            displayListenerRegistered = false
        }
        try { unregisterReceiver(screenReceiver) } catch (_: Exception) { }
        try { unregisterReceiver(mediaReceiver) } catch (_: Exception) { }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val ACTION_STOP = "com.thienbach.dexmonitor.STOP"
        const val ACTION_CLEAN = "com.thienbach.dexmonitor.CLEAN"
        const val ACTION_REFRESH = "com.thienbach.dexmonitor.REFRESH"
        const val ACTION_MEDIA_APP_CHANGED = "com.thienbach.dexmonitor.MEDIA_APP_CHANGED"
        const val ACTION_MEDIA_SESSION_CHANGED = "com.thienbach.dexmonitor.MEDIA_SESSION_CHANGED"
        const val EXTRA_MEDIA_PACKAGE = "media_package"
        const val EXTRA_MEDIA_TITLE = "media_title"
        const val EXTRA_MEDIA_ARTIST = "media_artist"
        const val EXTRA_MEDIA_PLAYING = "media_playing"
        const val EXTRA_MEDIA_DURATION = "media_duration"
        const val EXTRA_MEDIA_POSITION = "media_position"
        const val EXTRA_MEDIA_ACTIONS = "media_actions"
        private val MEDIA_PACKAGES = setOf(
            "com.google.android.youtube", "com.spotify.music", "com.sec.android.app.music",
            "com.google.android.apps.youtube.music", "com.vanced.android.youtube",
            "app.revanced.android.youtube", "org.videolan.vlc", "com.soundcloud.android",
            "com.apple.android.music", "deezer.android.app", "com.amazon.mp3"
        )
    }
}
