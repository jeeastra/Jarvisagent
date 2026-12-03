package com.example.service

import android.service.quicksettings.Tile
import android.service.quicksettings.TileService

class JarvisTile : TileService() {
    override fun onStartListening() {
        super.onStartListening()
        qsTile?.apply {
            state = if (JarvisService.isRunning) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
            updateTile()
        }
    }

    override fun onClick() {
        super.onClick()
        if (JarvisService.isRunning) {
            JarvisService.stop(this)
            qsTile?.state = Tile.STATE_INACTIVE
        } else {
            JarvisService.start(this)
            qsTile?.state = Tile.STATE_ACTIVE
        }
        qsTile?.updateTile()
    }
}
