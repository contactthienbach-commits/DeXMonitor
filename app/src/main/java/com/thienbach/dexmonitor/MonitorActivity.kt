package com.thienbach.dexmonitor

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.net.TrafficStats
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.StatFs
import android.os.storage.StorageManager
import android.provider.Settings
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextUtils
import android.text.style.ForegroundColorSpan
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * DeX Monitor: a compact portrait dashboard that fits one screen and never moves.
 * Hovering (mouse) or clicking a block opens a detail flyout right next to that block, as an overlay,
 * so the layout never shifts. Short windows collapse into a one-line bar.
 */
class MonitorActivity : Activity() {
    private enum class Focus { CPU, RAM, TEMP, BAT, NET, CORES, APPS, STORAGE }

    private data class StorageRow(val label: String, val text: String, val used: Float)

    private val handler = Handler(Looper.getMainLooper())
    private lateinit var statsReader: StatsReader
    private lateinit var appUsageReader: AppUsageReader

    // structure
    private lateinit var scroll: ScrollView
    private lateinit var miniText: TextView
    private lateinit var full: LinearLayout
    private lateinit var coreCard: LinearLayout
    private lateinit var appCard: LinearLayout
    private lateinit var storageCard: LinearLayout
    private var isMini = false
    private var isMedium = false

    // header
    private lateinit var statusDot: TextView
    private lateinit var statusText: TextView
    private lateinit var statusSub: TextView

    // gauges
    private lateinit var cpuGauge: RingGaugeView
    private lateinit var ramGauge: RingGaugeView
    private lateinit var tempGauge: RingGaugeView
    private lateinit var batGauge: RingGaugeView
    private lateinit var cpuCaption: TextView
    private lateinit var ramCaption: TextView
    private lateinit var tempCaption: TextView
    private lateinit var batCaption: TextView

    // network, chart, cores
    private lateinit var downValue: TextView
    private lateinit var upValue: TextView
    private lateinit var downSpark: SparkView
    private lateinit var upSpark: SparkView
    private lateinit var cpuLegend: TextView
    private lateinit var ramLegend: TextView
    private lateinit var historyChart: MiniHistoryView
    private lateinit var coreBars: CoreBarsView

    // compact lists
    private lateinit var appList: LinearLayout
    private lateinit var storageList: LinearLayout

    // state
    private var lastStats: MonitorStats? = null
    private var lastUsedMb: Long? = null
    private var lastApps: List<Pair<String, Long>> = emptyList()
    private var appsPermission = false
    private var lastStorage: List<StorageRow> = emptyList()
    private val tempHistory = ArrayDeque<Float>()
    private val downHistory = ArrayDeque<Float>()
    private val upHistory = ArrayDeque<Float>()
    private var lastUsageRefresh = 0L
    private var running = false

    // hover / flyout
    private var hovered: Focus? = null
    private var pinned: Focus? = null
    private val anchors = HashMap<Focus, View>()
    private val savedBackgrounds = HashMap<View, Drawable?>()
    private var popup: PopupWindow? = null
    private var popupFocus: Focus? = null
    private var popupUpdater: ((MonitorStats) -> Unit)? = null
    private val applyPopupTask = Runnable { applyPopup() }

