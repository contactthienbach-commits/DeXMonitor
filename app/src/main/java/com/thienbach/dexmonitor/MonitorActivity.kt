package com.thienbach.dexmonitor

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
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
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * DeX Monitor: one compact portrait dashboard that fits a single screen.
 * Short values are always visible; hover (mouse) or click on any block to read the full detail in the inspector at the bottom.
 * Short windows collapse into a one-line bar.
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

    // status header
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

    // inspector
    private lateinit var inspectorTitle: TextView
    private lateinit var inspectorBody: TextView

    // state
    private var pinned: Focus? = null
    private var hovered: Focus? = null
    private var lastStats: MonitorStats? = null
    private var lastUsedMb: Long? = null
    private var lastApps: List<Pair<String, Long>> = emptyList()
    private var appsPermission = false
    private var lastStorage: List<StorageRow> = emptyList()
    private val tempHistory = ArrayDeque<Float>()
    private var lastUsageRefresh = 0L
    private var running = false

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
        val delta = tempTrend()
        tempCaption.text = when {
            s.socTempC == null -> "pin"
            delta == null -> "chip"
            delta >= 1f -> "chip ↗"
            delta <= -1f -> "chip ↘"
            else -> "chip →"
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
        refreshInspector()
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
        for (item in lastApps.take(3)) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            row.addView(TextView(this).apply {
                text = item.first
                textSize = 12f
                setTextColor(TEXT)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }, LinearLayout.LayoutParams(0, -2, 1f))
            row.addView(TextView(this).apply {
                text = formatMinutes(item.second)
                textSize = 11f
                setTextColor(MUTED)
            })
            appList.addView(row, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })
            val bar = ThinBarView(this)
            bar.set(item.second.toFloat() / top.toFloat(), BLUE)
            appList.addView(bar, LinearLayout.LayoutParams(-1, dp(3)).apply { topMargin = dp(3) })
        }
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
        for (r in lastStorage) {
            val line = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            line.addView(TextView(this).apply {
                text = r.label
                textSize = 12f
                setTextColor(TEXT)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }, LinearLayout.LayoutParams(0, -2, 1f))
            line.addView(TextView(this).apply {
                text = r.text
                textSize = 11f
                setTextColor(MUTED)
            })
            storageList.addView(line, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })
            val bar = ThinBarView(this)
            bar.set(r.used, if (r.used >= 0.9f) RED else if (r.used >= 0.75f) AMBER else GREEN)
            storageList.addView(bar, LinearLayout.LayoutParams(-1, dp(3)).apply { topMargin = dp(3) })
        }
    }

    // ------------------------------------------------------------------ inspector (hover / click detail)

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

    private fun refreshInspector() {
        val s = lastStats ?: return
        val focus = hovered ?: pinned
        var title = "Tổng quan"
        var color = TEXT
        var body = ""
        when (focus) {
            null -> {
                val free = s.ramTotalMb - s.ramUsedMb
                body = "RAM còn trống ${fmtGb(free)} · pin ${s.batteryPercent ?: 0}%" +
                    (s.socTempC?.let { " · chip ${StatsReader.fmt(it)}°C" } ?: "") +
                    "\nRê chuột lên một ô, hoặc bấm vào, để xem chi tiết ở đây."
            }
            Focus.CPU -> {
                title = "CPU"
                color = BLUE
                val load = s.cpuPercent?.let { "${if (s.cpuEstimated) "~" else ""}$it%" } ?: "N/A"
                val note = if (s.cpuEstimated) " (ước lượng từ xung nhịp, Android không cho app đọc tải thật)" else ""
                val clocks = parseClocks(s.cpuCoreClocks)
                val gpu = s.gpu + (s.gpuMhz?.let { " · $it MHz" } ?: "") + (s.gpuLoadPercent?.let { " · $it%" } ?: "")
                body = "Tải: $load$note\nXung các nhân: " + (if (clocks.isEmpty()) "N/A" else clocks.joinToString(" · ")) + " MHz\nGPU: $gpu"
            }
            Focus.RAM -> {
                title = "RAM"
                color = PURPLE
                val pct = if (s.ramTotalMb > 0L) (s.ramUsedMb * 100L / s.ramTotalMb).toInt() else 0
                val avail = s.ramAvailMb?.let { fmtGb(it) } ?: "N/A"
                val cache = s.cachedMb?.let { fmtGb(it) } ?: "N/A"
                val swapTotal = s.swapTotalMb
                val swap = when {
                    swapTotal == null -> "N/A"
                    swapTotal <= 0L -> "không dùng"
                    else -> "${fmtGb(s.swapUsedMb ?: 0L)} / ${fmtGb(swapTotal)}"
                }
                body = "Đang dùng ${fmtGb(s.ramUsedMb)} / ${fmtGb(s.ramTotalMb)} ($pct%)\nCòn trống dùng ngay: $avail · bộ nhớ đệm: $cache (tự giải phóng)\nRAM ảo (swap): $swap"
            }
            Focus.TEMP -> {
                title = "Nhiệt độ"
                color = AMBER
                val soc = s.socTempC?.let { "${StatsReader.fmt(it)}°C" } ?: "N/A"
                val batt = s.batteryTempC?.let { "${StatsReader.fmt(it)}°C" } ?: "N/A"
                val sys = if (s.thermalLevel in 0..6) "${s.thermal} (${s.thermalLevel}/6): ${thermalMeaning(s.thermalLevel)}" else "N/A"
                val d = tempTrend()
                val trend = if (d == null) "đang thu thập..." else String.format(Locale.US, "%+.1f°C so với ~2 phút trước", d)
                body = "Chip (SoC): $soc · Pin: $batt\nHệ thống báo: $sys\nXu hướng chip: $trend"
            }
            Focus.BAT -> {
                title = "Pin"
                color = GREEN
                val current = s.currentMa?.let { "$it mA" } ?: "N/A"
                val power = s.powerW?.let { "${StatsReader.fmt(it)} W" } ?: "N/A"
                val note = if (s.charging.contains("giữ pin")) "\nMáy đang cắm điện nhưng tạm dừng sạc, thường do Bảo vệ pin." else ""
                body = "${s.batteryPercent ?: 0}% · ${s.charging}\nDòng: $current · Công suất: $power$note"
            }
            Focus.NET -> {
                title = "Mạng"
                color = GREEN
                val rx = TrafficStats.getTotalRxBytes()
                val tx = TrafficStats.getTotalTxBytes()
                val gb = 1024.0 * 1024.0 * 1024.0
                val totals = if (rx >= 0L && tx >= 0L) String.format(Locale.US, "Tổng từ lúc bật máy: ↓ %.2f GB · ↑ %.2f GB", rx / gb, tx / gb) else "Không đọc được tổng lưu lượng."
                body = "Tốc độ toàn máy, cập nhật mỗi giây.\n$totals"
            }
            Focus.CORES -> {
                title = "Xung nhịp từng nhân"
                color = BLUE
                val clocks = parseClocks(s.cpuCoreClocks)
                body = if (clocks.isEmpty()) "Không đọc được xung nhịp." else
                    clocks.mapIndexed { i, mhz -> "Nhân $i: $mhz" }.chunked(4).joinToString("\n") { it.joinToString(" · ") } + "  (MHz)"
            }
            Focus.APPS -> {
                title = "App dùng nhiều · 24 giờ"
                color = BLUE
                body = if (!appsPermission) "Chạm vào ô này để cấp quyền Usage Access."
                else if (lastApps.isEmpty()) "Chưa có dữ liệu."
                else lastApps.joinToString("\n") { "${it.first} · ${formatMinutes(it.second)}" }
            }
            Focus.STORAGE -> {
                title = "Lưu trữ"
                color = GREEN
                body = if (lastStorage.isEmpty()) "Không đọc được dung lượng."
                else lastStorage.joinToString("\n") { "${it.label}: ${it.text}" } + "\nỔ USB cắm vào hub sẽ hiện ở đây nếu máy nhận."
            }
        }
        inspectorTitle.text = title
        inspectorTitle.setTextColor(color)
        inspectorBody.text = body
    }

    private fun focusable(view: View, f: Focus, onClick: (() -> Unit)? = null) {
        view.isClickable = true
        view.setOnClickListener {
            if (onClick != null) onClick()
            pinned = if (pinned == f) null else f
            refreshInspector()
        }
        view.setOnHoverListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_HOVER_ENTER -> {
                    hovered = f
                    refreshInspector()
                }
                MotionEvent.ACTION_HOVER_EXIT -> {
                    if (hovered == f) hovered = null
                    refreshInspector()
                }
            }
            false
        }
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
        root.addView(full, LinearLayout.LayoutParams(-1, 0, 1f))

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

        // ---- history chart (takes the spare height) ----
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
        historyChart.minimumHeight = dp(70)
        chartCard.addView(historyChart, LinearLayout.LayoutParams(-1, 0, 1f).apply { topMargin = dp(4) })
        full.addView(chartCard, LinearLayout.LayoutParams(-1, 0, 1f).apply { topMargin = dp(8) })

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

        // ---- inspector ----
        val inspector = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(9), dp(12), dp(10))
            minimumHeight = dp(92)
            background = roundRect((CARD and 0x00FFFFFF) or 0xFF000000.toInt(), 14, Color.rgb(46, 62, 92))
        }
        inspectorTitle = TextView(this).apply {
            text = "Tổng quan"
            textSize = 12.5f
            setTextColor(TEXT)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        }
        inspectorBody = TextView(this).apply {
            text = "Rê chuột lên một ô, hoặc bấm vào, để xem chi tiết ở đây."
            textSize = 11.5f
            setTextColor(MUTED)
            maxLines = 6
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, dp(4), 0, 0)
        }
        inspector.addView(inspectorTitle)
        inspector.addView(inspectorBody)
        full.addView(inspector, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })

        full.addView(TextView(this).apply {
            text = "DeX Monitor 0.10"
            textSize = 9.5f
            setTextColor(DIM)
            gravity = Gravity.END
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) })

        scroll = ScrollView(this).apply {
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(BG1, BG2))
            isFillViewport = true
            addView(root)
        }
        scroll.addOnLayoutChangeListener { _, _, top, _, bottom, _, _, _, _ ->
            val h = bottom - top
            val mini = h in 1 until dp(210)
            val medium = h in dp(210) until dp(720)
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
    }

    companion object {
        private val BG1 = Color.rgb(9, 13, 24)
        private val BG2 = Color.rgb(15, 22, 36)
        private val CARD = Color.rgb(20, 27, 43)
        private val STROKE = Color.rgb(31, 42, 61)
        private val TEXT = Color.rgb(236, 240, 247)
        private val MUTED = Color.rgb(142, 154, 175)
        private val DIM = Color.rgb(96, 106, 124)
        private val BLUE = Color.rgb(105, 180, 255)
        private val PURPLE = Color.rgb(190, 160, 255)
        private val GREEN = Color.rgb(110, 220, 150)
        private val AMBER = Color.rgb(255, 176, 74)
        private val RED = Color.rgb(255, 99, 99)
    }
}
