package com.thienbach.dexmonitor

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.pm.PackageManager
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView

class MainActivity : Activity() {
    private val prefs by lazy { getSharedPreferences("monitor", MODE_PRIVATE) }
    private var startAfterOverlayGrant = false

    private fun startMonitorService() {
        if (!Settings.canDrawOverlays(this)) return
        val intent = Intent(this, MonitorService::class.java).setAction(MonitorService.ACTION_REFRESH)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(intent)
        else startService(intent)
    }

    override fun onResume() {
        super.onResume()
        if (startAfterOverlayGrant && Settings.canDrawOverlays(this)) {
            startAfterOverlayGrant = false
            startMonitorService()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(28, 28, 28, 28)
        }
        root.addView(TextView(this).apply {
            text = "DeX Monitor 0.9.3\n\nThanh giám sát nổi dành cho Samsung DeX. Cấp quyền Overlay rồi bật thanh."
            textSize = 19f
            setPadding(0, 0, 0, 18)
        })
        root.addView(TextView(this).apply { text = "Khoảng cách phía trên Taskbar: ${prefs.getInt("bottom_offset", 58)} dp" })
        val offset = SeekBar(this).apply {
            max = 88
            progress = (prefs.getInt("bottom_offset", 58) - 32).coerceIn(0, 88)
        }
        root.addView(offset, LinearLayout.LayoutParams(-1, -2))
        offset.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                (root.getChildAt(1) as TextView).text = "Khoảng cách phía trên Taskbar: ${progress + 32} dp"
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                prefs.edit().putInt("bottom_offset", (seekBar?.progress ?: 26) + 32).apply()
            }
        })
        root.addView(TextView(this).apply { text = "Độ đậm nền: ${prefs.getInt("opacity", 94)}%" })
        val opacity = SeekBar(this).apply {
            max = 45
            progress = (prefs.getInt("opacity", 94) - 55).coerceIn(0, 45)
        }
        root.addView(opacity, LinearLayout.LayoutParams(-1, -2))
        opacity.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                (root.getChildAt(3) as TextView).text = "Độ đậm nền: ${progress + 55}%"
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                prefs.edit().putInt("opacity", (seekBar?.progress ?: 39) + 55).apply()
            }
        })
        root.addView(Button(this).apply {
            text = "1. Cấp quyền Overlay"
            setOnClickListener {
                if (!Settings.canDrawOverlays(this@MainActivity)) {
                    startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
                }
            }
        })
        root.addView(Button(this).apply {
            text = "2. Cấp quyền Usage Access (thống kê ứng dụng)"
            setOnClickListener {
                startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
            }
        })
        root.addView(Button(this).apply {
            text = "3. Bật / áp dụng thanh DeX Monitor"
            setOnClickListener {
                if (!Settings.canDrawOverlays(this@MainActivity)) {
                    startAfterOverlayGrant = true
                    startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
                } else {
                    startMonitorService()
                }
            }
        })
        root.addView(Button(this).apply {
            text = "4. Tắt thanh giám sát"
            setOnClickListener { stopService(Intent(this@MainActivity, MonitorService::class.java)) }
        })
        root.addView(TextView(this).apply {
            text = "Lưu ý: thanh là cửa sổ nổi riêng, không được nhúng vào Taskbar Samsung. Thống kê ứng dụng chỉ là thời gian dùng foreground trong 24 giờ, không phải danh sách tiến trình sống hoặc RAM từng app. Bảng chi tiết tự thu gọn sau 10 giây. Khi tất cả màn hình tắt, overlay được gỡ và vòng đọc số liệu tạm dừng; khi màn hình DeX/điện thoại bật lại, ứng dụng thử tạo lại overlay. Ở chế độ thu gọn, chu kỳ đọc giảm còn 2,5 giây."
            textSize = 12f
            setPadding(0, 18, 0, 0)
        })
        root.addView(Button(this).apply {
            text = "5. Đặt lại vị trí thanh"
            setOnClickListener {
                prefs.edit().remove("pos_x").remove("pos_y").remove("pos_x_dp").remove("pos_y_dp").apply()
                if (Settings.canDrawOverlays(this@MainActivity)) startMonitorService()
            }
        })
        root.addView(Button(this).apply {
            text = "7. Mở cửa sổ giám sát (dùng trong DeX, nên chọn cách này)"
            setOnClickListener {
                startActivity(Intent(this@MainActivity, MonitorActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
        })
        root.addView(Button(this).apply {
            text = "8. Bật phím tắt Ctrl+Shift+Esc / Ctrl+Alt+Del (Trợ năng)"
            setOnClickListener {
                AlertDialog.Builder(this@MainActivity)
                    .setTitle("Bật phím tắt")
                    .setMessage("Trong màn hình tiếp theo, chọn DeX Monitor – phím tắt rồi bật công tắc. Nếu bị chặn \"cài đặt bị hạn chế\", vào Cài đặt > Ứng dụng > DeX Monitor > dấu ⋮ > Cho phép cài đặt bị hạn chế, rồi làm lại. Sau đó bấm Ctrl+Shift+Esc (hoặc Ctrl+Alt+Del) để mở cửa sổ giám sát.")
                    .setPositiveButton("Mở cài đặt") { _, _ ->
                        startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                    }
                    .setNegativeButton("Đóng", null)
                    .show()
            }
        })
        root.addView(Button(this).apply {
            text = "9. Cách thêm ô nhanh cạnh Wi-Fi"
            setOnClickListener {
                AlertDialog.Builder(this@MainActivity)
                    .setTitle("Ô nhanh trên taskbar DeX")
                    .setMessage("Mở bảng nhanh (bấm vào cụm Wi-Fi/pin ở góc phải taskbar), bấm biểu tượng chỉnh sửa (dấu ⋮ hoặc bút), kéo ô \"DeX Monitor\" và ô \"Dọn app nền\" vào danh sách. Tùy phiên bản One UI, tên nút chỉnh sửa có thể khác.")
                    .setPositiveButton("Đã hiểu", null)
                    .show()
            }
        })
        root.addView(Button(this).apply {
            text = "10. Bộ chỉnh âm thanh / tự động cho YouTube"
            setOnClickListener {
                startActivity(Intent(this@MainActivity, SoundProfileActivity::class.java))
            }
        })
        val diagTitle = TextView(this).apply {
            text = "Chẩn đoán hiển thị (chụp ảnh phần này gửi lại nếu thanh không hiện trên màn hình DeX):"
            textSize = 13f
            setPadding(0, 24, 0, 6)
        }
        val diagText = TextView(this).apply {
            textSize = 11f
            setTextIsSelectable(true)
            text = prefs.getString("diag", "Chưa có dữ liệu. Bấm nút 3, rồi cắm vào hub/DeX và bấm nút 6.")
        }
        root.addView(diagTitle)
        root.addView(diagText)
        root.addView(Button(this).apply {
            text = "6. Làm mới chẩn đoán"
            setOnClickListener {
                diagText.text = prefs.getString("diag", "Chưa có dữ liệu.")
            }
        })
        setContentView(ScrollView(this).apply { addView(root) })
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
    }
}
