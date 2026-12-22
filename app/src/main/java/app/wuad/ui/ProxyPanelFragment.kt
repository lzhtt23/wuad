package app.wuad.ui

import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import app.wuad.R
import app.wuad.core.MihomoApi
import app.wuad.core.MihomoEngine
import app.wuad.core.NetMode
import app.wuad.core.NetworkSwitch
import app.wuad.core.Prefs
import app.wuad.core.ProxyNode
import app.wuad.core.SubStore
import app.wuad.databinding.FragProxyBinding
import app.wuad.databinding.ItemNodeBinding
import com.google.android.material.R as MR

/** 网络面板的「代理」页：VPN 开关、出站模式、节点卡片、延迟测试与订阅刷新。 */
class ProxyPanelFragment : Fragment(), NetworkAware {
    private var _b: FragProxyBinding? = null
    private val bind get() = _b!!
    private val adapter = NodeAdapter()
    private var painting = false
    private var loadGen = 0

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _b = FragProxyBinding.inflate(inflater, container, false)
        return bind.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        painting = true
        SubStore.init(requireContext())
        bind.nodeList.layoutManager = LinearLayoutManager(requireContext())
        bind.nodeList.adapter = adapter
        bind.nodeList.isNestedScrollingEnabled = false

        bind.swVpn.setOnCheckedChangeListener { _, on ->
            if (painting) return@setOnCheckedChangeListener
            val prep = NetworkSwitch.setVpn(requireContext(), on)
            (activity as? MainActivity)?.applyNetwork(prep)
            toast(if (on) "VPN 全隧道开" else "VPN 全隧道关，DNS 按开关接手")
            refresh()
        }
        bind.modes.setOnCheckedChangeListener { _, id ->
            if (painting) return@setOnCheckedChangeListener
            val mode = when (id) {
                bind.modeGlobal.id -> "global"
                bind.modeDirect.id -> "direct"
                else -> "rule"
            }
            Prefs.mode = mode
            Thread {
                try { if (MihomoEngine.running) MihomoApi.setMode(mode) } catch (_: Exception) {}
                Handler(Looper.getMainLooper()).post { refresh() }
            }.start()
        }
        adapter.onPick = { name ->
            Thread {
                val msg = try {
                    MihomoApi.select(name)
                    if (MihomoEngine.running) "已切到 $name" else "已记下 $name，开 VPN 后走它"
                } catch (e: Exception) {
                    "切换失败：${e.message}"
                }
                Handler(Looper.getMainLooper()).post {
                    toast(msg)
                    refresh()
                }
            }.start()
        }
        bind.btnDelay.setOnClickListener {
            if (!MihomoEngine.running) {
                toast("VPN 没开，测不了延迟")
                return@setOnClickListener
            }
            bind.btnDelay.isEnabled = false
            Thread {
                val rows = adapter.snapshot()
                val map = try { MihomoApi.delayGroup("PROXY") } catch (_: Exception) { emptyMap() }
                rows.forEach { n ->
                    if (groupType(n.type)) return@forEach
                    n.delay = when {
                        map.containsKey(n.name) -> map.getValue(n.name)
                        else -> try { MihomoApi.delay(n.name) } catch (_: Exception) { -1 }
                    }
                }
                Handler(Looper.getMainLooper()).post {
                    if (_b == null) return@post
                    adapter.submit(rows)
                    bind.btnDelay.isEnabled = true
                    toast("测速结束")
                }
            }.start()
        }
        bind.btnUpdateSub.setOnClickListener {
            if (Prefs.subUrl.isBlank() && SubStore.all().isEmpty()) {
                toast("先去「配置」添加机场订阅")
                return@setOnClickListener
            }
            bind.btnUpdateSub.isEnabled = false
            Thread {
                val msg = try { MihomoApi.updateSub() } catch (e: Exception) { "刷新失败：${e.message}" }
                Handler(Looper.getMainLooper()).post {
                    if (_b == null) return@post
                    bind.btnUpdateSub.isEnabled = true
                    toast(msg)
                    refresh()
                }
            }.start()
        }
        bind.btnAllNodes.setOnClickListener {
            startActivity(Intent(requireContext(), NodesActivity::class.java))
        }
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    override fun onNetworkChanged() {
        refresh()
    }

