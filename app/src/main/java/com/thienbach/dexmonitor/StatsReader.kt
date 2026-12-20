package com.thienbach.dexmonitor

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.TrafficStats
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import android.os.Process
import java.io.File
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

data class MonitorStats(
    val cpuPercent: Int?,
    val ramUsedMb: Long,
    val ramTotalMb: Long,
    val cpuMhz: Int?,
    val cpuCoreClocks: String,
    val batteryPercent: Int?,
    val batteryTempC: Float?,
    val socTempC: Float?,
    val voltageV: Float?,
    val currentMa: Int?,
    val downMbps: Float?,
    val upMbps: Float?,
    val thermal: String,
    val gpu: String,
    val gpuMhz: Int?,
    val gpuLoadPercent: Int?,
    val powerW: Float?,
    val cpuEstimated: Boolean = false,
    val thermalLevel: Int = -1,
    val charging: String = "N/A",
    val ramAvailMb: Long? = null,
    val cachedMb: Long? = null,
    val swapUsedMb: Long? = null,
    val swapTotalMb: Long? = null,
    val cpuIsAppUsage: Boolean = false
)

/** Best-effort, permission-safe Android system metrics. Unreadable sysfs nodes remain N/A. */
class StatsReader(private val context: Context) {
    private var previousCpu: Pair<Long, Long>? = null
    private var previousAppCpuMs: Long? = null
    private var previousAppWallMs: Long? = null
    private var previousRx = TrafficStats.getTotalRxBytes()
    private var previousTx = TrafficStats.getTotalTxBytes()
    private var previousAt = System.nanoTime()

