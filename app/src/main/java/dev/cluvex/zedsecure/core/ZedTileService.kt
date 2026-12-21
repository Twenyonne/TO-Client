package dev.cluvex.zedsecure.core

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.toclient.integration.ConnectionRequestOwnership
import dev.cluvex.zedsecure.R
import dev.cluvex.zedsecure.core.platform.LocaleManager
import dev.cluvex.zedsecure.data.settings.SettingsRepository
import dev.cluvex.zedsecure.domain.config.VpnProfile
import dev.cluvex.zedsecure.domain.model.ConnectionState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/** Quick Settings tile for standard Bypass mode (independent from Gaming mode tile). */
class ZedTileService : TileService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var watcher: Job? = null
    private var planning: Job? = null

    override fun attachBaseContext(newBase: Context) {
        val tag = SettingsRepository.readLanguageTag(newBase)
        super.attachBaseContext(LocaleManager.wrap(newBase, tag))
    }

    override fun onStartListening() {
        super.onStartListening()

        runCatching { Ikev2Controller.resync(this) }
        watcher?.cancel()
        watcher = scope.launch {
            VpnManager.status.collectLatest { render(it.state, it.serverName) }
        }
    }

    override fun onStopListening() {
        watcher?.cancel()
        watcher = null
        super.onStopListening()
    }

    override fun onDestroy() {
        planning?.cancel()
        ConnectionRequestOwnership.cancel()
        scope.cancel()
        super.onDestroy()
    }

    override fun onClick() {
        super.onClick()

        val state = VpnManager.status.value.state
        val isBypassRunning = (state.isActive || state.isTransitioning) && !isGamingModeActive()
        if (isBypassRunning) {
            planning?.cancel()
            ConnectionRequestOwnership.cancel()
            runSafely {
                if (Ikev2Controller.isActive) Ikev2Controller.stop(this) else AndroidVpn.stop(this)
            }
        } else {
            connectOrOpen()
        }
    }

    private fun resolveBypassProfile(): VpnProfile? {
        val repo = runCatching {
            (application as dev.cluvex.zedsecure.ZedSecureApp).container.configRepository
        }.getOrNull() ?: return null
        val active = repo.activeProfile()
        if (active != null && !active.isWireguardFamily) return active
        val savedId = getSharedPreferences(UI_PREFS, Context.MODE_PRIVATE)
            .getString(KEY_BYPASS_PROFILE_ID, null)
        val all = repo.profiles.value
        return all.firstOrNull { it.id == savedId && !it.isWireguardFamily }
            ?: all.firstOrNull { !it.isWireguardFamily }
    }

    private fun connectOrOpen() {
        VpnNotifications.clearPausedState(this)
        getSystemService(NotificationManager::class.java)?.cancel(VpnNotifications.NOTIFICATION_ID)

        val profile = resolveBypassProfile()
        val needsConsent = runCatching { android.net.VpnService.prepare(this) != null }.getOrDefault(true)
        if (profile == null || needsConsent || isLocked) {
            openAppToConnect()
            return
        }
        val repository = (application as dev.cluvex.zedsecure.ZedSecureApp).container.configRepository
        val request = ConnectionRequestOwnership.begin()
        planning?.cancel()
        planning = scope.launch {
            val plan = runCatching {
                kotlinx.coroutines.withContext(Dispatchers.IO) { StartPlanner(this@ZedTileService).plan(profile) }
            }.getOrNull()
            val nowState = VpnManager.status.value.state
            val sameModeBusy = (nowState.isActive || nowState.isTransitioning) && !isGamingModeActive()
            if (!ConnectionRequestOwnership.isCurrent(request) ||
                nowState == ConnectionState.Disconnecting ||
                sameModeBusy
            ) return@launch
            val started = plan is StartPlanner.Plan.Start && runCatching {
                getSharedPreferences(UI_PREFS, Context.MODE_PRIVATE)
                    .edit()
                    .putBoolean(KEY_GAMING_MODE, false)
                    .apply {
                        if (!profile.id.startsWith("auto:")) putString(KEY_BYPASS_PROFILE_ID, profile.id)
                    }
                    .apply()
                runCatching { repository.setActive(profile.id) }
                AndroidVpn.start(
                    this@ZedTileService,
                    plan.configJson,
                    plan.remark,
                    plan.socksPort,
                    plan.kind,
                    proxyOnly = plan.proxyOnly,
                    profileSnapshot = plan.profileSnapshot,
                    memberSnapshots = plan.memberSnapshots,
                )
            }.isSuccess
            refreshSiblingTile()
            if (!started) {
                VpnManager.onDisconnected()
                openAppToConnect()
            }
        }
    }

    private fun refreshSiblingTile() {
        runCatching {
            requestListeningState(this, ComponentName(this, ZedGamingTileService::class.java))
        }
    }

    private fun runSafely(block: () -> Unit) {
        if (isLocked) unlockAndRun { block() } else block()
    }

    private fun openAppToConnect() {
        runCatching {
            getSharedPreferences(UI_PREFS, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_GAMING_MODE, false)
                .apply()
        }
        val intent = Intent(this, com.toclient.android.MainActivity::class.java).apply {
            action = VpnNotifications.ACTION_CONNECT
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startActivityAndCollapse(
                PendingIntent.getActivity(
                    this,
                    REQUEST_CONNECT,
                    intent,
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                ),
            )
        } else {
            startActivityAndCollapseLegacy(intent)
        }
    }

    @Suppress("DEPRECATION")
    private fun startActivityAndCollapseLegacy(intent: Intent) = startActivityAndCollapse(intent)

    private fun isGamingModeActive(): Boolean =
        VpnNotifications.isSessionGaming(this)

    private fun isPersian(): Boolean =
        SettingsRepository.readLanguageTag(this)?.startsWith("fa", ignoreCase = true) == true

    private fun render(state: ConnectionState, serverName: String?) {
        val tile = qsTile ?: return
        val activeBypass = state.isActive && !isGamingModeActive()
        tile.state = if (activeBypass) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.icon = Icon.createWithResource(
            this,
            R.drawable.ic_to_tile,
        )
        tile.label = getString(R.string.app_name)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.subtitle = when {
                isSecure -> null
                activeBypass -> serverName ?: getString(R.string.state_connected)
                else -> if (isPersian()) "فیلترشکن" else "Bypass"
            }
        }
        tile.updateTile()
    }

    private companion object {
        const val REQUEST_CONNECT = 4201
        const val UI_PREFS = "to_client_ui"
        const val KEY_GAMING_MODE = "gaming_mode"
        const val KEY_BYPASS_PROFILE_ID = "selected_bypass_profile"
    }
}
