package dev.cluvex.zedsecure.core

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.os.Build
import android.os.SystemClock
import android.view.View
import android.widget.RemoteViews
import androidx.core.app.NotificationCompat
import com.toclient.android.ui.ToAccentTheme
import com.toclient.android.ui.ToPalette
import dev.cluvex.zedsecure.domain.model.NotifChip
import androidx.core.graphics.drawable.IconCompat
import dev.cluvex.zedsecure.R
import dev.cluvex.zedsecure.ui.format.formatBytes
import dev.cluvex.zedsecure.ui.format.formatRate

class VpnNotifications(private val ctx: Context) {
    enum class Stage { Preparing, Interface, Engine, Tunnel, Connected }

    sealed interface Phase {
        data class Connecting(val stage: Stage) : Phase
        data object Connected : Phase
        data object Paused : Phase

        data class Failed(val reason: String, val retryable: Boolean = true) : Phase
    }

    fun createChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            ctx.getString(R.string.notif_channel_name),

            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = ctx.getString(R.string.notif_channel_desc)
            setShowBadge(false)
            enableVibration(false)
            setSound(null, null)
        }
        ctx.getSystemService(NotificationManager::class.java)?.createNotificationChannel(channel)
    }

    fun build(
        server: String,
        phase: Phase,
        protocolLabel: String = "",
        downBps: Long = 0,
        upBps: Long = 0,
        totalDown: Long = 0,
        totalUp: Long = 0,
        connectedAt: Long = 0,
        showSpeed: Boolean = true,
        livePromotion: Boolean = true,
        chip: NotifChip = NotifChip.Speed,
    ): android.app.Notification {
        val title = BidiText.auto(server.ifBlank { ctx.getString(R.string.app_name) })
        val palette = notificationPalette()
        val b = NotificationCompat.Builder(ctx, CHANNEL_ID)
            .setSmallIcon(com.toclient.android.R.drawable.ic_to_notification)
            .setContentTitle(title)
            .setColor(palette.primary)
            .setOngoing(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(openApp())

            .setRequestPromotedOngoing(livePromotion)

        return when (phase) {
            is Phase.Connecting -> b.applyConnecting(phase.stage, protocolLabel, palette).build()
            Phase.Connected -> b.applyConnected(
                protocolLabel, downBps, upBps, totalDown, totalUp, connectedAt, showSpeed, chip,
                title, palette,
            ).build()
            Phase.Paused -> b.applyPaused(protocolLabel, title, palette).build()
            is Phase.Failed -> b.applyFailed(phase, palette.error).build()
        }
    }

    private fun NotificationCompat.Builder.applyConnecting(
        stage: Stage,
        protocolLabel: String,
        palette: ToPalette,
    ): NotificationCompat.Builder {
        val step = stage.ordinal.coerceIn(0, STAGE_COUNT)
        val progress = step * SEGMENT_LEN
        val stageText = ctx.getString(stageLabel(stage))

        val style = NotificationCompat.ProgressStyle()
            .setProgressSegments(
                listOf(palette.secondary, palette.primary, palette.primary, palette.success)
                    .map { NotificationCompat.ProgressStyle.Segment(SEGMENT_LEN).setColor(it) },
            )
            .setProgressPoints(
                (1 until STAGE_COUNT).map { i ->
                    NotificationCompat.ProgressStyle.Point(i * SEGMENT_LEN).setColor(palette.text)
                },
            )
            .setProgress(progress)
            .setProgressTrackerIcon(IconCompat.createWithResource(ctx, R.drawable.ic_bolt))
            .setProgressStartIcon(IconCompat.createWithResource(ctx, R.drawable.ic_home))
            .setProgressEndIcon(IconCompat.createWithResource(ctx, R.drawable.ic_public))

        return setContentText(stageText)
            .setStyle(style)

            .setShortCriticalText(ctx.getString(R.string.notif_chip_connecting))
            .setSubText(protocolLabel.takeIf { it.isNotBlank() }?.let(BidiText::ltr))
            .setShowWhen(false)
            .addAction(R.drawable.ic_close, ctx.getString(R.string.action_cancel), stopTunnel())
    }

    private fun NotificationCompat.Builder.applyConnected(
        protocolLabel: String,
        downBps: Long,
        upBps: Long,
        totalDown: Long,
        totalUp: Long,
        connectedAt: Long,
        showSpeed: Boolean,
        chip: NotifChip,
        configName: String,
        palette: ToPalette,
    ): NotificationCompat.Builder {
        val (dl, dlU) = formatRate(downBps)
        val (ul, ulU) = formatRate(upBps)

        val dlText = BidiText.ltr("$dl $dlU")
        val ulText = BidiText.ltr("$ul $ulU")
        val totalDownText = BidiText.ltr(formatBytes(totalDown))
        val totalUpText = BidiText.ltr(formatBytes(totalUp))
        val speeds = BidiText.ltr(ctx.getString(R.string.notif_speeds, "$dl $dlU", "$ul $ulU"))
        val headline = if (showSpeed) speeds else ctx.getString(R.string.state_connected)

        val night = isSystemNightMode()
        val textPrimary = if (night) Color.rgb(242, 245, 248) else Color.rgb(20, 26, 33)
        val textMuted = if (night) Color.rgb(168, 178, 190) else Color.rgb(88, 99, 112)
        val gamingSession = isSessionGaming(ctx)
        val dotColor = if (gamingSession) palette.primary else palette.success
        val downColor = palette.primary
        val upColor = palette.secondary

        val collapsed = buildCollapsedRemoteView(
            configName = configName,
            protocolLabel = protocolLabel,
            connectedAt = connectedAt,
            showSpeed = showSpeed,
            dlText = dlText,
            ulText = ulText,
            statusText = ctx.getString(R.string.state_connected),
            dotColor = dotColor,
            downColor = downColor,
            upColor = upColor,
            textPrimary = textPrimary,
            textMuted = textMuted,
        )
        val expanded = buildExpandedRemoteView(
            configName = configName,
            protocolLabel = protocolLabel,
            connectedAt = connectedAt,
            showSpeed = showSpeed,
            dlText = dlText,
            ulText = ulText,
            totalDownText = totalDownText,
            totalUpText = totalUpText,
            statusText = ctx.getString(R.string.state_connected),
            dotColor = dotColor,
            downColor = downColor,
            upColor = upColor,
            textPrimary = textPrimary,
            textMuted = textMuted,
        )

        val builder = setContentText(headline)
            .setStyle(NotificationCompat.DecoratedCustomViewStyle())
            .setCustomContentView(collapsed)
            .setCustomBigContentView(expanded)
            .setShortCriticalText(
                chipText(chip, showSpeed, "$dl$dlU", totalDown + totalUp, connectedAt, configName),
            )
            .setSubText(protocolLabel.takeIf { it.isNotBlank() }?.let(BidiText::ltr))
            .setShowWhen(false)
            .setUsesChronometer(false)
            .addAction(R.drawable.ic_close, ctx.getString(R.string.action_disconnect), stopTunnel())
        if (gamingSession) {
            builder.addAction(R.drawable.ic_pause, ctx.getString(R.string.action_pause), pauseTunnel())
        } else {
            builder.addAction(R.drawable.ic_sync, ctx.getString(R.string.action_reconnect), reconnectTunnel())
        }
        return builder
    }

    private fun NotificationCompat.Builder.applyPaused(
        protocolLabel: String,
        configName: String,
        palette: ToPalette,
    ): NotificationCompat.Builder {
        val pausedLabel = ctx.getString(R.string.notif_state_paused)
        val night = isSystemNightMode()
        val textPrimary = if (night) Color.rgb(242, 245, 248) else Color.rgb(20, 26, 33)
        val textMuted = if (night) Color.rgb(168, 178, 190) else Color.rgb(88, 99, 112)
        val dotColor = Color.rgb(245, 166, 35)
        val accentColor = palette.primary

        val collapsed = buildCollapsedRemoteView(
            configName = configName,
            protocolLabel = protocolLabel,
            connectedAt = 0L,
            showSpeed = false,
            dlText = "",
            ulText = "",
            statusText = pausedLabel,
            dotColor = dotColor,
            downColor = accentColor,
            upColor = palette.secondary,
            textPrimary = textPrimary,
            textMuted = textMuted,
        )
        val expanded = buildExpandedRemoteView(
            configName = configName,
            protocolLabel = protocolLabel,
            connectedAt = 0L,
            showSpeed = false,
            dlText = "",
            ulText = "",
            totalDownText = "",
            totalUpText = "",
            statusText = pausedLabel,
            dotColor = dotColor,
            downColor = accentColor,
            upColor = palette.secondary,
            textPrimary = textPrimary,
            textMuted = textMuted,
        )

        return setContentText(pausedLabel)
            .setStyle(NotificationCompat.DecoratedCustomViewStyle())
            .setCustomContentView(collapsed)
            .setCustomBigContentView(expanded)
            .setShortCriticalText(ctx.getString(R.string.notif_chip_paused))
            .setSubText(protocolLabel.takeIf { it.isNotBlank() }?.let(BidiText::ltr))
            .setShowWhen(false)
            .setUsesChronometer(false)
            .addAction(R.drawable.ic_close, ctx.getString(R.string.action_disconnect), cancelPausedTunnel())
            .addAction(R.drawable.ic_play, ctx.getString(R.string.action_resume), resumeTunnel())
    }

    private fun buildCollapsedRemoteView(
        configName: String,
        protocolLabel: String,
        connectedAt: Long,
        showSpeed: Boolean,
        dlText: CharSequence,
        ulText: CharSequence,
        statusText: String,
        dotColor: Int,
        downColor: Int,
        upColor: Int,
        textPrimary: Int,
        textMuted: Int,
    ): RemoteViews = RemoteViews(ctx.packageName, R.layout.notif_vpn_collapsed).apply {
        setInt(R.id.notif_dot, "setColorFilter", dotColor)
        setTextViewText(R.id.notif_server, configName)
        setTextColor(R.id.notif_server, textPrimary)

        bindProtocolChip(this, protocolLabel, downColor)
        bindTimer(this, connectedAt, textMuted)

        if (showSpeed) {
            setViewVisibility(R.id.notif_speed_row, View.VISIBLE)
            setViewVisibility(R.id.notif_status_only, View.GONE)
            setInt(R.id.notif_down_icon, "setColorFilter", downColor)
            setTextViewText(R.id.notif_down_rate, dlText)
            setTextColor(R.id.notif_down_rate, textPrimary)
            setTextColor(R.id.notif_sep, textMuted)
            setInt(R.id.notif_up_icon, "setColorFilter", upColor)
            setTextViewText(R.id.notif_up_rate, ulText)
            setTextColor(R.id.notif_up_rate, textPrimary)
        } else {
            setViewVisibility(R.id.notif_speed_row, View.GONE)
            setViewVisibility(R.id.notif_status_only, View.VISIBLE)
            setTextViewText(R.id.notif_status_only, statusText)
            setTextColor(R.id.notif_status_only, textMuted)
        }
    }

    private fun buildExpandedRemoteView(
        configName: String,
        protocolLabel: String,
        connectedAt: Long,
        showSpeed: Boolean,
        dlText: CharSequence,
        ulText: CharSequence,
        totalDownText: CharSequence,
        totalUpText: CharSequence,
        statusText: String,
        dotColor: Int,
        downColor: Int,
        upColor: Int,
        textPrimary: Int,
        textMuted: Int,
    ): RemoteViews = RemoteViews(ctx.packageName, R.layout.notif_vpn_expanded).apply {
        setInt(R.id.notif_dot, "setColorFilter", dotColor)
        setTextViewText(R.id.notif_server, configName)
        setTextColor(R.id.notif_server, textPrimary)

        bindProtocolChip(this, protocolLabel, downColor)
        bindTimer(this, connectedAt, textMuted)

        if (showSpeed) {
            setViewVisibility(R.id.notif_cards_row, View.VISIBLE)
            setViewVisibility(R.id.notif_status_only, View.GONE)

            setInt(R.id.notif_down_icon, "setColorFilter", downColor)
            setTextColor(R.id.notif_down_label, downColor)
            setTextViewText(R.id.notif_down_rate, dlText)
            setTextColor(R.id.notif_down_rate, textPrimary)
            setTextViewText(R.id.notif_down_total, totalDownText)
            setTextColor(R.id.notif_down_total, textMuted)

            setInt(R.id.notif_up_icon, "setColorFilter", upColor)
            setTextColor(R.id.notif_up_label, upColor)
            setTextViewText(R.id.notif_up_rate, ulText)
            setTextColor(R.id.notif_up_rate, textPrimary)
            setTextViewText(R.id.notif_up_total, totalUpText)
            setTextColor(R.id.notif_up_total, textMuted)
        } else {
            setViewVisibility(R.id.notif_cards_row, View.GONE)
            setViewVisibility(R.id.notif_status_only, View.VISIBLE)
            setTextViewText(R.id.notif_status_only, statusText)
            setTextColor(R.id.notif_status_only, textMuted)
        }
    }

    private fun bindProtocolChip(views: RemoteViews, protocolLabel: String, accent: Int) {
        val clean = protocolLabel.trim()
        if (clean.isNotEmpty()) {
            views.setViewVisibility(R.id.notif_proto, View.VISIBLE)
            views.setTextViewText(R.id.notif_proto, BidiText.ltr(clean))
            views.setTextColor(R.id.notif_proto, accent)
        } else {
            views.setViewVisibility(R.id.notif_proto, View.GONE)
        }
    }

    private fun bindTimer(views: RemoteViews, connectedAt: Long, color: Int) {
        if (connectedAt > 0L) {
            val elapsed = (System.currentTimeMillis() - connectedAt).coerceAtLeast(0L)
            views.setViewVisibility(R.id.notif_timer, View.VISIBLE)
            views.setChronometer(R.id.notif_timer, SystemClock.elapsedRealtime() - elapsed, null, true)
            views.setTextColor(R.id.notif_timer, color)
        } else {
            views.setViewVisibility(R.id.notif_timer, View.GONE)
        }
    }

    private fun chipText(
        chip: NotifChip,
        showSpeed: Boolean,
        downRate: String,
        totalBytes: Long,
        connectedAt: Long,
        configName: String,
    ): String = when (chip) {
        NotifChip.Speed ->
            if (showSpeed) BidiText.ltr("↓ $downRate").toString() else ctx.getString(R.string.notif_chip_on)
        NotifChip.ConfigName -> BidiText.auto(shorten(configName)).toString()
        NotifChip.Duration -> BidiText.ltr(elapsedShort(connectedAt)).toString()
        NotifChip.Total -> BidiText.ltr(formatBytes(totalBytes)).toString()
        NotifChip.None -> ctx.getString(R.string.notif_chip_on)
    }

    private fun shorten(name: String): String {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return ctx.getString(R.string.app_name)
        return if (trimmed.length <= CHIP_MAX_CHARS) trimmed
        else trimmed.take(CHIP_MAX_CHARS - 1).trimEnd() + "…"
    }

    private fun elapsedShort(connectedAt: Long): String {
        if (connectedAt <= 0) return "0s"
        val seconds = ((System.currentTimeMillis() - connectedAt) / 1000).coerceAtLeast(0)
        return when {
            seconds < 60 -> "${seconds}s"
            seconds < 3600 -> "${seconds / 60}m"
            else -> "${seconds / 3600}h"
        }
    }

    private fun NotificationCompat.Builder.applyFailed(
        phase: Phase.Failed,
        errorColor: Int,
    ): NotificationCompat.Builder {
        val reason = BidiText.auto(phase.reason)
        val b = setContentTitle(ctx.getString(R.string.notif_title_disconnected))
            .setContentText(reason)
            .setStyle(NotificationCompat.BigTextStyle().bigText(reason))
            .setShortCriticalText(ctx.getString(R.string.notif_chip_off))
            .setShowWhen(false)
            .setColor(errorColor)
        if (phase.retryable) {
            b.addAction(R.drawable.ic_sync, ctx.getString(R.string.action_retry), reconnectTunnel())
        }
        return b.addAction(R.drawable.ic_close, ctx.getString(R.string.action_disconnect), stopTunnel())
    }

    private fun openApp(): PendingIntent =
        PendingIntent.getActivity(
            ctx, REQ_OPEN, ctx.packageManager.getLaunchIntentForPackage(ctx.packageName),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

    private fun stopTunnel(): PendingIntent =
        PendingIntent.getService(
            ctx, REQ_STOP,
            Intent(ctx, ZedVpnService::class.java)
                .putExtra(VpnManager.EXTRA_COMMAND, VpnManager.CMD_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

    private fun reconnectTunnel(): PendingIntent =
        PendingIntent.getService(
            ctx, REQ_RECONNECT,
            Intent(ctx, ZedVpnService::class.java).apply {
                action = ACTION_RECONNECT
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

    private fun pauseTunnel(): PendingIntent =
        PendingIntent.getService(
            ctx, REQ_PAUSE,
            Intent(ctx, ZedVpnService::class.java).apply {
                action = ACTION_PAUSE
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

    private fun resumeTunnel(): PendingIntent {
        val intent = Intent(ctx, ZedVpnService::class.java).apply {
            action = ACTION_RESUME
        }
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            PendingIntent.getForegroundService(
                ctx, REQ_RESUME,
                intent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
        } else {
            PendingIntent.getService(
                ctx, REQ_RESUME,
                intent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
        }
    }

    private fun cancelPausedTunnel(): PendingIntent =
        PendingIntent.getBroadcast(
            ctx, REQ_STOP_PAUSED,
            Intent(ctx, VpnPausedActionReceiver::class.java).apply {
                action = ACTION_DISCONNECT_PAUSED
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

    private fun stageLabel(stage: Stage): Int = when (stage) {
        Stage.Preparing -> R.string.notif_stage_preparing
        Stage.Interface -> R.string.notif_stage_interface
        Stage.Engine -> R.string.notif_stage_engine
        Stage.Tunnel -> R.string.notif_stage_tunnel
        Stage.Connected -> R.string.state_connected
    }

    private fun isSystemNightMode(): Boolean =
        (ctx.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES

    private fun notificationPalette(): ToPalette {
        val prefs = ctx.getSharedPreferences(UI_PREFS, Context.MODE_PRIVATE)
        val lightMode = prefs.getBoolean("light_theme", false)
        if (isSessionGaming(ctx)) {
            return ToPalette.gaming(light = lightMode)
        }
        val theme = ToAccentTheme.fromStorage(prefs.getString("accent_theme", null))
        return theme.palette(light = lightMode)
    }

    companion object {
        private const val CHIP_MAX_CHARS = 10
        private const val UI_PREFS = "to_client_ui"
        private const val KEY_GAMING_MODE = "gaming_mode"
        private const val KEY_GAMING_PAUSED = "gaming_paused"
        private const val KEY_PAUSED_REMARK = "gaming_paused_remark"
        private const val KEY_PAUSED_PROTO = "gaming_paused_proto"
        private const val KEY_PAUSED_PROFILE_ID = "gaming_paused_profile_id"

        const val CHANNEL_ID = "zed_vpn"
        const val NOTIFICATION_ID = 1

        const val ACTION_CONNECT = "dev.cluvex.zedsecure.action.CONNECT"
        const val ACTION_RECONNECT = "dev.cluvex.zedsecure.action.RECONNECT"
        const val ACTION_PAUSE = "dev.cluvex.zedsecure.action.PAUSE"
        const val ACTION_RESUME = "dev.cluvex.zedsecure.action.RESUME"
        const val ACTION_DISCONNECT_PAUSED = "dev.cluvex.zedsecure.action.DISCONNECT_PAUSED"

        private const val REQ_OPEN = 0
        private const val REQ_STOP = 1
        private const val REQ_RECONNECT = 3
        private const val REQ_PAUSE = 4
        private const val REQ_RESUME = 5
        private const val REQ_STOP_PAUSED = 6

        private const val STAGE_COUNT = 4
        private const val SEGMENT_LEN = 25

        fun savePausedState(
            context: Context,
            remark: String,
            protocol: String,
            profileId: String?,
        ) {
            context.getSharedPreferences(UI_PREFS, Context.MODE_PRIVATE).edit()
                .putBoolean(KEY_GAMING_PAUSED, true)
                .putString(KEY_PAUSED_REMARK, remark)
                .putString(KEY_PAUSED_PROTO, protocol)
                .putString(KEY_PAUSED_PROFILE_ID, profileId)
                .apply()
        }

        fun clearPausedState(context: Context) {
            context.getSharedPreferences(UI_PREFS, Context.MODE_PRIVATE).edit()
                .remove(KEY_GAMING_PAUSED)
                .remove(KEY_PAUSED_REMARK)
                .remove(KEY_PAUSED_PROTO)
                .remove(KEY_PAUSED_PROFILE_ID)
                .apply()
        }

        fun isPaused(context: Context): Boolean =
            context.getSharedPreferences(UI_PREFS, Context.MODE_PRIVATE)
                .getBoolean(KEY_GAMING_PAUSED, false)

        fun pausedRemark(context: Context): String =
            context.getSharedPreferences(UI_PREFS, Context.MODE_PRIVATE)
                .getString(KEY_PAUSED_REMARK, null).orEmpty()

        fun pausedProtocol(context: Context): String =
            context.getSharedPreferences(UI_PREFS, Context.MODE_PRIVATE)
                .getString(KEY_PAUSED_PROTO, null).orEmpty()

        fun pausedProfileId(context: Context): String? =
            context.getSharedPreferences(UI_PREFS, Context.MODE_PRIVATE)
                .getString(KEY_PAUSED_PROFILE_ID, null)

        /** Resolves whether the active/transitioning VPN session belongs to Gaming mode. */
        fun isSessionGaming(context: Context): Boolean {
            val running = VpnManager.status.value.runningProfile
            if (running != null) return running.isWireguardFamily
            return context.getSharedPreferences(UI_PREFS, Context.MODE_PRIVATE)
                .getBoolean(KEY_GAMING_MODE, false)
        }
    }
}
