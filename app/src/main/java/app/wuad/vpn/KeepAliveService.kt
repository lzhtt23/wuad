package app.wuad.vpn

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import app.wuad.R
import app.wuad.core.EventStore
import app.wuad.core.NetMode
import app.wuad.core.Prefs
import app.wuad.ui.MainActivity

/**
 * 通知文案 / 保活必要性的纯逻辑，供 JVM 单测覆盖。
 */
object KeepAliveLogic {
    const val TEXT_VPN = "VPN 全隧道 · 代理与广告过滤运行中"
    const val TEXT_DNS = "DNS 去广告运行中"
    const val TEXT_PAUSED = "防护已暂停 · 点此恢复"
    const val TEXT_GKD = "GKD 跳过引擎待命中"
    const val TEXT_IDLE = "等待开启防护"
    const val TEXT_AWAIT_AUTH = "请打开 kdclash 完成授权"

    /** 只要还有 DNS / VPN / GKD 任一诉求，或处于通知栏暂停态（等待从通知恢复），就需要保活通知。 */
    fun needed(dnsOn: Boolean, routeOn: Boolean, skipOn: Boolean, paused: Boolean): Boolean =
        paused || dnsOn || routeOn || skipOn

    /** 暂停 > 待授权 > 实际运行模式 > 仅 GKD > 空闲。 */
    fun notificationText(
        mode: NetMode,
        skipOn: Boolean,
        paused: Boolean,
        awaitAuth: Boolean = false
    ): String = when {
        paused -> TEXT_PAUSED
        awaitAuth -> TEXT_AWAIT_AUTH
        mode == NetMode.VPN_FULL -> TEXT_VPN
        mode == NetMode.DNS_ONLY -> TEXT_DNS
        skipOn -> TEXT_GKD
        else -> TEXT_IDLE
    }
}

/**
 * 唯一的常驻通知 / 前台保活拥有者（通知 id 41，渠道 keepalive）。
 *
 * WuadVpnService 不再自己 startForeground：它通过本服务保持同进程为前台，
 * 通知文案随 DNS_ONLY / VPN_FULL / 暂停 / 仅 GKD / 待授权 变化。
 */
class KeepAliveService : Service() {
    override fun onCreate() {
        super.onCreate()
        running = true
        createChannel(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        try {
            val n = buildNotification(this)
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(NOTIFY_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            } else {
                startForeground(NOTIFY_ID, n)
            }
        } catch (e: Exception) {
            log(this, "保活通知刷新失败", e)
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        running = false
        super.onDestroy()
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // 划掉最近任务后约 2 秒由 KeepAliveReceiver 重启保活（setAndAllowWhileIdle 不需要精确闹钟权限）
        try {
            val am = getSystemService(AlarmManager::class.java)
            val pi = PendingIntent.getBroadcast(
                this,
                REQ_RESTART,
                Intent(this, KeepAliveReceiver::class.java).setAction(KeepAliveReceiver.ACTION_RESTART),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            am?.setAndAllowWhileIdle(
                AlarmManager.ELAPSED_REALTIME_WAKEUP,
                SystemClock.elapsedRealtime() + 2000L,
                pi
            )
        } catch (e: Exception) {
            log(this, "保活重启定时失败", e)
        }
        super.onTaskRemoved(rootIntent)
    }

    companion object {
        const val CHANNEL = "keepalive"
        const val NOTIFY_ID = 41
        private const val REQ_CONTENT = 4100
        private const val REQ_PAUSE = 4102
        private const val REQ_RESUME = 4103
        private const val REQ_RESTART = 4101
        private const val ACTION_REFRESH = "app.wuad.keepalive.REFRESH"

        @Volatile
        var running: Boolean = false
            private set

        fun createChannel(ctx: Context) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
                val ch = NotificationChannel(
                    CHANNEL,
                    ctx.getString(R.string.keepalive_channel),
                    NotificationManager.IMPORTANCE_LOW
                )
                ch.setShowBadge(false)
                ch.enableVibration(false)
                ch.setSound(null, null)
                ch.lockscreenVisibility = Notification.VISIBILITY_PUBLIC
                nm.createNotificationChannel(ch)
            }
        }

        /** 启动或刷新保活通知。所有失败（含 Android 12+ 后台 FGS 限制）只记日志不崩溃。 */
        fun ensure(ctx: Context) {
            val app = ctx.applicationContext
            try {
                if (running) {
                    app.startService(Intent(app, KeepAliveService::class.java).setAction(ACTION_REFRESH))
                } else {
                    app.startForegroundService(Intent(app, KeepAliveService::class.java))
                }
            } catch (e: Exception) {
                log(app, "保活通知启动失败", e)
            }
        }

        /** 按当前开关 / 暂停态决定保持还是停止保活通知。 */
        fun sync(ctx: Context) {
            val app = ctx.applicationContext
            if (KeepAliveLogic.needed(Prefs.dnsOn, Prefs.routeOn, Prefs.skipOn, Prefs.guardPaused)) {
                ensure(app)
            } else {
                stop(app)
            }
        }

        fun stop(ctx: Context) {
            val app = ctx.applicationContext
            try {
                app.stopService(Intent(app, KeepAliveService::class.java))
            } catch (e: Exception) {
                log(app, "保活通知停止失败", e)
            }
        }

        internal fun buildNotification(ctx: Context): Notification {
            val paused = Prefs.guardPaused
            val text = KeepAliveLogic.notificationText(
                WuadVpnService.currentMode(),
                Prefs.skipOn,
                paused,
                Prefs.keepAliveAwaitAuth
            )
            val content = PendingIntent.getActivity(
                ctx,
                REQ_CONTENT,
                Intent(ctx, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val actionTitle = ctx.getString(
                if (paused) R.string.keepalive_action_resume else R.string.keepalive_action_pause
            )
            val actionPi = PendingIntent.getBroadcast(
                ctx,
                if (paused) REQ_RESUME else REQ_PAUSE,
                Intent(ctx, KeepAliveReceiver::class.java).setAction(
                    if (paused) KeepAliveReceiver.ACTION_RESUME else KeepAliveReceiver.ACTION_PAUSE
                ),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            return NotificationCompat.Builder(ctx, CHANNEL)
                .setSmallIcon(R.drawable.ic_notify)
                .setContentTitle(ctx.getString(R.string.app_name))
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setShowWhen(false)
                .setCategory(NotificationCompat.CATEGORY_SERVICE)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
                .setContentIntent(content)
                .addAction(0, actionTitle, actionPi)
                .build()
        }

        internal fun log(ctx: Context, title: String, e: Exception) {
            try {
                EventStore.ensure(ctx)
                EventStore.add(
                    "sys",
                    title,
                    (e.javaClass.simpleName + ": " + (e.message ?: "")).take(120)
                )
            } catch (_: Exception) {
            }
        }
    }
}
