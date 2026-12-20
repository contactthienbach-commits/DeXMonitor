package com.thienbach.dexmonitor

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

class MainActivity : Activity() {
    private lateinit var usageStatus: TextView
    private lateinit var mediaStatus: TextView

    private fun hasUsageAccess(): Boolean = try {
        val appOps = getSystemService(android.app.AppOpsManager::class.java)
        val mode = appOps.checkOpNoThrow(
            "android:get_usage_stats",
            android.os.Process.myUid(),
            packageName
        )
        mode == android.app.AppOpsManager.MODE_ALLOWED
    } catch (_: Exception) { false }

    private fun hasNotificationAccess(): Boolean {
        val enabled = Settings.Secure.getString(contentResolver, "enabled_notification_listeners").orEmpty()
        return enabled.contains(packageName)
    }

    private fun card(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(20, 18, 20, 18)
        background = android.graphics.drawable.GradientDrawable().apply {
            setColor(android.graphics.Color.rgb(22, 37, 57))
            cornerRadius = 24f
            setStroke(1, android.graphics.Color.rgb(48, 72, 98))
        }
    }

    private fun action(label: String, description: String, onClick: () -> Unit): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 8, 0, 8)
            addView(TextView(this@MainActivity).apply {
                text = label
                textSize = 15f
                setTextColor(android.graphics.Color.rgb(239, 246, 253))
                typeface = android.graphics.Typeface.DEFAULT_BOLD
            })
            addView(TextView(this@MainActivity).apply {
                text = description
                textSize = 12f
                setTextColor(android.graphics.Color.rgb(154, 176, 198))
                setPadding(0, 4, 0, 0)
            })
            isClickable = true
            isFocusable = true
            setOnClickListener { onClick() }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = "Cài đặt DeX Monitor"
        val bg = android.graphics.Color.rgb(7, 15, 27)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(22, 22, 22, 24)
            setBackgroundColor(bg)
        }
        root.addView(TextView(this).apply {
            text = "CÀI ĐẶT"
            textSize = 22f
            setTextColor(android.graphics.Color.rgb(239, 246, 253))
            typeface = android.graphics.Typeface.DEFAULT_BOLD
        })
        root.addView(TextView(this).apply {
            text = "Chỉ giữ lại những quyền và tính năng DeX Monitor thực sự sử dụng."
            textSize = 12f
            setTextColor(android.graphics.Color.rgb(154, 176, 198))
            setPadding(0, 5, 0, 18)
        })

        val usageCard = card()
        usageCard.addView(TextView(this).apply {
            text = "THỐNG KÊ ỨNG DỤNG"
            textSize = 10f
            letterSpacing = 0.08f
            setTextColor(android.graphics.Color.rgb(75, 197, 255))
        })
        usageStatus = TextView(this).apply {
            textSize = 13f
            setTextColor(android.graphics.Color.rgb(239, 246, 253))
            setPadding(0, 8, 0, 4)
        }
        usageCard.addView(usageStatus)
        usageCard.addView(action("Cấp quyền Usage Access", "Dùng để đọc thời gian sử dụng ứng dụng trong 24 giờ. Không có quyền này, CPU/RAM và các thông số hệ thống vẫn hoạt động; riêng danh sách ứng dụng sẽ không có dữ liệu.") {
            startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
        })
        root.addView(usageCard)

        val mediaCard = card()
        val mediaTitle = TextView(this).apply {
            text = "ĐIỀU KHIỂN NHẠC"
            textSize = 10f
            letterSpacing = 0.08f
            setTextColor(android.graphics.Color.rgb(183, 154, 255))
        }
        mediaCard.addView(mediaTitle)
        mediaStatus = TextView(this).apply {
            textSize = 13f
            setTextColor(android.graphics.Color.rgb(239, 246, 253))
            setPadding(0, 8, 0, 4)
        }
        mediaCard.addView(mediaStatus)
        mediaCard.addView(action("Cấp quyền Truy cập thông báo", "Bắt buộc để nhận MediaSession từ YouTube và gửi lệnh phát / tạm dừng / chuyển bài.") {
            try { startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) } catch (_: Exception) { }
        })
        root.addView(mediaCard, LinearLayout.LayoutParams(-1, -2).apply { topMargin = 12 })

        val soundCard = card()
        soundCard.addView(TextView(this).apply {
            text = "ÂM THANH"
            textSize = 10f
            letterSpacing = 0.08f
            setTextColor(android.graphics.Color.rgb(92, 226, 185))
        })
        soundCard.addView(action("Bộ chỉnh âm thanh", "Chọn cấu hình, chỉnh EQ 5 dải và bật tự động khi có phiên phát YouTube.") {
            startActivity(Intent(this@MainActivity, SoundProfileActivity::class.java))
        })
        root.addView(soundCard, LinearLayout.LayoutParams(-1, -2).apply { topMargin = 12 })

        root.addView(TextView(this).apply {
            text = "Không còn Overlay, bật/tắt thanh nổi, đặt lại vị trí, phím tắt trợ năng hoặc hướng dẫn ô nhanh. DeX Monitor chạy trực tiếp trong cửa sổ DeX."
            textSize = 11f
            setTextColor(android.graphics.Color.rgb(104, 127, 151))
            setPadding(2, 18, 2, 0)
        })
        setContentView(ScrollView(this).apply { addView(root) })
        refreshStatuses()
    }

    override fun onResume() {
        super.onResume()
        if (::usageStatus.isInitialized) refreshStatuses()
    }

    private fun refreshStatuses() {
        usageStatus.text = if (hasUsageAccess()) "● Đã cấp quyền — thống kê ứng dụng sẵn sàng" else "○ Chưa cấp quyền — chỉ thiếu danh sách ứng dụng"
        mediaStatus.text = if (hasNotificationAccess()) "● Đã cấp quyền — có thể đọc phiên phát nhạc" else "○ Chưa cấp quyền — trình phát nhạc sẽ chưa kết nối"
    }
}
