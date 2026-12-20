package com.thienbach.dexmonitor

import android.app.Activity
import android.os.Bundle
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView

class SoundProfileActivity : Activity() {
    private lateinit var status: TextView
    private lateinit var autoSwitch: Switch
    private lateinit var presetGrid: LinearLayout
    private lateinit var eqPanel: LinearLayout
    private val sliders = mutableListOf<SeekBar>()

    private val bg = Color.rgb(7, 15, 27)
    private val cardColor = Color.rgb(22, 37, 57)
    private val stroke = Color.rgb(48, 72, 98)
    private val textColor = Color.rgb(239, 246, 253)
    private val muted = Color.rgb(154, 176, 198)
    private val cyan = Color.rgb(75, 197, 255)
    private val teal = Color.rgb(92, 226, 185)
    private val purple = Color.rgb(183, 154, 255)

    private fun rounded(fill: Int): GradientDrawable = GradientDrawable().apply {
        setColor(fill)
        cornerRadius = 22f
        setStroke(1, stroke)
    }

    private fun card(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(18, 16, 18, 16)
        background = rounded(cardColor)
    }

    private fun label(value: String, size: Float = 13f, color: Int = textColor): TextView =
        TextView(this).apply { text = value; textSize = size; setTextColor(color) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = "Âm thanh"
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(20, 22, 20, 24)
            setBackgroundColor(bg)
        }
        root.addView(label("SOUND STUDIO", 21f).apply {
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        })
        root.addView(label("Chọn chất âm hoặc tự tinh chỉnh EQ theo tai nghe / loa đang dùng.", 12f, muted).apply {
            setPadding(0, 5, 0, 18)
        })

        val autoCard = card()
        autoCard.addView(label("TỰ ĐỘNG CHO YOUTUBE", 10f, teal))
        autoSwitch = Switch(this).apply {
            text = "Tự áp dụng khi YouTube phát nhạc / video"
            setTextColor(textColor)
            isChecked = SoundProfileController.isAutoEnabled(this@SoundProfileActivity)
            setOnCheckedChangeListener { _, checked ->
                SoundProfileController.setAutoEnabled(this@SoundProfileActivity, checked)
                SoundProfileController.onForegroundPackage(this@SoundProfileActivity, MediaSessionBridge.activeController?.packageName)
                updateStatus()
            }
        }
        autoCard.addView(autoSwitch)
        autoCard.addView(label("Nhận biết YouTube qua MediaSession, không cần bật Trợ năng hay phím tắt.", 11f, muted).apply {
            setPadding(0, 6, 0, 0)
        })
        root.addView(autoCard)

        val presets = card()
        presets.addView(label("CHẤT ÂM", 10f, cyan))
        presets.addView(label("Chạm một lần để áp dụng cấu hình.", 11f, muted).apply { setPadding(0, 4, 0, 10) })
        presetGrid = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        presets.addView(presetGrid)
        root.addView(presets, LinearLayout.LayoutParams(-1, -2).apply { topMargin = 12 })

        val eq = card()
        eq.addView(label("EQUALIZER 5 DẢI", 10f, purple))
        eq.addView(label("Kéo thanh để chỉnh. Thay đổi được lưu và áp dụng khi thả tay.", 11f, muted).apply {
            setPadding(0, 4, 0, 10)
        })
        eqPanel = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        eq.addView(eqPanel)
        eq.addView(TextView(this).apply {
            text = "ĐẶT LẠI EQ · 0 dB"
            textSize = 10f
            gravity = Gravity.CENTER
            setTextColor(cyan)
            setPadding(12, 12, 12, 12)
            background = rounded(Color.rgb(27, 55, 81))
            isClickable = true
            setOnClickListener {
                val zero = IntArray(5) { 0 }
                sliders.forEach { it.progress = 15 }
                SoundProfileController.applyCustom(this@SoundProfileActivity, zero)
                buildPresets()
                updateStatus()
            }
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = 8 })
        root.addView(eq, LinearLayout.LayoutParams(-1, -2).apply { topMargin = 12 })

