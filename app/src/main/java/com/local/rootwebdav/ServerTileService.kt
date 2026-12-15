package com.local.rootwebdav

import android.content.Intent
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import androidx.core.content.ContextCompat

class ServerTileService : TileService() {
    override fun onStartListening() {
        qsTile?.state = if (ServerService.isRunning) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        qsTile?.updateTile()
    }

    override fun onClick() {
        val intent = Intent(this, ServerService::class.java)
        if (ServerService.isRunning) {
            intent.action = ServerService.ACTION_STOP
            startService(intent)
            qsTile?.state = Tile.STATE_INACTIVE
        } else {
            intent.action = ServerService.ACTION_START
            ContextCompat.startForegroundService(this, intent)
            qsTile?.state = Tile.STATE_ACTIVE
        }
        qsTile?.updateTile()
    }
}