    private val ticker = object : Runnable {
        override fun run() {
            if (!running) return
            val s = try { statsReader.read() } catch (_: Exception) { null }
            if (s != null) render(s)
            handler.postDelayed(this, 1000L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = "DeX Monitor"
        statsReader = StatsReader(this)
        appUsageReader = AppUsageReader(this)
        setContentView(buildUi())
    }

    override fun onStart() {
        super.onStart()
        running = true
        lastUsageRefresh = 0L
        handler.removeCallbacks(ticker)
        handler.post(ticker)
    }

    override fun onStop() {
        running = false
        handler.removeCallbacks(ticker)
        handler.removeCallbacks(applyPopupTask)
        hovered = null
        hidePopup()
        updateHighlights()
        super.onStop()
    }

    // ------------------------------------------------------------------ rendering

    private fun render(s: MonitorStats) {
        lastStats = s
        lastUsedMb = s.ramUsedMb
        val soc = s.socTempC
        if (soc != null) {
            tempHistory.addLast(soc)
            while (tempHistory.size > 120) tempHistory.removeFirst()
        }
        downHistory.addLast(s.downMbps ?: 0f)
        upHistory.addLast(s.upMbps ?: 0f)
        while (downHistory.size > 60) downHistory.removeFirst()
        while (upHistory.size > 60) upHistory.removeFirst()
        val approx = if (s.cpuEstimated) "~" else ""

        // gauges
        val cpuP = s.cpuPercent
        val cpuText = if (cpuP != null) "$approx$cpuP%" else "N/A"
        cpuGauge.set((cpuP ?: 0) / 100f, loadColor(cpuP ?: 0, BLUE), cpuText, "CPU")
        cpuCaption.text = if (s.cpuEstimated) "ước lượng" else "mức tải"

        val ramPercent = if (s.ramTotalMb > 0L) ((s.ramUsedMb * 100L) / s.ramTotalMb).toInt() else 0
        ramGauge.set(ramPercent / 100f, loadColor(ramPercent, PURPLE), "$ramPercent%", "RAM")
        ramCaption.text = String.format(Locale.US, "%.1f/%.1f GB", s.ramUsedMb / 1024.0, s.ramTotalMb / 1024.0)

        val mainTemp = s.socTempC ?: s.batteryTempC
        val tempText = if (mainTemp != null) "${StatsReader.fmt(mainTemp)}°" else "N/A"
        tempGauge.set(((mainTemp ?: 20f) - 20f) / 60f, tempRingColor(s.socTempC, s.batteryTempC), tempText, "NHIỆT ĐỘ")
        if (s.thermalLevel in 0..6) {
            tempCaption.text = "${s.thermal} ${s.thermalLevel}/6"
            tempCaption.setTextColor(thermalColor(s.thermalLevel))
        } else {
            tempCaption.text = "chip"
            tempCaption.setTextColor(MUTED)
        }

        val batP = s.batteryPercent
        batGauge.set((batP ?: 0) / 100f, batteryColor(batP), if (batP != null) "$batP%" else "N/A", "PIN")
        batCaption.text = shortCharge(s.charging)

        // verdict
        val v = verdict(s, ramPercent)
        statusDot.setTextColor(v.first)
        statusText.text = v.second
        val free = s.ramTotalMb - s.ramUsedMb
        statusSub.text = String.format(Locale.US, "RAM còn trống %.1f GB", free / 1024.0) +
            (if (mainTemp != null) " · chip ${StatsReader.fmt(mainTemp)}°C" else "")

        // network + chart + cores
        downValue.text = "↓ " + (s.downMbps?.let { String.format(Locale.US, "%.1f", it) } ?: "N/A") + " Mbps"
        upValue.text = "↑ " + (s.upMbps?.let { String.format(Locale.US, "%.1f", it) } ?: "N/A") + " Mbps"
        downSpark.add(s.downMbps)
        upSpark.add(s.upMbps)
        historyChart.addSample(cpuP, ramPercent)
        cpuLegend.text = "●  CPU " + (if (cpuP != null) "$approx$cpuP%" else "N/A")
        ramLegend.text = "●  RAM $ramPercent%"
        coreBars.set(parseClocks(s.cpuCoreClocks))

        updateMini(cpuText, cpuP, ramPercent, tempText, batP, s)

        val now = System.currentTimeMillis()
        if (now - lastUsageRefresh >= 15_000L) {
            lastUsageRefresh = now
            refreshApps()
            refreshStorage()
        }
        if (popup?.isShowing == true) popupUpdater?.invoke(s)
    }

    private fun parseClocks(raw: String): List<Int> =
        Regex("(\\d+):(\\d+)").findAll(raw).map { it.groupValues[2].toInt() }.toList()

    private fun tempTrend(): Float? =
        if (tempHistory.size >= 30) tempHistory.last() - tempHistory.first() else null

    private fun shortCharge(label: String): String = when {
        label.contains("giữ pin") -> "giữ pin"
        label.contains("Đang sạc") -> "đang sạc"
        label.contains("xả") -> "đang xả"
        label.contains("đầy") -> "đầy"
        else -> " "
    }

    private fun verdict(s: MonitorStats, ramPercent: Int): Pair<Int, String> {
        val soc = s.socTempC ?: 0f
        val batt = s.batteryTempC ?: 0f
        val cpu = s.cpuPercent ?: 0
        return when {
            soc >= 70f || batt >= 45f || s.thermalLevel >= 4 -> RED to "Máy đang nóng, nên làm mát"
            ramPercent >= 90 -> RED to "Sắp hết RAM, nên đóng bớt app"
            ramPercent >= 80 || (!s.cpuEstimated && cpu >= 85) -> AMBER to "Máy hơi nặng"
            soc >= 60f -> AMBER to "Chip hơi ấm"
            else -> GREEN to "Máy đang chạy mượt"
        }
    }

    private fun updateMini(cpuText: String, cpuP: Int?, ramPercent: Int, tempText: String, batP: Int?, s: MonitorStats) {
        val sb = SpannableStringBuilder()
        fun part(text: String, color: Int) {
            val start = sb.length
            sb.append(text)
            sb.setSpan(ForegroundColorSpan(color), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            sb.append("      ")
        }
        part("CPU $cpuText", loadColor(cpuP ?: 0, BLUE))
        part("RAM $ramPercent%", loadColor(ramPercent, PURPLE))
        part("$tempText C", tempRingColor(s.socTempC, s.batteryTempC))
        part("PIN " + (if (batP != null) "$batP%" else "N/A"), batteryColor(batP))
        val down = s.downMbps?.let { String.format(Locale.US, "%.1f", it) } ?: "N/A"
        val up = s.upMbps?.let { String.format(Locale.US, "%.1f", it) } ?: "N/A"
        part("↓ $down  ↑ $up Mbps", MUTED)
        miniText.text = sb
    }

    // ------------------------------------------------------------------ apps + storage

    private fun refreshApps() {
        appsPermission = appUsageReader.hasPermission()
        appList.removeAllViews()
        if (!appsPermission) {
            lastApps = emptyList()
            appList.addView(infoText("Chạm để cấp quyền Usage Access và xem app dùng nhiều."))
            return
        }
        val items = appUsageReader.topRecentApps(5)
        lastApps = items.map { it.label to it.minutes }
        if (lastApps.isEmpty()) {
            appList.addView(infoText("Chưa có dữ liệu 24 giờ gần nhất."))
            return
        }
        val top = max(1L, lastApps.maxOf { it.second })
        for (item in lastApps.take(3)) addBarRow(appList, item.first, formatMinutes(item.second), item.second.toFloat() / top.toFloat(), BLUE, 12f)
    }

    private fun addBarRow(parent: LinearLayout, label: String, value: String, fraction: Float, color: Int, size: Float) {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        row.addView(TextView(this).apply {
            text = label
            textSize = size
            setTextColor(TEXT)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }, LinearLayout.LayoutParams(0, -2, 1f))
        row.addView(TextView(this).apply {
            text = value
            textSize = size - 1f
            setTextColor(MUTED)
        })
        parent.addView(row, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })
        val bar = ThinBarView(this)
        bar.set(fraction, color)
        parent.addView(bar, LinearLayout.LayoutParams(-1, dp(3)).apply { topMargin = dp(3) })
    }

    private fun formatMinutes(m: Long): String =
        if (m >= 60L) "${m / 60} giờ ${m % 60} phút" else "$m phút"

    private fun usedFraction(avail: Long, total: Long): Float =
        if (total > 0L) (1.0 - avail.toDouble() / total.toDouble()).toFloat() else 0f

    private fun fmtStorage(avail: Long, total: Long): String {
        val gb = 1024.0 * 1024.0 * 1024.0
        return String.format(Locale.US, "%.0f GB trống / %.0f GB", avail / gb, total / gb)
    }

    private fun readStorage(): List<StorageRow> {
        val rows = ArrayList<StorageRow>()
        try {
            val st = StatFs(Environment.getDataDirectory().path)
            rows.add(StorageRow("Bộ nhớ trong", fmtStorage(st.availableBytes, st.totalBytes), usedFraction(st.availableBytes, st.totalBytes)))
        } catch (_: Exception) { }
        if (Build.VERSION.SDK_INT >= 30) {
            try {
                val sm = getSystemService(StorageManager::class.java)
                for (vol in sm.storageVolumes) {
                    if (!vol.isRemovable || vol.state != Environment.MEDIA_MOUNTED) continue
                    val dir = vol.directory ?: continue
                    val st = StatFs(dir.path)
                    rows.add(StorageRow(vol.getDescription(this), fmtStorage(st.availableBytes, st.totalBytes), usedFraction(st.availableBytes, st.totalBytes)))
                }
            } catch (_: Exception) { }
        }
        return rows
    }

    private fun refreshStorage() {
        lastStorage = readStorage()
        storageList.removeAllViews()
        if (lastStorage.isEmpty()) {
            storageList.addView(infoText("Không đọc được dung lượng."))
            return
        }
        for (r in lastStorage) addBarRow(storageList, r.label, r.text, r.used, if (r.used >= 0.9f) RED else if (r.used >= 0.75f) AMBER else GREEN, 12f)
    }

    // ------------------------------------------------------------------ hover flyout

    private fun focusable(view: View, f: Focus, onClick: (() -> Unit)? = null) {
        anchors[f] = view
        view.isClickable = true
        view.setOnClickListener {
            if (onClick != null) onClick()
            pinned = if (pinned == f) null else f
            focusChanged()
        }
        view.setOnHoverListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_HOVER_ENTER -> {
                    hovered = f
                    focusChanged()
                }
                MotionEvent.ACTION_HOVER_EXIT -> {
                    if (hovered == f) hovered = null
                    focusChanged()
                }
            }
            false
        }
    }

