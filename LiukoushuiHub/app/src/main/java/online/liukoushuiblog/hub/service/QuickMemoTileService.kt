package online.liukoushuiblog.hub.service

import android.app.PendingIntent
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import online.liukoushuiblog.hub.R
import online.liukoushuiblog.hub.ui.share.ShareTargetActivity

/**
 * Android 下拉控制中心快捷设置磁贴 (Quick Settings TileService)
 * 允许用户在任意界面下拉通知栏，一键点击唤起轻量速记半窗。
 */
class QuickMemoTileService : TileService() {

    override fun onClick() {
        super.onClick()

        val intent = Intent(this, ShareTargetActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val pendingIntent = PendingIntent.getActivity(
                this,
                0,
                intent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            startActivityAndCollapse(pendingIntent)
        } else {
            @Suppress("DEPRECATION")
            startActivityAndCollapse(intent)
        }
    }

    override fun onStartListening() {
        super.onStartListening()
        val tile = qsTile ?: return
        tile.state = Tile.STATE_ACTIVE
        tile.label = getString(R.string.quick_memo_tile_label)
        tile.icon = Icon.createWithResource(this, R.drawable.ic_quick_memo)
        tile.updateTile()
    }
}
