package com.seemantgeolabs.xpsleep.platform

import android.app.PendingIntent
import android.app.StatusBarManager
import android.content.ComponentName
import android.content.Context
import android.graphics.drawable.Icon
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import androidx.annotation.RequiresApi
import androidx.core.service.quicksettings.PendingIntentActivityWrapper
import androidx.core.service.quicksettings.TileServiceCompat
import com.seemantgeolabs.xpsleep.R
import com.seemantgeolabs.xpsleep.data.SleepStore
import com.seemantgeolabs.xpsleep.tracking.TrackingService
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged

/** Refresh only while Quick Settings is visible. Locked taps open the app after unlock. */
class SleepTile : TileService() {
    private val scope = MainScope()
    private var listening: Job? = null
    private var shown = TrackingShortcut.OPEN

    override fun onStartListening() {
        listening?.cancel()
        render(TrackingShortcut.OPEN)
        if (isLocked || !unlocked()) return
        listening = scope.launch {
            val store = SleepStore.get(this@SleepTile)
            val initial = try {
                withContext(Dispatchers.IO) { store.trackingState() }
            } catch (_: RuntimeException) {
                return@launch
            }
            combine(store.state, TrackingService.live) { library, live ->
                if (isLocked) TrackingShortcut.OPEN else trackingShortcut(if (library.ready) library else initial, live)
            }.distinctUntilChanged().collect(::render)
        }
    }

    private fun render(action: TrackingShortcut) {
        val tile = qsTile ?: return
        val name = getString(R.string.app_name)
        val status = getString(action.label)
        tile.state = if (action.active) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.contentDescription = "$name · $status"
        if (Build.VERSION.SDK_INT >= 29) {
            tile.label = name
            tile.subtitle = status
        } else tile.label = status
        tile.updateTile()
        shown = action
    }

    override fun onClick() {
        if (isLocked) unlockAndRun { open(TrackingShortcut.OPEN) }
        else open(shown)
    }

    private fun open(action: TrackingShortcut) {
        val launch = PendingIntentActivityWrapper(this, 613, action.intent(this), PendingIntent.FLAG_UPDATE_CURRENT, false)
        TileServiceCompat.startActivityAndCollapse(this, launch)
    }

    override fun onStopListening() {
        listening?.cancel()
        listening = null
        shown = TrackingShortcut.OPEN
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}

private const val MANUAL_TILE = "Open Quick Settings and use Edit to add XP-Sleep."

@RequiresApi(33)
internal fun tileRequestMessage(status: Int): String = when (status) {
    StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ADDED -> "Added XP-Sleep to Quick Settings."
    StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED -> "XP-Sleep is already in Quick Settings."
    StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_NOT_ADDED -> "Quick Settings stayed the same."
    else -> MANUAL_TILE
}

@RequiresApi(33)
internal fun Context.addSleepTile(result: (String) -> Unit) {
    try {
        val manager = getSystemService(StatusBarManager::class.java) ?: return result(MANUAL_TILE)
        manager.requestAddTileService(ComponentName(this, SleepTile::class.java), getString(R.string.app_name),
            Icon.createWithResource(this, R.drawable.ic_status), mainExecutor) { status ->
            result(tileRequestMessage(status))
        }
    } catch (_: RuntimeException) {
        result(MANUAL_TILE)
    }
}
