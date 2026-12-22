package app.wuad.ui

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.fragment.app.Fragment
import app.wuad.R
import app.wuad.core.EventStore
import app.wuad.core.NetMode
import app.wuad.core.NetworkSwitch
import app.wuad.core.Prefs
import app.wuad.databinding.FragNetworkOverviewBinding
import com.google.android.material.R as MR

/** 网络面板的「概览」：当前接管模式、DNS/VPN 两个开关与快捷入口。 */
class NetworkOverviewFragment : Fragment(), NetworkAware {
    private var _b: FragNetworkOverviewBinding? = null
    private val bind get() = _b!!
    private var painting = false

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _b = FragNetworkOverviewBinding.inflate(inflater, container, false)
        return bind.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        painting = true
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
        bind.ovGoDns.setOnClickListener { (parentFragment as? NetworkFragment)?.go(1) }
        bind.ovGoProxy.setOnClickListener { (parentFragment as? NetworkFragment)?.go(2) }
        bind.ovGoConfig.setOnClickListener { (parentFragment as? NetworkFragment)?.go(3) }
        bind.ovGoTools.setOnClickListener { (parentFragment as? NetworkFragment)?.go(4) }
        bind.ovTileDns.setOnClickListener { (parentFragment as? NetworkFragment)?.go(1) }
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    override fun onNetworkChanged() {
        refresh()
    }

    private fun refresh() {
        if (_b == null) return
        painting = true
        bind.swDns.isChecked = Prefs.dnsOn
        bind.swVpn.isChecked = Prefs.routeOn
        painting = false
        val state = NetworkSwitch.state()
        val desired = NetworkSwitch.desired()
        val active = app.wuad.vpn.WuadVpnService.running.get() || Prefs.vpnWanted
        val ctx = requireContext()
        when (state) {
            NetMode.VPN_FULL -> {
                bind.ovMode.text = "VPN 接管中"
                bind.ovMode.setTextColor(ctx.getColor(R.color.success))
                bind.ovHeadline.text = "VPN 全隧道正在接管"
                bind.ovDesc.text = "mihomo 接管全部流量，独立 DNS 已暂停；秋风 + anti-AD 广告规则由内核 DNS 生效。"
            }
            NetMode.DNS_ONLY -> {
                bind.ovMode.text = "DNS 接管中"
                bind.ovMode.setTextColor(ctx.getColor(R.color.success))
                bind.ovHeadline.text = "本机 DNS 去广告正在接管"
                bind.ovDesc.text = "VPN 未开启，DNS-only 隧道拦截广告域；打开 VPN 后会无缝切换给 mihomo。"
            }
            else -> {
                bind.ovMode.text = "未开启"
                bind.ovMode.setTextColor(ctx.themeColor(MR.attr.colorOnSurfaceVariant))
                val text = when {
                    active && desired == NetMode.VPN_FULL -> "正在启动 VPN 全隧道…"
                    active && desired == NetMode.DNS_ONLY -> "正在启动 DNS 去广告…"
                    else -> "DNS 与 VPN 都关闭，当前不会拦截广告。"
                }
                bind.ovHeadline.text = if (!active || desired == NetMode.OFF) "当前没有网络接管" else "正在切换接管模式"
                bind.ovDesc.text = text
            }
        }
        bind.ovBlocked.text = EventStore.today("dns").toString()
        bind.ovClicks.text = EventStore.today("click").toString()
    }

    override fun onDestroyView() {
        _b = null
        super.onDestroyView()
    }

    private fun toast(s: String) = Toast.makeText(requireContext(), s, Toast.LENGTH_SHORT).show()
}
