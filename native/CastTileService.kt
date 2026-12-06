package com.example.screen_cast

import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService

/** زر في لوحة الإعدادات السريعة: يبدأ/يوقف العرض من غير ما تفتح التطبيق. */
class CastTileService : TileService() {
    override fun onStartListening() {
        refresh()
    }

    private fun refresh() {
        val t = qsTile ?: return
        t.state = if (MirrorService.running) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        t.label = "عرض الشاشة"
        t.updateTile()
    }

    @Suppress("DEPRECATION")
    override fun onClick() {
        if (MirrorService.running) {
            stopService(Intent(this, MirrorService::class.java))
            refresh()
            return
        }
        val i = Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .putExtra("autostart", true)
        if (Build.VERSION.SDK_INT >= 34) {
            startActivityAndCollapse(
                PendingIntent.getActivity(this, 0, i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            )
        } else {
            startActivityAndCollapse(i)
        }
    }
}
