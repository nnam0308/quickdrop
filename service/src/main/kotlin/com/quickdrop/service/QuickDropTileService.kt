package com.quickdrop.service

import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.quickdrop.protocol.VisibilityMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Quick Settings Tile toggling QuickDrop visibility between "Everyone (10 min)" and "Hidden".
 */
class QuickDropTileService : TileService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    override fun onStartListening() {
        super.onStartListening()
        scope.launch {
            val settings = QuickDropPreferences(this@QuickDropTileService).settingsFlow.first()
            updateTile(settings.isCurrentlyVisible)
        }
    }

    override fun onClick() {
        super.onClick()
        scope.launch {
            val prefs = QuickDropPreferences(this@QuickDropTileService)
            val current = prefs.settingsFlow.first()
            val nextVisible = !current.isCurrentlyVisible
            prefs.setVisibilityMode(
                if (nextVisible) VisibilityMode.EVERYONE_10_MIN else VisibilityMode.HIDDEN
            )
            if (nextVisible) {
                QuickDropForegroundService.start(
                    context = this@QuickDropTileService,
                    title = "QuickDrop",
                    status = "Temporarily visible to everyone",
                )
            } else {
                QuickDropForegroundService.stop(this@QuickDropTileService)
            }
            updateTile(nextVisible)
        }
    }

    private fun updateTile(active: Boolean) {
        val tile = qsTile ?: return
        tile.state = if (active) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.label = "QuickDrop"
        tile.subtitle = if (active) "Visible" else "Hidden"
        tile.updateTile()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