    private fun focusChanged() {
        updateHighlights()
        handler.removeCallbacks(applyPopupTask)
        handler.postDelayed(applyPopupTask, 110L)
    }

    private fun updateHighlights() {
        val active = hovered ?: pinned
        for ((f, v) in anchors) {
            if (f == active) {
                if (!savedBackgrounds.containsKey(v)) savedBackgrounds[v] = v.background
                v.background = roundRect(CARD_HI, 14, Color.rgb(78, 112, 170))
            } else if (savedBackgrounds.containsKey(v)) {
                v.background = savedBackgrounds.remove(v)
            }
        }
    }

    private fun hidePopup() {
        try { popup?.dismiss() } catch (_: Exception) { }
        popup = null
        popupFocus = null
        popupUpdater = null
    }

    private fun applyPopup() {
        val f = hovered ?: pinned
        if (f == null) {
            hidePopup()
            return
        }
        if (popupFocus == f && popup?.isShowing == true) return
        showPopup(f)
    }

    private fun showPopup(f: Focus) {
        val s = lastStats ?: return
        val anchor = anchors[f] ?: return
        hidePopup()
        val content = buildPopupContent(f)
        popupUpdater?.invoke(s)
        val width = min(scroll.width - dp(16), dp(460))
        if (width <= 0) return
        content.measure(
            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        )
        val h = content.measuredHeight
        val loc = IntArray(2)
        anchor.getLocationInWindow(loc)
        val roomBelow = scroll.height - (loc[1] + anchor.height)
        val roomAbove = loc[1]
        val below = roomBelow >= h + dp(6) || roomBelow >= roomAbove
        val xOff = -loc[0] + max(0, (scroll.width - width) / 2)
        val yOff = if (below) dp(4) else -(anchor.height + h + dp(4))
        val p = PopupWindow(content, width, ViewGroup.LayoutParams.WRAP_CONTENT, false)
        p.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        p.isTouchable = false
        p.isFocusable = false
        p.isOutsideTouchable = false
        try {
            p.showAsDropDown(anchor, xOff, yOff)
            popup = p
            popupFocus = f
        } catch (_: Exception) {
            popup = null
            popupFocus = null
        }
    }

