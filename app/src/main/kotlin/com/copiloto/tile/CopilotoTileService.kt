package com.copiloto.tile

import android.graphics.drawable.Icon
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.copiloto.R
import com.copiloto.core.common.AppLogger
import com.copiloto.core.domain.DrivingState
import com.copiloto.core.domain.DrivingStatusHolder
import com.copiloto.core.platform.ServiceContract
import com.copiloto.service.ServiceStartGate
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject

/** Ajuste rápido de un toque para armar/desarmar el asistente. */
class CopilotoTileService : TileService(), KoinComponent {

    private val logger: AppLogger by inject()
    private val statusHolder: DrivingStatusHolder by inject()

    override fun onStartListening() {
        super.onStartListening()
        refreshTile()
    }

    override fun onClick() {
        super.onClick()
        val state = statusHolder.current().state
        val action = if (state == DrivingState.Idle) {
            ServiceContract.ACTION_TILE_TOGGLE
        } else {
            ServiceContract.ACTION_DISARM
        }
        val started = ServiceStartGate.start(this, action, logger)
        logger.info("TILE", "CLICK", "Tile pulsado", metrics = mapOf("armed" to if (state != DrivingState.Idle) 1.0 else 0.0, "started" to if (started) 1.0 else 0.0))
        refreshTile()
    }

    private fun refreshTile() {
        val tile: Tile = qsTile ?: return
        val armed = statusHolder.current().state != DrivingState.Idle && !statusHolder.current().muted
        tile.label = "Kitt Copiloto"
        tile.icon = Icon.createWithResource(this, R.drawable.ic_tile)
        tile.state = if (armed) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.subtitle = when {
            statusHolder.current().muted -> "Silenciado"
            armed -> statusHolder.current().state.label
            else -> "En espera"
        }
        tile.updateTile()
    }
}
