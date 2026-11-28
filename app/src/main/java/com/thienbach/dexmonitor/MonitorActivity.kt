package com.thienbach.dexmonitor

import android.app.Activity
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.StatFs
import android.os.storage.StorageManager
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextUtils
import android.text.style.ForegroundColorSpan
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.util.Locale
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Monitor as a normal app window. In Samsung DeX it opens as a resizable window,
 * and the DeX "pin" button on its title bar keeps it on top.
 * Three layouts depending on window size: mini bar (short window), one column (narrow), two columns (wide).
 */
class MonitorActivity : Activity() {
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var statsReader: StatsReader
    private lateinit var appUsageReader: AppUsageReader

    // structure
    private lateinit var scroll: ScrollView
    private lateinit var miniText: TextView
    private lateinit var full: LinearLayout
    private lateinit var body: LinearLayout
    private lateinit var leftCol: LinearLayout
    private lateinit var rightCol: LinearLayout
    private var isWide = false
    private var isMini = false

    // header / alerts
    private lateinit var cleanStatus: TextView
    private lateinit var alertBanner: TextView

    // gauges
    private lateinit var cpuGauge: RingGaugeView
    private lateinit var ramGauge: RingGaugeView
    private lateinit var tempGauge: RingGaugeView
    private lateinit var batGauge: RingGaugeView
    private lateinit var cpuCaption: TextView
    private lateinit var ramCaption: TextView
    private lateinit var tempCaption: TextView
    private lateinit var batCaption: TextView

    // chips
    private lateinit var socChip: TextView
    private lateinit var battChip: TextView
    private lateinit var sysChip: TextView

    // network
    private lateinit var downValue: TextView
    private lateinit var upValue: TextView
    private lateinit var downSpark: SparkView
    private lateinit var upSpark: SparkView

    // chart
    private lateinit var cpuLegend: TextView
    private lateinit var ramLegend: TextView
    private lateinit var historyChart: MiniHistoryView

    // details
    private lateinit var coreBars: CoreBarsView
    private lateinit var powerValue: TextView
    private lateinit var gpuValue: TextView

    // lists
    private lateinit var appList: LinearLayout
    private lateinit var storageList: LinearLayout

    private var lastUsedMb: Long? = null
    private var lastUsageRefresh = 0L
    private var running = false

    private data class StorageRow(val label: String, val text: String, val used: Float)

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
        lastUsedMb = s.ramUsedMb
        val approx = if (s.cpuEstimated) "~" else ""

        // CPU
        val cpuP = s.cpuPercent
        val cpuText = if (cpuP != null) "$approx$cpuP%" else "N/A"
        cpuGauge.set((cpuP ?: 0) / 100f, loadColor(cpuP ?: 0, BLUE), cpuText, "CPU")
        cpuCaption.text = if (s.cpuEstimated) "ước lượng theo xung" else "mức tải"

        // RAM
        val ramPercent = if (s.ramTotalMb > 0L) ((s.ramUsedMb * 100L) / s.ramTotalMb).toInt() else 0
        ramGauge.set(ramPercent / 100f, loadColor(ramPercent, PURPLE), "$ramPercent%", "RAM")
        ramCaption.text = String.format(Locale.US, "%.1f / %.1f GB", s.ramUsedMb / 1024.0, s.ramTotalMb / 1024.0)

        // temperature
        val mainTemp = s.socTempC ?: s.batteryTempC
        val tempText = if (mainTemp != null) "${StatsReader.fmt(mainTemp)}°" else "N/A"
        tempGauge.set(((mainTemp ?: 20f) - 20f) / 60f, tempRingColor(s.socTempC, s.batteryTempC), tempText, "NHIỆT ĐỘ")
        tempCaption.text = if (s.socTempC != null) "chip (SoC)" else "pin"

        // battery
        val batP = s.batteryPercent
        batGauge.set((batP ?: 0) / 100f, batteryColor(batP), if (batP != null) "$batP%" else "N/A", "PIN")
        batCaption.text = if (s.charging != "N/A") s.charging else " "

        // chips
        styleChip(socChip, s.socTempC?.let { "SoC ${StatsReader.fmt(it)}°C" } ?: "SoC N/A", tempColorSoc(s.socTempC))
        styleChip(battChip, s.batteryTempC?.let { "Pin ${StatsReader.fmt(it)}°C" } ?: "Pin N/A", tempColorBatt(s.batteryTempC))
        if (s.thermalLevel in 0..6) {
            styleChip(sysChip, "Hệ thống: ${s.thermal} ${s.thermalLevel}/6", thermalColor(s.thermalLevel))
        } else {
            styleChip(sysChip, "Hệ thống: N/A", DIM)
        }

