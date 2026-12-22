package app.wuad.ui

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import app.wuad.R
import app.wuad.databinding.FragNetworkBinding

/**
 * 统一的「网络」面板：概览 / DNS / 代理 / 配置 / 工具。
 * DNS 与 VPN 的注意事项都收在这里，底部 Dock 不再分成两个 Tab。
 */
class NetworkFragment : Fragment(), NetworkAware {
    private var _b: FragNetworkBinding? = null
    private val bind get() = _b!!
    private val pages = arrayOfNulls<Fragment>(5)
    private val tags = arrayOf("net-overview", "net-dns", "net-proxy", "net-config", "net-tools")
    private var index = -1
    private var switching = false
    /** 视图尚未就绪时缓存深链目标分段，等 onViewCreated / onResume 再消费。 */
    private var pendingPage: String? = null

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _b = FragNetworkBinding.inflate(inflater, container, false)
        return bind.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        bind.segments.setOnCheckedChangeListener { _, id ->
            if (switching) return@setOnCheckedChangeListener
            showPage(
                when (id) {
                    bind.segDns.id -> 1
                    bind.segProxy.id -> 2
                    bind.segConfig.id -> 3
                    bind.segTools.id -> 4
                    else -> 0
                }
            )
        }
        showPage(0)
        consumePendingPage()
    }

    /** 供首页跳转：openPage("dns" | "proxy" | "config" | "tools" | "overview") */
    fun openPage(page: String) {
        if (_b == null || view == null) {
            pendingPage = page
            return
        }
        applyPage(page)
    }

    private fun applyPage(page: String) {
        val i = when (page) {
            "dns" -> 1
            "proxy" -> 2
            "config" -> 3
            "tools" -> 4
            else -> 0
        }
        val target = when (i) {
            1 -> bind.segDns
            2 -> bind.segProxy
            3 -> bind.segConfig
            4 -> bind.segTools
            else -> bind.segOverview
        }
        if (!target.isChecked) target.isChecked = true else showPage(i)
    }

    private fun consumePendingPage() {
        if (_b == null) return
        val page = pendingPage ?: return
        pendingPage = null
        applyPage(page)
    }

    fun go(i: Int) {
        openPage(when (i) { 1 -> "dns"; 2 -> "proxy"; 3 -> "config"; 4 -> "tools"; else -> "overview" })
    }

    override fun onResume() {
        super.onResume()
        consumePendingPage()
    }

    private fun create(i: Int): Fragment = when (i) {
        1 -> DnsFragment()
        2 -> ProxyPanelFragment()
        3 -> RouteFragment()
        4 -> ToolsPanelFragment()
        else -> NetworkOverviewFragment()
    }

    private fun showPage(i: Int) {
        if (_b == null) return
        if (i == index && pages[i]?.isAdded == true) return
        val fm = childFragmentManager.beginTransaction()
        pages.forEach { f -> f?.let { if (it.isAdded) fm.hide(it) } }
        val page = pages[i] ?: create(i).also { pages[i] = it }
        if (!page.isAdded) fm.add(R.id.pageBox, page, tags[i]) else fm.show(page)
        fm.commitNow()
        index = i
        (page as? NetworkAware)?.onNetworkChanged()
    }

    override fun onNetworkChanged() {
        if (_b == null) return
        (pages.getOrNull(index) as? NetworkAware)?.onNetworkChanged()
    }

    override fun onDestroyView() {
        _b = null
        index = -1
        super.onDestroyView()
    }
}