        status = label("", 12f, teal).apply { setPadding(2, 16, 2, 0) }
        root.addView(status)
        root.addView(label("GHI CHÚ", 10f, muted).apply { setPadding(2, 18, 2, 4) })
        root.addView(label("EQ toàn hệ thống phụ thuộc Android và firmware Samsung. Nếu thiết bị từ chối xử lý âm thanh, cấu hình vẫn được lưu nhưng hiệu ứng có thể không áp dụng. Âm thanh vòm là giả lập hiệu ứng stereo.", 11f, muted))
        root.addView(TextView(this).apply {
            text = "TẮT HIỆU ỨNG ÂM THANH"
            textSize = 11f
            gravity = Gravity.CENTER
            setTextColor(Color.rgb(255, 150, 160))
            setPadding(14, 14, 14, 14)
            background = rounded(Color.rgb(55, 35, 47))
            isClickable = true
            setOnClickListener { SoundProfileController.disable(); updateStatus() }
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = 14 })

        setContentView(ScrollView(this).apply { addView(root) })
        buildPresets()
        buildEqualizer()
        updateStatus()
    }

    private fun buildPresets() {
        presetGrid.removeAllViews()
        val items = listOf(
            SoundProfileController.STANDARD to "Standard",
            SoundProfileController.SURROUND to "Vòm",
            SoundProfileController.GAME to "Game",
            SoundProfileController.CINEMA to "Cinema",
            SoundProfileController.BALLAD to "Ballad",
            SoundProfileController.CUSTOM to "Tùy chỉnh"
        )
        items.chunked(2).forEach { pair ->
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            pair.forEachIndexed { index, item ->
                val active = SoundProfileController.selected(this) == item.first
                val button = TextView(this).apply {
                    text = (if (active) "✓  " else "") + item.second
                    textSize = 13f
                    gravity = Gravity.CENTER
                    setTextColor(if (active) textColor else muted)
                    setPadding(8, 13, 8, 13)
                    background = rounded(if (active) Color.rgb(34, 76, 108) else Color.rgb(28, 45, 65))
                    isClickable = true
                    setOnClickListener {
                        if (item.first == SoundProfileController.CUSTOM) {
                            val levels = IntArray(5) { i -> sliders.getOrNull(i)?.progress?.minus(15) ?: 0 }
                            SoundProfileController.applyCustom(this@SoundProfileActivity, levels)
                        } else {
                            SoundProfileController.select(this@SoundProfileActivity, item.first)
                        }
                        buildPresets()
                        updateStatus()
                    }
                }
                row.addView(button, LinearLayout.LayoutParams(0, -2, 1f).apply {
                    if (index == 0) rightMargin = 8
                })
            }
            presetGrid.addView(row, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = 8 })
        }
    }

    private fun buildEqualizer() {
        eqPanel.removeAllViews()
        sliders.clear()
        val names = listOf("Bass · 60 Hz", "Low Mid · 230 Hz", "Mid · 910 Hz", "High Mid · 3.6 kHz", "Treble · 14 kHz")
        val values = SoundProfileController.customLevels(this)
        names.forEachIndexed { index, name ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            row.addView(label(name, 12f), LinearLayout.LayoutParams(0, -2, 1f))
            val value = label("${values[index]} dB", 11f, cyan)
            row.addView(value)
            eqPanel.addView(row)
            val slider = SeekBar(this).apply {
                max = 30
                progress = values[index] + 15
                progressTintList = android.content.res.ColorStateList.valueOf(cyan)
                thumbTintList = android.content.res.ColorStateList.valueOf(textColor)
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                        value.text = "${progress - 15} dB"
                    }
                    override fun onStartTrackingTouch(seekBar: SeekBar?) {}
                    override fun onStopTrackingTouch(seekBar: SeekBar?) {
                        val levels = IntArray(5) { i -> sliders.getOrNull(i)?.progress?.minus(15) ?: 0 }
                        SoundProfileController.applyCustom(this@SoundProfileActivity, levels)
                        buildPresets()
                        updateStatus()
                    }
                })
            }
            sliders.add(slider)
            eqPanel.addView(slider, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = 8 })
        }
    }

    private fun updateStatus() { status.text = SoundProfileController.lastStatus }

    override fun onResume() {
        super.onResume()
        if (::autoSwitch.isInitialized) {
            autoSwitch.isChecked = SoundProfileController.isAutoEnabled(this)
            updateStatus()
        }
    }
}