        // alert: based on real temperatures, not only on Android's label
        val hot = (s.socTempC ?: 0f) >= 70f || (s.batteryTempC ?: 0f) >= 45f || s.thermalLevel >= 4
        if (hot) {
            val soc = s.socTempC?.let { "${StatsReader.fmt(it)}°C" } ?: "N/A"
            val batt = s.batteryTempC?.let { "${StatsReader.fmt(it)}°C" } ?: "N/A"
            alertBanner.text = "⚠  Nhiệt độ cao: chip $soc · pin $batt. Nên làm mát hoặc giảm tải."
            alertBanner.visibility = View.VISIBLE
        } else {
            alertBanner.visibility = View.GONE
        }

        // network
        downValue.text = s.downMbps?.let { String.format(Locale.US, "%.1f Mbps", it) } ?: "N/A"
        upValue.text = s.upMbps?.let { String.format(Locale.US, "%.1f Mbps", it) } ?: "N/A"
        downSpark.add(s.downMbps)
        upSpark.add(s.upMbps)

        // history + cores
        historyChart.addSample(cpuP, ramPercent)
        cpuLegend.text = "●  CPU " + (if (cpuP != null) "$approx$cpuP%" else "N/A")
        ramLegend.text = "●  RAM $ramPercent%"
        val clocks = Regex("(\\d+):(\\d+)").findAll(s.cpuCoreClocks).map { it.groupValues[2].toInt() }.toList()
        coreBars.set(clocks)

        // details
        val chargeText = if (s.charging != "N/A") s.charging else null
        val currentText = s.currentMa?.let { "$it mA" }
        val powerText = s.powerW?.let { "${StatsReader.fmt(it)} W" }
        setRow(powerValue, listOfNotNull(chargeText, currentText, powerText).joinToString(" · ").ifEmpty { null })
        val gpuParts = ArrayList<String>()
        gpuParts.add(s.gpu)
        s.gpuMhz?.let { gpuParts.add("$it MHz") }
        s.gpuLoadPercent?.let { gpuParts.add("$it%") }
        setRow(gpuValue, gpuParts.joinToString(" · "))

        updateMini(cpuText, cpuP, ramPercent, tempText, mainTemp, batP, s)

