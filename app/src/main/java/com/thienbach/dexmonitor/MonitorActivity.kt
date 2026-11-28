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
import android.text.TextUtils
import android.util.TypedValue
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
 * Layout: 4 metric tiles on top, then two columns (network + chart | details + apps) when wide enough.
 */
class MonitorActivity : Activity() {
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var statsReader: StatsReader
    private lateinit var appUsageReader: AppUsageReader

    // top tiles
    private lateinit var cpuValue: TextView
    private lateinit var ramValue: TextView
    private lateinit var tempValue: TextView
    private lateinit var batteryValue: TextView
    private lateinit var cpuBar: ThinBarView
    private lateinit var ramBar: ThinBarView
    private lateinit var tempBar: ThinBarView
    private lateinit var batteryBar: ThinBarView

    // network
    private lateinit var downValue: TextView
    private lateinit var upValue: TextView

    // chart
    private lateinit var cpuLegend: TextView
    private lateinit var ramLegend: TextView
    private lateinit var historyChart: MiniHistoryView

    // details
    private lateinit var coreBars: CoreBarsView
    private lateinit var socTempValue: TextView
    private lateinit var battTempValue: TextView
    private lateinit var thermalValue: TextView
    private lateinit var thermalHint: TextView
    private lateinit var alertBanner: TextView
    private lateinit var cleanStatus: TextView
    private lateinit var ramUsedRow: TextView
    private lateinit var ramAvailRow: TextView
    private lateinit var ramCacheRow: TextView
    private lateinit var ramSwapRow: TextView
    private lateinit var storageList: LinearLayout
    private var lastUsedMb: Long? = null
    private var tick = 0

    private data class StorageRow(val label: String, val text: String, val used: Float)
    private lateinit var powerValue: TextView
    private lateinit var gpuValue: TextView

    // apps
    private lateinit var appList: LinearLayout

    // responsive body
    private lateinit var body: LinearLayout
    private lateinit var leftCol: LinearLayout
    private lateinit var rightCol: LinearLayout
    private var isWide = false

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

    // ---------- rendering ----------

