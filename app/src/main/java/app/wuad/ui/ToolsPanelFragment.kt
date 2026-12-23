package app.wuad.ui

import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.Fragment
import app.wuad.BuildConfig
import app.wuad.R
import app.wuad.core.Prefs
import app.wuad.core.RuleStore
import app.wuad.databinding.FragToolsBinding

/**
 * FlClash ToolsView 风格「工具」页：圆角分组卡片 + 主题色图标 + 标题 / 状态副标题 + 箭头。
 * 核心（DNS 去广告、规则与分流、分应用、Geo、GKD）/ 设置（主题、保活、高级设置）/ 其他（日志、关于）。
 */
class ToolsPanelFragment : Fragment(), NetworkAware {
    private var _b: FragToolsBinding? = null
    private val bind get() = _b!!

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _b = FragToolsBinding.inflate(inflater, container, false)
        return bind.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        bind.rowDns.setOnClickListener { (activity as? MainActivity)?.openSecondary("dns") }
        bind.rowRules.setOnClickListener { startActivity(Intent(requireContext(), RulesActivity::class.java)) }
        bind.rowApps.setOnClickListener { startActivity(Intent(requireContext(), AppsActivity::class.java)) }
        bind.rowIgnoreApps.setOnClickListener {
            startActivity(Intent(requireContext(), AppsActivity::class.java).putExtra("mode", "route"))
        }
        bind.rowGeo.setOnClickListener { startActivity(Intent(requireContext(), ResourcesActivity::class.java)) }
        bind.rowGkd.setOnClickListener { (activity as? MainActivity)?.openSecondary("gkd") }
        bind.rowTheme.setOnClickListener { startActivity(Intent(Settings.ACTION_DISPLAY_SETTINGS)) }
        bind.rowKeepAlive.setOnClickListener { startActivity(Intent(requireContext(), GuideActivity::class.java)) }
        bind.rowAdvanced.setOnClickListener { startActivity(Intent(requireContext(), SettingsActivity::class.java)) }
        bind.rowLogs.setOnClickListener { startActivity(Intent(requireContext(), LogsActivity::class.java)) }
        bind.rowAbout.setOnClickListener { showAbout() }
        bind.aboutSub.text = "版本 ${BuildConfig.VERSION_NAME}"
    }

    override fun onResume() {
        super.onResume()
        refreshStatus()
    }

    override fun onNetworkChanged() {
        refreshStatus()
    }

    private fun refreshStatus() {
        if (_b == null) return
        val dnsOn = Prefs.dnsOn
        val mode = app.wuad.core.NetworkSwitch.state()
        bind.dnsSub.text = when {
            !dnsOn -> "已关闭"
            mode == app.wuad.core.NetMode.VPN_FULL -> "已开启 · 全隧道中由 mihomo 内置规则接管"
            mode == app.wuad.core.NetMode.DNS_ONLY -> "已开启 · 本机 DNS 接管中"
            else -> "已开启 · 等待网络栈启动"
        }
        val gkdOn = Prefs.skipOn
        val count = try { RuleStore.gkdPresetCount() } catch (_: Exception) { 0 }
        bind.gkdSub.text = if (gkdOn) "已开启 · 预置 $count 条 · 支持 4 个内置规则源" else "已关闭"
    }

    private fun showAbout() {
        AlertDialog.Builder(requireContext())
            .setTitle("关于 kdclash")
            .setMessage(
                "kdclash ${BuildConfig.VERSION_NAME}\n" +
                    "包名 app.wuad（覆盖安装兼容旧版）\n\n" +
                    "DNS-only 与 VPN 全隧道互斥接管，内置秋风广告规则；" +
                    "GKD 内置 Lin-arm、Dear-Ded、664873568、ltt2077 社区规则离线快照，版权归原作者。\n\n" +
                    "界面信息架构参考 FlClash（GPL-3.0），仅参考布局与视觉语言。"
            )
            .setPositiveButton("好", null)
            .show()
    }

    override fun onDestroyView() {
        _b = null
        super.onDestroyView()
    }
}
