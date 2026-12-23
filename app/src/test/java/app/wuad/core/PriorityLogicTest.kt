package app.wuad.core

import app.wuad.dns.DnsCodec
import app.wuad.vpn.KeepAliveLogic
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PriorityLogicTest {
    @Test
    fun selector_sibling_and_child() {
        val sib = SelectorParse.parse("[id=\"ad\"] + [text=\"跳过\"]")
        assertEquals(2, sib.size)
        assertEquals(SelComb.DESC, sib[0].comb)
        assertEquals(SelComb.SIBLING, sib[1].comb)
        assertEquals("id" to "ad", sib[0].seg.attrs.first())
        assertEquals("text" to "跳过", sib[1].seg.attrs.first())

        val child = SelectorParse.parse("FrameLayout > @Button[text=\"跳过\"]")
        assertEquals(2, child.size)
        assertEquals(SelComb.CHILD, child[1].comb)
        assertTrue(child[1].seg.click)
        assertEquals("Button", child[1].seg.tag)
    }

    @Test
    fun selector_weibo_lite_splash() {
        val next = SelectorParse.parse("@[clickable=true][visibleToUser=true] + * > [text=\"跳过\"]")
        assertEquals(3, next.size)
        assertTrue(next[0].seg.click)
        assertTrue(next[0].seg.attrs.any { it == "clickable" to "true" })
        assertTrue(next[1].seg.any)
        assertEquals(SelComb.SIBLING, next[1].comb)
        assertEquals(SelComb.CHILD, next[2].comb)
        assertEquals("text" to "跳过", next[2].seg.attrs.first())

        val prev = SelectorParse.parse("@[clickable=true] - [text*=\"跳过\"][text.length<10]")
        assertEquals(2, prev.size)
        assertEquals(SelComb.PREV, prev[1].comb)
        assertTrue(prev[1].seg.attrs.any { it == "text*" to "跳过" })
        assertTrue(prev[1].seg.attrs.any { it.first == "text.length" && it.second == "<10" })
    }

    @Test
    fun selector_text_contains() {
        val one = SelectorParse.parse("[text*=\"跳过\"][clickable=true]")
        assertEquals(1, one.size)
        assertTrue(one[0].seg.attrs.any { it == "text*" to "跳过" })
        assertTrue(one[0].seg.attrs.any { it == "clickable" to "true" })
    }

    @Test
    fun dns_log_reject_and_type() {
        val a = DnsLogParse.parse("[DNS] ads.example.com A --> REJECT")
        assertNotNull(a)
        assertEquals("ads.example.com", a!!.host)
        assertEquals("A", a.qtype)
        assertEquals("REJECT", a.result)

        val b = DnsLogParse.parse("[TCP] www.google.com:443 --> PROXY")
        assertNotNull(b)
        assertEquals("www.google.com", b!!.host)
        assertEquals("TCP", b.qtype)

        val c = DnsLogParse.parse("""time="2026-11-03T15:43:07+08:00" level=info msg="[TCP] ads.doubleclick.net:443 --> reject"""")
        assertNotNull(c)
        assertEquals("ads.doubleclick.net", c!!.host)
        assertEquals("REJECT", c.result)

        val d = DnsLogParse.parse("""{"type":"info","payload":"[TCP] 198.18.0.23:443 --> REJECT"}""")
        assertNotNull(d)
        assertEquals("198.18.0.23", d!!.host)
        assertEquals("REJECT", d.result)

        assertTrue(DnsLogParse.parse("hello world") == null)
        val fail = DnsLogParse.parse("[DNS] www.google.com resolve failed")
        assertNotNull(fail)
        assertEquals("www.google.com", fail!!.host)
        assertEquals("FAIL", fail.result)

        val tcp = DnsLogParse.parse(
            """[TCP] 172.19.0.1:42108 --> www.google.com:443 match RuleSet(ls-proxy) using PROXY"""
        )
        assertNotNull(tcp)
        assertEquals("www.google.com", tcp!!.host)
        assertEquals("172.19.0.1", tcp.srcIp)
        assertEquals(42108, tcp.srcPort)
    }

    @Test
    fun conn_label_puts_app_first() {
        assertEquals("www.google.com TCP → PROXY", ConnLabel.title("", "www.google.com", "tcp", "PROXY"))
        assertEquals("微信 · www.google.com TCP → PROXY", ConnLabel.title("微信", "www.google.com", "tcp", "PROXY"))
        assertEquals("淘宝 · ads.example.com A → REJECT", ConnLabel.title("淘宝", "ads.example.com", "A", "REJECT"))
        assertEquals("ads.example.com A → REJECT", ConnLabel.title("", "ads.example.com", "A", "REJECT"))
        assertEquals("MATCH · :443", ConnLabel.sub("MATCH", "443"))
        assertEquals(listOf("119.147.19.76", "198.18.0.9"), ConnLabel.destCandidates("119.147.19.76", "198.18.0.9"))
        assertEquals(listOf("198.18.0.9"), ConnLabel.destCandidates("", "198.18.0.9"))
        assertEquals(emptyList<String>(), ConnLabel.destCandidates("127.0.0.1", ""))
        assertEquals("微信(分身)", ConnLabel.dualSuffix(99910287, "微信"))
        assertEquals("微信", ConnLabel.dualSuffix(10287, "微信"))
        assertTrue(ConnLabel.isFakeIp("198.18.0.9"))
        assertFalse(ConnLabel.isFakeIp("8.8.8.8"))
    }

    @Test
    fun click_tab_keeps_skip_and_clicks() {
        val boot = WuadEvent(1, "sys", "跳过引擎已接管", "启动")
        val tap = WuadEvent(2, "click", "点击 淘宝 · 开屏广告", "com.taobao.taobao")
        val dns = WuadEvent(3, "dns", "ads.example.com A → REJECT", "")
        assertFalse(EventStore.inClickTab(boot))
        assertTrue(EventStore.inClickTab(tap))
        assertFalse(EventStore.inClickTab(dns))
        assertTrue(EventStore.isClick(tap))
        assertFalse(EventStore.isClick(boot))
    }

    @Test
    fun event_persist_keeps_clicks() {
        val src = (1..120).map { i ->
            WuadEvent(i.toLong(), "conn", "host$i", "")
        } + listOf(
            WuadEvent(200, "click", "点击 淘宝 · 开屏广告", "com.taobao.taobao"),
            WuadEvent(201, "dns", "ads.example.com TCP → REJECT", "")
        )
        val kept = EventStore.pickPersist(src.sortedByDescending { it.t })
        assertTrue(kept.any { it.kind == "click" && it.title.contains("淘宝") })
        assertTrue(kept.any { it.kind == "dns" })
        assertTrue(kept.count { it.kind == "click" } >= 1)
    }

    @Test
    fun stat_agg_top_hosts() {
        assertEquals("ads.example.com", StatAgg.dnsHost("REJECT ads.example.com"))
        assertEquals("ads.example.com", StatAgg.dnsHost("ads.example.com TCP → REJECT"))
        val now = System.currentTimeMillis()
        val src = listOf(
            WuadEvent(now, "dns", "REJECT ads.a.com", ""),
            WuadEvent(now, "dns", "REJECT ads.a.com", ""),
            WuadEvent(now, "dns", "REJECT ads.b.com", ""),
            WuadEvent(now, "click", "点击 淘宝 · 开屏", "com.taobao.taobao")
        )
        val top = StatAgg.top(src, "dns", now - 1000, 5)
        assertEquals("ads.a.com", top.first().first)
        assertEquals(2, top.first().second)
        val dig = StatAgg.digest(src, now - 1000)
        assertTrue(dig.contains("ads.a.com"))
        assertTrue(dig.contains("淘宝"))
    }

    @Test
    fun proxy_delay_path_encodes_space() {
        val enc = MihomoApi.encodeProxy("[主力] 香港 01")
        assertFalse(enc.contains("+"))
        assertTrue(enc.contains("%20"))
        assertTrue(enc.contains("%5B") || enc.contains("["))
        assertEquals("GLOBAL", MihomoApi.activeGroup("global"))
        assertEquals("PROXY", MihomoApi.activeGroup("rule"))
        assertEquals("PROXY", MihomoApi.activeGroup("direct"))
        val q = java.net.URLEncoder.encode("https://www.gstatic.com/generate_204", "UTF-8")
        assertTrue(q.contains("%3A"))
        assertFalse(q.contains("://"))
    }

    @Test
    fun hostlist_parse_hosts_and_adblock() {
        assertEquals("ads.example.com", HostlistParse.host("ads.example.com"))
        assertEquals("tracker.com", HostlistParse.host("||tracker.com^"))
        assertEquals("foo.bar", HostlistParse.host("0.0.0.0 foo.bar"))
        assertTrue(HostlistParse.host("@@||good.com^") == null)
        assertTrue(HostlistParse.host("! comment") == null)
        assertEquals("dns.weixin.qq.com", HostlistParse.host("||dns.weixin.qq.com^"))
    }

    @Test
    fun dns_subs_keep_official_lists() {
        val factory = DnsSubStore.factory()
        assertTrue(factory.any { it.id == DnsSubStore.ANTI_AD && it.enabled && it.url.contains("anti-ad.net") })
        assertTrue(factory.any { it.id == DnsSubStore.TRACK && !it.enabled })
        val rules = factory.find { it.id == DnsSubStore.ADRULES }
        assertNotNull(rules)
        assertFalse(rules!!.enabled)
        assertEquals(DnsSubStore.ADRULES_URL, rules.url)
        assertNull(DnsSubStore.normalize("1.1.1.1"))
        assertEquals(DnsSubStore.ADRULES_URL, DnsSubStore.normalize(DnsSubStore.ADRULES_URL))
    }

    @Test
    fun dns_safe_follows_flclash_filter() {
        assertTrue(DnsSafe.fakeIpFilter.contains("*.lan"))
        assertTrue(DnsSafe.fakeIpFilter.contains("localhost.ptlogin2.qq.com"))
        assertTrue(DnsSafe.fakeIpFilter.any { it.contains("stun") })
        assertFalse(DnsSafe.fakeIpFilter.any { it.contains("feishu") })
        assertFalse(DnsSafe.fakeIpFilter.any { it.contains("wechat.com") })
        assertFalse(DnsSafe.fakeIpFilter.any { it == "+.qq.com" })
    }

    @Test
    fun traffic_fmt_compact() {
        assertEquals("0 B", TrafficFmt.human(0))
        assertEquals("512 B", TrafficFmt.human(512))
        assertEquals("1.5 KB", TrafficFmt.human(1536))
        assertEquals("12 KB", TrafficFmt.human(12L * 1024))
        assertEquals("3.4 MB", TrafficFmt.human((3.4 * 1024 * 1024).toLong()))
        assertEquals("2.0 GB", TrafficFmt.human(2L * 1024 * 1024 * 1024))
    }

    @Test
    fun dns_normalize() {
        assertEquals("1.1.1.1", DnsUpStore.normalize("1.1.1.1"))
        assertEquals("https://1.1.1.1/dns-query", DnsUpStore.normalize("https://1.1.1.1/dns-query"))
        assertEquals("tls://1.1.1.1", DnsUpStore.normalize(" tls://1.1.1.1 "))
        assertEquals("quic://dns.adguard.com", DnsUpStore.normalize("quic://dns.adguard.com"))
        assertTrue(DnsUpStore.normalize("not a dns") == null)
        assertTrue(DnsUpStore.normalize("") == null)
        assertEquals("1.1.1.1", DnsUpStore.udpHost("1.1.1.1"))
        assertEquals("1.1.1.1", DnsUpStore.udpHost("https://1.1.1.1/dns-query"))
        assertEquals("dns.alidns.com", DnsUpStore.udpHost("https://dns.alidns.com/dns-query"))
        assertEquals("1.1.1.1", DnsUpStore.udpHost("tls://1.1.1.1"))
        assertEquals("223.5.5.5", DnsUpStore.udpHost(""))
        val ups = DnsUpStore.factory()
        assertEquals(DnsUpStore.ALI, ups.first().id)
        assertEquals(DnsUpStore.ALI_URL, ups.first().url)
        assertEquals(3, ups.size)
        assertTrue(ups.any { it.id == "plain-cf" })
        assertFalse(ups.any { it.id == "plain-google" || it.id == "doh-google" || it.id == "doh-cf" || it.id == "dot-cf" })
    }

    @Test
    fun dns_sinkhole_like_adguard() {
        val q = DnsCodec.queryA(0x1234, "ads.example.com")
        assertEquals("ads.example.com", DnsCodec.readQueryName(q))
        assertEquals(1, DnsCodec.qtype(q))
        val r = DnsCodec.sinkhole(q)
        assertEquals(0, r[3].toInt() and 0x0f)
        assertEquals(1, DnsCodec.u16(r, 6))
        assertEquals(0, r[r.size - 4].toInt() and 0xff)
        assertEquals(0, r[r.size - 1].toInt() and 0xff)
        val fail = DnsCodec.nxdomain(q)
        assertEquals(3, fail[3].toInt() and 0x0f)
        val sink = DnsCodec.sinkhole(q)
        assertEquals(listOf("0.0.0.0"), DnsCodec.aRecords(sink))
        val aaaa = DnsCodec.queryAAAA(0x1234, "ads.example.com")
        assertEquals(28, DnsCodec.qtype(aaaa))
        val hole6 = DnsCodec.sinkhole(aaaa)
        assertEquals(1, DnsCodec.u16(hole6, 6))
        assertEquals(16, DnsCodec.u16(hole6, hole6.size - 18))
        assertTrue(hole6.takeLast(16).all { it == 0.toByte() })
    }

    @Test
    fun fake_ip_filter_quotes_geosite_and_covers_wechat() {
        val yaml = ClashConfig.fakeIpFilterYaml(true)
        assertTrue(yaml.contains("\"geosite:cn\""))
        assertTrue(yaml.contains("\"geosite:private\""))
        assertTrue(yaml.contains("\"geosite:category-ads-all\""))
        assertFalse(yaml.contains("\"+.qq.com\""))
        assertFalse(yaml.contains("\"+.baidu.com\""))
        assertTrue(yaml.contains("localhost.ptlogin2.qq.com"))
        assertTrue(ClashConfig.fakeIpFilterYaml(false).contains("\"+.cn\""))
        assertFalse(ClashConfig.fakeIpFilterYaml(false).contains("geosite:cn"))
        val lines = ClashConfig.fakeIpFilterLines(true)
        assertEquals(lines.size, lines.distinct().size)
        // VPN 全隧道自带 DNS：默认海外 DoH 走 PROXY，国内走直连 DNS，不再指向独立 127.0.0.1:1053。
        val ns = ClashConfig.nameserverYaml(true)
        assertTrue(ns.contains("nameserver:"))
        assertTrue(ns.contains("\"https://8.8.8.8/dns-query#PROXY\""))
        assertTrue(ns.contains("\"https://1.1.1.1/dns-query#PROXY\""))
        assertTrue(ns.contains("nameserver-policy:"))
        assertTrue(ns.contains("\"geosite:cn,private\":"))
        assertTrue(ns.contains("\"223.5.5.5\""))
        assertTrue(ns.contains("\"119.29.29.29\""))
        assertFalse(ns.contains("1053"))
        assertFalse(ns.contains("127.0.0.1"))
        val noGeo = ClashConfig.nameserverYaml(false)
        assertTrue(noGeo.contains("\"+.cn\":"))
        assertFalse(noGeo.contains("geosite:cn"))
        assertFalse(noGeo.contains("1053"))
        // 无订阅：PROXY 只有 DIRECT，默认 nameserver 不能再走 #PROXY，直接回退国内直连 DNS
        val noSubs = ClashConfig.nameserverYaml(true, hasSubs = false)
        assertTrue(noSubs.contains("nameserver:"))
        assertTrue(noSubs.contains("\"223.5.5.5\""))
        assertTrue(noSubs.contains("\"119.29.29.29\""))
        assertTrue(noSubs.contains("nameserver-policy:"))
        assertTrue(noSubs.contains("\"geosite:cn,private\":"))
        assertFalse(noSubs.contains("#PROXY"))
        assertFalse(noSubs.contains("dns-query"))
        assertFalse(noSubs.contains("8.8.8.8"))
        assertFalse(noSubs.contains("1053"))
        val noSubsNoGeo = ClashConfig.nameserverYaml(false, hasSubs = false)
        assertTrue(noSubsNoGeo.contains("\"+.cn\":"))
        assertFalse(noSubsNoGeo.contains("#PROXY"))
        // hasSubs=true（默认）保持原行为
        assertTrue(ClashConfig.nameserverYaml(true, hasSubs = true).contains("\"https://8.8.8.8/dns-query#PROXY\""))
        assertTrue(ClashConfig.dnsHijackLines().contains("tcp://any:53"))
        assertTrue(ClashConfig.dnsHijackLines().contains("8.8.8.8:53"))
        assertTrue(ClashConfig.dnsHijackLines().contains("tcp://[2001:4860:4860::8888]:53"))
        assertTrue(ClashConfig.vpnDnsServers.contains(ClashConfig.TUN_DNS))
        assertTrue(ClashConfig.vpnDnsServers.contains(ClashConfig.TUN_DNS6))
        assertTrue(ClashConfig.vpnDnsServers.contains("2001:4860:4860::8888"))
        assertEquals(128, ClashConfig.dnsRoutePrefix(ClashConfig.TUN_DNS6))
        assertEquals(32, ClashConfig.dnsRoutePrefix("1.1.1.1"))
        assertEquals("off", ClashConfig.processMode())
        assertFalse(ClashConfig.TUN_AUTO_DETECT)
        assertFalse(ClashConfig.TUN_IPV6)
    }

    @Test
    fun dns_ads_domains_follow_blocked_priority() {
        val preset = setOf(
            "Ads.Example.com.", "tracker.example.org", "dup.example.com",
            "dup.example.com", "sub.removed.example.com"
        )
        val allow = setOf("good.example.com", "except.example.com.")
        val block = setOf(
            "Custom.Example.NET.", "except.example.com", "good.example.com",
            "tracker.example.org"
        )
        val deleted = setOf("removed.example.com", "TRACKER.example.org.")

        // 预置开：放行 > 自定义拦截 > 预置；删除只作用于预置，父域删除连带子域。
        val on = ClashConfig.effectiveDnsDomains(preset, true, allow, block, deleted)
        assertEquals(
            listOf("ads.example.com", "custom.example.net", "dup.example.com", "tracker.example.org"),
            on
        )

        // 预置关：只导出自定义拦截（仍受放行约束，删除不影响自定义拦截）。
        val off = ClashConfig.effectiveDnsDomains(preset, false, allow, block, deleted)
        assertEquals(listOf("custom.example.net", "tracker.example.org"), off)

        // 放行域名的子域同样放行，且不会误伤后缀相似的域名。
        assertTrue(ClashConfig.isDnsHostAllowed("a.good.example.com", allow))
        assertTrue(ClashConfig.isDnsHostAllowed("good.example.com", allow))
        assertFalse(ClashConfig.isDnsHostAllowed("notgood.example.com", allow))
        assertEquals("ads.example.com", ClashConfig.normalizeDnsHost("  Ads.Example.COM. "))

        // 预置关且无自定义拦截：不导出任何域名。
        assertEquals(
            emptyList<String>(),
            ClashConfig.effectiveDnsDomains(preset, false, allow, emptySet(), deleted)
        )
    }

    @Test
    fun dns_ads_provider_text_and_yaml() {
        assertEquals("", ClashConfig.providerText(emptyList()))
        assertEquals("+.a.example.com\n+.b.example.com\n", ClashConfig.providerText(listOf("a.example.com", "b.example.com")))

        val yaml = ClashConfig.dnsRuleProviderYaml(true)
        assertTrue(yaml.contains("${ClashConfig.DNS_ADS_PROVIDER}:\n    type: file"))
        assertTrue(yaml.contains("behavior: domain"))
        assertTrue(yaml.contains("format: text"))
        assertTrue(yaml.contains("path: ./ruleset/${ClashConfig.DNS_ADS_PROVIDER}.txt"))
        assertEquals("", ClashConfig.dnsRuleProviderYaml(false))
        assertEquals("- RULE-SET,${ClashConfig.DNS_ADS_PROVIDER},REJECT", ClashConfig.dnsAdsRuleLine())
    }

    @Test
    fun network_switch_desired_and_consent_rollback() {
        assertEquals(NetMode.VPN_FULL, NetSwitchLogic.desired(routeOn = true, dnsOn = true))
        // VPN 全隧道接管时 dnsOn=false 也仍是 VPN_FULL（广告规则照常生效）
        assertEquals(NetMode.VPN_FULL, NetSwitchLogic.desired(routeOn = true, dnsOn = false))
        assertEquals(NetMode.DNS_ONLY, NetSwitchLogic.desired(routeOn = false, dnsOn = true))
        assertEquals(NetMode.OFF, NetSwitchLogic.desired(routeOn = false, dnsOn = false))

        // 停止 VPN：DNS 还开着就转 DNS_ONLY，而不是退出服务
        assertEquals(NetMode.DNS_ONLY, NetSwitchLogic.afterVpnStopped(dnsOn = true))
        assertEquals(NetMode.OFF, NetSwitchLogic.afterVpnStopped(dnsOn = false))
        assertEquals(NetMode.VPN_FULL, NetSwitchLogic.afterDnsChanged(routeOn = true, dnsOn = false))

        // 授权被拒：回到切换前；没有切换前快照时回到最近成功状态；都没有则 OFF
        val before = NetSwitchLogic.Pref(dnsOn = true, routeOn = false)
        assertEquals(before, NetSwitchLogic.onDenied(before, null))
        val lastGood = NetSwitchLogic.Pref(dnsOn = true, routeOn = true)
        assertEquals(lastGood, NetSwitchLogic.onDenied(null, lastGood))
        assertEquals(NetSwitchLogic.Pref(false, false), NetSwitchLogic.onDenied(null, null))
        // 授权通过：保持目标 Prefs
        val target = NetSwitchLogic.Pref(dnsOn = true, routeOn = true)
        assertEquals(target, NetSwitchLogic.onGranted(target))
        // 回滚到某快照后再推 desired：仍按该快照决定模式
        assertEquals(NetMode.DNS_ONLY, NetSwitchLogic.desired(NetSwitchLogic.onDenied(before, null).routeOn, NetSwitchLogic.onDenied(before, null).dnsOn))
    }

    @Test
    fun guard_paused_is_off_and_resumes_original_target() {
        // 暂停态：无论 dnsOn / routeOn 是什么，desired 都是 OFF
        assertEquals(NetMode.OFF, NetSwitchLogic.desired(true, true, paused = true))
        assertEquals(NetMode.OFF, NetSwitchLogic.desired(true, false, paused = true))
        assertEquals(NetMode.OFF, NetSwitchLogic.desired(false, true, paused = true))
        // 恢复（paused=false）：按原 dnsOn / routeOn 回到原目标
        assertEquals(NetMode.VPN_FULL, NetSwitchLogic.afterPause(false, routeOn = true, dnsOn = true))
        assertEquals(NetMode.DNS_ONLY, NetSwitchLogic.afterPause(false, routeOn = false, dnsOn = true))
        assertEquals(NetMode.OFF, NetSwitchLogic.afterPause(false, routeOn = false, dnsOn = false))
        assertEquals(NetMode.OFF, NetSwitchLogic.afterPause(true, routeOn = true, dnsOn = true))
        // 暂停期间改开关仍是 OFF
        assertEquals(NetMode.OFF, NetSwitchLogic.afterVpnStopped(dnsOn = true, paused = true))
        assertEquals(NetMode.OFF, NetSwitchLogic.afterDnsChanged(true, true, paused = true))
    }

    @Test
    fun keepalive_needed_and_notification_text() {
        assertFalse(KeepAliveLogic.needed(false, false, false, paused = false))
        // 暂停态仍保活，便于从通知恢复
        assertTrue(KeepAliveLogic.needed(false, false, false, paused = true))
        assertTrue(KeepAliveLogic.needed(true, false, false, false))
        assertTrue(KeepAliveLogic.needed(false, true, false, false))
        assertTrue(KeepAliveLogic.needed(false, false, true, false))

        assertEquals(KeepAliveLogic.TEXT_VPN, KeepAliveLogic.notificationText(NetMode.VPN_FULL, true, false))
        assertEquals(KeepAliveLogic.TEXT_DNS, KeepAliveLogic.notificationText(NetMode.DNS_ONLY, true, false))
        assertEquals(KeepAliveLogic.TEXT_PAUSED, KeepAliveLogic.notificationText(NetMode.VPN_FULL, true, true))
        assertEquals(KeepAliveLogic.TEXT_GKD, KeepAliveLogic.notificationText(NetMode.OFF, true, false))
        assertEquals(KeepAliveLogic.TEXT_IDLE, KeepAliveLogic.notificationText(NetMode.OFF, false, false))
        assertEquals(KeepAliveLogic.TEXT_AWAIT_AUTH, KeepAliveLogic.notificationText(NetMode.OFF, true, false, true))
        assertEquals("VPN 全隧道 · 代理与广告过滤运行中", KeepAliveLogic.TEXT_VPN)
        assertEquals("DNS 去广告运行中", KeepAliveLogic.TEXT_DNS)
        assertEquals("防护已暂停 · 点此恢复", KeepAliveLogic.TEXT_PAUSED)
        assertEquals("GKD 跳过引擎待命中", KeepAliveLogic.TEXT_GKD)
        assertEquals("等待开启防护", KeepAliveLogic.TEXT_IDLE)
    }

    @Test
    fun awa_rule_parse_supports_adguard_hosts_and_exceptions() {
        val parsed = HostlistParse.parseList(
            listOf(
                "!Title: AWAvenue Ads Rule",
                "[Adblock Plus]",
                "# comment",
                "",
                "||ad.example.com^",
                "@@||good.example.com^",
                "plain.example.net",
                "0.0.0.0 hosts.example.org",
                "127.0.0.1 hosts2.example.org # inline",
                "::1 hosts3.example.org",
                "||mod.example.com^\$third-party",
                "||path.example.com/ads^",
                "*-ad.wtzw.com*",
                "/regexp/",
                "example.com##.ad",
                "||good.example.com^",
                "||sub.good.example.com^",
                "||ads.example.com^|"
            )
        )
        assertEquals(
            setOf(
                "ad.example.com", "plain.example.net", "hosts.example.org",
                "hosts2.example.org", "hosts3.example.org", "ads.example.com"
            ),
            parsed.blocked
        )
        assertEquals(setOf("good.example.com"), parsed.exceptions)

        assertEquals("ad.example.com", HostlistParse.host("||ad.example.com^"))
        assertNull(HostlistParse.host("@@||good.example.com^"))
        assertNull(HostlistParse.host("||mod.example.com^\$third-party"))
        assertNull(HostlistParse.host("*-ad.wtzw.com*"))
        assertNull(HostlistParse.host("example.com##.ad"))
        assertEquals("good.example.com", HostlistParse.parseException("@@||good.example.com^"))

        // 只有例外、没有拦截规则时不产出拦截项
        assertTrue(HostlistParse.parseList(listOf("@@||only-good.example.com^")).blocked.isEmpty())
    }

    @Test
    fun gkd_sources_merge_with_prefix_and_enabled_filter() {
        val srcA = """
            {"format":4,"rules":[
              {"id":"com.a:0","pkg":"com.a","app":"A","group":"开屏广告","match":"[text='跳过']","enabled":true},
              {"id":"com.b:0","pkg":"com.b","app":"B","group":"全局规则","match":"[text='跳']","enabled":false}
            ]}
        """.trimIndent()
        val srcB = """
            {"format":4,"rules":[
              {"id":"com.a:0","pkg":"com.a","app":"A","group":"开屏广告","match":"[text='关闭']","enabled":true}
            ]}
        """.trimIndent()
        val rowsA = GkdSourceLogic.readCompact(srcA, preset = true, prefix = "dear-ded")
        val rowsB = GkdSourceLogic.readCompact(srcB, preset = true, prefix = "ltt2077")
        assertEquals(listOf("dear-ded:com.a:0", "dear-ded:com.b:0"), rowsA.map { it.id })
        assertTrue(rowsA.all { it.preset })
        assertTrue(rowsA[0].enabled)
        assertFalse(rowsA[1].enabled)
        assertEquals("[text='关闭']", rowsB.single().match)

        val per = listOf("dear-ded" to rowsA, "ltt2077" to rowsB)
        // 默认关闭（启用集合为空）：不合并任何规则
        assertTrue(GkdSourceLogic.merge(per, emptySet()).isEmpty())
        assertEquals(rowsA, GkdSourceLogic.merge(per, setOf("dear-ded")))
        val both = GkdSourceLogic.merge(per, setOf("dear-ded", "ltt2077"))
        assertEquals(3, both.size)
        assertEquals(
            listOf("dear-ded:com.a:0", "dear-ded:com.b:0", "ltt2077:com.a:0"),
            both.map { it.id }
        )
        // 已带前缀的 id 不会重复加前缀
        assertEquals(
            "ltt2077:com.a:0",
            GkdSourceLogic.merge(listOf("ltt2077" to rowsB), setOf("ltt2077")).single().id
        )

        val meta = GkdSourceLogic.metadata(
            """{"sources":[{"id":"dear-ded","name":"清净","author":"Dear-Ded","repoUrl":"https://github.com/Dear-Ded/gkd-subscription","description":"d","ruleCount":8076,"updatedAt":"2026-12-22","license":"MIT/GPL-3.0","bundled":true}]}"""
        )
        assertEquals(1, meta.size)
        assertEquals("dear-ded", meta[0].id)
        assertEquals("Dear-Ded", meta[0].author)
        assertEquals(8076, meta[0].ruleCount)
        assertEquals("2026-12-22", meta[0].updatedAt)
        assertTrue(meta[0].bundled)
    }

    @Test
    fun tun_start_error_detects_netlink_ban() {
        val dir = kotlin.io.path.createTempDirectory("mihomo-work").toFile()
        try {
            assertNull(MihomoEngine.tunStartError(dir))
            java.io.File(dir, "mihomo.log").writeText(
                "Start TUN listening error: create NetworkUpdateMonitor: netlink socket in Android is banned by Google"
            )
            assertEquals("Android 禁了 netlink，auto-detect 不能开", MihomoEngine.tunStartError(dir))
            java.io.File(dir, "mihomo.log").writeText(
                "Start TUN listening error: build android rules: read packages list: open /data/system/packages.xml: permission denied"
            )
            assertEquals("读不到 packages.xml，TUN 没挂上", MihomoEngine.tunStartError(dir))
            java.io.File(dir, "mihomo.log").writeText(
                "External controller listen error: listen tcp 127.0.0.1:19090: bind: address already in use"
            )
            assertEquals("内核端口被占，多开了实例", MihomoEngine.tunStartError(dir))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun mihomo_cmd_detects_forked_binary() {
        assertTrue(MihomoEngine.isMihomoCmd("/data/app/app.wuad/lib/arm64/libmihomo.so\u0000-d\u0000/data/data/app.wuad/files/mihomo"))
        assertFalse(MihomoEngine.isMihomoCmd("app.wuad"))
        assertFalse(MihomoEngine.isMihomoCmd(""))
    }

    @Test
    fun route_factory_puts_geosite_before_geoip() {
        val ids = RouteStore.factory().map { it.id }
        assertEquals(
            listOf("ls-reject", "ls-proxy", "ls-direct", "site-gfw", "site-cn", "geo-private", "geo-cn", "match"),
            ids
        )
        assertTrue(ids.indexOf("site-gfw") < ids.indexOf("geo-cn"))
        assertFalse(RouteStore.factory().first { it.id == "ls-reject" }.enabled)
        val scrambled = listOf(
            RouteStore.factory().first { it.id == "geo-cn" },
            RouteStore.factory().first { it.id == "match" },
            RouteStore.factory().first { it.id == "site-gfw" },
            RouteRule("r-custom", "DOMAIN", "example.com", "PROXY", "", true, false)
        )
        assertEquals(
            listOf("site-gfw", "geo-cn", "r-custom", "match"),
            RouteStore.ordered(scrambled).map { it.id }
        )
        val fac = RouteStore.factory().associateBy { it.id }
        assertEquals(GeoStore.URL_GEOSITE, fac.getValue("site-gfw").url)
        assertEquals(GeoStore.URL_GEOSITE, fac.getValue("site-cn").url)
        assertEquals(GeoStore.URL_GEOIP_DAT, fac.getValue("geo-private").url)
        assertEquals(GeoStore.URL_GEOIP_DAT, fac.getValue("geo-cn").url)
        assertEquals(
            "https://github.com/MetaCubeX/meta-rules-dat/releases/download/latest/geosite.dat",
            GeoStore.URL_GEOSITE
        )
        assertEquals(
            "https://github.com/MetaCubeX/meta-rules-dat/releases/download/latest/geoip.dat",
            GeoStore.URL_GEOIP_DAT
        )
        assertEquals("geosite", GeoStore.packForUrl(GeoStore.URL_GEOSITE)?.key)
        assertEquals("geoip_dat", GeoStore.packForUrl(GeoStore.URL_GEOIP_DAT)?.key)
    }

    @Test
    fun loyalsoldier_keeps_plus_dot_suffix() {
        assertEquals("+.google.com", RouteUpdater.plusDot("google.com"))
        assertEquals("+.youtube.com", RouteUpdater.plusDot("+.youtube.com"))
        assertEquals("+.facebook.com", RouteUpdater.plusDot(".facebook.com"))
        assertEquals("+.github.com", RouteUpdater.plusDot("GITHUB.COM"))
        assertEquals("1.2.3.4", RouteUpdater.plusDot("1.2.3.4"))
        val hosts = RouteUpdater.parsePayload(
            """
            payload:
              - +.google.com
              - '+.youtube.com'
              - baidu.com
              - www.github.com
            """.trimIndent()
        )
        assertTrue(hosts.contains("+.google.com"))
        assertTrue(hosts.contains("+.youtube.com"))
        assertTrue(hosts.contains("+.baidu.com"))
        assertTrue(hosts.contains("+.www.github.com"))
        assertFalse(hosts.contains("google.com"))
        assertFalse(hosts.contains("baidu.com"))
        assertEquals("FAKE-IP", DnsProbe.classify("198.18.0.23"))
        assertEquals("真IP", DnsProbe.classify("1.2.3.4"))
        assertEquals("无记录", DnsProbe.classify("失败:1054 没应答"))
        assertTrue(DnsProbe.samples.any { it.host == "chatgpt.com" && it.wantFake })
        assertTrue(DnsProbe.samples.any { it.host == "www.baidu.com" && !it.wantFake })
    }

    @Test
    fun mihomo_shell_proxies_are_not_nodes() {
        assertTrue(MihomoApi.isShell("COMPATIBLE", "Compatible"))
        assertTrue(MihomoApi.isShell("REJECT", "Reject"))
        assertTrue(MihomoApi.isShell("PROXY", "Selector"))
        assertTrue(MihomoApi.isShell("AUTO", "URLTest"))
        assertFalse(MihomoApi.isShell("香港01", "ss"))
        assertFalse(MihomoApi.isShell("[主力] 东京", "vmess"))
    }

    @Test
    fun clash_multi_sub_has_auto_group() {
        val empty = ClashBits.proxyYaml(emptyList())
        assertTrue(empty.contains("PROXY"))
        assertFalse(empty.contains("AUTO"))
        assertFalse(empty.contains("proxy-providers"))

        val yaml = ClashBits.proxyYaml(
            listOf(
                Triple("s-a", "主力", "https://a.example/clash"),
                Triple("s-b", "备用", "https://b.example/clash")
            )
        )
        assertTrue(yaml.contains("name: AUTO"))
        assertTrue(yaml.contains("type: url-test"))
        assertTrue(yaml.contains("- s-a"))
        assertTrue(yaml.contains("- s-b"))
        assertTrue(yaml.contains("[主力]"))
        assertTrue(yaml.contains("type: file"))
        assertTrue(yaml.contains("./providers/s-a.yaml"))
        assertTrue(yaml.contains("- AUTO"))
        assertFalse(yaml.contains("type: http"))
        assertFalse(yaml.contains("https://a.example/clash"))
    }

    @Test
    fun sub_fetch_extracts_clash_profile_and_share_links() {
        val profile = """
            mixed-port: 7890
            proxies:
              - {name: 香港01, type: ss, server: 1.2.3.4, port: 443}
              - name: 东京02
                type: vmess
            proxy-groups:
              - name: PROXY
                type: select
                proxies: [香港01, 东京02]
            rules:
              - MATCH,PROXY
        """.trimIndent()
        val extracted = SubFetch.extractProxies(profile)!!
        assertTrue(extracted.startsWith("proxies:"))
        assertFalse(extracted.contains("proxy-groups"))
        assertEquals(2, SubFetch.countNodes(extracted))

        val b64 = java.util.Base64.getEncoder().encodeToString(
            "vmess://abcd0123456789\nss://efgh0123456789\n".toByteArray()
        )
        val norm = SubFetch.normalize(b64.toByteArray())
        assertTrue(SubFetch.looksShareLinks(norm))
        assertEquals(2, SubFetch.countNodes(norm))
        assertEquals(0, SubFetch.countNodes("DIRECT\nREJECT\nCOMPATIBLE\n"))

        val parsed = SubFetch.parseNodes(extracted, "主力")
        assertEquals(2, parsed.size)
        assertEquals("[主力] 香港01", parsed[0].name)
        assertEquals("ss", parsed[0].type)
        assertEquals("[主力] 东京02", parsed[1].name)
        assertEquals("vmess", parsed[1].type)
        assertTrue(SubFetch.parseNodes("proxies:\n  - name: DIRECT\n    type: Direct\n").isEmpty())
    }

    @Test
    fun gkd_parser_keeps_selector_and_delay() {
        val raw = """
            {"apps":[{"id":"com.demo","name":"演示","groups":[{
              "key":0,"name":"开屏广告","rules":[{
                "matches":"[id='ad'] + [text='跳过']",
                "actionDelay":300,
                "activityIds":"com.demo.Splash"
              }]
            }]}]}
        """.trimIndent()
        val compact = GkdParser.toCompact(raw)
        assertTrue(compact.contains("[id='ad'] + [text='跳过']") || compact.contains("[id=\\\"ad\\\"]"))
        assertTrue(compact.contains("\"delay\":300"))
        assertTrue(compact.contains("开屏广告"))
        assertTrue(compact.contains("com.demo.Splash"))
    }

    @Test
    fun gkd_parser_keeps_any_matches() {
        val raw = """
            {"apps":[{"id":"com.weico.international","name":"微博轻享版","groups":[{
              "key":-1,"name":"开屏广告","rules":[{
                "anyMatches":[
                  "@[clickable=true] + ViewGroup > [text='跳过']",
                  "@[clickable=true] - [text*='跳过'][text.length<10]"
                ]
              }]
            }]}]}
        """.trimIndent()
        val compact = GkdParser.toCompact(raw)
        assertTrue(compact.contains("ViewGroup") || compact.contains("clickable=true"))
        assertTrue(compact.contains("weico.international"))
        assertFalse(compact.contains("vid*=\\\"close\\\""))
    }

    @Test
    fun gkd_parser_imports_rule_fields_as_is() {
        val raw = """
            {"version":1,"apps":[{"id":"com.autonavi.minimap","name":"高德地图","groups":[{
              "key":-1,"name":"开屏广告","matchTime":10000,"actionMaximum":1,"resetMatch":"app",
              "rules":[{"matches":"[text*='跳过'][text.length<10][width<500 && height<300][visibleToUser=true]"}]
            }]}],"globalGroups":[{
              "key":0,"name":"开屏广告-全局","matchTime":10000,"actionMaximum":2,"resetMatch":"app",
              "disableIfAppGroupMatch":"开屏广告",
              "rules":[{"anyMatches":["[text*='跳过'][text.length<10][visibleToUser=true]"],
                "excludeMatches":"[text*='搜索'][visibleToUser=true]"}]
            }]}
        """.trimIndent()
        val compact = GkdParser.toCompact(raw)
        val root = org.json.JSONObject(compact)
        assertEquals(4, root.getInt("format"))
        val rules = root.getJSONArray("rules")
        val gd = rules.getJSONObject(0)
        assertEquals("com.autonavi.minimap", gd.getString("pkg"))
        assertTrue(gd.getString("match").contains("跳过"))
        assertTrue(gd.getString("match").contains("text.length"))
        assertEquals(10000, gd.getInt("matchTime"))
        assertEquals(1, gd.getInt("actionMaximum"))
        assertEquals("app", gd.getString("resetMatch"))
        assertEquals("", gd.optString("excludeMatch"))
        val global = rules.getJSONObject(1)
        assertEquals("*", global.getString("pkg"))
        assertEquals("开屏广告", global.getString("disableIfGroup"))
        assertTrue(global.getString("excludeMatch").contains("搜索"))
        assertFalse(global.getBoolean("matchLauncher"))
        assertFalse(global.getBoolean("matchSystemApp"))
    }

    @Test
    fun gkd_groups_by_app() {
        val items = listOf(
            GkdItem("a:0", "com.weico.international", "微博轻享版", "开屏广告", "跳过", true, true),
            GkdItem("a:1", "com.weico.international", "微博轻享版", "分段广告-信息流", "x", true, false),
            GkdItem("b:0", "com.sina.weibo", "微博", "开屏广告", "跳过", true, true),
            GkdItem("*:0", "*", "全局", "开屏广告-全局", "跳过", true, true)
        )
        val apps = GkdGroups.of(items)
        assertEquals(3, apps.size)
        assertEquals("*", apps.first().pkg)
        val lite = apps.find { it.pkg == "com.weico.international" }!!
        assertEquals("微博轻享版", lite.name)
        assertEquals(2, lite.total)
        assertEquals(1, lite.onCount)
        assertTrue(lite.splashOn)
        assertEquals("开屏广告", lite.items.first().group)

        val q = GkdGroups.of(items, "轻享")
        assertEquals(1, q.size)
        assertEquals("com.weico.international", q.first().pkg)

        val inner = GkdGroups.ofPkg(items, "com.weico.international", "开屏")
        assertEquals(1, inner.size)
    }

    @Test
    fun splash_hunt_and_vid_star() {
        assertTrue(SplashHunt.textHit("跳过广告"))
        assertTrue(SplashHunt.textHit("跳过 3"))
        assertFalse(SplashHunt.textHit("登录"))
        assertTrue(SplashHunt.vidHit("com.taobao.taobao:id/splash_close"))
        assertTrue(SplashHunt.vidHit("com.jd.lib.splash:id/tv_skip"))
        assertFalse(SplashHunt.vidHit("com.taobao.taobao:id/tab_cart"))
        assertTrue(SplashHunt.looksSplashAct("com.taobao.tao.welcome.Welcome"))
        assertTrue(SplashHunt.looksSplashAct("com.bytedance.sdk.openadsdk.stub.activity.Stub_Standard_Activity"))
        assertFalse(SplashHunt.looksSplashAct("com.jingdong.app.mall.MainFrameActivity"))
        assertTrue(SplashHunt.looksMainAct("com.jingdong.app.mall.MainFrameActivity"))
        assertTrue(SplashHunt.looksMainAct("com.xxx.MainActivity"))
        assertFalse(SplashHunt.looksSplashAct("com.xxx.MainActivity"))

        val vid = SelectorParse.parse("@[vid*=\"close\"] > [text*=\"跳过\"][text.length<10]")
        assertEquals(2, vid.size)
        assertTrue(vid[0].seg.click)
        assertTrue(vid[0].seg.attrs.any { it == "vid*" to "close" })
        assertEquals(SelComb.CHILD, vid[1].comb)
        assertEquals(
            "[text*=\"跳过\"][text.length<10][width<500 && height<300][visibleToUser=true]",
            GkdParser.splashBundle("跳过")
        )
    }

    @Test
    fun json5_lite_quotes_keys() {
        val json = Json5Lite.toJson("{id:1,name:'开屏',enable:true}")
        val o = org.json.JSONObject(json)
        assertEquals(1, o.getInt("id"))
        assertEquals("开屏", o.getString("name"))
        assertTrue(o.getBoolean("enable"))
    }

    @Test
    fun unsupported_selector_is_dropped() {
        assertTrue(SelectorParse.isSupported("[text*=\"跳过\"][text.length<10][width<500 && height<300][visibleToUser=true]"))
        assertTrue(SelectorParse.isSupported("TextView[text^=\"跳过\"][text.length<=10][!(vid=\"title\")]"))
        assertTrue(SelectorParse.isSupported("[childCount=0][(text.length<10 && (text*=\"跳过\"))]"))
        assertTrue(SelectorParse.isSupported("@View[clickable=true] +(1,2) TextView"))
        assertTrue(SelectorParse.isSupported("ImageView <<n [vid=\"x\"]"))
        assertFalse(SelectorParse.isSupported("A ->1 B > C"))
        assertFalse(SelectorParse.isSupported("[width=getPrev(1).width]"))
        val notVid = SelectorParse.parse("TextView[!(vid=\"title\")]")
        assertEquals("vid!", notVid[0].seg.attrs.first().first)
        assertEquals("title", notVid[0].seg.attrs.first().second)
        val nth = SelectorParse.path("@View +(1,2) TextView")
        assertEquals(2, nth.segs.size)
        assertEquals(RelOp.PLUS, nth.rels[0].op)
        assertTrue(nth.rels[0].nth.hit(1) && nth.rels[0].nth.hit(2))
    }

    @Test
    fun gkd_global_defaults_skip_launcher_and_system() {
        val raw = """
            {"globalGroups":[{"key":0,"name":"开屏广告-全局","disableIfAppGroupMatch":"开屏广告","apps":[{"id":"com.tencent.mm","enable":false},{"id":"com.android.chrome","enable":true}],"rules":[{"matches":"[text*='跳过']"}]}]}
        """.trimIndent()
        val compact = GkdParser.toCompact(raw)
        val g = org.json.JSONObject(compact).getJSONArray("rules").getJSONObject(0)
        assertEquals("*", g.getString("pkg"))
        assertTrue(g.getBoolean("matchAnyApp"))
        assertFalse(g.getBoolean("matchLauncher"))
        assertFalse(g.getBoolean("matchSystemApp"))
        assertTrue(g.getString("denyApps").contains("com.tencent.mm"))
        assertTrue(g.getString("allowApps").contains("com.android.chrome"))
        val item = GkdItem("*:0", "*", "全局", "开屏广告-全局", "[text*='跳过']", true, true)
        assertTrue(GkdScope.allow(item, "com.autonavi.minimap", launcher = false, system = false))
        assertFalse(GkdScope.allow(item, "com.android.launcher", launcher = true, system = true))
        assertFalse(GkdScope.allow(item, "com.oplus.systemui", launcher = false, system = true))
        val appRule = GkdItem("a:0", "com.autonavi.minimap", "高德", "开屏广告", "[text*='跳过']", true, true)
        assertTrue(GkdScope.allow(appRule, "com.autonavi.minimap", launcher = false, system = false))
        assertFalse(GkdScope.allow(appRule, "com.android.launcher", launcher = true, system = true))
        val denied = GkdItem(
            "*:0", "*", "全局", "开屏广告-全局", "[text*='跳过']", true, true,
            denyApps = "com.tencent.mm,com.eg.android.AlipayGphone"
        )
        assertFalse(GkdScope.allow(denied, "com.tencent.mm", launcher = false, system = false))
        assertTrue(GkdScope.allow(denied, "com.tencent.mobileqq", launcher = false, system = false))
        assertFalse(GkdScope.allow(denied, "com.android.systemui", launcher = false, system = true))
    }

    @Test
    fun selector_or_inside_brackets_stays_one() {
        val parts = SelectorParse.splitOr("[text*=\"跳过\" || text*=\"Skip\"][visibleToUser=true]")
        assertEquals(1, parts.size)
        val seg = SelectorParse.parse(parts[0])
        assertEquals(1, seg.size)
        assertTrue(seg[0].seg.clauses.size >= 1)
    }

    @Test
    fun gkd_parser_splits_group_rules() {
        val raw = """
            {"apps":[{"id":"com.demo","name":"Demo","groups":[{
              "key":2,"name":"分段广告","rules":[
                {"key":0,"matches":"[text='广告']"},
                {"key":1,"preKeys":[0],"matches":"[text='关闭']"}
              ]
            }]}]}
        """.trimIndent()
        val compact = GkdParser.toCompact(raw)
        val rules = org.json.JSONObject(compact).getJSONArray("rules")
        assertEquals(2, rules.length())
        assertEquals("com.demo:2:0", rules.getJSONObject(0).getString("id"))
        assertEquals("com.demo:2:1", rules.getJSONObject(1).getString("id"))
        assertEquals("0", rules.getJSONObject(1).getString("preKeys"))
        assertEquals(1, rules.getJSONObject(1).getInt("ruleKey"))
    }

    @Test
    fun gkd_mirrors_keep_lin_arm() {
        assertTrue(Prefs.GKD_DEFAULT_URL.contains("Lin-arm"))
        assertTrue(Prefs.GKD_MIRRORS.any { it.contains("ghfast") || it.contains("gitmirror") })
        assertTrue(Prefs.GKD_LEGACY_URL.contains("jsdelivr"))
    }

    @Test
    fun gkd_cats_official_prefix() {
        assertEquals(11, GkdCats.all.size)
        assertTrue(GkdCats.all[0].defaultOn)
        assertTrue(GkdCats.all.drop(1).all { !it.defaultOn })
        assertEquals("开屏广告", GkdCats.of("开屏广告-全局").name)
        assertEquals("全屏广告", GkdCats.of("全屏广告-弹窗广告").name)
        assertEquals("局部广告", GkdCats.of("局部广告").name)
        assertEquals("分段广告", GkdCats.of("分段广告-信息流").name)
        assertEquals("权限提示", GkdCats.of("权限提示-通知权限").name)
        assertEquals("功能类", GkdCats.of("功能类-签到").name)
        assertEquals("其他", GkdCats.of("自定义").name)
        assertEquals("其他", GkdCats.of("").name)
    }

    @Test
    fun subscription_userinfo_parse_and_subitem_json() {
        val a = SubFetch.SubUserInfo.parse("upload=123; download=456; total=789; expire=1700000000")
        assertEquals(579L, a.usedBytes)
        assertEquals(789L, a.totalBytes)
        assertEquals(1700000000L, a.expireAt)

        // 键大小写不敏感、容错空格、缺项为 0
        val b = SubFetch.SubUserInfo.parse("  UPLOAD = 10 ;Download=20;total=100 ")
        assertEquals(30L, b.usedBytes)
        assertEquals(100L, b.totalBytes)
        assertEquals(0L, b.expireAt)
        val c = SubFetch.SubUserInfo.parse("upload=5")
        assertEquals(5L, c.usedBytes)
        assertEquals(0L, c.totalBytes)
        assertEquals(0L, c.expireAt)
        assertEquals(SubFetch.SubInfo(), SubFetch.SubUserInfo.parse(null))
        assertEquals(SubFetch.SubInfo(), SubFetch.SubUserInfo.parse(""))
        // 脏值不崩溃：非法数字按 0，负数归零
        val e = SubFetch.SubUserInfo.parse("upload=abc; download=-5; total=1e9; expire=1700000000; garbage")
        assertEquals(SubFetch.SubInfo(0L, 0L, 1700000000L), e)

        // SubItem 元数据 JSON 往返
        val item = SubItem(
            "s-1", "主力", "https://a.example/sub",
            updatedAt = 1700000000123L, expireAt = 1700000000L,
            usedBytes = 5368709120L, totalBytes = 137438953472L
        )
        assertEquals(item, SubItemJson.fromJson(SubItemJson.toJson(item)))

        // 旧数据没有元数据字段：补默认 0
        val old = SubItemJson.fromJson(
            org.json.JSONObject("""{"id":"sub","name":"旧","url":"https://old.example/x"}"""), 3
        )
        assertEquals(SubItem("sub", "旧", "https://old.example/x"), old)
        assertEquals(0L, old.updatedAt)
        assertEquals(0L, old.expireAt)
        assertEquals(0L, old.usedBytes)
        assertEquals(0L, old.totalBytes)

        val listRaw = SubItemJson.listToJson(listOf(item, old))
        assertEquals(listOf(item, old), SubItemJson.listFromJson(listRaw))
        assertTrue(SubItemJson.listFromJson("").isEmpty())
        assertTrue(SubItemJson.listFromJson("not json").isEmpty())
    }

    @Test
    fun proxy_groups_parse_and_synth() {
        val root = org.json.JSONObject(
            """
            {"proxies":{
              "GLOBAL":{"type":"Selector","now":"日本 01","all":["日本 01","香港 02","DIRECT","GLOBAL"]},
              "PROXY":{"type":"Selector","now":"日本 01","all":["日本 01","香港 02","自动选择","DIRECT","REJECT","AUTO"]},
              "AUTO":{"type":"URLTest","now":"","all":["日本 01","香港 02"]},
              "日本 01":{"type":"Vless","history":[{"delay":0},{"delay":82}]},
              "香港 02":{"type":"Trojan","history":[{"delay":120},{"delay":0}]},
              "自动选择":{"type":"URLTest","all":[]}
            }}
            """.trimIndent()
        )
        val groups = MihomoApi.parseProxyGroups(root, "香港 02")
        assertEquals(listOf("GLOBAL", "PROXY", "AUTO"), groups.map { it.key })
        assertEquals(listOf("GLOBAL", "节点选择", "自动选择"), groups.map { it.name })
        val global = groups[0]
        assertEquals("日本 01", global.now)
        assertEquals(listOf("日本 01", "香港 02"), global.nodes.map { it.name })
        assertEquals(listOf(82, 120), global.nodes.map { it.delay })
        assertEquals("Vless", global.nodes[0].type)
        assertTrue(global.nodes[0].now)
        assertFalse(global.nodes[1].now)
        // DIRECT / REJECT / AUTO / 分组壳都被过滤
        assertEquals(listOf("日本 01", "香港 02"), groups[1].nodes.map { it.name })
        // AUTO 的 now 为空时回退 Prefs.node
        assertEquals("香港 02", groups[2].now)
        assertTrue(groups[2].nodes.first { it.name == "香港 02" }.now)
        assertEquals("URLTest", groups[2].type)

        // 只返回存在的分组
        val only = MihomoApi.parseProxyGroups(
            org.json.JSONObject("""{"proxies":{"PROXY":{"type":"Selector","now":"n1","all":["n1"]},"n1":{"type":"Vmess","history":[]}}}"""),
            ""
        )
        assertEquals(listOf("PROXY"), only.map { it.key })
        assertEquals(0, only[0].nodes[0].delay)

        // 内核未存活：用本地目录合成 GLOBAL / 节点选择 / 自动选择
        val cat = listOf(
            ProxyNode("AUTO", "URLTest", true),
            ProxyNode("DIRECT", "Direct", false),
            ProxyNode("日本 01", "Vless", false),
            ProxyNode("香港 02", "Trojan", false)
        )
        val sg = MihomoApi.synthGroups(cat, "香港 02")
        assertEquals(listOf("GLOBAL", "PROXY", "AUTO"), sg.map { it.key })
        assertEquals(listOf("日本 01", "香港 02"), sg[1].nodes.map { it.name })
        assertEquals("香港 02", sg[1].now)
        assertTrue(sg[1].nodes[1].now)
        assertFalse(sg[1].nodes[0].now)
        assertEquals(listOf("日本 01", "香港 02"), sg[2].nodes.map { it.name })

        // 测速候选顺序：GLOBAL → PROXY；AUTO 先 AUTO 失败回退 PROXY
        assertEquals(listOf("PROXY"), MihomoApi.delayGroupOrder("GLOBAL"))
        assertEquals(listOf("PROXY"), MihomoApi.delayGroupOrder("PROXY"))
        assertEquals(listOf("AUTO", "PROXY"), MihomoApi.delayGroupOrder("AUTO"))
        assertEquals(listOf("Custom", "PROXY"), MihomoApi.delayGroupOrder("Custom"))
    }

    @Test
    fun proxy_node_selection_self_heal_logic() {
        val real = listOf("香港 02", "日本 01", "[PC Test] PC-Proxy")
        // 空白 / DIRECT / REJECT / 分组壳 / 失效名 → 自动选第一个真实节点
        assertEquals("香港 02", MihomoApi.chooseNode("", real))
        assertEquals("香港 02", MihomoApi.chooseNode("   ", real))
        assertEquals("香港 02", MihomoApi.chooseNode("DIRECT", real))
        assertEquals("香港 02", MihomoApi.chooseNode("REJECT", real))
        assertEquals("香港 02", MihomoApi.chooseNode("GLOBAL", real))
        assertEquals("香港 02", MihomoApi.chooseNode("DNS", real))
        assertEquals("香港 02", MihomoApi.chooseNode("已删除的节点", real))
        // 已选有效真实节点 → 保留（含去空格）
        assertEquals("[PC Test] PC-Proxy", MihomoApi.chooseNode("[PC Test] PC-Proxy", real))
        assertEquals("日本 01", MihomoApi.chooseNode(" 日本 01 ", real))
        // AUTO / PROXY 是有效分组选择 → 不被首个真实节点覆盖
        assertEquals("AUTO", MihomoApi.chooseNode("AUTO", real))
        assertEquals("PROXY", MihomoApi.chooseNode("PROXY", real))
        // 没有任何真实节点 → 保持现状
        assertNull(MihomoApi.chooseNode("DIRECT", emptyList()))
        assertNull(MihomoApi.chooseNode("AUTO", emptyList()))
        assertNull(MihomoApi.chooseNode("", listOf("DIRECT", "AUTO", "REJECT")))
        // 候选里混入分组壳也会先过滤
        assertEquals("香港 02", MihomoApi.chooseNode("DIRECT", listOf("DIRECT", "AUTO", "REJECT", "香港 02")))

        // /proxies 回退候选：从 PROXY / AUTO.all 过滤真实节点
        val root = org.json.JSONObject(
            """
            {"proxies":{
              "PROXY":{"type":"Selector","now":"DIRECT","all":["AUTO","DIRECT","香港 02","jc-group"]},
              "AUTO":{"type":"URLTest","all":["日本 01","香港 02","REJECT"]},
              "香港 02":{"type":"Vless","history":[]},
              "日本 01":{"type":"Trojan","history":[]},
              "jc-group":{"type":"Selector","all":[]}
            }}
            """.trimIndent()
        )
        assertEquals(listOf("香港 02", "日本 01"), MihomoApi.realNodesFromProxies(root))
        assertEquals(emptyList<String>(), MihomoApi.realNodesFromProxies(org.json.JSONObject("{}")))
    }

    @Test
    fun global_group_syncs_to_proxy_member() {
        // 真机配置：GLOBAL 成员为 DIRECT/REJECT/AUTO/PROXY，不含真实节点名 → 回退指向 PROXY
        val members = listOf("DIRECT", "REJECT", "AUTO", "PROXY")
        // 顺序为先 PROXY，PROXY 选择失败才兜底 AUTO
        assertEquals(listOf("PROXY", "AUTO"), MihomoApi.globalSyncOrder("[PC Test] PC-Proxy", members))
        assertEquals(listOf("PROXY", "AUTO"), MihomoApi.globalSyncOrder("香港 02", members))
        // 兼容平铺节点配置：name 是 GLOBAL 成员时先试 name，失败仍回退 PROXY
        assertEquals(listOf("香港 02", "PROXY"), MihomoApi.globalSyncOrder("香港 02", listOf("DIRECT", "香港 02", "PROXY")))
        assertEquals(listOf("PROXY", "AUTO"), MihomoApi.globalSyncOrder("x", listOf("AUTO", "PROXY")))
        assertEquals(listOf("AUTO"), MihomoApi.globalSyncOrder("", listOf("DIRECT", "AUTO")))
        assertEquals(emptyList<String>(), MihomoApi.globalSyncOrder("香港 02", listOf("DIRECT", "REJECT")))

        // 全局模式：GLOBAL 未指向 PROXY 且成员含 PROXY 时要求同步到 PROXY
        assertEquals("PROXY", MihomoApi.globalModeTarget("DIRECT", members))
        assertEquals("PROXY", MihomoApi.globalModeTarget("AUTO", members))
        assertNull(MihomoApi.globalModeTarget("PROXY", members))
        assertNull(MihomoApi.globalModeTarget("DIRECT", listOf("DIRECT", "REJECT")))
    }
}
