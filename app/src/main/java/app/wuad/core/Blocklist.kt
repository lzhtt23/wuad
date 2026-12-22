package app.wuad.core

import android.content.Context
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

object Blocklist {
    @Volatile
    private var hosts: Set<String> = emptySet()
    val size = AtomicInteger(0)
    @Volatile
    var ready: Boolean = false
        private set
    /** 已加载名单对应的订阅快照：启用项 + 文件大小/修改时间。变了就必须重新合并。 */
    @Volatile
    private var loadedSig: String = ""

    fun load(ctx: Context) {
        DnsSubStore.init(ctx)
        val sig = fingerprint(ctx)
        val set = HashSet<String>(180000)
        var ate = false
        DnsSubStore.enabled().forEach { sub ->
            val f = DnsSubStore.file(ctx, sub.id)
            if (f.exists() && f.length() > 32) {
                eatStream(f.inputStream(), set)
                ate = true
            } else if (sub.id == DnsSubStore.ANTI_AD) {
                eat(ctx, f, "anti-ad.txt", set)
                ate = true
            }
        }
        if (!ate) eat(ctx, File(ctx.filesDir, "anti-ad.txt"), "anti-ad.txt", set)
        // 内置秋风广告规则（TG-Twilight/AWAvenue-Ads-Rule，GPL-3.0）：无条件并入，
        // 与订阅名单共享预置开关 / 放行 / 删除覆盖；搜索与计数自然覆盖。
        loadAwa(ctx, set)
        hosts = set
        size.set(set.size)
        ready = true
        loadedSig = sig
    }

    /** 启用的订阅增删、或名单文件被更新后重新合并；返回是否发生了重载。 */
    fun refreshIfStale(ctx: Context): Boolean {
        val sig = fingerprint(ctx)
        if (ready && sig == loadedSig) return false
        load(ctx)
        return true
    }

    private fun fingerprint(ctx: Context): String {
        return try {
            DnsSubStore.enabled().joinToString("|") { sub ->
                val f = DnsSubStore.file(ctx, sub.id)
                val state = if (f.exists()) "${f.length()}:${f.lastModified()}" else "asset"
                "${sub.id}:${sub.url}:$state"
            }
        } catch (_: Exception) {
            "error"
        }
    }

    private fun eat(ctx: Context, updated: File, asset: String, set: HashSet<String>) {
        val stream = if (updated.exists() && updated.length() > 32) {
            updated.inputStream()
        } else {
            try { ctx.assets.open(asset) } catch (_: Exception) { return }
        }
        eatStream(stream, set)
    }

    private fun eatStream(stream: java.io.InputStream, set: HashSet<String>) {
        stream.bufferedReader().useLines { lines ->
            lines.forEach { line -> HostlistParse.host(line)?.let { set.add(it) } }
        }
    }

    private fun loadAwa(ctx: Context, set: HashSet<String>) {
        try {
            ctx.assets.open(AWA_ASSET).bufferedReader().useLines { lines ->
                set.addAll(HostlistParse.parseList(lines).blocked)
            }
        } catch (_: Exception) {
        }
    }

    const val AWA_ASSET = "awa-ads.txt"

    fun blocked(host: String): Boolean {
        if (!Prefs.dnsOn) return false
        val h = ClashConfig.normalizeDnsHost(host)
        if (h.isEmpty()) return false
        val custom = RuleStore.dnsCustom()
        val allow = custom.filter { it.action == "allow" }
            .map { ClashConfig.normalizeDnsHost(it.host) }.filter { it.isNotEmpty() }.toSet()
        if (ClashConfig.isDnsHostAllowed(h, allow)) return false
        val extra = custom.filter { it.action == "block" }
            .map { ClashConfig.normalizeDnsHost(it.host) }.filter { it.isNotEmpty() }.toSet()
        if (match(h, extra)) return true
        if (!RuleStore.dnsPresetOn()) return false
        val deleted = RuleStore.dnsDeleted().map { ClashConfig.normalizeDnsHost(it) }.toSet()
        if (h in deleted) return false
        var cur = h
        while (true) {
            if (cur in deleted) return false
            val dot = cur.indexOf('.')
            if (dot <= 0 || dot == cur.lastIndex) break
            cur = cur.substring(dot + 1)
        }
        return match(h, hosts)
    }

    fun containsPreset(host: String): Boolean {
        val h = host.trim().lowercase()
        return ready && match(h, hosts)
    }

    fun searchPreset(query: String, limit: Int = 40): List<String> {
        val q = query.trim().lowercase()
        if (!ready || q.length < 2) return emptyList()
        val del = RuleStore.dnsDeleted()
        return hosts.asSequence()
            .filter { it.contains(q) && it !in del }
            .take(limit)
            .toList()
    }

    /**
     * 导出当前 VPN 全隧道要拦截的域名（已按放行/预置开关/手动删除处理）。
     * 与 blocked() 的判定顺序保持一致，VPN 规则集与本地 DNS 过滤才不会有行为差异。
     */
    fun ruleDomains(): List<String> {
        if (!ready) return emptyList()
        val custom = try { RuleStore.dnsCustom() } catch (_: Exception) { emptyList() }
        val allow = custom.filter { it.action == "allow" }.map { it.host }.toSet()
        val block = custom.filter { it.action == "block" }.map { it.host }.toSet()
        val deleted = try { RuleStore.dnsDeleted() } catch (_: Exception) { emptySet() }
        val presetOn = try { RuleStore.dnsPresetOn() } catch (_: Exception) { true }
        return ClashConfig.effectiveDnsDomains(hosts, presetOn, allow, block, deleted)
    }

    private fun match(host: String, set: Collection<String>): Boolean {
        if (set.isEmpty()) return false
        var cur = host
        while (true) {
            if (set is Set<*>) {
                if (set.contains(cur)) return true
            } else if (set.contains(cur)) return true
            val dot = cur.indexOf('.')
            if (dot <= 0 || dot == cur.lastIndex) return false
            cur = cur.substring(dot + 1)
        }
    }
}
