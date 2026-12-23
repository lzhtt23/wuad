package app.wuad.core

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import java.io.File

object ClashConfig {
    const val TUN_ADDR = "172.19.0.1"
    const val TUN_DNS = "172.19.0.2"
    const val TUN_PREFIX = 30
    const val TUN_ADDR6 = "fdfe:dcba:9876::1"
    const val TUN_DNS6 = "fdfe:dcba:9876::2"
    const val TUN_PREFIX6 = 126
    /**
     * gvisor 直连 IPv6 在这台环境会 network is unreachable，豆包等国内 App 爱走 v6/QUIC，
     * 关隧道 IPv6 让它们回落 A 记录直连。不是给某个 App 开白名单。
     */
    const val TUN_IPV6 = false
    const val MIXED_PORT = 17890
    const val API = "127.0.0.1:19090"
    const val FAKE_IP_RANGE = "198.18.0.1/16"
    const val TUN_AUTO_DETECT = false
    const val DNS_ADS_PROVIDER = "wuad-dns-ads"

    /**
     * AdGuard DNS-only：系统解析器指向公网 v4/v6，隧道只路由这些地址。
     * 172.19.0.2 / fdfe::2 单独作兜底，避免被当成空对端。
     */
    val vpnDnsServers = listOf(
        "8.8.8.8", "8.8.4.4", "1.1.1.1", "1.0.0.1", TUN_DNS,
        "2001:4860:4860::8888", "2001:4860:4860::8844",
        "2606:4700:4700::1111", "2606:4700:4700::1001",
        TUN_DNS6
    )

    fun isIpv6(ip: String): Boolean = ':' in ip

    fun dnsRoutePrefix(ip: String): Int = if (isIpv6(ip)) 128 else 32

    fun dnsHijackLines(): List<String> {
        val out = ArrayList<String>()
        out += "any:53"
        out += "tcp://any:53"
        vpnDnsServers.forEach { ip ->
            val host = if (isIpv6(ip)) "[$ip]" else ip
            out += "$host:53"
            out += "tcp://$host:53"
        }
        return out.distinct()
    }

