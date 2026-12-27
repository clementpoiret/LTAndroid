package io.github.clementpoiret.ltandroid.tile

import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.widget.Toast
import io.github.clementpoiret.ltandroid.LTAndroidApplication
import io.github.clementpoiret.ltandroid.R
import io.github.clementpoiret.ltandroid.ServiceReadiness
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.io.IOException

class PauseQuickSettingsTileService : TileService() {
    private val container by lazy { (application as LTAndroidApplication).container }

    /** Nothing else asks for the first update of a tile that is added while this app is already running. */
    override fun onTileAdded() = refresh()

    override fun onStartListening() = refresh()

    override fun onClick() {
        // The panel may close and take this service with it before the choice is stored.
        container.appScope.launch(Dispatchers.Main) {
            try {
                val settings = container.settings
                settings.awaitLoaded()
                val current = settings.observeRuntimeSettings().value
                settings.setGloballyPaused(!current.globallyPaused)
            } catch (_: IOException) {
                Toast.makeText(applicationContext, R.string.qs_tile_save_failed, Toast.LENGTH_LONG).show()
            }
            refresh()
        }
    }

    private fun refresh() {
        val (tileState, subtitle) =
            when (container.readiness()) {
                ServiceReadiness.ACTIVE, ServiceReadiness.NO_APPS_ALLOWED ->
                    Tile.STATE_ACTIVE to R.string.qs_tile_active
                ServiceReadiness.PAUSED -> Tile.STATE_INACTIVE to R.string.qs_tile_paused
                ServiceReadiness.SETUP_REQUIRED -> Tile.STATE_UNAVAILABLE to R.string.qs_tile_setup_required
                ServiceReadiness.SERVICE_OFF -> Tile.STATE_UNAVAILABLE to R.string.qs_tile_service_off
                ServiceReadiness.CRASH_GUARD -> Tile.STATE_UNAVAILABLE to R.string.qs_tile_crash_guard
            }
        qsTile.apply {
            state = tileState
            label = getString(R.string.qs_tile_label)
            this.subtitle = getString(subtitle)
            contentDescription = label
            stateDescription = this.subtitle
            updateTile()
        }
    }
}
