package app.wuad.ui

import android.Manifest
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.fragment.app.Fragment
import app.wuad.BuildConfig
import app.wuad.R
import app.wuad.core.EventStore
import app.wuad.core.MihomoApi
import app.wuad.core.MihomoEngine
import app.wuad.core.NetMode
import app.wuad.core.NetworkSwitch
import app.wuad.core.Prefs
import app.wuad.core.RouteStore
import app.wuad.core.RouteUpdater
import app.wuad.core.RuleStore
import app.wuad.core.RuleUpdater
import app.wuad.core.TrafficFmt
import app.wuad.databinding.FragHomeBinding
import app.wuad.skip.WuadSkipService
import com.google.android.material.R as MR

class HomeFragment : Fragment(), NetworkAware {
    private var _b: FragHomeBinding? = null
    private val bind get() = _b!!
    private var painting = false
    private var nodeBusy = false
    private var shownPower = false
    private var entered = false
    private val notifyPermit = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _b = FragHomeBinding.inflate(inflater, container, false)
        return bind.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        // 配置变更重建时，先屏蔽视图状态恢复触发的 checked 回调，避免误改网络开关。
        painting = true
        if (Build.VERSION.SDK_INT >= 33) notifyPermit.launch(Manifest.permission.POST_NOTIFICATIONS)
        playEntrance()
        // 主电源按钮：开启 = DNS 去广告接管；关闭 = DNS 与 VPN 全部关闭（按状态机收敛到 OFF）。
        bind.swPower.setOnClickListener {
            if (painting) return@setOnClickListener
            val ctx = requireContext()
            val currentlyOn = NetworkSwitch.state() != NetMode.OFF ||
                (Prefs.vpnWanted && NetworkSwitch.desired() != NetMode.OFF)
            if (currentlyOn) {
                var prep: Intent? = null
                prep = NetworkSwitch.setVpn(ctx, false) ?: prep
                prep = NetworkSwitch.setDns(ctx, false) ?: prep
                (activity as? MainActivity)?.applyNetwork(prep)
                toast("网络防护已关闭")
            } else {
                val prep = if (NetworkSwitch.desired() != NetMode.OFF) NetworkSwitch.sync(ctx)
                else NetworkSwitch.setDns(ctx, true)
                (activity as? MainActivity)?.applyNetwork(prep)
                toast("网络防护已开启")
            }
            refresh()
        }
        bind.swDns.setOnCheckedChangeListener { _, on ->
            if (painting) return@setOnCheckedChangeListener
            val prep = NetworkSwitch.setDns(requireContext(), on)
            (activity as? MainActivity)?.applyNetwork(prep)
            toast(if (on) "DNS 去广告开" else "DNS 去广告关")
            refresh()
        }
        bind.swVpn.setOnCheckedChangeListener { _, on ->
            if (painting) return@setOnCheckedChangeListener
            val prep = NetworkSwitch.setVpn(requireContext(), on)
            (activity as? MainActivity)?.applyNetwork(prep)
            toast(if (on) "VPN 全隧道开" else "VPN 全隧道关")
            refresh()
        }
        bind.guideWarn.setOnClickListener { startActivity(Intent(requireContext(), GuideActivity::class.java)) }
        bind.tileDns.setOnClickListener { (activity as? MainActivity)?.openNetwork("dns") }
        bind.tileRoute.setOnClickListener { (activity as? MainActivity)?.openNetwork("proxy") }
        bind.tileGkd.setOnClickListener { openLogs("click") }
        bind.modes.setOnCheckedChangeListener { _, id ->
            if (painting) return@setOnCheckedChangeListener
            Prefs.mode = when (id) {
                bind.modeGlobal.id -> "global"
                bind.modeDirect.id -> "direct"
                else -> "rule"
            }
            Thread {
                try { if (MihomoEngine.running) MihomoApi.setMode(Prefs.mode) } catch (_: Exception) {}
                activity?.runOnUiThread { refresh() }
            }.start()
        }
        bind.btnNetwork.setOnClickListener { (activity as? MainActivity)?.openNetwork("overview") }
        bind.routeRow.setOnClickListener { (activity as? MainActivity)?.openNetwork("proxy") }
        bind.btnNodes.setOnClickListener { startActivity(Intent(requireContext(), NodesActivity::class.java)) }
        bind.btnLogs.setOnClickListener { startActivity(Intent(requireContext(), LogsActivity::class.java)) }
        bind.btnGuide.setOnClickListener { startActivity(Intent(requireContext(), GuideActivity::class.java)) }
        if (Prefs.checkOnOpen) {
            Thread {
                try { RuleUpdater.updateAntiAd(requireContext()) } catch (_: Exception) {}
                try { RuleUpdater.updateGkd(requireContext()) } catch (_: Exception) {}
                try { RouteStore.init(requireContext()); RouteUpdater.updateEnabled(requireContext()) } catch (_: Exception) {}
                activity?.runOnUiThread { refresh() }
            }.start()
        }
    }

    override fun onResume() {
        super.onResume()
        refresh()
        bind.root.removeCallbacks(tick)
        bind.root.post(tick)
    }

    override fun onPause() {
        bind.root.removeCallbacks(tick)
        super.onPause()
    }

    override fun onNetworkChanged() {
        refresh()
    }

    override fun onDestroyView() {
        bind.root.removeCallbacks(tick)
        _b = null
        super.onDestroyView()
    }

    private val tick = object : Runnable {
        override fun run() {
            if (_b == null) return
            refresh()
            bind.root.postDelayed(this, 1500)
        }
    }

    /** 首页入场：卡片由下向上淡入，轻微错峰。 */
    private fun playEntrance() {
        if (entered) return
        entered = true
        val cards = listOf(bind.heroCard, bind.powerCard, bind.metricsRow, bind.routeCard, bind.moreCard)
        val dy = 18f * resources.displayMetrics.density
        cards.forEachIndexed { index, card ->
            card.alpha = 0f
            card.translationY = dy
            card.animate()
                .alpha(1f)
                .translationY(0f)
                .setStartDelay(40L + index * 55L)
                .setDuration(280L)
                .setInterpolator(DecelerateInterpolator())
                .start()
        }
    }

    /** 连接状态变化时，电源按钮给一次很轻的按压反馈。 */
    private fun pulsePower() {
        bind.swPower.animate().cancel()
        bind.swPower.animate()
            .scaleX(0.92f).scaleY(0.92f)
            .setDuration(90L)
            .withEndAction {
                if (_b == null) return@withEndAction
                bind.swPower.animate().scaleX(1f).scaleY(1f).setDuration(160L).start()
            }
            .start()
    }

    private fun refresh() {
        if (_b == null) return
        val ctx = requireContext()
        painting = true
        val modeBtn = when (Prefs.mode) {
            "global" -> bind.modeGlobal
            "direct" -> bind.modeDirect
            else -> bind.modeRule
        }
        if (!modeBtn.isChecked) modeBtn.isChecked = true
        val state = NetworkSwitch.state()
        val desired = NetworkSwitch.desired()
        val active = app.wuad.vpn.WuadVpnService.running.get() || Prefs.vpnWanted
        val switching = active && state != desired
        bind.heroTitle.text = when (state) {
            NetMode.VPN_FULL -> "VPN 接管中"
            NetMode.DNS_ONLY -> "DNS 接管中"
            NetMode.OFF -> if (switching) "正在切换…" else "未开启"
        }
        bind.heroTitle.setTextColor(
            when {
                state != NetMode.OFF -> ctx.getColor(R.color.success)
                switching -> ctx.getColor(R.color.warn)
                else -> ctx.themeColor(MR.attr.colorOnSurfaceVariant)
            }
        )
        bind.heroHeadline.text = when (state) {
            NetMode.VPN_FULL -> "VPN 全隧道接管中"
            NetMode.DNS_ONLY -> "本机 DNS 拦截广告"
            NetMode.OFF -> if (switching) "正在切换接管模式" else "尚未开启网络防护"
        }
        val desc = when (state) {
            NetMode.VPN_FULL -> {
                val extra = if (Prefs.dnsOn) "独立 DNS 已暂停，" else "DNS 开关虽然关着，但"
                "${extra}秋风 + anti-AD 广告规则由 mihomo 内置 DNS 继续生效；GKD 跳过${if (Prefs.skipOn) "已开" else "未开"}。"
            }
            NetMode.DNS_ONLY -> {
                "VPN 未开启，DNS-only 隧道独立拦截广告。需要代理时打开 VPN，DNS 会自动让位给 mihomo 规则。"
            }
            NetMode.OFF -> "打开 DNS 开关即可去广告；需要代理时再打开 VPN 全隧道。"
        }
        if (bind.heroDesc.text?.toString() != desc) bind.heroDesc.text = desc
        val powerOn = state != NetMode.OFF || (Prefs.vpnWanted && desired != NetMode.OFF)
        if (bind.swPower.isChecked != powerOn) {
            bind.swPower.isChecked = powerOn
            if (shownPower) pulsePower()
        }
        shownPower = true
        if (bind.swDns.isChecked != Prefs.dnsOn) bind.swDns.isChecked = Prefs.dnsOn
        if (bind.swVpn.isChecked != Prefs.routeOn) bind.swVpn.isChecked = Prefs.routeOn
        bindingSettled()
        bind.kpiBlock.text = EventStore.today("dns").toString()
        bind.kpiClick.text = EventStore.today("click").toString()
        paintTile(bind.titleDns, Prefs.dnsOn)
        paintTile(bind.titleRoute, Prefs.routeOn)
        paintTile(bind.titleGkd, Prefs.skipOn)
        if (state == NetMode.VPN_FULL && MihomoEngine.running) {
            if (bind.nodeLine.text.isNullOrBlank()) paintRouteNode(Prefs.node.ifBlank { "连接中" })
            if (!nodeBusy) {
                nodeBusy = true
                Thread {
                    val now = try { MihomoApi.groupNow().first } catch (_: Exception) { Prefs.node.ifBlank { "—" } }
                    val bytes = try { MihomoApi.trafficBytes() } catch (_: Exception) { -1L }
                    activity?.runOnUiThread {
                        nodeBusy = false
                        if (_b == null) return@runOnUiThread
                        paintRouteNode(now)
                        if (bytes >= 0) bind.kpiTraffic.text = TrafficFmt.human(bytes)
                    }
                }.start()
            }
        } else if (desired == NetMode.VPN_FULL && Prefs.routeOn) {
            paintRouteNode("内核还在起来")
            bind.kpiTraffic.text = "—"
        } else {
            paintRouteNode("")
            bind.kpiTraffic.text = "—"
        }
        bind.versionLine.text = "kdclash ${BuildConfig.VERSION_NAME}"
    }

    /** 开关状态写完后再放开 painting，避免 Refresh 期间回调重入。 */
    private fun bindingSettled() {
        bind.root.post { painting = false }
    }

    private fun paintRouteNode(now: String) {
        if (!Prefs.routeOn) {
            if (bind.nodeLine.visibility != View.INVISIBLE) bind.nodeLine.visibility = View.INVISIBLE
            if (bind.nodeLine.text?.isNotEmpty() == true) bind.nodeLine.text = ""
            return
        }
        val text = when {
            now.isNotBlank() && now != "—" -> now
            NetworkSwitch.desired() == NetMode.VPN_FULL -> "内核还在起来"
            else -> ""
        }
        if (text.isBlank()) {
            if (bind.nodeLine.visibility != View.INVISIBLE) bind.nodeLine.visibility = View.INVISIBLE
            return
        }
        if (bind.nodeLine.visibility != View.VISIBLE) bind.nodeLine.visibility = View.VISIBLE
        if (bind.nodeLine.text?.toString() != text) bind.nodeLine.text = text
    }

    private fun paintTile(title: android.widget.TextView, on: Boolean) {
        title.setTextColor(
            if (on) requireContext().themeColor(MR.attr.colorPrimary)
            else requireContext().themeColor(MR.attr.colorOnSurfaceVariant)
        )
    }

    private fun skipEnabled(): Boolean {
        val flat = Settings.Secure.getString(requireContext().contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: return false
        val want = requireContext().packageName + "/" + WuadSkipService::class.java.name
        return flat.split(':').any { it.equals(want, true) || it.endsWith(WuadSkipService::class.java.simpleName) }
    }

    private fun openLogs(filter: String) {
        startActivity(Intent(requireContext(), LogsActivity::class.java).putExtra("filter", filter))
    }

    private fun toast(s: String) = Toast.makeText(requireContext(), s, Toast.LENGTH_SHORT).show()
}
