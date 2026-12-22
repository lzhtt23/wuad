package app.wuad

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.os.Build
import com.google.android.material.color.DynamicColors
import app.wuad.core.AppNames
import app.wuad.core.Blocklist
import app.wuad.core.DnsSubStore
import app.wuad.core.DnsUpStore
import app.wuad.core.EventStore
import app.wuad.core.GkdScope
import app.wuad.core.Prefs
import app.wuad.core.RouteStore
import app.wuad.core.RuleStore
import app.wuad.core.SubFetch
import app.wuad.core.SubStore
import app.wuad.vpn.KeepAliveService
import kotlin.concurrent.thread

class WuadApp : Application() {
    override fun onCreate() {
        super.onCreate()
        // Android 12+ 使用系统壁纸动态取色；低版本保留 values / values-night 暖橙调色板
        DynamicColors.applyToActivitiesIfAvailable(this)
        Prefs.init(this)
        EventStore.init(this)
        AppNames.init(this)
        GkdScope.refresh(this)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(
                NotificationChannel("vpn", getString(R.string.channel_vpn), NotificationManager.IMPORTANCE_LOW)
            )
        }
        // 单一常驻通知（id 41，渠道 keepalive）：Application 启动时按当前开关/暂停态决定是否保活。
        KeepAliveService.createChannel(this)
        KeepAliveService.sync(this)
        thread(name = "rules-load", isDaemon = true) {
            RuleStore.init(this)
            RouteStore.init(this)
            DnsUpStore.init(this)
            DnsSubStore.init(this)
            SubStore.init(this)
            SubFetch.init(this)
            Blocklist.load(this)
        }
    }

    override fun onTrimMemory(level: Int) {
        EventStore.flush()
        super.onTrimMemory(level)
    }
}
