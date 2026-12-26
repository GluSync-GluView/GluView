package com.gluview.app.service

import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import androidx.annotation.RequiresApi
import com.gluview.app.R
import com.gluview.app.alert.AlertManager
import com.gluview.app.util.inAppLanguage
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import javax.inject.Inject

@RequiresApi(Build.VERSION_CODES.N)
@AndroidEntryPoint
class GluViewTileService : TileService() {

    @Inject lateinit var alertManager: AlertManager

    private val scope = MainScope()

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    // O bloco costuma ser quem acorda o app: antes de ler a soneca guardada, ele diria que não há nenhuma.
    override fun onStartListening() {
        super.onStartListening()
        scope.launch { alertManager.awaitSnooze(); refreshTile() }
    }

    override fun onClick() {
        super.onClick()
        val done = alertManager.toggleSilence(hours = 2)
        scope.launch { done.join(); refreshTile() }
    }

    private fun refreshTile() {
        val tile = qsTile ?: return
        val res = inAppLanguage()
        if (alertManager.isSilenced()) {
            tile.state = Tile.STATE_ACTIVE
            tile.label = res.getString(R.string.tile_silenced_label)
            tile.contentDescription = res.getString(R.string.tile_silenced_desc)
        } else {
            tile.state = Tile.STATE_INACTIVE
            tile.label = res.getString(R.string.tile_label)
            tile.contentDescription = res.getString(R.string.tile_active_desc)
        }
        tile.updateTile()
    }
}
