package com.thienbach.dexmonitor

import android.app.Activity
import android.os.Bundle
import android.provider.Settings
import android.content.Intent
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView

class SoundProfileActivity : Activity() {
    private lateinit var status: TextView
    private lateinit var autoSwitch: Switch
    private lateinit var profileButtons: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(24, 24, 24, 24)
        }
        root.addView(TextView(this).apply {
            text = "BỘ CHỈNH ÂM THANH"
            textSize = 20f
            setTextColor(0xFFEAF0FA.toInt())
        })
        root.addView(TextView(this).apply {
            text = "Chọn chất âm để áp dụng cho đầu ra âm thanh của thiết bị."
            textSize = 13f
            setTextColor(0xFF9AA8BC.toInt())
            setPadding(0, 8, 0, 16)
        })
        autoSwitch = Switch(this).apply {
            text = "Tự động áp dụng khi mở YouTube"
            isChecked = SoundProfileController.isAutoEnabled(this@SoundProfileActivity)
            setOnCheckedChangeListener { _, checked ->
                SoundProfileController.setAutoEnabled(this@SoundProfileActivity, checked)
                updateStatus()
            }
        }
        root.addView(autoSwitch)
        root.addView(TextView(this).apply {
            text = "Để tự động nhận biết YouTube, bật dịch vụ Trợ năng DeX Monitor – Phím tắt. Usage Access hỗ trợ kiểm tra YouTube nếu bật tự động khi YouTube đã mở sẵn."
            textSize = 11f
            setTextColor(0xFF9AA8BC.toInt())
            setPadding(0, 8, 0, 8)
        })
        root.addView(android.widget.Button(this).apply {
            text = "Mở cài đặt Trợ năng"
            setOnClickListener { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = 6 })
        root.addView(android.widget.Button(this).apply {
            text = "Mở cài đặt Usage Access"
            setOnClickListener { startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)) }
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = 6 })
        root.addView(TextView(this).apply {
            text = "CHẾ ĐỘ ÂM THANH"
            textSize = 11f
            setTextColor(0xFF9AA8BC.toInt())
            setPadding(0, 22, 0, 8)
        })
        profileButtons = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(profileButtons)
        status = TextView(this).apply {
            textSize = 12f
            setTextColor(0xFF9FD8B5.toInt())
            setPadding(0, 18, 0, 0)
        }
        root.addView(status)
        root.addView(TextView(this).apply {
            text = "Tắt hiệu ứng âm thanh"
            textSize = 14f
            setTextColor(0xFFFFB0A0.toInt())
            setPadding(16, 14, 16, 14)
            setBackgroundColor(0xFF3A252B.toInt())
            setOnClickListener {
                SoundProfileController.disable()
                updateStatus()
            }
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = 14 })
        root.addView(TextView(this).apply {
            text = "Lưu ý: Android hạn chế ứng dụng bên ngoài chỉnh âm thanh của YouTube. DeX Monitor thử dùng EQ đầu ra toàn hệ thống (session 0, API Android đã đánh dấu deprecated). Một số máy Samsung có thể từ chối hoặc không hỗ trợ. Surround là giả lập, không biến loa stereo thành hệ thống loa thật."
            textSize = 11f
            setTextColor(0xFF9AA8BC.toInt())
            setPadding(0, 20, 0, 0)
        })
        setContentView(ScrollView(this).apply { addView(root) })
        rebuildButtons()
        updateStatus()
    }

    private fun rebuildButtons() {
        profileButtons.removeAllViews()
        val selected = SoundProfileController.selected(this)
        SoundProfileController.profileNames.forEach { (key, label) ->
            val button = TextView(this).apply {
                text = (if (key == selected) "✓  " else "") + label
                textSize = 15f
                setTextColor(0xFFEAF0FA.toInt())
                setPadding(16, 14, 16, 14)
                setBackgroundColor(if (key == selected) 0xFF263D59.toInt() else 0xFF172235.toInt())
                setOnClickListener {
                    SoundProfileController.select(this@SoundProfileActivity, key)
                    rebuildButtons()
                    updateStatus()
                }
            }
            profileButtons.addView(button, LinearLayout.LayoutParams(-1, -2).apply {
                bottomMargin = 8
            })
        }
    }

    private fun updateStatus() {
        status.text = SoundProfileController.lastStatus
    }

    override fun onResume() {
        super.onResume()
        if (::autoSwitch.isInitialized) {
            autoSwitch.isChecked = SoundProfileController.isAutoEnabled(this)
            updateStatus()
        }
    }
}