    fun underlyingIface(ctx: Context): String {
        val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return ""
        val nets = try { cm.allNetworks } catch (_: Exception) { return "" }
        for (n in nets) {
            val caps = try { cm.getNetworkCapabilities(n) } catch (_: Exception) { null } ?: continue
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) continue
            if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) continue
            val ok = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) ||
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
            if (!ok) continue
            val name = try { cm.getLinkProperties(n)?.interfaceName } catch (_: Exception) { null }
            if (!name.isNullOrBlank()) return name
        }
        return ""
    }

    fun processMode(): String {
        val need = try {
            Prefs.featureOff("route").any { it != "app.wuad" } ||
                Prefs.policies().any { it.key != "app.wuad" }
        } catch (_: Exception) {
            false
        }
        return if (need) "strict" else "off"
    }

    fun workDir(ctx: Context) = File(ctx.filesDir, "mihomo").apply { mkdirs() }

    fun write(ctx: Context, fd: Int): File {
        val work = workDir(ctx)
        File(work, "ruleset").mkdirs()
        File(work, "providers").mkdirs()
        copyGeo(ctx, work)
        copyRouteProviders(work)
        SubStore.all().forEach { SubFetch.touchEmpty(it.id) }
        try {
            Blocklist.refreshIfStale(ctx)
        } catch (_: Exception) {
        }
        writeDnsAdProvider(ctx, work)
        val cfg = File(work, "config.yaml")
        cfg.writeText(build(work, fd, underlyingIface(ctx)))
        return cfg
    }

    /**
     * 把当前生效的 DNS 广告规则导出为 mihomo domain rule-provider。
     * VPN 全隧道（routeOn）下 fake-ip 不会替所有域名查上游 DNS，因此还需要这份规则集在分流前直接 REJECT。
     * 返回文件内容是否发生变化。
     */
    fun writeDnsAdProvider(ctx: Context, work: File): Boolean {
        val f = File(work, "ruleset/$DNS_ADS_PROVIDER.txt")
        val domains = try {
            Blocklist.refreshIfStale(ctx)
            Blocklist.ruleDomains()
        } catch (_: Exception) {
            emptyList()
        }
        val text = providerText(domains)
        val old = if (f.exists()) try { f.readText() } catch (_: Exception) { "" } else ""
        if (text.isEmpty()) {
            if (f.exists()) f.delete()
            return old.isNotEmpty()
        }
        if (text == old) return false
        f.parentFile?.mkdirs()
        f.writeText(text)
        return true
    }

    fun writeDnsAdProvider(ctx: Context): Boolean = writeDnsAdProvider(ctx, workDir(ctx))

    /**
     * 与 Blocklist.blocked 保持同一优先级：放行 > 自定义拦截 > 预置；预置关闭时只导出自定义拦截。
     */
    fun effectiveDnsDomains(
        preset: Set<String>,
        presetOn: Boolean,
        allow: Set<String>,
        block: Set<String>,
        deleted: Set<String>
    ): List<String> {
        fun clean(raw: String): String = normalizeDnsHost(raw)
        val allows = allow.map(::clean).filter { it.isNotEmpty() }.toSet()
        val deletes = deleted.map(::clean).filter { it.isNotEmpty() }.toSet()
        fun allowed(host: String): Boolean = allows.any { host == it || host.endsWith(".$it") }
        fun deletedHost(host: String): Boolean {
            if (deletes.isEmpty()) return false
            var cur = host
            while (true) {
                if (cur in deletes) return true
                val dot = cur.indexOf('.')
                if (dot <= 0 || dot == cur.lastIndex) return false
                cur = cur.substring(dot + 1)
            }
        }
        val out = HashSet<String>()
        if (presetOn) {
            preset.forEach { raw ->
                val h = clean(raw)
                if (h.isNotEmpty() && !allowed(h) && !deletedHost(h)) out.add(h)
            }
        }
        block.forEach { raw ->
            val h = clean(raw)
            if (h.isNotEmpty() && !allowed(h)) out.add(h)
        }
        return out.sorted()
    }

    /** 与 Blocklist.blocked 共用的域名归一化，保证导出规则与本地过滤判定一致。 */
    fun normalizeDnsHost(raw: String): String = raw.trim().lowercase().trimEnd('.')

    fun isDnsHostAllowed(host: String, allow: Collection<String>): Boolean =
        allow.any { host == it || host.endsWith(".$it") }

    fun providerText(domains: Collection<String>): String =
        if (domains.isEmpty()) "" else domains.joinToString("\n", postfix = "\n") { "+.$it" }

    fun dnsAdsRuleLine(): String = "- RULE-SET,$DNS_ADS_PROVIDER,REJECT"

    fun dnsRuleProviderYaml(enabled: Boolean): String {
        if (!enabled) return ""
        return """
  $DNS_ADS_PROVIDER:
    type: file
    behavior: domain
    format: text
    path: ./ruleset/$DNS_ADS_PROVIDER.txt
""".trimEnd()
    }

    fun build(work: File, fd: Int, iface: String = ""): String {
        val routeOn = Prefs.routeOn
        val mode = Prefs.mode.ifBlank { "rule" }
        val providers = StringBuilder()
        val rules = ArrayList<String>()
        // VPN 全隧道下广告规则始终挂载：不再依赖 dnsOn，也不再依赖独立 WuadDnsServer(:1053)。
        val dnsAdsActive =
            File(work, "ruleset/$DNS_ADS_PROVIDER.txt").let { it.exists() && it.length() > 4 }
        if (dnsAdsActive) {
            providers.append(dnsRuleProviderYaml(true)).append("\n")
            rules.add(dnsAdsRuleLine())
        }

        Prefs.featureOff("route").forEach { pkg ->
            if (pkg != "app.wuad") rules.add("- PROCESS-NAME,$pkg,DIRECT")
        }

        Prefs.policies().forEach { (pkg, pol) ->
            if (pkg == "app.wuad") return@forEach
            when (pol) {
                "direct" -> rules.add("- PROCESS-NAME,$pkg,DIRECT")
                "proxy" -> rules.add("- PROCESS-NAME,$pkg,PROXY")
            }
        }

        if (routeOn) {
            RouteStore.all().filter { it.enabled }.forEach { r ->
                when (r.type) {
                    "PROVIDER" -> {
                        val f = File(work, "ruleset/${r.id}.txt")
                        if (f.exists() && f.length() > 4) {
                            providers.append(
                                """
  ${r.id}:
    type: file
    behavior: domain
    format: text
    path: ./ruleset/${r.id}.txt
"""
                            )
                            rules.add("- RULE-SET,${r.id},${r.policy}")
                        }
                    }
                    "MATCH" -> rules.add("- MATCH,${r.policy}")
                    "GEOIP" -> if (hasGeoIp(work)) rules.add("- GEOIP,${r.payload},${r.policy}")
                    "GEOSITE" -> if (hasGeoSite(work)) rules.add("- GEOSITE,${r.payload},${r.policy}")
                    else -> rules.add("- ${r.type},${r.payload},${r.policy}")
                }
            }
        }

        if (rules.none { it.startsWith("- MATCH,") }) {
            rules.add(if (routeOn) "- MATCH,PROXY" else "- MATCH,DIRECT")
        }

        val proxyBlock = ClashBits.proxyYaml(SubStore.all().map { Triple(it.id, it.name, it.url) })
        val ruleProviders = if (providers.isNotEmpty()) "rule-providers:\n$providers" else ""
        val geoSite = hasGeoSite(work)
        val hasSubs = try { SubStore.all().isNotEmpty() } catch (_: Exception) { false }
        val nsBlock = nameserverYaml(geoSite, hasSubs)
        val ifaceLine = if (iface.isBlank()) "" else "interface-name: ${ClashBits.q(iface)}\n"

        return """
mixed-port: $MIXED_PORT
socks-port: 17891
allow-lan: false
bind-address: 127.0.0.1
mode: $mode
log-level: info
ipv6: $TUN_IPV6
external-controller: $API
secret: ""
find-process-mode: ${processMode()}
auto-detect-interface: $TUN_AUTO_DETECT
${ifaceLine}unified-delay: true
tcp-concurrent: true
geodata-mode: true
geo-auto-update: false

dns:
  enable: true
  listen: 0.0.0.0:1054
  ipv6: $TUN_IPV6
  enhanced-mode: fake-ip
  fake-ip-range: $FAKE_IP_RANGE
  fake-ip-filter-mode: blacklist
  use-hosts: true
  default-nameserver:
    - 223.5.5.5
    - 119.29.29.29
  proxy-server-nameserver:
    - 223.5.5.5
    - 119.29.29.29
$nsBlock
  fake-ip-filter:
${fakeIpFilterYaml(geoSite)}

tun:
  enable: true
  stack: gvisor
  auto-route: false
  auto-detect-interface: $TUN_AUTO_DETECT
  file-descriptor: $fd
  mtu: 1500
  inet4-address:
    - $TUN_ADDR/$TUN_PREFIX
${if (TUN_IPV6) "  inet6-address:\n    - $TUN_ADDR6/$TUN_PREFIX6\n" else ""}  dns-hijack:
${dnsHijackLines().joinToString("\n") { "    - ${ClashBits.q(it)}" }}

${if (routeOn || Prefs.dnsOn) """
sniffer:
  enable: true
  override-destination: false
  parse-pure-ip: true
  force-dns-mapping: true
  sniff:
    HTTP:
      ports: [80, 8080]
    TLS:
      ports: [443, 8443]
    QUIC:
      ports: [443, 8443]
""" else ""}

$proxyBlock
$ruleProviders
rules:
${rules.joinToString("\n")}
""".trimStart()
    }

    fun hasGeoSite(work: File) = File(work, "geosite.dat").let { it.exists() && it.length() > 32 }

    fun hasGeoIp(work: File) =
        File(work, "geoip.metadb").let { it.exists() && it.length() > 32 } ||
            File(work, "geoip.dat").let { it.exists() && it.length() > 32 }

    fun fakeIpFilterLines(hasGeoSite: Boolean): List<String> {
        val out = ArrayList<String>()
        if (hasGeoSite) {
            out += "geosite:private"
            out += "geosite:cn"
            out += "geosite:category-ads-all"
        } else {
            out += "+.cn"
        }
        out += DnsSafe.fakeIpFilter
        return out.distinct()
    }

    fun fakeIpFilterYaml(hasGeoSite: Boolean): String =
        fakeIpFilterLines(hasGeoSite).joinToString("\n") { "    - ${ClashBits.q(it)}" }

    /**
     * mihomo 自带 DNS（VPN 全隧道 / DNS 接管都在内核内完成，独立 WuadDnsServer 此时并不运行）：
     * - 默认 nameserver 走经 PROXY 的海外 DoH（8.8.8.8 / 1.1.1.1 用 IP 直连，不再解析域名，不会环回）；
     * - 国内/私有域名走直连的国内 DNS（223.5.5.5 / 119.29.29.29）；
     * - bootstrap / proxy-server 名解析用模板里的 default-nameserver、proxy-server-nameserver 纯 IP；
     * - 广告域由 wuad-dns-ads rule-provider REJECT 在分流前拦截，fake-ip-filter 中的域名（geosite:cn、
     *   category-ads-all）则会走这里解析，被 Blocklist 拒绝的返回 0.0.0.0。
     */
    fun nameserverYaml(geoSite: Boolean, hasSubs: Boolean = true): String {
        val domestic = listOf("223.5.5.5", "119.29.29.29")
        val overseas = listOf("https://8.8.8.8/dns-query#PROXY", "https://1.1.1.1/dns-query#PROXY")
        // 无订阅（PROXY 只有 DIRECT）时海外 DoH #PROXY 会直连被墙而超时；此时默认 nameserver 直接走国内 DNS。
        val servers = if (hasSubs) overseas else domestic
        val policy = if (geoSite) "geosite:cn,private" else "+.cn"
        return buildString {
            appendLine("  nameserver:")
            servers.forEach { appendLine("    - ${ClashBits.q(it)}") }
            appendLine("  nameserver-policy:")
            appendLine("    ${ClashBits.q(policy)}:")
            domestic.forEach { appendLine("      - ${ClashBits.q(it)}") }
        }.trimEnd()
    }

    private fun copyGeo(ctx: Context, work: File) {
        GeoStore.packs.forEach { pack ->
            val src = GeoStore.file(ctx, pack)
            if (src.exists() && src.length() > 32) {
                src.copyTo(File(work, pack.fileName), overwrite = true)
            }
        }
    }

    private fun copyRouteProviders(work: File) {
        RouteStore.all().filter { it.type == "PROVIDER" }.forEach { r ->
            val src = RouteStore.file(r.id)
            if (src.exists() && src.length() > 4) {
                src.copyTo(File(work, "ruleset/${r.id}.txt"), overwrite = true)
            }
        }
    }

}
