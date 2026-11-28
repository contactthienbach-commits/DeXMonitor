package com.thienbach.dexmonitor

import android.content.Intent
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.widget.Toast

/** Quick panel tile that opens the monitor window. */
class MonitorTileService : TileService() {
    override fun onStartListening() {
        super.onStartListening()
        qsTile?.let {
            it.state = Tile.STATE_INACTIVE
            it.label = "DeX Monitor"
            it.updateTile()
        }
    }

    override fun onClick() {
        super.onClick()
        val intent = Intent(this, MonitorActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        startActivityAndCollapse(intent)
    }
}

/** Quick panel tile that closes background apps. */
class CleanTileService : TileService() {
    override fun onStartListening() {
        super.onStartListening()
        qsTile?.let {
            it.state = Tile.STATE_INACTIVE
            it.label = "Dọn app nền"
            it.updateTile()
        }
    }

    override fun onClick() {
        super.onClick()
        BackgroundCleaner.clean(this)
        Toast.makeText(this, "Đã gửi lệnh dọn app chạy nền (kết quả xem trong cửa sổ DeX Monitor)", Toast.LENGTH_SHORT).show()
    }
}