    private fun popupFrame(titleText: String, accent: Int): LinearLayout {
        val frame = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(14))
            background = roundRect(Color.rgb(22, 30, 48), 16, (accent and 0x00FFFFFF) or 0xCC000000.toInt())
        }
        frame.addView(TextView(this).apply {
            text = titleText
            textSize = 11f
            letterSpacing = 0.08f
            setTextColor(accent)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        })
        return frame
    }

    private fun bigValueRow(parent: LinearLayout, accent: Int): Pair<TextView, TextView> {
        val head = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.BOTTOM
        }
        val big = TextView(this).apply {
            textSize = 28f
            setTextColor(accent)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            maxLines = 1
        }
        val note = TextView(this).apply {
            textSize = 11.5f
            setTextColor(MUTED)
            setPadding(dp(10), 0, 0, dp(5))
        }
        head.addView(big)
        head.addView(note, LinearLayout.LayoutParams(0, -2, 1f))
        parent.addView(head, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) })
        return big to note
    }

    private fun keyRow(parent: LinearLayout, key: String): TextView {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        row.addView(TextView(this).apply {
            text = key
            textSize = 12f
            setTextColor(MUTED)
        }, LinearLayout.LayoutParams(0, -2, 1f))
        val value = TextView(this).apply {
            text = "N/A"
            textSize = 12f
            setTextColor(TEXT)
            gravity = Gravity.END
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }
        row.addView(value)
        parent.addView(row, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(7) })
        return value
    }

    private fun fmtGb(mb: Long): String = String.format(Locale.US, "%.1f GB", mb / 1024.0)

    private fun thermalMeaning(level: Int): String = when (level) {
        0 -> "không hạn chế gì."
        1 -> "hạn chế nhẹ, chưa ảnh hưởng."
        2 -> "hạn chế vừa, ít ảnh hưởng."
        3 -> "hạn chế mạnh, trải nghiệm có thể bị ảnh hưởng."
        4 -> "đã giảm tối đa hiệu năng."
        5 -> "đang tắt bớt thành phần."
        else -> "cần tắt máy ngay."
    }

    private fun buildPopupContent(f: Focus): LinearLayout {
        popupUpdater = null
        return when (f) {
            Focus.CPU -> cpuPopup()
            Focus.RAM -> ramPopup()
            Focus.TEMP -> tempPopup()
            Focus.BAT -> batPopup()
            Focus.NET -> netPopup()
            Focus.CORES -> coresPopup()
            Focus.APPS -> appsPopup()
            Focus.STORAGE -> storagePopup()
        }
    }

    private fun cpuPopup(): LinearLayout {
        val frame = popupFrame("CPU", BLUE)
        val head = bigValueRow(frame, BLUE)
        val cores = CoreBarsView(this)
        frame.addView(cores, LinearLayout.LayoutParams(-1, dp(66)).apply { topMargin = dp(8) })
        val gpu = keyRow(frame, "GPU")
        popupUpdater = { s ->
            head.first.text = s.cpuPercent?.let { "${if (s.cpuEstimated) "~" else ""}$it%" } ?: "N/A"
            head.second.text = if (s.cpuEstimated) "ước lượng từ xung nhịp\n(Android không cho app đọc tải thật)" else "mức tải"
            cores.set(parseClocks(s.cpuCoreClocks))
            gpu.text = s.gpu + (s.gpuMhz?.let { " · $it MHz" } ?: "") + (s.gpuLoadPercent?.let { " · $it%" } ?: "")
        }
        return frame
    }

    private fun ramPopup(): LinearLayout {
        val frame = popupFrame("RAM", PURPLE)
        val head = bigValueRow(frame, PURPLE)
        val stack = StackBarView(this)
        frame.addView(stack, LinearLayout.LayoutParams(-1, dp(10)).apply { topMargin = dp(8) })
        val used = keyRow(frame, "●  Đang dùng")
        val avail = keyRow(frame, "●  Còn trống dùng ngay")
        val cache = keyRow(frame, "Bộ nhớ đệm (tự giải phóng)")
        val swap = keyRow(frame, "RAM ảo (swap)")
        used.setTextColor(PURPLE)
        avail.setTextColor(GREEN)
        popupUpdater = { s ->
            val total = max(1L, s.ramTotalMb).toFloat()
            val pct = (s.ramUsedMb * 100L / max(1L, s.ramTotalMb)).toInt()
            head.first.text = "$pct%"
            head.second.text = "${fmtGb(s.ramUsedMb)} / ${fmtGb(s.ramTotalMb)}"
            stack.set(listOf(s.ramUsedMb / total, (s.ramTotalMb - s.ramUsedMb) / total), listOf(PURPLE, GREEN_DIM))
            used.text = fmtGb(s.ramUsedMb)
            avail.text = fmtGb(s.ramTotalMb - s.ramUsedMb)
            cache.text = s.cachedMb?.let { fmtGb(it) } ?: "N/A"
            val swapTotal = s.swapTotalMb
            swap.text = when {
                swapTotal == null -> "N/A"
                swapTotal <= 0L -> "không dùng"
                else -> "${fmtGb(s.swapUsedMb ?: 0L)} / ${fmtGb(swapTotal)}"
            }
        }
        return frame
    }

    private fun tempPopup(): LinearLayout {
        val frame = popupFrame("NHIỆT ĐỘ", AMBER)
        val head = bigValueRow(frame, AMBER)
        val soc = keyRow(frame, "Chip (SoC)")
        val socBar = ThinBarView(this)
        frame.addView(socBar, LinearLayout.LayoutParams(-1, dp(4)).apply { topMargin = dp(4) })
        val batt = keyRow(frame, "Pin")
        val battBar = ThinBarView(this)
        frame.addView(battBar, LinearLayout.LayoutParams(-1, dp(4)).apply { topMargin = dp(4) })
        val strip = LevelStripView(this)
        frame.addView(strip, LinearLayout.LayoutParams(-1, dp(16)).apply { topMargin = dp(12) })
        val sys = TextView(this).apply {
            textSize = 11.5f
            setTextColor(TEXT)
            setPadding(0, dp(6), 0, 0)
        }
        frame.addView(sys)
        popupUpdater = { s ->
            val main = s.socTempC ?: s.batteryTempC
            head.first.text = if (main != null) "${StatsReader.fmt(main)}°C" else "N/A"
            val d = tempTrend()
            head.second.text = if (d == null) "đang thu thập xu hướng..." else String.format(Locale.US, "%+.1f°C so với ~2 phút trước", d)
            soc.text = s.socTempC?.let { "${StatsReader.fmt(it)}°C" } ?: "N/A"
            batt.text = s.batteryTempC?.let { "${StatsReader.fmt(it)}°C" } ?: "N/A"
            socBar.set(((s.socTempC ?: 20f) - 20f) / 60f, tempColorSoc(s.socTempC))
            battBar.set(((s.batteryTempC ?: 20f) - 20f) / 40f, tempColorBatt(s.batteryTempC))
            strip.set(s.thermalLevel)
            sys.text = if (s.thermalLevel in 0..6) "Hệ thống báo: ${s.thermal} (${s.thermalLevel}/6), ${thermalMeaning(s.thermalLevel)}" else "Hệ thống không báo mức nhiệt."
        }
        return frame
    }

    private fun batPopup(): LinearLayout {
        val frame = popupFrame("PIN", GREEN)
        val head = bigValueRow(frame, GREEN)
        val bar = ThinBarView(this)
        frame.addView(bar, LinearLayout.LayoutParams(-1, dp(6)).apply { topMargin = dp(8) })
        val current = keyRow(frame, "Dòng")
        val power = keyRow(frame, "Công suất")
        val note = TextView(this).apply {
            textSize = 11.5f
            setTextColor(MUTED)
            setPadding(0, dp(6), 0, 0)
        }
        frame.addView(note)
        popupUpdater = { s ->
            head.first.text = "${s.batteryPercent ?: 0}%"
            head.second.text = s.charging
            bar.set((s.batteryPercent ?: 0) / 100f, batteryColor(s.batteryPercent))
            current.text = s.currentMa?.let { "$it mA" } ?: "N/A"
            power.text = s.powerW?.let { "${StatsReader.fmt(it)} W" } ?: "N/A"
            note.text = if (s.charging.contains("giữ pin")) "Máy đang cắm điện nhưng tạm dừng sạc, thường do Bảo vệ pin." else " "
        }
        return frame
    }

    private fun netPopup(): LinearLayout {
        val frame = popupFrame("MẠNG", GREEN)
        val down = keyRow(frame, "↓ Tải xuống")
        val up = keyRow(frame, "↑ Tải lên")
        val peak = keyRow(frame, "Đỉnh trong 1 phút")
        val total = keyRow(frame, "Tổng từ lúc bật máy")
        down.setTextColor(GREEN)
        up.setTextColor(BLUE)
        popupUpdater = { s ->
            down.text = s.downMbps?.let { String.format(Locale.US, "%.1f Mbps", it) } ?: "N/A"
            up.text = s.upMbps?.let { String.format(Locale.US, "%.1f Mbps", it) } ?: "N/A"
            val pd = downHistory.maxOrNull() ?: 0f
            val pu = upHistory.maxOrNull() ?: 0f
            peak.text = String.format(Locale.US, "↓ %.1f · ↑ %.1f Mbps", pd, pu)
            val rx = TrafficStats.getTotalRxBytes()
            val tx = TrafficStats.getTotalTxBytes()
            val gb = 1024.0 * 1024.0 * 1024.0
            total.text = if (rx >= 0L && tx >= 0L) String.format(Locale.US, "↓ %.2f · ↑ %.2f GB", rx / gb, tx / gb) else "N/A"
        }
        return frame
    }

    private fun coresPopup(): LinearLayout {
        val frame = popupFrame("XUNG NHỊP TỪNG NHÂN · MHz", BLUE)
        val cores = CoreBarsView(this)
        frame.addView(cores, LinearLayout.LayoutParams(-1, dp(86)).apply { topMargin = dp(8) })
        val high = keyRow(frame, "Cao nhất")
        val low = keyRow(frame, "Thấp nhất")
        popupUpdater = { s ->
            val clocks = parseClocks(s.cpuCoreClocks)
            cores.set(clocks)
            high.text = clocks.maxOrNull()?.let { "$it MHz" } ?: "N/A"
            low.text = clocks.minOrNull()?.let { "$it MHz" } ?: "N/A"
        }
        return frame
    }

    private fun appsPopup(): LinearLayout {
        val frame = popupFrame("APP DÙNG NHIỀU · 24 GIỜ", BLUE)
        if (!appsPermission) {
            frame.addView(infoText("Bấm vào ô này để cấp quyền Usage Access."))
            return frame
        }
        if (lastApps.isEmpty()) {
            frame.addView(infoText("Chưa có dữ liệu."))
            return frame
        }
        val top = max(1L, lastApps.maxOf { it.second })
        for (item in lastApps) addBarRow(frame, item.first, formatMinutes(item.second), item.second.toFloat() / top.toFloat(), BLUE, 12.5f)
        return frame
    }

    private fun storagePopup(): LinearLayout {
        val frame = popupFrame("LƯU TRỮ", GREEN)
        if (lastStorage.isEmpty()) {
            frame.addView(infoText("Không đọc được dung lượng."))
            return frame
        }
        for (r in lastStorage) addBarRow(frame, r.label, r.text, r.used, if (r.used >= 0.9f) RED else if (r.used >= 0.75f) AMBER else GREEN, 12.5f)
        frame.addView(infoText("Ổ USB cắm vào hub sẽ hiện ở đây nếu máy nhận."))
        return frame
    }

    // ------------------------------------------------------------------ actions

    private fun cleanNow() {
        val before = lastUsedMb
        BackgroundCleaner.clean(this)
        Toast.makeText(this, "Đang dọn app chạy nền...", Toast.LENGTH_SHORT).show()
        handler.postDelayed({
            val after = try { statsReader.read().ramUsedMb } catch (_: Exception) { null }
            val freed = if (before != null && after != null) max(0L, before - after) else null
            val msg = when {
                freed == null -> "Đã gửi lệnh dọn."
                freed >= 100L -> "Đã giải phóng khoảng $freed MB RAM."
                else -> "Không có nhiều để dọn (khoảng $freed MB). App đang hiện trên màn hình không bị đóng."
            }
            Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
        }, 2500L)
    }

    // ------------------------------------------------------------------ colours

    private fun loadColor(percent: Int, base: Int): Int = when {
        percent >= 90 -> RED
        percent >= 75 -> AMBER
        else -> base
    }

    private fun tempColorSoc(c: Float?): Int = when {
        c == null -> DIM
        c >= 70f -> RED
        c >= 60f -> AMBER
        else -> GREEN
    }

    private fun tempColorBatt(c: Float?): Int = when {
        c == null -> DIM
        c >= 45f -> RED
        c >= 42f -> AMBER
        else -> GREEN
    }

    private fun tempRingColor(soc: Float?, batt: Float?): Int {
        val a = tempColorSoc(soc)
        val b = tempColorBatt(batt)
        return when {
            a == RED || b == RED -> RED
            a == AMBER || b == AMBER -> AMBER
            else -> GREEN
        }
    }

    private fun batteryColor(p: Int?): Int = when {
        p == null -> GREEN
        p <= 15 -> RED
        p <= 30 -> AMBER
        else -> GREEN
    }

    private fun thermalColor(level: Int): Int = when (level) {
        0 -> GREEN
        1 -> TEAL
        2 -> YELLOW
        3 -> AMBER
        else -> RED
    }

    // ------------------------------------------------------------------ layout helpers

    private fun dp(v: Int) = (v * resources.displayMetrics.density).roundToInt()

    private fun roundRect(fill: Int, radiusDp: Int, strokeColor: Int): GradientDrawable =
        GradientDrawable().apply {
            setColor(fill)
            cornerRadius = dp(radiusDp).toFloat()
            setStroke(dp(1), strokeColor)
        }

    private fun card(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(12), dp(10), dp(12), dp(10))
        background = roundRect(CARD, 14, STROKE)
    }

    private fun sectionTitle(label: String): TextView = TextView(this).apply {
        text = label
        textSize = 10f
        letterSpacing = 0.08f
        setTextColor(MUTED)
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
    }

    private fun infoText(message: String): TextView = TextView(this).apply {
        text = message
        textSize = 11.5f
        setTextColor(MUTED)
        setPadding(0, dp(6), 0, 0)
    }

    private fun gaugeColumn(parent: LinearLayout, f: Focus, last: Boolean): Triple<RingGaugeView, TextView, LinearLayout> {
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(2), dp(4), dp(2), dp(4))
        }
        val gauge = RingGaugeView(this)
        col.addView(gauge, LinearLayout.LayoutParams(-1, -2))
        val caption = TextView(this).apply {
            textSize = 10.5f
            setTextColor(MUTED)
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            text = " "
        }
        col.addView(caption, LinearLayout.LayoutParams(-1, -2))
        parent.addView(col, LinearLayout.LayoutParams(0, -2, 1f).apply { if (!last) rightMargin = dp(4) })
        focusable(col, f)
        return Triple(gauge, caption, col)
    }

    private fun buildUi(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), dp(8), dp(10), dp(10))
        }

        // mini bar (only in a short window)
        miniText = TextView(this).apply {
            textSize = 15f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            gravity = Gravity.CENTER_VERTICAL
            maxLines = 1
            setPadding(dp(4), dp(6), dp(4), dp(6))
            visibility = View.GONE
            text = "Đang đọc..."
        }
        root.addView(miniText, LinearLayout.LayoutParams(-1, -2))

        full = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(full, LinearLayout.LayoutParams(-1, -2))

        // ---- header: verdict + clean button ----
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        statusDot = TextView(this).apply {
            text = "●"
            textSize = 20f
            setTextColor(GREEN)
        }
        header.addView(statusDot)
        val statusCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        statusText = TextView(this).apply {
            text = "Đang đọc..."
            textSize = 14.5f
            setTextColor(TEXT)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        statusSub = TextView(this).apply {
            text = " "
            textSize = 11f
            setTextColor(MUTED)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        statusCol.addView(statusText)
        statusCol.addView(statusSub)
        header.addView(statusCol, LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = dp(8) })
        val clean = TextView(this).apply {
            text = "🧹 Dọn"
            textSize = 12.5f
            setTextColor(AMBER)
            gravity = Gravity.CENTER
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setPadding(dp(12), dp(7), dp(12), dp(7))
            background = roundRect((AMBER and 0x00FFFFFF) or 0x1E000000, 18, (AMBER and 0x00FFFFFF) or 0x99000000.toInt())
            isClickable = true
            setOnClickListener { cleanNow() }
        }
        header.addView(clean)
        full.addView(header, LinearLayout.LayoutParams(-1, -2))

        // ---- hero: four gauges ----
        val hero = card()
        val gaugeRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val cpuCol = gaugeColumn(gaugeRow, Focus.CPU, false)
        val ramCol = gaugeColumn(gaugeRow, Focus.RAM, false)
        val tempCol = gaugeColumn(gaugeRow, Focus.TEMP, false)
        val batCol = gaugeColumn(gaugeRow, Focus.BAT, true)
        cpuGauge = cpuCol.first
        cpuCaption = cpuCol.second
        ramGauge = ramCol.first
        ramCaption = ramCol.second
        tempGauge = tempCol.first
        tempCaption = tempCol.second
        batGauge = batCol.first
        batCaption = batCol.second
        hero.addView(gaugeRow, LinearLayout.LayoutParams(-1, -2))
        full.addView(hero, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })

        // ---- network ----
        val netCard = card()
        val netRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        fun netColumn(color: Int, last: Boolean): Pair<TextView, SparkView> {
            val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            val value = TextView(this).apply {
                text = "N/A"
                textSize = 15f
                setTextColor(color)
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                maxLines = 1
            }
            col.addView(value)
            val spark = SparkView(this, color)
            col.addView(spark, LinearLayout.LayoutParams(-1, dp(24)).apply { topMargin = dp(3) })
            netRow.addView(col, LinearLayout.LayoutParams(0, -2, 1f).apply { if (!last) rightMargin = dp(12) })
            return value to spark
        }
        val down = netColumn(GREEN, false)
        val up = netColumn(BLUE, true)
        downValue = down.first
        downSpark = down.second
        upValue = up.first
        upSpark = up.second
        netCard.addView(netRow, LinearLayout.LayoutParams(-1, -2))
        focusable(netCard, Focus.NET)
        full.addView(netCard, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })

        // ---- history chart (fixed height, so nothing ever resizes) ----
        val chartCard = card()
        val chartHeader = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        chartHeader.addView(sectionTitle("CPU & RAM · 2 PHÚT"), LinearLayout.LayoutParams(0, -2, 1f))
        cpuLegend = TextView(this).apply {
            text = "●  CPU"
            textSize = 11f
            setTextColor(BLUE)
        }
        ramLegend = TextView(this).apply {
            text = "●  RAM"
            textSize = 11f
            setTextColor(PURPLE)
            setPadding(dp(10), 0, 0, 0)
        }
        chartHeader.addView(cpuLegend)
        chartHeader.addView(ramLegend)
        chartCard.addView(chartHeader)
        historyChart = MiniHistoryView(this)
        chartCard.addView(historyChart, LinearLayout.LayoutParams(-1, dp(96)).apply { topMargin = dp(4) })
        full.addView(chartCard, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })

        // ---- cores ----
        coreCard = card()
        coreCard.addView(sectionTitle("XUNG NHỊP TỪNG NHÂN · MHz"))
        coreBars = CoreBarsView(this)
        coreCard.addView(coreBars, LinearLayout.LayoutParams(-1, dp(52)).apply { topMargin = dp(6) })
        focusable(coreCard, Focus.CORES)
        full.addView(coreCard, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })

        // ---- apps ----
        appCard = card()
        appCard.addView(sectionTitle("APP DÙNG NHIỀU · 24 GIỜ"))
        appList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        appList.addView(infoText("Đang đọc..."))
        appCard.addView(appList)
        focusable(appCard, Focus.APPS) {
            if (!appsPermission) {
                try { startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)) } catch (_: Exception) { }
            }
        }
        full.addView(appCard, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })

        // ---- storage ----
        storageCard = card()
        storageCard.addView(sectionTitle("LƯU TRỮ"))
        storageList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        storageList.addView(infoText("Đang đọc..."))
        storageCard.addView(storageList)
        focusable(storageCard, Focus.STORAGE)
        full.addView(storageCard, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })

        full.addView(TextView(this).apply {
            text = "DeX Monitor 0.11 · rê chuột hoặc bấm vào một ô để xem chi tiết"
            textSize = 9.5f
            setTextColor(DIM)
            gravity = Gravity.CENTER
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })

        scroll = ScrollView(this).apply {
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(BG1, BG2))
            isFillViewport = true
            addView(root)
        }
        scroll.addOnLayoutChangeListener { _, _, top, _, bottom, _, _, _, _ ->
            val h = bottom - top
            val mini = h in 1 until dp(210)
            val medium = h in dp(210) until dp(700)
            if (mini != isMini || medium != isMedium) scroll.post { applyMode(mini, medium) }
        }
        return scroll
    }

    /** Mini: one-line bar. Medium (shorter window): hide the three list cards so everything still fits. */
    private fun applyMode(mini: Boolean, medium: Boolean) {
        isMini = mini
        isMedium = medium
        full.visibility = if (mini) View.GONE else View.VISIBLE
        miniText.visibility = if (mini) View.VISIBLE else View.GONE
        val listVisibility = if (medium) View.GONE else View.VISIBLE
        coreCard.visibility = listVisibility
        appCard.visibility = listVisibility
        storageCard.visibility = listVisibility
        if (mini || medium) {
            hovered = null
            hidePopup()
            updateHighlights()
        }
    }

    companion object {
        private val BG1 = Color.rgb(9, 13, 24)
        private val BG2 = Color.rgb(15, 22, 36)
        private val CARD = Color.rgb(20, 27, 43)
        private val CARD_HI = Color.rgb(27, 37, 60)
        private val STROKE = Color.rgb(31, 42, 61)
        private val TEXT = Color.rgb(236, 240, 247)
        private val MUTED = Color.rgb(142, 154, 175)
        private val DIM = Color.rgb(96, 106, 124)
        private val BLUE = Color.rgb(105, 180, 255)
        private val PURPLE = Color.rgb(190, 160, 255)
        private val GREEN = Color.rgb(110, 220, 150)
        private val GREEN_DIM = Color.argb(150, 110, 220, 150)
        private val TEAL = Color.rgb(120, 220, 200)
        private val YELLOW = Color.rgb(255, 214, 102)
        private val AMBER = Color.rgb(255, 176, 74)
        private val RED = Color.rgb(255, 99, 99)
    }
}
