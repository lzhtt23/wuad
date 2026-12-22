package app.wuad.core

import android.content.Context
import app.wuad.vpn.WuadVpnService

/**
 * DNS 广告规则的唯一同步出口。
 *
 * 任何会影响 DNS 拦截集合的改动（订阅启停/更新、预置开关、自定义放行/拦截、删除/恢复）之后都叫这里：
 * 1) 名单过期就先重新合并（Blocklist.refreshIfStale），再重写 wuad-dns-ads rule-provider；
 * 2) provider 内容真的变了、且 VPN 在跑时，重载隧道，让 mihomo 用上新规则集；
 * 3) VPN 没在跑时只落盘，下次启动 ClashConfig.write 会直接读到新文件。
 */
object DnsRuleSync {
    fun sync(ctx: Context): Boolean {
        val changed = try {
            ClashConfig.writeDnsAdProvider(ctx)
        } catch (_: Exception) {
            false
        }
        // DNS_ONLY 下 WuadDnsServer 直接读内存 Blocklist，不需要重建隧道；只有 VPN 全隧道需要重载 provider。
        if (changed && WuadVpnService.currentMode() == NetMode.VPN_FULL) {
            try {
                WuadVpnService.reload(ctx)
            } catch (_: Exception) {
            }
        }
        return changed
    }
}
