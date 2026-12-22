package app.wuad.vpn

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import app.wuad.core.EventStore
import app.wuad.core.NetworkSwitch
import app.wuad.core.Prefs

/**
 * 通知操作按钮（显式 Intent，exported=false）：
 * - 暂停防护：guardPaused=true，按状态机协调到 OFF（保留 dnsOn/routeOn 原值），保活通知继续存活；
 * - 恢复防护：清 guardPaused 并按原开关恢复；若后台缺 VPN 授权，只置等待授权标记并更新通知提示，
 *   由用户打开 App 后 MainActivity.onResume 的 sync 发起授权；
 * - 任务被划掉后的 2 秒定时重启：重新 ensure 保活并按需重建隧道。
 */
class KeepAliveReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val ctx = context.applicationContext
        try {
            EventStore.ensure(ctx)
            when (intent?.action) {
                ACTION_PAUSE -> {
                    Prefs.guardPaused = true
                    Prefs.keepAliveAwaitAuth = false
                    NetworkSwitch.sync(ctx)
                    KeepAliveService.sync(ctx)
                    EventStore.add("sys", "防护已暂停", "通知栏暂停；原 DNS / VPN 开关保留")
                }
                ACTION_RESUME -> {
                    Prefs.guardPaused = false
                    val prep = NetworkSwitch.sync(ctx)
                    if (prep != null) {
                        Prefs.keepAliveAwaitAuth = true
                        EventStore.add("sys", "恢复防护需要 VPN 授权", "请打开 kdclash 完成授权")
                    } else {
                        EventStore.add("sys", "防护已恢复", "按原开关恢复接管")
                    }
                    KeepAliveService.sync(ctx)
                }
                ACTION_RESTART -> {
                    if (KeepAliveLogic.needed(Prefs.dnsOn, Prefs.routeOn, Prefs.skipOn, Prefs.guardPaused)) {
                        KeepAliveService.ensure(ctx)
                    }
                    if (!Prefs.guardPaused) {
                        val prep = NetworkSwitch.sync(ctx)
                        if (prep != null) Prefs.keepAliveAwaitAuth = true
                    }
                    KeepAliveService.sync(ctx)
                }
            }
        } catch (e: Exception) {
            KeepAliveService.log(ctx, "保活通知操作失败", e)
        }
    }

    companion object {
        const val ACTION_PAUSE = "app.wuad.keepalive.PAUSE"
        const val ACTION_RESUME = "app.wuad.keepalive.RESUME"
        const val ACTION_RESTART = "app.wuad.keepalive.RESTART"
    }
}

/** 开机 / 应用更新后按需恢复保活通知与网络接管（全部异常安全）。 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED && action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val ctx = context.applicationContext
        try {
            EventStore.ensure(ctx)
            if (!KeepAliveLogic.needed(Prefs.dnsOn, Prefs.routeOn, Prefs.skipOn, Prefs.guardPaused)) return
            KeepAliveService.ensure(ctx)
            if (!Prefs.guardPaused) {
                val prep = NetworkSwitch.sync(ctx)
                if (prep != null) {
                    Prefs.keepAliveAwaitAuth = true
                    EventStore.add("sys", "开机恢复需要 VPN 授权", "请打开 kdclash 完成授权")
                }
            }
            KeepAliveService.sync(ctx)
            EventStore.add("sys", "开机保活已恢复", action)
        } catch (e: Exception) {
            KeepAliveService.log(ctx, "开机保活恢复失败", e)
        }
    }
}
