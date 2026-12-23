package app.wuad.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.fragment.app.Fragment
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import app.wuad.R
import app.wuad.core.GkdScope
import app.wuad.core.NetworkSwitch
import app.wuad.databinding.ActivityMainBinding
import app.wuad.databinding.DialogVpnPrimerBinding

/**
 * kdclash 0.6 主壳：底部 Dock 四项（仪表盘 / 代理 / 配置 / 工具）+ 全屏二级页宿主（DNS / GKD / 设置）。
 * 配置变更重建时按 tag 接回已有 Fragment，并恢复当前 Tab 与二级页，避免叠加或 Dock 高亮错位。
 */
class MainActivity : AppCompatActivity() {
    private lateinit var bind: ActivityMainBinding
    private val pages = HashMap<Int, Fragment>()
    private val secondaryFragments = HashMap<String, Fragment>()
    private var currentTab = 0
    private var pendingTab = 0
    private var pendingSecondary: String? = null
    private var secondaryKey: String? = null
    /** 说明弹窗 / 通知权限 / 系统 VPN 授权串行化用：待拉起的授权 Intent 与在途标记。 */
    private var pendingPrep: Intent? = null
    private var primerDialog: AlertDialog? = null
    private var pendingNotifyAsk = false
    private var awaitingSystemConsent = false

