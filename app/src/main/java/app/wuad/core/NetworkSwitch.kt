package app.wuad.core

import android.content.Context
import android.content.Intent
import android.net.VpnService
import app.wuad.vpn.KeepAliveService
import app.wuad.vpn.WuadVpnService

/** 当前生效的网络接管模式。 */
enum class NetMode { OFF, DNS_ONLY, VPN_FULL }

/** 状态机里可脱离 Android 做单测的纯逻辑。 */
object NetSwitchLogic {
    data class Pref(val dnsOn: Boolean, val routeOn: Boolean)

    fun desired(routeOn: Boolean, dnsOn: Boolean, paused: Boolean = false): NetMode = when {
        paused -> NetMode.OFF
        routeOn -> NetMode.VPN_FULL
        dnsOn -> NetMode.DNS_ONLY
        else -> NetMode.OFF
    }

    /** 授权被拒：回滚到切换前；没有切换前快照就用最近成功应用的状态；都没有则回 OFF。 */
    fun onDenied(rollback: Pref?, applied: Pref?): Pref = rollback ?: applied ?: Pref(false, false)

    /** 授权通过：保持当前目标 Prefs 不变。 */
    fun onGranted(current: Pref): Pref = current

    /** 界面停止 VPN（routeOn=false）后的目标：DNS 开关仍开则转 DNS_ONLY，而不是退出服务。 */
    fun afterVpnStopped(dnsOn: Boolean, paused: Boolean = false): NetMode = desired(false, dnsOn, paused)

    /** 界面关闭 DNS（dnsOn=false）后：VPN 在跑就仍是 VPN_FULL（广告规则照常生效），否则 OFF。 */
    fun afterDnsChanged(routeOn: Boolean, dnsOn: Boolean, paused: Boolean = false): NetMode =
        desired(routeOn, dnsOn, paused)

    /** 暂停/恢复：暂停只改变接管目标，不动 dnsOn/routeOn；恢复后按原开关回到 DNS_ONLY / VPN_FULL。 */
    fun afterPause(paused: Boolean, routeOn: Boolean, dnsOn: Boolean): NetMode = desired(routeOn, dnsOn, paused)
}

/**
 * DNS 与 VPN 的互斥接管状态机。
 *
 * VPN_FULL（routeOn=true）时由 mihomo 全隧道接管，DNS-only 隧道与 WuadDnsServer 都不运行，
 * 广告拦截由 mihomo 内的 wuad-dns-ads provider 完成；routeOn=false 且 dnsOn=true 时转 DNS_ONLY，
 * 由 WuadDnsServer + DnsTunLoop 接管；两者都关才是 OFF。
 *
 * 界面统一通过 [setDns] / [setVpn] / [sync] 协调，拿到非空 Intent 就 launch，
 * 结果回调统一交给 [onConsentResult]。
 */
object NetworkSwitch {
    private data class Snap(val dnsOn: Boolean, val routeOn: Boolean)

    private val lock = Any()

    /** 最近一次成功协调（返回 null）时的 Prefs，用于授权被拒时恢复。 */
    @Volatile
    private var applied: Snap? = null

    /** 本次待授权切换之前的 Prefs。 */
    @Volatile
    private var rollback: Snap? = null

    /** 由 Prefs 推出的目标模式。 */
    fun desired(): NetMode = NetSwitchLogic.desired(Prefs.routeOn, Prefs.dnsOn, Prefs.guardPaused)

    /** 实际运行模式（服务实际建立的隧道类型；未运行时为 OFF）。 */
    fun state(): NetMode = WuadVpnService.currentMode()

    fun setDns(ctx: Context, on: Boolean): Intent? = change(ctx, resume = on) { Prefs.dnsOn = on }

    fun setVpn(ctx: Context, on: Boolean): Intent? = change(ctx, resume = on) { Prefs.routeOn = on }

    /** 按当前 Prefs 重新协调；返回非空 Intent 时需界面发起授权后再回调 [onConsentResult]。 */
    fun sync(ctx: Context): Intent? = synchronized(lock) {
        val intent = reconcile(ctx.applicationContext)
        if (intent == null) {
            rollback = null
            applied = Snap(Prefs.dnsOn, Prefs.routeOn)
            Prefs.keepAliveAwaitAuth = false
        } else if (rollback == null) {
            rollback = applied
        }
        intent
    }

    /** VpnService 授权结果：true 按当前 Prefs 启动目标模式；false 回滚到切换前并恢复原模式。 */
    fun onConsentResult(ctx: Context, granted: Boolean) {
        synchronized(lock) {
            val appCtx = ctx.applicationContext
            if (granted) {
                rollback = null
                Prefs.keepAliveAwaitAuth = false
                val again = reconcile(appCtx)
                if (again == null) applied = Snap(Prefs.dnsOn, Prefs.routeOn)
                return
            }
            val back = NetSwitchLogic.onDenied(rollback?.toPref(), applied?.toPref())
            rollback = null
            Prefs.keepAliveAwaitAuth = false
            Prefs.dnsOn = back.dnsOn
            Prefs.routeOn = back.routeOn
            applied = Snap(back.dnsOn, back.routeOn)
            // 恢复原模式：仍在跑就切回原模式；OFF 则停服务。
            reconcile(appCtx)
        }
    }

    /**
     * 系统撤销 VPN（WuadVpnService.onRevoke / 用户在其他地方关掉 VPN）后调用：
     * 服务已停，丢弃挂起的授权回滚，把"已应用状态"对齐为当前 Prefs（routeOn 已被服务置 false）。
     */
    fun onSystemRevoke() {
        synchronized(lock) {
            rollback = null
            applied = Snap(Prefs.dnsOn, Prefs.routeOn)
        }
    }

    private inline fun change(ctx: Context, resume: Boolean, mutate: () -> Unit): Intent? = synchronized(lock) {
        val appCtx = ctx.applicationContext
        val prev = Snap(Prefs.dnsOn, Prefs.routeOn)
        // 从 App 手动打开 DNS / VPN 即视为用户主动恢复防护，清掉暂停态。
        if (resume) Prefs.guardPaused = false
        Prefs.keepAliveAwaitAuth = false
        mutate()
        val intent = reconcile(appCtx)
        if (intent == null) {
            rollback = null
            applied = Snap(Prefs.dnsOn, Prefs.routeOn)
        } else {
            rollback = prev
        }
        intent
    }

    private fun reconcile(ctx: Context): Intent? {
        val target = desired()
        if (target == NetMode.OFF) {
            Prefs.vpnWanted = false
            if (WuadVpnService.running.get()) WuadVpnService.stop(ctx)
            KeepAliveService.sync(ctx)
            return null
        }
        if (!WuadVpnService.running.get()) {
            val prep = try {
                VpnService.prepare(ctx)
            } catch (_: Exception) {
                null
            }
            if (prep != null) {
                KeepAliveService.sync(ctx)
                return prep
            }
            Prefs.vpnWanted = true
            KeepAliveService.ensure(ctx)
            WuadVpnService.start(ctx)
            return null
        }
        Prefs.vpnWanted = true
        KeepAliveService.ensure(ctx)
        // 同一个 VpnService 内按目标模式重建隧道：切换前 stopTunnel()，不会残留旧模式。
        WuadVpnService.reload(ctx)
        return null
    }

    private fun Snap.toPref() = NetSwitchLogic.Pref(dnsOn, routeOn)
}