    fun read(): MonitorStats {
        // CPU utilization must come from a time-delta counter. Clock frequency is
        // not utilization, so do not present a frequency ratio as a CPU percentage.
        val systemCpu = readCpuPercent()
        val appCpu = readAppCpuPercent()
        val cpu = systemCpu ?: appCpu
        val cpuIsAppUsage = systemCpu == null && appCpu != null
        val thermalLevel = readThermalLevel()
        val memory = context.getSystemService(ActivityManager::class.java).let { am ->
            val info = ActivityManager.MemoryInfo()
            am.getMemoryInfo(info)
            val total = info.totalMem / 1024 / 1024
            val used = (info.totalMem - info.availMem) / 1024 / 1024
            used to total
        }
        val battery = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = battery?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = battery?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val pct = if (level >= 0 && scale > 0) level * 100 / scale else null
        val batteryTemp = battery?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, -1)
            ?.takeIf { it >= 0 }?.div(10f)
        val voltage = battery?.getIntExtra(BatteryManager.EXTRA_VOLTAGE, -1)
            ?.takeIf { it > 0 }?.div(1000f)
        val bm = context.getSystemService(BatteryManager::class.java)
        // BATTERY_PROPERTY_CURRENT_NOW is reported in microamps; convert to mA.
        // Some devices report microamps, others milliamps; 0 usually means "not reported" (or charging is paused).
        val rawNow = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW).takeIf { it != Int.MIN_VALUE }
        val rawAvg = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_AVERAGE).takeIf { it != Int.MIN_VALUE }
        val rawCurrent = listOfNotNull(rawNow, rawAvg).firstOrNull { it != 0 }
        val current = rawCurrent?.let { if (abs(it) > 10_000) it / 1000 else it }
        val chargingLabel = when (battery?.getIntExtra(BatteryManager.EXTRA_STATUS, -1)) {
            BatteryManager.BATTERY_STATUS_CHARGING -> "Đang sạc"
            BatteryManager.BATTERY_STATUS_DISCHARGING -> "Đang xả pin"
            BatteryManager.BATTERY_STATUS_NOT_CHARGING -> "Không sạc (giữ pin)"
            BatteryManager.BATTERY_STATUS_FULL -> "Pin đầy"
            else -> "N/A"
        }

        val now = System.nanoTime()
        val seconds = max(0.001, (now - previousAt) / 1_000_000_000.0)
        val rx = TrafficStats.getTotalRxBytes()
        val tx = TrafficStats.getTotalTxBytes()
        val down = if (rx >= previousRx && previousRx >= 0L) (((rx - previousRx) * 8.0 / seconds) / 1_000_000.0).toFloat() else null
        val up = if (tx >= previousTx && previousTx >= 0L) (((tx - previousTx) * 8.0 / seconds) / 1_000_000.0).toFloat() else null
        previousRx = rx
        previousTx = tx
        previousAt = now

        val mem = readMeminfo()
        val memTotal = mem?.get("MemTotal")
        val memAvail = mem?.get("MemAvailable")
        val usedMb = if (memTotal != null && memAvail != null && memTotal > 0L) memTotal - memAvail else memory.first
        val swapTotal = mem?.get("SwapTotal")
        val swapFree = mem?.get("SwapFree")
        val clocks = readCpuCoreFrequencies()
        val gpu = readGpuMetrics()
        val watts = if (voltage != null && current != null) voltage * abs(current) / 1000f else null
        return MonitorStats(
            cpuPercent = cpu,
            ramUsedMb = usedMb,
            ramTotalMb = memory.second,
            cpuMhz = clocks.firstOrNull(),
            cpuCoreClocks = if (clocks.isEmpty()) "N/A" else clocks.mapIndexed { i, mhz -> "${i}:$mhz" }.joinToString("  ") + " MHz",
            batteryPercent = pct,
            batteryTempC = batteryTemp,
            socTempC = readSocTemperature(),
            voltageV = voltage,
            currentMa = current,
            downMbps = down,
            upMbps = up,
            thermal = thermalLabel(thermalLevel),
            gpu = gpu.name,
            gpuMhz = gpu.mhz,
            gpuLoadPercent = gpu.load,
            powerW = watts,
            cpuEstimated = false,
            thermalLevel = thermalLevel,
            charging = chargingLabel,
            ramAvailMb = memAvail,
            cachedMb = if (mem != null) (mem["Cached"] ?: 0L) + (mem["Buffers"] ?: 0L) else null,
            swapUsedMb = if (swapTotal != null && swapFree != null) swapTotal - swapFree else null,
            swapTotalMb = swapTotal,
            cpuIsAppUsage = cpuIsAppUsage
        )
    }

    private fun readCpuPercent(): Int? {
        return try {
            val line = File("/proc/stat").bufferedReader().use { reader ->
                reader.lineSequence().firstOrNull { it.startsWith("cpu ") }
            } ?: return null
            val values = line.trim().split(Regex("\\s+")).drop(1).mapNotNull { it.toLongOrNull() }
            if (values.size < 4) return null
            // guest and guest_nice are already included in user/nice; don't count them twice.
            val total = values.take(8).sum()
            val idle = values[3] + (values.getOrNull(4) ?: 0L)
            val old = previousCpu
            previousCpu = total to idle
            if (old == null) null else {
                val dt = total - old.first
                val di = idle - old.second
                if (dt <= 0L || di < 0L || di > dt) null
                else (((dt - di).toDouble() / dt) * 100.0).roundToInt().coerceIn(0, 100)
            }
        } catch (_: Exception) { null }
    }

    /**
     * Restricted Android kernels sometimes hide /proc/stat from ordinary apps.
     * In that case report this app's own CPU use rather than inventing a device-wide figure.
     * The UI labels this fallback explicitly as APP CPU.
     */
    private fun readAppCpuPercent(): Int? = try {
        val nowWall = android.os.SystemClock.elapsedRealtime()
        val nowCpu = Process.getElapsedCpuTime()
        val oldWall = previousAppWallMs
        val oldCpu = previousAppCpuMs
        previousAppWallMs = nowWall
        previousAppCpuMs = nowCpu
        if (oldWall == null || oldCpu == null) null else {
            val wallDelta = nowWall - oldWall
            val cpuDelta = nowCpu - oldCpu
            if (wallDelta <= 0L || cpuDelta < 0L) null
            else ((cpuDelta.toDouble() / wallDelta.toDouble()) * 100.0).roundToInt().coerceIn(0, 100)
        }
    } catch (_: Exception) { null }


    /** /proc/meminfo values converted from kB to MB; null if unreadable. */
    private fun readMeminfo(): Map<String, Long>? {
        return try {
            val map = HashMap<String, Long>()
            File("/proc/meminfo").forEachLine { line ->
                val parts = line.trim().split(Regex("\\s+"))
                if (parts.size >= 2) {
                    val value = parts[1].toLongOrNull()
                    if (value != null) map[parts[0].removeSuffix(":")] = value / 1024L
                }
            }
            if (map.isEmpty()) null else map
        } catch (_: Exception) {
            null
        }
    }

    private fun readLongOrNull(file: File): Long? =
        try { file.readText().trim().toLongOrNull() } catch (_: Exception) { null }

    /** Read one current frequency per CPU core; access may be restricted by the vendor kernel. */
    private fun readCpuCoreFrequencies(): List<Int> {
        val cpuDir = File("/sys/devices/system/cpu")
        val cores = cpuDir.listFiles()?.mapNotNull { dir ->
            val match = Regex("cpu(\\d+)").matchEntire(dir.name) ?: return@mapNotNull null
            match.groupValues[1].toIntOrNull()
        }?.sorted() ?: return emptyList()
        return cores.mapNotNull { core ->
            val candidates = listOf(
                File("/sys/devices/system/cpu/cpu$core/cpufreq/scaling_cur_freq"),
                File("/sys/devices/system/cpu/cpu$core/cpufreq/cpuinfo_cur_freq")
            )
            candidates.firstNotNullOfOrNull { file ->
                try { file.readText().trim().toLong().takeIf { it > 0 }?.div(1000)?.toInt() }
                catch (_: Exception) { null }
            }
        }
    }

    private data class GpuMetrics(val name: String, val mhz: Int?, val load: Int?)

    /** Qualcomm KGSL nodes are commonly readable on Snapdragon devices, but not guaranteed. */
    private fun readGpuMetrics(): GpuMetrics {
        val name = if (Build.HARDWARE.contains("qcom", ignoreCase = true) || Build.BOARD.contains("kona", ignoreCase = true)) "Adreno (Qualcomm)" else "GPU"
        val freqFiles = listOf(
            File("/sys/class/kgsl/kgsl-3d0/gpuclk"),
            File("/sys/class/devfreq/kgsl-3d0/cur_freq"),
            File("/sys/class/devfreq/kgsl-3d0/device/cur_freq")
        )
        val freq = freqFiles.firstNotNullOfOrNull { file ->
            try {
                val raw = file.readText().trim().toLong()
                if (raw <= 0) null else if (raw > 10_000_000L) (raw / 1_000_000L).toInt() else (raw / 1000L).toInt()
            } catch (_: Exception) { null }
        }
        val busy = try {
            val parts = File("/sys/class/kgsl/kgsl-3d0/gpubusy").readText().trim().split(Regex("\\s+"))
            val used = parts.getOrNull(0)?.toLongOrNull()
            val total = parts.getOrNull(1)?.toLongOrNull()
            if (used != null && total != null && total > 0) ((used * 100L) / total).toInt().coerceIn(0, 100) else null
        } catch (_: Exception) { null }
        return GpuMetrics(name, freq, busy)
    }

    /** Only labels a sensor as SoC when its kernel zone name clearly identifies CPU/AP/SoC. */
    private fun readSocTemperature(): Float? {
        val zones = File("/sys/class/thermal").listFiles()?.filter { it.name.startsWith("thermal_zone") } ?: return null
        for (zone in zones) {
            try {
                val type = File(zone, "type").readText().trim().lowercase(Locale.US)
                if (!(type.contains("cpu") || type.contains("soc") || type.startsWith("ap") || type.contains("tsens"))) continue
                val raw = File(zone, "temp").readText().trim().toLongOrNull() ?: continue
                val celsius = if (raw > 1000) raw / 1000f else raw.toFloat()
                if (celsius in 0f..120f) return celsius
            } catch (_: Exception) { }
        }
        return null
    }

    /** Android thermal status 0..6 (none, light, moderate, severe, critical, emergency, shutdown); -1 if unknown. */
    private fun readThermalLevel(): Int {
        if (Build.VERSION.SDK_INT >= 29) {
            return try {
                context.getSystemService(PowerManager::class.java).currentThermalStatus
            } catch (_: Exception) {
                -1
            }
        }
        return -1
    }

    private fun thermalLabel(level: Int): String = when (level) {
        0 -> "Bình thường"
        1 -> "Nhẹ"
        2 -> "Vừa"
        3 -> "Nặng"
        4 -> "Nghiêm trọng"
        5 -> "Khẩn cấp"
        6 -> "Sắp tắt máy"
        else -> "N/A"
    }

    companion object {
        fun fmt(value: Float?): String = value?.let { String.format(Locale.US, "%.1f", it) } ?: "N/A"
    }
}
