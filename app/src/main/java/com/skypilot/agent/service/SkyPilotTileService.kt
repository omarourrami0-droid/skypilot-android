package com.skypilot.agent.service

import android.Manifest
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.widget.Toast
import androidx.core.content.ContextCompat
import com.skypilot.agent.MainActivity
import com.skypilot.agent.config.SecurePrefs
import com.skypilot.agent.i18n.AppStrings
import com.skypilot.agent.live.AgentStateStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Quick Settings Tile allowing one-tap activation/deactivation of SkyPilot
 * directly from the Android notification shade on any screen.
 * Security: when device is locked, requires unlocking first via `unlockAndRun` before starting a live session.
 */
class SkyPilotTileService : TileService() {

    private var tileScope: CoroutineScope? = null
    private var stateJob: Job? = null

    override fun onStartListening() {
        super.onStartListening()
        refreshTile(AgentStateStore.state.value.isRunning)
        stateJob?.cancel()
        tileScope?.cancel()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        tileScope = scope
        stateJob = scope.launch {
            AgentStateStore.state
                .map { it.isRunning }
                .distinctUntilChanged()
                .collect { running ->
                    refreshTile(running)
                }
        }
    }

    override fun onStopListening() {
        stateJob?.cancel()
        stateJob = null
        tileScope?.cancel()
        tileScope = null
        super.onStopListening()
    }

    override fun onDestroy() {
        stateJob?.cancel()
        stateJob = null
        tileScope?.cancel()
        tileScope = null
        super.onDestroy()
    }

    override fun onClick() {
        super.onClick()
        val running = AgentStateStore.state.value.isRunning
        if (running) {
            // Emergency stop is always allowed immediately, even on lock screen
            SkyPilotForegroundService.stop(this)
            refreshTile(false)
            return
        }

        val startAction = Runnable {
            val prefs = SecurePrefs(this)
            val str = AppStrings.forCode(prefs.uiLanguage)
            val hasMic = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.RECORD_AUDIO
            ) == PackageManager.PERMISSION_GRANTED
            if (!prefs.hasCredentialsFor(prefs.model) || !hasMic) {
                Toast.makeText(this, str.needSetupLaunchToast, Toast.LENGTH_LONG).show()
                val intent = Intent(this, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    val pi = PendingIntent.getActivity(
                        this,
                        201,
                        intent,
                        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                    )
                    startActivityAndCollapse(pi)
                } else {
                    @Suppress("DEPRECATION")
                    startActivityAndCollapse(intent)
                }
                return@Runnable
            }
            SkyPilotForegroundService.start(this)
            refreshTile(true)
        }

        if (isLocked) {
            unlockAndRun(startAction)
        } else {
            startAction.run()
        }
    }

    private fun refreshTile(running: Boolean) {
        val tile = qsTile ?: return
        val str = AppStrings.forCode(SecurePrefs(this).uiLanguage)
        tile.state = if (running) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.label = "SkyPilot"
        tile.subtitle = if (running) str.tileActiveSub else str.tileIdleSub
        tile.updateTile()
    }
}