        val now = System.currentTimeMillis()
        if (now - lastUsageRefresh >= 15_000L) {
            lastUsageRefresh = now
            renderApps()
            renderStorage()
        }
    }

    private fun updateMini(cpuText: String, cpuP: Int?, ramPercent: Int, tempText: String, mainTemp: Float?, batP: Int?, s: MonitorStats) {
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

    private fun renderApps() {
        appList.removeAllViews()
        if (!appUsageReader.hasPermission()) {
            appList.addView(infoText("Cần cấp Usage Access trong màn hình chính (nút 2)."))
            return
        }
        val items = appUsageReader.topRecentApps(5)
        if (items.isEmpty()) {
            appList.addView(infoText("Chưa có dữ liệu sử dụng trong 24 giờ gần nhất."))
            return
        }
        val top = max(1L, items.maxOf { it.minutes })
        for (item in items) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            row.addView(TextView(this).apply {
                text = item.label
                textSize = 12.5f
                setTextColor(TEXT)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }, LinearLayout.LayoutParams(0, -2, 1f))
            row.addView(TextView(this).apply {
                text = formatMinutes(item.minutes)
                textSize = 11.5f
                setTextColor(MUTED)
            })
            appList.addView(row, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
            val bar = ThinBarView(this)
            bar.set(item.minutes.toFloat() / top.toFloat(), BLUE)
            appList.addView(bar, LinearLayout.LayoutParams(-1, dp(4)).apply { topMargin = dp(4) })
        }
    }

    private fun formatMinutes(m: Long): String =
        if (m >= 60L) "${m / 60} giờ ${m % 60} phút" else "$m phút"

    private fun usedFraction(avail: Long, total: Long): Float =
        if (total > 0L) (1.0 - avail.toDouble() / total.toDouble()).toFloat() else 0f

    private fun fmtStorage(avail: Long, total: Long): String {
        val gb = 1024.0 * 1024.0 * 1024.0
        return String.format(Locale.US, "%.1f GB trống / %.0f GB", avail / gb, total / gb)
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
                for (v in sm.storageVolumes) {
                    if (!v.isRemovable || v.state != Environment.MEDIA_MOUNTED) continue
                    val dir = v.directory ?: continue
                    val st = StatFs(dir.path)
                    rows.add(StorageRow(v.getDescription(this), fmtStorage(st.availableBytes, st.totalBytes), usedFraction(st.availableBytes, st.totalBytes)))
                }
            } catch (_: Exception) { }
        }
        return rows
    }

    private fun renderStorage() {
        storageList.removeAllViews()
        val rows = readStorage()
        if (rows.isEmpty()) {
            storageList.addView(infoText("Không đọc được dung lượng."))
            return
        }
        for (r in rows) {
            val line = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            line.addView(TextView(this).apply {
                text = r.label
                textSize = 12.5f
                setTextColor(TEXT)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }, LinearLayout.LayoutParams(0, -2, 1f))
            line.addView(TextView(this).apply {
                text = r.text
                textSize = 11.5f
                setTextColor(MUTED)
            })
            storageList.addView(line, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
            val bar = ThinBarView(this)
            bar.set(r.used, if (r.used >= 0.9f) RED else if (r.used >= 0.75f) AMBER else GREEN)
            storageList.addView(bar, LinearLayout.LayoutParams(-1, dp(4)).apply { topMargin = dp(4) })
        }
    }

    private fun cleanNow() {
        val before = lastUsedMb
        BackgroundCleaner.clean(this)
        cleanStatus.text = "Đang dọn..."
        handler.postDelayed({
            val after = try { statsReader.read().ramUsedMb } catch (_: Exception) { null }
            val freed = if (before != null && after != null) max(0L, before - after) else null
            cleanStatus.text = when {
                freed == null -> "Đã gửi lệnh dọn. Không đo được RAM."
                freed >= 100L -> "Đã giải phóng khoảng $freed MB RAM."
                else -> "Không có nhiều để dọn (khoảng $freed MB). App đang hiện trên màn hình không bị đóng, và Android có thể tự mở lại app nền."
            }
        }, 2500L)
    }

    private fun setRow(view: TextView, value: String?) {
        if (value == null || value == "N/A") {
            view.text = "N/A"
            view.setTextColor(DIM)
        } else {
            view.text = value
            view.setTextColor(TEXT)
        }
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

    /** Android thermal status 0..6, shown calmly: only 4+ turns red. */
    private fun thermalColor(level: Int): Int = when (level) {
        0 -> GREEN
        1 -> TEAL
        2 -> YELLOW
        3 -> AMBER
        else -> RED
    }

    // ------------------------------------------------------------------ layout helpers

    private fun dp(v: Int) = (v * resources.displayMetrics.density).roundToInt()

    private fun roundRect(fill: Int, radiusDp: Int, strokeColor: Int, strokeDp: Int = 1): GradientDrawable =
        GradientDrawable().apply {
            setColor(fill)
            cornerRadius = dp(radiusDp).toFloat()
            setStroke(dp(strokeDp), strokeColor)
        }

    private fun card(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(14), dp(12), dp(14), dp(14))
        background = roundRect(CARD, 16, STROKE)
    }

    private fun sectionTitle(label: String): TextView = TextView(this).apply {
        text = label
        textSize = 10.5f
        letterSpacing = 0.08f
        setTextColor(MUTED)
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
    }

    private fun infoText(message: String): TextView = TextView(this).apply {
        text = message
        textSize = 12f
        setTextColor(MUTED)
        setPadding(0, dp(6), 0, 0)
    }

    private fun addKeyRow(parent: LinearLayout, key: String): TextView {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        row.addView(TextView(this).apply {
            text = key
            textSize = 12.5f
            setTextColor(MUTED)
        }, LinearLayout.LayoutParams(0, -2, 1f))
        val value = TextView(this).apply {
            text = "N/A"
            textSize = 12.5f
            setTextColor(TEXT)
            gravity = Gravity.END
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }
        row.addView(value)
        parent.addView(row, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        return value
    }

    private fun styleChip(view: TextView, label: String, color: Int) {
        view.text = "●  $label"
        view.setTextColor(TEXT)
        view.background = roundRect((color and 0x00FFFFFF) or 0x22000000, 20, (color and 0x00FFFFFF) or 0x88000000.toInt())
        val dot = SpannableStringBuilder("●  $label")
        dot.setSpan(ForegroundColorSpan(color), 0, 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        view.text = dot
    }

    private fun makeChip(): TextView = TextView(this).apply {
        textSize = 11.5f
        gravity = Gravity.CENTER
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        setPadding(dp(10), dp(7), dp(10), dp(7))
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        setTextColor(TEXT)
        text = "●  ..."
    }

    private fun pillButton(label: String, color: Int, onClick: () -> Unit): TextView = TextView(this).apply {
        text = label
        textSize = 12.5f
        setTextColor(color)
        gravity = Gravity.CENTER
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        setPadding(dp(14), dp(8), dp(14), dp(8))
        background = roundRect((color and 0x00FFFFFF) or 0x1E000000, 20, (color and 0x00FFFFFF) or 0x99000000.toInt())
        isClickable = true
        setOnClickListener { onClick() }
    }

    private fun gaugeColumn(parent: LinearLayout, last: Boolean): Triple<LinearLayout, RingGaugeView, TextView> {
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
        }
        val gauge = RingGaugeView(this)
        col.addView(gauge, LinearLayout.LayoutParams(-1, -2))
        val caption = TextView(this).apply {
            textSize = 11f
            setTextColor(MUTED)
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            text = " "
        }
        col.addView(caption, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(2) })
        parent.addView(col, LinearLayout.LayoutParams(0, -2, 1f).apply {
            if (!last) rightMargin = dp(6)
        })
        return Triple(col, gauge, caption)
    }

    private fun buildUi(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(14))
        }

        // ---- mini bar (only visible in a short window) ----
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

        // ---- header ----
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(TextView(this).apply {
            text = "DeX Monitor"
            textSize = 17f
            setTextColor(TEXT)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        }, LinearLayout.LayoutParams(0, -2, 1f))
        header.addView(pillButton("🧹  Dọn app nền", AMBER) { cleanNow() })
        full.addView(header, LinearLayout.LayoutParams(-1, -2))
        cleanStatus = TextView(this).apply {
            textSize = 11f
            setTextColor(DIM)
            setPadding(0, dp(4), 0, 0)
            text = "Đóng tiến trình nền để lấy lại RAM. Không đóng app đang hiện trên màn hình."
        }
        full.addView(cleanStatus, LinearLayout.LayoutParams(-1, -2))

        alertBanner = TextView(this).apply {
            textSize = 12.5f
            setTextColor(BG1)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setPadding(dp(12), dp(8), dp(12), dp(8))
            background = roundRect(RED, 12, RED)
            visibility = View.GONE
        }
        full.addView(alertBanner, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })

        // ---- hero: four ring gauges ----
        val hero = card()
        val gaugeRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val cpuCol = gaugeColumn(gaugeRow, false)
        val ramCol = gaugeColumn(gaugeRow, false)
        val tempCol = gaugeColumn(gaugeRow, false)
        val batCol = gaugeColumn(gaugeRow, true)
        cpuGauge = cpuCol.second
        cpuCaption = cpuCol.third
        ramGauge = ramCol.second
        ramCaption = ramCol.third
        tempGauge = tempCol.second
        tempCaption = tempCol.third
        batGauge = batCol.second
        batCaption = batCol.third
        hero.addView(gaugeRow, LinearLayout.LayoutParams(-1, -2))

        val chips = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        socChip = makeChip()
        battChip = makeChip()
        sysChip = makeChip()
        chips.addView(socChip, LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = dp(6) })
        chips.addView(battChip, LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = dp(6) })
        chips.addView(sysChip, LinearLayout.LayoutParams(0, -2, 1.5f))
        hero.addView(chips, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })
        full.addView(hero, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })

        // ---- network card ----
        val netCard = card()
        netCard.addView(sectionTitle("MẠNG"))
        val netRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        fun netColumn(arrow: String, color: Int, last: Boolean): Pair<TextView, SparkView> {
            val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            col.addView(TextView(this).apply {
                text = arrow
                textSize = 10.5f
                setTextColor(MUTED)
            })
            val value = TextView(this).apply {
                text = "N/A"
                textSize = 20f
                setTextColor(color)
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                maxLines = 1
            }
            col.addView(value)
            val spark = SparkView(this, color)
            col.addView(spark, LinearLayout.LayoutParams(-1, dp(34)).apply { topMargin = dp(4) })
            netRow.addView(col, LinearLayout.LayoutParams(0, -2, 1f).apply { if (!last) rightMargin = dp(14) })
            return value to spark
        }
        val down = netColumn("↓  TẢI XUỐNG", GREEN, false)
        val up = netColumn("↑  TẢI LÊN", BLUE, true)
        downValue = down.first
        downSpark = down.second
        upValue = up.first
        upSpark = up.second
        netCard.addView(netRow, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })

        // ---- history chart card ----
        val chartCard = card()
        val chartHeader = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        chartHeader.addView(sectionTitle("CPU & RAM · 2 PHÚT"), LinearLayout.LayoutParams(0, -2, 1f))
        cpuLegend = TextView(this).apply {
            text = "●  CPU"
            textSize = 11.5f
            setTextColor(BLUE)
        }
        ramLegend = TextView(this).apply {
            text = "●  RAM"
            textSize = 11.5f
            setTextColor(PURPLE)
            setPadding(dp(12), 0, 0, 0)
        }
        chartHeader.addView(cpuLegend)
        chartHeader.addView(ramLegend)
        chartCard.addView(chartHeader)
        historyChart = MiniHistoryView(this)
        chartCard.addView(historyChart, LinearLayout.LayoutParams(-1, dp(130)).apply { topMargin = dp(6) })

        // ---- cores + details card ----
        val coreCard = card()
        coreCard.addView(sectionTitle("XUNG NHỊP TỪNG NHÂN · MHz"))
        coreBars = CoreBarsView(this)
        coreCard.addView(coreBars, LinearLayout.LayoutParams(-1, dp(72)).apply { topMargin = dp(8) })
        powerValue = addKeyRow(coreCard, "Pin · dòng · công suất")
        gpuValue = addKeyRow(coreCard, "GPU")

        // ---- apps card ----
        val appCard = card()
        appCard.addView(sectionTitle("ỨNG DỤNG DÙNG NHIỀU · 24 GIỜ"))
        appList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        appList.addView(infoText("Đang đọc..."))
        appCard.addView(appList)

        // ---- storage card ----
        val storageCard = card()
        storageCard.addView(sectionTitle("LƯU TRỮ · USB"))
        storageList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        storageList.addView(infoText("Đang đọc..."))
        storageCard.addView(storageList)

        // ---- responsive body ----
        leftCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        rightCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        leftCol.addView(netCard, LinearLayout.LayoutParams(-1, -2))
        leftCol.addView(chartCard, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })
        rightCol.addView(coreCard, LinearLayout.LayoutParams(-1, -2))
        rightCol.addView(appCard, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })
        rightCol.addView(storageCard, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })
        body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        body.addView(leftCol)
        body.addView(rightCol)
        applyMode(mini = false, wide = false)
        full.addView(body, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })

        full.addView(TextView(this).apply {
            text = "DeX Monitor 0.9.5"
            textSize = 10f
            setTextColor(DIM)
            gravity = Gravity.END
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })

        scroll = ScrollView(this).apply {
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(BG1, BG2))
            isFillViewport = true
            addView(root)
        }
        scroll.addOnLayoutChangeListener { _, left, top, right, bottom, _, _, _, _ ->
            val w = right - left
            val h = bottom - top
            val wide = w >= dp(640)
            val mini = h in 1 until dp(210)
            if (wide != isWide || mini != isMini) scroll.post { applyMode(mini, wide) }
        }
        return scroll
    }

    private fun applyMode(mini: Boolean, wide: Boolean) {
        isMini = mini
        isWide = wide
        full.visibility = if (mini) View.GONE else View.VISIBLE
        miniText.visibility = if (mini) View.VISIBLE else View.GONE
        body.orientation = if (wide) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
        val leftParams = if (wide) LinearLayout.LayoutParams(0, -2, 1f) else LinearLayout.LayoutParams(-1, -2)
        val rightParams = if (wide) LinearLayout.LayoutParams(0, -2, 1f) else LinearLayout.LayoutParams(-1, -2)
        if (wide) {
            leftParams.rightMargin = dp(5)
            rightParams.leftMargin = dp(5)
        } else {
            rightParams.topMargin = dp(10)
        }
        leftCol.layoutParams = leftParams
        rightCol.layoutParams = rightParams
        body.requestLayout()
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
        private val TEAL = Color.rgb(120, 220, 200)
        private val YELLOW = Color.rgb(255, 214, 102)
        private val AMBER = Color.rgb(255, 176, 74)
        private val RED = Color.rgb(255, 99, 99)
    }
}