    /** 统一的 VPN 授权回调：交给 NetworkSwitch 决定启动/回滚/恢复。 */
    private val networkPermit = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        awaitingSystemConsent = false
        NetworkSwitch.onConsentResult(this, r.resultCode == RESULT_OK)
        notifyNetworkChanged()
    }

    /** 通知权限结果：无论允许还是拒绝，都继续拉起已经排队的系统 VPN 授权。 */
    private val notifyPermit = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        pendingNotifyAsk = false
        launchPendingPrep()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, true)
        bind = ActivityMainBinding.inflate(layoutInflater)
        setContentView(bind.root)
        ViewCompat.setOnApplyWindowInsetsListener(bind.root) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        // 配置变更重建时 FragmentManager 已经恢复了旧页，先按 tag 接回，避免再新建一份叠上去。
        restorePages()
        val savedSec = savedInstanceState?.getString(STATE_SECONDARY)
        restoreSecondary(savedSec)

        bind.nav.setOnItemSelectedListener { item ->
            show(item.itemId)
            true
        }
        bind.secondaryBack.setOnClickListener { closeSecondary() }

        val extra = intent.getStringExtra("tab")
        val savedTab = savedInstanceState?.getInt(STATE_TAB, 0) ?: 0
        if (savedTab != 0) {
            pendingTab = savedTab
            currentTab = savedTab
            pendingSecondary = savedSec
        } else {
            pendingTab = when (extra) {
                "proxy" -> TAB_PROXY
                "config", "route" -> TAB_CONFIG
                "tools", "network" -> TAB_TOOLS
                else -> TAB_DASHBOARD
            }
            pendingSecondary = when (extra) {
                "dns", "gkd", "settings" -> extra
                else -> null
            }
        }
        bind.nav.selectedItemId = pendingTab
        show(pendingTab)
        pendingSecondary?.let {
            pendingSecondary = null
            openSecondary(it)
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        if (currentTab != 0) outState.putInt(STATE_TAB, currentTab)
        secondaryKey?.let { outState.putString(STATE_SECONDARY, it) }
    }

    private fun restorePages() {
        val known = setOf(TAB_DASHBOARD, TAB_PROXY, TAB_CONFIG, TAB_TOOLS)
        supportFragmentManager.fragments.forEach { f ->
            val tab = f.tag?.toIntOrNull() ?: return@forEach
            if (tab in known) pages.putIfAbsent(tab, f)
        }
    }

    private fun restoreSecondary(savedKey: String?) {
        supportFragmentManager.fragments.forEach { f ->
            val tag = f.tag ?: return@forEach
            if (tag.startsWith(SEC_TAG_PREFIX)) secondaryFragments[tag.removePrefix(SEC_TAG_PREFIX)] = f
        }
        if (savedKey != null && secondaryFragments.containsKey(savedKey)) {
            secondaryKey = savedKey
            bind.secondaryTitle.text = secondaryTitleOf(savedKey)
            bind.secondaryHost.visibility = View.VISIBLE
        }
    }

    override fun onResume() {
        super.onResume()
        GkdScope.refresh(this)
        // 按当前偏好恢复/协调网络模式；需要 VPN 授权时由状态机返回 Intent（首次进入可能弹一次系统确认）。
        applyNetwork(NetworkSwitch.sync(this))
    }

    override fun onDestroy() {
        primerDialog?.let { if (it.isShowing) it.dismiss() }
        primerDialog = null
        super.onDestroy()
    }

    /** 切到某个底部 Tab（兼容旧 ID：navHome/navNetwork/navRoute/navDns/navGkd/navSettings）。 */
    fun openTab(id: Int) {
        when (id) {
            TAB_DASHBOARD, TAB_HOME -> selectTab(TAB_DASHBOARD)
            TAB_PROXY -> selectTab(TAB_PROXY)
            TAB_CONFIG, TAB_ROUTE -> selectTab(TAB_CONFIG)
            TAB_TOOLS, TAB_NETWORK -> selectTab(TAB_TOOLS)
            TAB_DNS -> openSecondary("dns")
            TAB_GKD -> openSecondary("gkd")
            TAB_SETTINGS -> openSecondary("settings")
            else -> selectTab(TAB_DASHBOARD)
        }
    }

    private fun selectTab(tab: Int) {
        if (secondaryKey != null) closeSecondary()
        bind.nav.selectedItemId = tab
    }

    /** 兼容 0.5 的调用：把旧「网络面板」分段映射到新 Tab / 二级页。 */
    fun openNetwork(page: String) {
        when (page) {
            "dns" -> openSecondary("dns")
            "proxy" -> selectTab(TAB_PROXY)
            "config" -> selectTab(TAB_CONFIG)
            "tools" -> selectTab(TAB_TOOLS)
            else -> selectTab(TAB_DASHBOARD)
        }
    }

    /** 打开全屏二级页：dns / gkd / settings。 */
    fun openSecondary(key: String) {
        val k = when (key) {
            "dns", "gkd", "settings" -> key
            else -> return
        }
        bind.secondaryTitle.text = secondaryTitleOf(k)
        bind.secondaryHost.visibility = View.VISIBLE
        val fm = supportFragmentManager.beginTransaction()
        secondaryFragments.values.forEach { if (it.isAdded) fm.hide(it) }
        val tag = SEC_TAG_PREFIX + k
        val page = secondaryFragments.getOrPut(k) {
            supportFragmentManager.findFragmentByTag(tag) ?: createSecondary(k)
        }
        if (!page.isAdded) fm.add(R.id.secondaryBox, page, tag) else fm.show(page)
        fm.commitNow()
        secondaryKey = k
        (page as? NetworkAware)?.onNetworkChanged()
    }

    /** 关闭二级页，回到原来的 Tab，保持其状态不变。 */
    fun closeSecondary() {
        if (secondaryKey == null && bind.secondaryHost.visibility != View.VISIBLE) return
        val fm = supportFragmentManager.beginTransaction()
        secondaryFragments.values.forEach { if (it.isAdded) fm.hide(it) }
        fm.commitNow()
        bind.secondaryHost.visibility = View.GONE
        secondaryKey = null
        notifyNetworkChanged()
    }

    private fun secondaryTitleOf(key: String): String = when (key) {
        "dns" -> "DNS 去广告"
        "gkd" -> "GKD 跳过"
        "settings" -> "设置"
        else -> key
    }

    private fun createSecondary(key: String): Fragment = when (key) {
        "dns" -> DnsFragment()
        "gkd" -> GkdFragment()
        else -> SettingsFragment()
    }

    /** 兼容旧调用：按当前偏好重新协调网络模式。 */
    fun syncNetwork() {
        applyNetwork(NetworkSwitch.sync(this))
        notifyNetworkChanged()
    }

    /**
     * NetworkSwitch 返回非空 Intent 时由此统一发起授权；否则只刷新界面。
     * 首次授权前先显示自绘说明弹窗，再按顺序串行：说明弹窗 → 通知权限（Android 13+ 未授权时）→ 系统 VPN 授权。
     * 说明弹窗已显示或系统授权在途时只更新 pendingPrep，不叠弹、不重复 launch。
     */
    fun applyNetwork(prep: Intent?) {
        if (prep == null) {
            notifyNetworkChanged()
            return
        }
        if (pendingNotifyAsk || awaitingSystemConsent) {
            pendingPrep = prep
            return
        }
        if (!primerSeen()) {
            pendingPrep = prep
            if (primerDialog?.isShowing != true) showVpnPrimer()
            return
        }
        pendingPrep = prep
        launchPendingPrep()
    }

    private fun primerSeen(): Boolean =
        getSharedPreferences("wuad", MODE_PRIVATE).getBoolean("vpn_primer_seen", false)

    /** 自绘「启用网络防护」说明弹窗：Material3 主题属性，跟随日夜与动态取色。 */
    private fun showVpnPrimer() {
        if (isFinishing || isDestroyed) return
        val view = DialogVpnPrimerBinding.inflate(layoutInflater)
        var handled = false
        val dlg = MaterialAlertDialogBuilder(this)
            .setView(view.root)
            .setCancelable(true)
            .setOnCancelListener {
                if (!handled) {
                    handled = true
                    declinePrimer()
                }
            }
            .create()
        view.btnLater.setOnClickListener {
            handled = true
            dlg.dismiss()
            declinePrimer()
        }
        view.btnContinue.setOnClickListener {
            handled = true
            dlg.dismiss()
            acceptPrimer()
        }
        dlg.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        primerDialog = dlg
        dlg.show()
        val margin = (16 * resources.displayMetrics.density).toInt()
        val w = (resources.displayMetrics.widthPixels - margin * 2)
            .coerceAtLeast((280 * resources.displayMetrics.density).toInt())
        dlg.window?.setLayout(w, ViewGroup.LayoutParams.WRAP_CONTENT)
    }

    /** 「继续授权」：记住已读，Android 13+ 未授通知权限时先请求通知权限，回调后再拉起系统 VPN 授权。 */
    private fun acceptPrimer() {
        getSharedPreferences("wuad", MODE_PRIVATE).edit().putBoolean("vpn_primer_seen", true).apply()
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            pendingNotifyAsk = true
            notifyPermit.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            launchPendingPrep()
        }
    }

    /** 「暂不启用」/返回键/点外部取消：按授权被拒回滚，不写 vpn_primer_seen。 */
    private fun declinePrimer() {
        pendingPrep = null
        NetworkSwitch.onConsentResult(this, false)
        notifyNetworkChanged()
    }

    private fun launchPendingPrep() {
        if (pendingNotifyAsk || awaitingSystemConsent) return
        val p = pendingPrep ?: return
        pendingPrep = null
        awaitingSystemConsent = true
        networkPermit.launch(p)
    }

    private fun notifyNetworkChanged() {
        pages.values.forEach { (it as? NetworkAware)?.onNetworkChanged() }
        secondaryFragments.values.forEach { (it as? NetworkAware)?.onNetworkChanged() }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (secondaryKey != null) {
            val sec = secondaryFragments[secondaryKey]
            if (sec is GkdFragment && sec.onBack()) return
            closeSecondary()
            return
        }
        if (bind.nav.selectedItemId != TAB_DASHBOARD) {
            openTab(TAB_DASHBOARD)
            return
        }
        super.onBackPressed()
    }

    private fun show(id: Int) {
        if (id !in setOf(TAB_DASHBOARD, TAB_PROXY, TAB_CONFIG, TAB_TOOLS)) return
        restorePages()
        val fm = supportFragmentManager.beginTransaction()
        pages.values.forEach { fm.hide(it) }
        val page = pages.getOrPut(id) {
            supportFragmentManager.findFragmentByTag(id.toString()) ?: when (id) {
                TAB_PROXY -> ProxyPanelFragment()
                TAB_CONFIG -> RouteFragment()
                TAB_TOOLS -> ToolsPanelFragment()
                else -> HomeFragment()
            }
        }
        if (!page.isAdded) fm.add(R.id.pager, page, id.toString())
        fm.show(page)
        fm.commitNow()
        // 页面用 hide/show 切换，不会重新走 onResume；切回代理页时主动拉一次最新分组（订阅更新/选择变更后立即生效）。
        if (id == TAB_PROXY) (page as? ProxyPanelFragment)?.onNetworkChanged()
        if (currentTab != id) {
            page.view?.let { v ->
                v.animate().cancel()
                v.alpha = 0f
                v.translationY = 14f * resources.displayMetrics.density
                v.animate()
                    .alpha(1f)
                    .translationY(0f)
                    .setDuration(240L)
                    .setInterpolator(DecelerateInterpolator())
                    .start()
            }
        }
        currentTab = id
    }

    companion object {
        private const val STATE_TAB = "kd_tab"
        private const val STATE_SECONDARY = "kd_secondary"
        private const val SEC_TAG_PREFIX = "sec:"

        // 0.6 新版 Dock 四项
        val TAB_DASHBOARD = R.id.navDashboard
        val TAB_PROXY = R.id.navProxy
        val TAB_CONFIG = R.id.navConfig
        val TAB_TOOLS = R.id.navTools

        // 兼容 0.5 及更早的常量
        val TAB_HOME = R.id.navHome
        val TAB_NETWORK = R.id.navNetwork
        val TAB_GKD = R.id.navGkd
        val TAB_SETTINGS = R.id.navSettings
        val TAB_DNS = R.id.navDns
        val TAB_ROUTE = R.id.navRoute
    }
}