    private fun render(s: MonitorStats) {
        tick++
        lastUsedMb = s.ramUsedMb
        val approx = if (s.cpuEstimated) "~" else ""
        val cpuP = s.cpuPercent
        cpuValue.text = if (cpuP != null) "$approx$cpuP%" else "N/A"
        cpuBar.set((cpuP ?: 0) / 100f, loadColor(cpuP ?: 0, BLUE))

        val ramPercent = if (s.ramTotalMb > 0L) ((s.ramUsedMb * 100L) / s.ramTotalMb).toInt() else 0
        ramValue.text = String.format(Locale.US, "%.1f / %.1f GB", s.ramUsedMb / 1024.0, s.ramTotalMb / 1024.0)
        ramBar.set(ramPercent / 100f, loadColor(ramPercent, PURPLE))

        val mainTemp = s.socTempC ?: s.batteryTempC
        tempValue.text = if (mainTemp != null) "${StatsReader.fmt(mainTemp)}°C" else "N/A"
        tempBar.set(((mainTemp ?: 20f) - 20f) / 60f, tempColor(mainTemp))

        val batP = s.batteryPercent
        batteryValue.text = if (batP != null) "$batP%" else "N/A"
        batteryBar.set((batP ?: 0) / 100f, batteryColor(batP))

        downValue.text = s.downMbps?.let { String.format(Locale.US, "%.1f Mbps", it) } ?: "N/A"
        upValue.text = s.upMbps?.let { String.format(Locale.US, "%.1f Mbps", it) } ?: "N/A"

        historyChart.addSample(cpuP, ramPercent)
        cpuLegend.text = "●  CPU " + (if (cpuP != null) "$approx$cpuP%" else "N/A")
        ramLegend.text = "●  RAM $ramPercent%"

        val clocks = Regex("(\\d+):(\\d+)").findAll(s.cpuCoreClocks).map { it.groupValues[2].toInt() }.toList()
        coreBars.set(clocks)

        setRow(socTempValue, s.socTempC?.let { "${StatsReader.fmt(it)}°C" }, tempColor(s.socTempC))
        setRow(battTempValue, s.batteryTempC?.let { "${StatsReader.fmt(it)}°C" }, tempColor(s.batteryTempC))
        if (s.thermalLevel in 0..6) {
            setRow(thermalValue, "●  ${s.thermal} · ${s.thermalLevel}/6", thermalColor(s.thermalLevel))
            if (s.thermalLevel >= 2) {
                thermalHint.text = thermalHintText(s.thermalLevel)
                thermalHint.setTextColor(thermalColor(s.thermalLevel))
                thermalHint.visibility = View.VISIBLE
            } else {
                thermalHint.visibility = View.GONE
            }
        } else {
            setRow(thermalValue, null, TEXT)
            thermalHint.visibility = View.GONE
        }
        val chargeText = if (s.charging != "N/A") s.charging else null
        val currentText = s.currentMa?.let { "$it mA" }
        val powerText = s.powerW?.let { "${StatsReader.fmt(it)} W" }
        setRow(powerValue, listOfNotNull(chargeText, currentText, powerText).joinToString(" · ").ifEmpty { null }, TEXT)
        val gpuParts = ArrayList<String>()
        gpuParts.add(s.gpu)
        s.gpuMhz?.let { gpuParts.add("$it MHz") }
        s.gpuLoadPercent?.let { gpuParts.add("$it%") }
        setRow(gpuValue, gpuParts.joinToString(" · "), TEXT)

        if (s.thermalLevel >= 3) {
            alertBanner.text = "⚠  Máy đang nóng (mức ${s.thermal}): hệ thống đang giảm hiệu năng. Hãy làm mát hoặc đóng bớt app."
            alertBanner.background = GradientDrawable().apply {
                setColor(thermalColor(s.thermalLevel))
                cornerRadius = dp(10).toFloat()
            }
            alertBanner.alpha = if (tick % 2 == 0) 1f else 0.65f
            alertBanner.visibility = View.VISIBLE
        } else {
            alertBanner.visibility = View.GONE
        }

        setRow(ramUsedRow, String.format(Locale.US, "%.1f / %.1f GB", s.ramUsedMb / 1024.0, s.ramTotalMb / 1024.0), TEXT)
        setRow(ramAvailRow, s.ramAvailMb?.let { String.format(Locale.US, "%.1f GB", it / 1024.0) }, GREEN)
        setRow(ramCacheRow, s.cachedMb?.let { String.format(Locale.US, "%.1f GB", it / 1024.0) }, TEXT)
        val swapTotal = s.swapTotalMb
        val swapText = when {
            swapTotal == null -> null
            swapTotal <= 0L -> "Không dùng"
            else -> String.format(Locale.US, "%.1f / %.1f GB", (s.swapUsedMb ?: 0L) / 1024.0, swapTotal / 1024.0)
        }
        setRow(ramSwapRow, swapText, TEXT)

        val now = System.currentTimeMillis()
        if (now - lastUsageRefresh >= 15_000L) {
            lastUsageRefresh = now
            renderApps()
            renderStorage()
        }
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
            val name = TextView(this).apply {
                text = item.label
                textSize = 12f
                setTextColor(TEXT)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }
            val time = TextView(this).apply {
                text = formatMinutes(item.minutes)
                textSize = 11.5f
                setTextColor(MUTED)
            }
            row.addView(name, LinearLayout.LayoutParams(0, -2, 1f))
            row.addView(time)
            appList.addView(row, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })
            val bar = ThinBarView(this)
            bar.set(item.minutes.toFloat() / top.toFloat(), AMBER_SOFT)
            appList.addView(bar, LinearLayout.LayoutParams(-1, dp(4)).apply { topMargin = dp(3) })
        }
    }

    private fun formatMinutes(m: Long): String =
        if (m >= 60L) "${m / 60} giờ ${m % 60} phút" else "$m phút"

    private fun setRow(view: TextView, value: String?, color: Int) {
        if (value == null || value == "N/A") {
            view.text = "N/A"
            view.setTextColor(DIM)
        } else {
            view.text = value
            view.setTextColor(color)
        }
    }

    private fun loadColor(percent: Int, base: Int): Int = when {
        percent >= 90 -> RED
        percent >= 75 -> AMBER
        else -> base
    }

    private fun tempColor(c: Float?): Int = when {
        c == null -> TEXT
        c >= 55f -> RED
        c >= 45f -> AMBER
        else -> TEXT
    }

    private fun thermalColor(level: Int): Int = when (level) {
        0 -> GREEN
        1 -> Color.rgb(120, 220, 200)
        2 -> Color.rgb(255, 214, 102)
        3 -> Color.rgb(255, 160, 64)
        4 -> RED
        5 -> Color.rgb(255, 60, 90)
        else -> Color.rgb(230, 80, 200)
    }

    private fun thermalHintText(level: Int): String = when (level) {
        2 -> "Ấm: ứng dụng nên giảm tải, máy có thể hơi chậm."
        3 -> "Nóng: hệ thống đang giảm hiệu năng mạnh nên có thể giật lag."
        4 -> "Rất nóng: nhiều tính năng bị hạn chế, cần làm mát ngay."
        5 -> "Khẩn cấp: gần như tắt mọi tính năng để bảo vệ máy."
        else -> "Máy sắp tự tắt để tránh hỏng."
    }

    private fun batteryColor(p: Int?): Int = when {
        p == null -> GREEN
        p <= 15 -> RED
        p <= 30 -> AMBER
        else -> GREEN
    }

    // ---------- layout ----------

    private fun dp(v: Int) = (v * resources.displayMetrics.density).roundToInt()

    private fun card(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(12), dp(10), dp(12), dp(12))
        background = GradientDrawable().apply {
            setColor(CARD)
            cornerRadius = dp(12).toFloat()
            setStroke(dp(1), STROKE)
        }
    }

    private fun sectionTitle(label: String): TextView = TextView(this).apply {
        text = label
        textSize = 10.5f
        letterSpacing = 0.06f
        setTextColor(MUTED)
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
    }

    private fun infoText(message: String): TextView = TextView(this).apply {
        text = message
        textSize = 12f
        setTextColor(MUTED)
        setPadding(0, dp(6), 0, 0)
    }

    private fun gap(h: Int): View = View(this).also {
        it.layoutParams = LinearLayout.LayoutParams(-1, dp(h))
    }

    /** Tile with label, big value and a thin bar. Returns value view and bar. */
    private fun addTile(parent: LinearLayout, label: String, accent: Int, last: Boolean): Pair<TextView, ThinBarView> {
        val tile = card().apply { setPadding(dp(12), dp(9), dp(12), dp(11)) }
        tile.addView(TextView(this).apply {
            text = label
            textSize = 10.5f
            letterSpacing = 0.06f
            setTextColor(MUTED)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        })
        val value = TextView(this).apply {
            text = "N/A"
            setTextColor(accent)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            maxLines = 1
        }
        value.setAutoSizeTextTypeUniformWithConfiguration(10, 20, 1, TypedValue.COMPLEX_UNIT_SP)
        tile.addView(value, LinearLayout.LayoutParams(-1, -2))
        val bar = ThinBarView(this)
        tile.addView(bar, LinearLayout.LayoutParams(-1, dp(4)).apply { topMargin = dp(7) })
        parent.addView(tile, LinearLayout.LayoutParams(0, -2, 1f).apply {
            if (!last) rightMargin = dp(8)
        })
        return value to bar
    }

    private fun addKeyRow(parent: LinearLayout, key: String): TextView {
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

    private fun buildUi(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(12), dp(12), dp(12))
        }

        // --- thermal alert banner ---
        alertBanner = TextView(this).apply {
            textSize = 12.5f
            setTextColor(BG)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setPadding(dp(12), dp(8), dp(12), dp(8))
            visibility = View.GONE
        }
        root.addView(alertBanner, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })

        // --- metric tiles ---
        val tiles = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val cpuTile = addTile(tiles, "CPU", BLUE, false)
        val ramTile = addTile(tiles, "RAM", PURPLE, false)
        val tempTile = addTile(tiles, "TEMP", AMBER_SOFT, false)
        val batTile = addTile(tiles, "BATTERY", GREEN, true)
        cpuValue = cpuTile.first
        cpuBar = cpuTile.second
        ramValue = ramTile.first
        ramBar = ramTile.second
        tempValue = tempTile.first
        tempBar = tempTile.second
        batteryValue = batTile.first
        batteryBar = batTile.second
        root.addView(tiles, LinearLayout.LayoutParams(-1, -2))

        // --- action buttons ---
        val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        actions.addView(
            pillButton("🧹  Đóng app chạy nền", AMBER) { cleanNow() },
            LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = dp(8) }
        )
        actions.addView(
            pillButton("⌄  Ẩn xuống", BLUE) { moveTaskToBack(true) },
            LinearLayout.LayoutParams(0, -2, 1f)
        )
        root.addView(actions, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        cleanStatus = TextView(this).apply {
            textSize = 11f
            setTextColor(MUTED)
            setPadding(dp(2), dp(4), 0, 0)
            text = "Không đóng app đang hiện trên màn hình. DeX Monitor luôn được giữ lại."
        }
        root.addView(cleanStatus)

        // --- network card ---
        val netCard = card()
        netCard.addView(sectionTitle("MẠNG"))
        val netRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val downCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        downCol.addView(TextView(this).apply {
            text = "↓  TẢI XUỐNG"
            textSize = 10.5f
            setTextColor(MUTED)
        })
        downValue = TextView(this).apply {
            text = "N/A"
            textSize = 18f
            setTextColor(GREEN)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        }
        downCol.addView(downValue)
        val upCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        upCol.addView(TextView(this).apply {
            text = "↑  TẢI LÊN"
            textSize = 10.5f
            setTextColor(MUTED)
        })
        upValue = TextView(this).apply {
            text = "N/A"
            textSize = 18f
            setTextColor(BLUE)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        }
        upCol.addView(upValue)
        netRow.addView(downCol, LinearLayout.LayoutParams(0, -2, 1f))
        netRow.addView(upCol, LinearLayout.LayoutParams(0, -2, 1f))
        netCard.addView(netRow, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })

        // --- chart card ---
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
        chartCard.addView(historyChart, LinearLayout.LayoutParams(-1, dp(120)).apply { topMargin = dp(6) })

        // --- details card ---
        val detailCard = card()
        detailCard.addView(sectionTitle("XUNG NHỊP TỪNG NHÂN · MHz"))
        coreBars = CoreBarsView(this)
        detailCard.addView(coreBars, LinearLayout.LayoutParams(-1, dp(66)).apply { topMargin = dp(6) })
        detailCard.addView(gap(4))
        socTempValue = addKeyRow(detailCard, "Nhiệt độ SoC")
        battTempValue = addKeyRow(detailCard, "Nhiệt độ pin")
        thermalValue = addKeyRow(detailCard, "Mức nhiệt hệ thống")
        thermalHint = TextView(this).apply {
            textSize = 11f
            visibility = View.GONE
        }
        detailCard.addView(thermalHint, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(3) })
        powerValue = addKeyRow(detailCard, "Dòng pin · công suất")
        gpuValue = addKeyRow(detailCard, "GPU")

        // --- apps card ---
        val appCard = card()
        appCard.addView(sectionTitle("ỨNG DỤNG DÙNG NHIỀU · 24 GIỜ"))
        appList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        appList.addView(infoText("Đang đọc..."))
        appCard.addView(appList)

        // --- RAM detail card ---
        val ramCard = card()
        ramCard.addView(sectionTitle("RAM CHI TIẾT"))
        ramUsedRow = addKeyRow(ramCard, "Đang dùng thật")
        ramAvailRow = addKeyRow(ramCard, "Còn trống (dùng ngay được)")
        ramCacheRow = addKeyRow(ramCard, "Bộ nhớ đệm (tự giải phóng)")
        ramSwapRow = addKeyRow(ramCard, "RAM ảo (swap) đã dùng")

        // --- storage card ---
        val storageCard = card()
        storageCard.addView(sectionTitle("LƯU TRỮ · USB"))
        storageList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        storageList.addView(infoText("Đang đọc..."))
        storageCard.addView(storageList)

        // --- responsive body: two columns when the window is wide ---
        leftCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        rightCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        leftCol.addView(netCard, LinearLayout.LayoutParams(-1, -2))
        leftCol.addView(chartCard, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        leftCol.addView(ramCard, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        rightCol.addView(storageCard, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        rightCol.addView(detailCard, LinearLayout.LayoutParams(-1, -2))
        rightCol.addView(appCard, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        body.addView(leftCol)
        body.addView(rightCol)
        applyColumns(false)
        root.addView(body, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        root.addView(TextView(this).apply {
            text = "DeX Monitor 0.9.4"
            textSize = 10f
            setTextColor(DIM)
            gravity = Gravity.END
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })

        root.addOnLayoutChangeListener { _, left, _, right, _, _, _, _, _ ->
            val wide = (right - left) >= dp(620)
            if (wide != isWide) body.post { applyColumns(wide) }
        }

        return ScrollView(this).apply {
            setBackgroundColor(BG)
            isFillViewport = true
            addView(root)
        }
    }

    private fun pillButton(label: String, color: Int, onClick: () -> Unit): TextView = TextView(this).apply {
        text = label
        textSize = 12.5f
        setTextColor(color)
        gravity = Gravity.CENTER
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        setPadding(dp(12), dp(10), dp(12), dp(10))
        background = GradientDrawable().apply {
            setColor(CARD)
            cornerRadius = dp(10).toFloat()
            setStroke(dp(1), color)
        }
        isClickable = true
        setOnClickListener { onClick() }
    }

    private fun cleanNow() {
        val before = lastUsedMb
        val count = BackgroundCleaner.clean(this)
        cleanStatus.text = "Đang dọn $count app chạy nền..."
        handler.postDelayed({
            val after = try { statsReader.read().ramUsedMb } catch (_: Exception) { null }
            val freed = if (before != null && after != null) max(0L, before - after) else null
            cleanStatus.text = "Đã gửi lệnh đóng $count app chạy nền" +
                (if (freed != null) " · RAM giảm ≈ $freed MB" else "") +
                ". App đang hiện trên màn hình không bị đóng."
        }, 2000L)
    }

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
                textSize = 12f
                setTextColor(MUTED)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }, LinearLayout.LayoutParams(0, -2, 1f))
            line.addView(TextView(this).apply {
                text = r.text
                textSize = 12f
                setTextColor(TEXT)
            })
            storageList.addView(line, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(7) })
            val bar = ThinBarView(this)
            bar.set(r.used, if (r.used >= 0.9f) RED else if (r.used >= 0.75f) AMBER else BLUE)
            storageList.addView(bar, LinearLayout.LayoutParams(-1, dp(4)).apply { topMargin = dp(3) })
        }
    }

    private fun applyColumns(wide: Boolean) {
        isWide = wide
        body.orientation = if (wide) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
        val leftParams = if (wide) LinearLayout.LayoutParams(0, -2, 1f) else LinearLayout.LayoutParams(-1, -2)
        val rightParams = if (wide) LinearLayout.LayoutParams(0, -2, 1f) else LinearLayout.LayoutParams(-1, -2)
        if (wide) leftParams.rightMargin = dp(4) else rightParams.topMargin = dp(8)
        if (wide) rightParams.leftMargin = dp(4)
        leftCol.layoutParams = leftParams
        rightCol.layoutParams = rightParams
        body.requestLayout()
    }

    companion object {
        private val BG = Color.rgb(14, 18, 26)
        private val CARD = Color.rgb(22, 28, 39)
        private val STROKE = Color.rgb(38, 48, 64)
        private val TEXT = Color.rgb(230, 234, 242)
        private val MUTED = Color.rgb(142, 154, 175)
        private val DIM = Color.rgb(96, 106, 124)
        private val BLUE = Color.rgb(105, 180, 255)
        private val PURPLE = Color.rgb(190, 160, 255)
        private val GREEN = Color.rgb(110, 220, 150)
        private val AMBER = Color.rgb(255, 190, 90)
        private val AMBER_SOFT = Color.rgb(255, 190, 90)
        private val RED = Color.rgb(255, 99, 99)
    }
}