    override fun onDestroyView() {
        _b = null
        super.onDestroyView()
    }

    private fun refresh() {
        if (_b == null) return
        painting = true
        bind.swVpn.isChecked = Prefs.routeOn
        when (Prefs.mode) {
            "global" -> bind.modeGlobal.isChecked = true
            "direct" -> bind.modeDirect.isChecked = true
            else -> bind.modeRule.isChecked = true
        }
        painting = false
        val state = NetworkSwitch.state()
        val ctx = requireContext()
        when (state) {
            NetMode.VPN_FULL -> {
                bind.vpnPill.text = "VPN 接管中"
                bind.vpnPill.setTextColor(ctx.getColor(R.color.success))
                bind.proxySub.text = "mihomo 全隧道已接管，节点与出站模式改动会实时生效。"
            }
            NetMode.DNS_ONLY -> {
                bind.vpnPill.text = "DNS 接管中"
                bind.vpnPill.setTextColor(ctx.getColor(R.color.warn))
                bind.proxySub.text = "VPN 未开启，当前由 DNS-only 接管；打开开关后切到 VPN 全隧道。"
            }
            else -> {
                bind.vpnPill.text = "未开启"
                bind.vpnPill.setTextColor(ctx.themeColor(MR.attr.colorOnSurfaceVariant))
                bind.proxySub.text = if (Prefs.routeOn && (app.wuad.vpn.WuadVpnService.running.get() || Prefs.vpnWanted)) "正在启动 VPN 全隧道…" else "VPN 关闭。打开后由 mihomo 接管全部流量。"
            }
        }
        bind.proxyHint.text = "正在读取节点…"
        val gen = ++loadGen
        Thread {
            val rows = try { MihomoApi.visibleNodes().second } catch (_: Exception) { emptyList() }
            Handler(Looper.getMainLooper()).post {
                if (_b == null || gen != loadGen) return@post
                adapter.submit(rows)
                val real = rows.count { it.name != "AUTO" && it.name != "DIRECT" }
                bind.proxyHint.text = when {
                    SubStore.all().isEmpty() && Prefs.subUrl.isBlank() -> "还没有订阅。先到「配置」添加订阅。"
                    state != NetMode.VPN_FULL -> "可以查看和预选节点，VPN 开启后才会真正走代理。"
                    real == 0 -> "订阅在，本地还没节点。点「更新订阅」。"
                    else -> "点一行切换节点。延迟标签：绿色快捷、橙色一般、红色超时。"
                }
            }
        }.start()
    }

    private class NodeAdapter : RecyclerView.Adapter<NodeAdapter.VH>() {
        private var rows: List<ProxyNode> = emptyList()
        var onPick: (String) -> Unit = {}
        fun snapshot() = rows
        fun submit(v: List<ProxyNode>) {
            rows = v
            notifyDataSetChanged()
        }
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
            VH(ItemNodeBinding.inflate(LayoutInflater.from(parent.context), parent, false))
        override fun onBindViewHolder(holder: VH, position: Int) {
            val n = rows[position]
            val ctx = holder.itemView.context
            holder.b.name.text = n.name + if (n.now) "  · 当前" else ""
            holder.b.meta.text = n.type
            holder.b.delay.text = when {
                n.delay > 0 -> "${n.delay} ms"
                n.delay < 0 -> "超时"
                else -> ""
            }
            holder.b.delay.setTextColor(
                ctx.getColor(
                    when {
                        n.delay in 1..200 -> R.color.success
                        n.delay > 200 -> R.color.warn
                        n.delay < 0 -> R.color.danger
                        else -> R.color.muted
                    }
                )
            )
            holder.itemView.setOnClickListener { onPick(n.name) }
        }
        override fun getItemCount() = rows.size
        class VH(val b: ItemNodeBinding) : RecyclerView.ViewHolder(b.root)
    }

    companion object {
        fun groupType(type: String): Boolean =
            type.equals("Selector", true) || type.equals("URLTest", true) ||
                type.equals("Fallback", true) || type.equals("LoadBalance", true)
    }

    private fun toast(s: String) = Toast.makeText(requireContext(), s, Toast.LENGTH_SHORT).show()
}
