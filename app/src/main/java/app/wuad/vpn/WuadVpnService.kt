package app.wuad.vpn

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import app.wuad.R
import app.wuad.core.ClashConfig
import app.wuad.core.EventStore
import app.wuad.core.MihomoApi
import app.wuad.core.MihomoEngine
import app.wuad.core.NetMode
import app.wuad.core.NetworkSwitch
import app.wuad.core.Prefs
import app.wuad.dns.WuadDnsServer
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

class WuadVpnService : VpnService() {
    private var tun: ParcelFileDescriptor? = null
    private var loop: DnsTunLoop? = null
    private var netCb: ConnectivityManager.NetworkCallback? = null
    private val bootGen = AtomicInteger(0)

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopTunnel()
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_RELOAD -> {
                startTunnel()
                return START_STICKY
            }
        }
        // 通知与前台保活由 KeepAliveService(id 41) 独占，本服务不再 startForeground。
        startTunnel()
        return START_STICKY
    }

    override fun onDestroy() {
        stopTunnel()
        KeepAliveService.sync(this)
        super.onDestroy()
    }

    override fun onRevoke() {
        stopTunnel()
        // 系统撤销 VPN：清掉"想开 VPN"的标记，避免下次 onResume 按 routeOn=true 反复请求授权；
        // dnsOn 保持用户选择（DNS-only 重开仍需一次系统授权，由 NetworkSwitch 正常发起）。
        Prefs.vpnWanted = false
        Prefs.routeOn = false
        NetworkSwitch.onSystemRevoke()
        KeepAliveService.sync(this)
        stopSelf()
    }

    private fun startTunnel() {
        stopTunnel()
        val target = NetworkSwitch.desired()
        if (target == NetMode.OFF) {
            current.set(NetMode.OFF)
            KeepAliveService.sync(this)
            stopSelf()
            return
        }
        val full = target == NetMode.VPN_FULL
        val builder = Builder()
            .setSession(getString(R.string.app_name))
            .setMtu(1500)
            .addAddress(ClashConfig.TUN_ADDR, ClashConfig.TUN_PREFIX)
            .setBlocking(!full)
        if (ClashConfig.TUN_IPV6) {
            try {
                builder.addAddress(ClashConfig.TUN_ADDR6, ClashConfig.TUN_PREFIX6)
            } catch (_: Exception) {
            }
        }
        ClashConfig.vpnDnsServers.forEach { ip ->
            if (!ClashConfig.TUN_IPV6 && ClashConfig.isIpv6(ip)) return@forEach
            try {
                builder.addDnsServer(ip)
            } catch (_: Exception) {
            }
        }
        if (full) {
            builder.addRoute("0.0.0.0", 0)
            if (ClashConfig.TUN_IPV6) {
                try {
                    builder.addRoute("::", 0)
                } catch (_: Exception) {
                }
            }
        }
        ClashConfig.vpnDnsServers.forEach { ip ->
            if (!ClashConfig.TUN_IPV6 && ClashConfig.isIpv6(ip)) return@forEach
            try {
                builder.addRoute(ip, ClashConfig.dnsRoutePrefix(ip))
            } catch (_: Exception) {
            }
        }
        try {
            builder.addDisallowedApplication(packageName)
        } catch (_: Exception) {
        }
        Prefs.excluded().forEach { pkg ->
            if (pkg != packageName) {
                try {
                    builder.addDisallowedApplication(pkg)
                } catch (_: Exception) {
                }
            }
        }
        if (Build.VERSION.SDK_INT >= 29) {
            builder.setMetered(false)
        }
        applyUnderlying(builder)
        val fd = builder.establish()
        if (fd == null) {
            EventStore.add("sys", "VPN 建立失败", "系统没给出隧道")
            stopSelf()
            return
        }
        tun = fd
        running.set(true)
        current.set(target)
        KeepAliveService.sync(this)
        watchUnderlying()
        if (target == NetMode.DNS_ONLY) {
            try {
                WuadDnsServer.start()
                EventStore.add("sys", "DNS 服务器 :${WuadDnsServer.PORT}", "广告域 0.0.0.0，其余转上游")
            } catch (e: Exception) {
                EventStore.add("sys", "DNS 服务器没起来", e.message ?: "")
            }
        }
        if (full) {
            val gen = bootGen.get()
            val rawFd = fd.fd
            thread(name = "mihomo-boot", isDaemon = true) { bootEngine(rawFd, gen) }
            EventStore.add("sys", "VPN 全隧道已开启", "mihomo 接管 · 广告走 wuad-dns-ads 规则")
        } else {
            loop = DnsTunLoop(fd)
            loop?.start()
            EventStore.add("sys", "DNS 接管中", "UDP/TCP 53 + IPv6，流量走网卡")
        }
    }

    private fun bootEngine(rawFd: Int, gen: Int) {
        if (gen != bootGen.get()) return
        val ok = MihomoEngine.start(this, rawFd)
        if (gen != bootGen.get()) {
            MihomoEngine.stop()
            return
        }
        if (ok) {
            EventStore.add("sys", "mihomo 已启动 pid=${MihomoEngine.pid}", comboHint())
            return
        }
        // VPN_FULL 下绝不启动 WuadDnsServer，因此没有 DNS-only 回退；如实记录错误，模式仍由状态机决定。
        EventStore.add("sys", "mihomo 没起来", MihomoEngine.lastError)
    }

    private fun applyUnderlying(builder: Builder? = null) {
        if (Build.VERSION.SDK_INT < 22) return
        val cm = getSystemService(ConnectivityManager::class.java) ?: return
        val nets = cm.allNetworks.filter { n ->
            val c = cm.getNetworkCapabilities(n) ?: return@filter false
            !c.hasTransport(NetworkCapabilities.TRANSPORT_VPN) &&
                c.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                (c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                    c.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) ||
                    c.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))
        }.toTypedArray()
        val pick = nets.ifEmpty { null }
        try {
            builder?.setUnderlyingNetworks(pick)
            setUnderlyingNetworks(pick)
        } catch (_: Exception) {
        }
        val iface = pick?.firstOrNull()?.let { n ->
            try { cm.getLinkProperties(n)?.interfaceName } catch (_: Exception) { null }
        }.orEmpty()
        if (MihomoEngine.running && iface.isNotBlank()) {
            try { MihomoApi.setInterfaceName(iface) } catch (_: Exception) {}
        }
    }

    private fun watchUnderlying() {
        dropUnderlying()
        val cm = getSystemService(ConnectivityManager::class.java) ?: return
        val req = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            .build()
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) { applyUnderlying() }
            override fun onLost(network: Network) { applyUnderlying() }
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                applyUnderlying()
            }
        }
        netCb = cb
        try {
            cm.registerNetworkCallback(req, cb)
        } catch (_: Exception) {
            netCb = null
        }
        applyUnderlying()
    }

    private fun dropUnderlying() {
        val cb = netCb ?: return
        netCb = null
        try {
            getSystemService(ConnectivityManager::class.java)?.unregisterNetworkCallback(cb)
        } catch (_: Exception) {
        }
    }

    private fun stopTunnel() {
        bootGen.incrementAndGet()
        running.set(false)
        current.set(NetMode.OFF)
        dropUnderlying()
        WuadDnsServer.stop()
        MihomoEngine.stop()
        loop?.cancel()
        loop = null
        try {
            tun?.close()
        } catch (_: Exception) {
        }
        tun = null
    }

    private fun comboHint(): String {
        val bits = ArrayList<String>()
        if (Prefs.dnsOn) bits.add("DNS去广告")
        if (Prefs.routeOn) bits.add("分流")
        if (Prefs.skipOn) bits.add("GKD待命")
        return if (bits.isEmpty()) "隧道空转" else bits.joinToString(" + ")
    }

    companion object {
        const val ACTION_STOP = "app.wuad.STOP_VPN"
        const val ACTION_RELOAD = "app.wuad.RELOAD_VPN"
        val running = AtomicBoolean(false)
        private val current = AtomicReference(NetMode.OFF)

        /** 服务实际运行模式；未运行或隧道未建立时为 OFF。 */
        fun currentMode(): NetMode = if (running.get()) current.get() else NetMode.OFF

        fun start(ctx: Context) {
            val app = ctx.applicationContext
            try {
                // 同进程已有 KeepAliveService 前台保活，这里用普通 startService 即可（后台受限失败只记日志）。
                app.startService(Intent(app, WuadVpnService::class.java))
            } catch (e: Exception) {
                KeepAliveService.log(app, "VPN 服务启动失败", e)
            }
        }

        fun stop(ctx: Context) {
            val app = ctx.applicationContext
            try {
                app.startService(Intent(app, WuadVpnService::class.java).setAction(ACTION_STOP))
            } catch (e: Exception) {
                KeepAliveService.log(app, "VPN 服务停止失败", e)
            }
        }

        fun reload(ctx: Context) {
            if (!running.get()) return
            val app = ctx.applicationContext
            try {
                app.startService(Intent(app, WuadVpnService::class.java).setAction(ACTION_RELOAD))
            } catch (e: Exception) {
                KeepAliveService.log(app, "VPN 服务重载失败", e)
            }
        }

        fun restoreIfWanted(ctx: Context): Intent? {
            if (!Prefs.vpnWanted || running.get()) return null
            val prep = VpnService.prepare(ctx) ?: run {
                start(ctx)
                return null
            }
            return prep
        }
    }
}
