package app.wuad.ui

import android.content.Intent
import android.os.Bundle
import android.view.animation.DecelerateInterpolator
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.fragment.app.Fragment
import app.wuad.R
import app.wuad.core.GkdScope
import app.wuad.core.NetworkSwitch
import app.wuad.databinding.ActivityMainBinding

class MainActivity : AppCompatActivity() {
    private lateinit var bind: ActivityMainBinding
    private val pages = HashMap<Int, Fragment>()
    private var currentTab = 0
    private var pendingTab = 0
    private var pendingNetPage: String? = null

    /** 统一的 VPN 授权回调：交给 NetworkSwitch 决定启动/回滚/恢复。 */
    private val networkPermit = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        NetworkSwitch.onConsentResult(this, r.resultCode == RESULT_OK)
        notifyNetworkChanged()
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
        bind.nav.setOnItemSelectedListener { item ->
            show(item.itemId)
            true
        }
        val extra = intent.getStringExtra("tab")
        pendingNetPage = intent.getStringExtra("net_page") ?: when (extra) {
            "dns" -> "dns"
            "route", "config" -> "config"
            "proxy" -> "proxy"
            "tools" -> "tools"
            else -> null
        }
        pendingTab = when (extra) {
            "dns", "network", "route", "proxy", "config", "tools" -> TAB_NETWORK
            "gkd" -> TAB_GKD
            "settings" -> TAB_SETTINGS
            else -> TAB_HOME
        }
        bind.nav.selectedItemId = pendingTab
        if (pages.isEmpty()) show(pendingTab)
    }

    override fun onResume() {
        super.onResume()
        GkdScope.refresh(this)
        // 按当前偏好恢复/协调网络模式；需要 VPN 授权时由状态机返回 Intent（首次进入可能弹一次系统确认）。
        applyNetwork(NetworkSwitch.sync(this))
    }

    /** 切到某个底部 Tab。 */
    fun openTab(id: Int) {
        val netPage = when (id) {
            TAB_DNS -> "dns"
            TAB_ROUTE -> "config"
            else -> null
        }
        if (netPage != null) {
            openNetwork(netPage)
            return
        }
        bind.nav.selectedItemId = id
    }

    /** 打开网络面板并定位到指定分段（overview/dns/proxy/config/tools）。 */
    fun openNetwork(page: String) {
        // 已经在「网络」Tab 时 selectedItemId 不会变化、不会再触发监听，需要直接切子页。
        if (bind.nav.selectedItemId == TAB_NETWORK) {
            (pages[TAB_NETWORK] as? NetworkFragment)?.openPage(page)
            return
        }
        pendingNetPage = page
        bind.nav.selectedItemId = TAB_NETWORK
    }

    /** 兼容旧调用：按当前偏好重新协调网络模式。 */
    fun syncNetwork() {
        applyNetwork(NetworkSwitch.sync(this))
        notifyNetworkChanged()
    }

    /** NetworkSwitch 返回非空 Intent 时由此统一发起授权；否则只刷新界面。 */
    fun applyNetwork(prep: Intent?) {
        if (prep != null) {
            networkPermit.launch(prep)
        } else {
            notifyNetworkChanged()
        }
    }

    private fun notifyNetworkChanged() {
        pages.values.forEach { (it as? NetworkAware)?.onNetworkChanged() }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        val gkd = pages[TAB_GKD] as? GkdFragment
        if (bind.nav.selectedItemId == TAB_GKD && gkd?.onBack() == true) return
        if (bind.nav.selectedItemId != TAB_HOME) {
            openTab(TAB_HOME)
            return
        }
        super.onBackPressed()
    }

    private fun show(id: Int) {
        val fm = supportFragmentManager.beginTransaction()
        pages.values.forEach { fm.hide(it) }
        val page = pages.getOrPut(id) {
            when (id) {
                TAB_NETWORK, TAB_DNS, TAB_ROUTE -> NetworkFragment()
                TAB_GKD -> GkdFragment()
                TAB_SETTINGS -> SettingsFragment()
                else -> HomeFragment()
            }
        }
        if (!page.isAdded) fm.add(R.id.pager, page, id.toString())
        fm.show(page)
        fm.commitNow()
        if (page is NetworkFragment) {
            pendingNetPage?.let { page.openPage(it); pendingNetPage = null }
        }
        if (currentTab != id) {
            currentTab = id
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
    }

    companion object {
        val TAB_HOME = R.id.navHome
        val TAB_NETWORK = R.id.navNetwork
        val TAB_GKD = R.id.navGkd
        val TAB_SETTINGS = R.id.navSettings
        // 兼容旧常量：DNS 与分流面板现在都在「网络」里。
        val TAB_DNS = R.id.navDns
        val TAB_ROUTE = R.id.navRoute
    }
}
