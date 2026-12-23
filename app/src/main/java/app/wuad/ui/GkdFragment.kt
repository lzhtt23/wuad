package app.wuad.ui

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.InputType
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.Fragment
import app.wuad.R
import app.wuad.core.EventStore
import app.wuad.core.GkdCats
import app.wuad.core.GkdSourceStore
import app.wuad.core.Prefs
import app.wuad.core.RemoteFiles
import app.wuad.core.RuleStore
import app.wuad.core.RuleUpdater
import app.wuad.databinding.FragGkdBinding
import app.wuad.databinding.ItemExcludedAppBinding
import app.wuad.databinding.ItemGkdSourceBinding
import app.wuad.skip.WuadSkipService
import app.wuad.vpn.KeepAliveService
import com.google.android.material.R as MR
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.switchmaterial.SwitchMaterial

/**
 * GKD 二级页，按 GKD 原仓库布局分为 4 个页签：首页 / 订阅 / 应用 / 设置。
 * 顶部由 MainActivity 二级页宿主提供返回栏；这里使用 Material3 底部 NavigationBar 切换内容。
 */
class GkdFragment : Fragment(), NetworkAware {
    private var _b: FragGkdBinding? = null
    private val bind get() = _b!!
    private var bindingSwitches = false
    private val sourceSwitches = ArrayList<Pair<String, SwitchMaterial>>()
    private var tab = TAB_HOME

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _b = FragGkdBinding.inflate(inflater, container, false)
        return bind.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        // 视图状态会在 onViewCreated 与 onResume 之间恢复；先上锁，避免恢复出的 checked=true 被当成用户点击。
        bindingSwitches = true
        tab = savedInstanceState?.getInt(KEY_TAB, TAB_HOME) ?: TAB_HOME

        bind.gkdNav.setOnItemSelectedListener { item ->
            showTab(when (item.itemId) {
                R.id.gkdTabSubs -> TAB_SUBS
                R.id.gkdTabApps -> TAB_APPS
                R.id.gkdTabSettings -> TAB_SETTINGS
                else -> TAB_HOME
            })
            true
        }
        val navId = when (tab) {
            TAB_SUBS -> R.id.gkdTabSubs
            TAB_APPS -> R.id.gkdTabApps
            TAB_SETTINGS -> R.id.gkdTabSettings
            else -> R.id.gkdTabHome
        }
        bind.gkdNav.selectedItemId = navId
        showTab(tab)

        // 主开关：保留原监听与 bindingSwitches 守卫；开启时若无障碍未开，跳系统设置并提示。
        bind.swSkip.setOnCheckedChangeListener { _, on ->
            if (bindingSwitches) return@setOnCheckedChangeListener
            Prefs.skipOn = on
            if (on && !skipEnabled()) {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                Toast.makeText(requireContext(), "打开「kdclash · 跳过引擎」", Toast.LENGTH_LONG).show()
            }
            KeepAliveService.sync(requireContext())
            paintA11y()
            paintHomeStats()
        }
        bind.a11yCard.setOnClickListener { openA11ySettings() }

        // 首页快捷入口
        bind.rowRules.setOnClickListener { startActivity(Intent(requireContext(), GkdRulesActivity::class.java)) }
        bind.rowIgnoreApps.setOnClickListener { openAppsManager() }
        bind.rowSubsEntry.setOnClickListener { selectTab(TAB_SUBS) }
        bind.rowLogs.setOnClickListener { startActivity(Intent(requireContext(), LogsActivity::class.java)) }

        // 订阅页
        bind.btnEditUrl.setOnClickListener { showUrlDialog() }
        bind.btnUpdate.setOnClickListener { updateGkd() }
        bind.btnPreset.setOnClickListener {
            if (RuleStore.gkdPresetOn()) RuleStore.removeGkdPreset() else RuleStore.enableGkd(true)
            Toast.makeText(requireContext(), "预置状态已改", Toast.LENGTH_SHORT).show()
            KeepAliveService.sync(requireContext())
            withSwitchGuard { syncSources() }
            paintMeta()
            paintHomeStats()
        }
        bind.btnRestore.setOnClickListener {
            RuleStore.restoreGkdPreset()
            Toast.makeText(requireContext(), "预置已恢复", Toast.LENGTH_SHORT).show()
            withSwitchGuard { syncSources() }
            paintMeta()
            paintHomeStats()
        }

        // 应用页
        bind.rowManageApps.setOnClickListener { openAppsManager() }

        // 设置页
        bind.rowA11ySettings.setOnClickListener { openA11ySettings() }
        bind.rowKeepAlive.setOnClickListener { startActivity(Intent(requireContext(), GuideActivity::class.java)) }
        bind.rowLogsSettings.setOnClickListener { startActivity(Intent(requireContext(), LogsActivity::class.java)) }

        fillCats()
        fillSources()
    }

    override fun onResume() {
        super.onResume()
        bindingSwitches = true
        try {
            bind.swSkip.isChecked = Prefs.skipOn
            syncCats()
            syncSources()
        } finally {
            bindingSwitches = false
        }
        paintA11y()
        paintIgnoreHint()
        paintMeta()
        paintHomeStats()
        refreshExcludedApps()
    }

    override fun onNetworkChanged() {
        paintHomeStats()
    }

    fun onBack(): Boolean {
        if (tab != TAB_HOME) {
            selectTab(TAB_HOME)
            return true
        }
        return false
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(KEY_TAB, tab)
    }

    override fun onDestroyView() {
        sourceSwitches.clear()
        _b = null
        super.onDestroyView()
    }

    // ---------------- tabs ----------------

    private fun selectTab(i: Int) {
        if (_b == null) return
        val id = when (i) {
            TAB_SUBS -> R.id.gkdTabSubs
            TAB_APPS -> R.id.gkdTabApps
            TAB_SETTINGS -> R.id.gkdTabSettings
            else -> R.id.gkdTabHome
        }
        if (bind.gkdNav.selectedItemId != id) bind.gkdNav.selectedItemId = id else showTab(i)
    }

    private fun showTab(i: Int) {
        if (_b == null) return
        tab = i
        bind.tabHome.visibility = if (i == TAB_HOME) View.VISIBLE else View.GONE
        bind.tabSubs.visibility = if (i == TAB_SUBS) View.VISIBLE else View.GONE
        bind.tabApps.visibility = if (i == TAB_APPS) View.VISIBLE else View.GONE
        bind.tabSettings.visibility = if (i == TAB_SETTINGS) View.VISIBLE else View.GONE
        if (i == TAB_APPS) {
            paintIgnoreHint()
            refreshExcludedApps()
        }
        if (i == TAB_HOME) paintHomeStats()
    }

    // ---------------- 首页 ----------------

    private fun paintHomeStats() {
        if (_b == null) return
        bind.statClicks.text = EventStore.today("click").toString()
        bind.statPreset.text = try { RuleStore.gkdPresetCount() } catch (_: Exception) { 0 }.toString()
        val enabled = try {
            val ctx = requireContext()
            GkdSourceStore.init(ctx)
            GkdSourceStore.sources().count { runCatching { GkdSourceStore.isEnabled(it.id) }.getOrDefault(false) }
        } catch (_: Exception) {
            0
        }
        bind.statSources.text = enabled.toString()
    }

    private fun paintIgnoreHint() {
        if (_b == null) return
        bind.ignoreHint.text = if (Prefs.featureOff("gkd").isEmpty()) {
            "默认全部应用启用跳过，点这里查看或管理"
        } else {
            "已排除 ${Prefs.featureOff("gkd").size} 个应用，点这里查看或管理"
        }
    }

    private fun openAppsManager() {
        startActivity(Intent(requireContext(), AppsActivity::class.java).putExtra("mode", "gkd"))
    }

    // ---------------- 订阅 ----------------

    private fun paintMeta() {
        if (_b == null) return
        val on = RuleStore.gkdPresetOn()
        val n = RuleStore.gkdPresetCount()
        bind.presetLine.text = "预置 GKD $n 条" + (if (on) " · 已启用" else " · 已停用") +
            "。上次更新 ${RemoteFiles.fmtTime(Prefs.lastUpdate("gkd"))}"
        bind.btnPreset.text = if (on) "停用预置" else "启用预置"
        bind.rulesHint.text = "$n 条预置 · 今日跳过 ${EventStore.today("click")} 次 · 按应用打开"
        bind.subUrlNow.text = Prefs.gkdUrl
    }

    private fun showUrlDialog() {
        val ctx = requireContext()
        val box = EditText(ctx).apply {
            hint = "GKD 订阅地址（http/https）"
            setText(Prefs.gkdUrl)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setSingleLine(true)
            setBackgroundResource(R.drawable.bg_input)
            setTextColor(themeColor(MR.attr.colorOnSurface))
            setHintTextColor(themeColor(MR.attr.colorOnSurfaceVariant))
            textSize = 14f
            setPadding(dp(14), dp(12), dp(14), dp(12))
        }
        val wrapper = LinearLayout(ctx).apply {
            setPadding(dp(22), dp(8), dp(22), dp(4))
            addView(box, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        }
        MaterialAlertDialogBuilder(ctx)
            .setTitle("编辑订阅地址")
            .setView(wrapper)
            .setPositiveButton("保存") { _, _ ->
                Prefs.gkdUrl = box.text.toString().trim()
                Toast.makeText(ctx, "地址已保存", Toast.LENGTH_SHORT).show()
                paintMeta()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun updateGkd() {
        bind.btnUpdate.isEnabled = false
        bind.btnUpdate.text = "更新中…"
        val appCtx = requireContext().applicationContext
        Thread {
            val msg = try {
                RuleUpdater.updateGkd(appCtx)
            } catch (e: Exception) {
                "更新失败：${e.message}"
            }
            Handler(Looper.getMainLooper()).post {
                if (_b == null) return@post
                bind.btnUpdate.isEnabled = true
                bind.btnUpdate.text = "更新规则"
                Toast.makeText(requireContext(), msg, Toast.LENGTH_LONG).show()
                paintMeta()
                paintHomeStats()
            }
        }.start()
    }

    private fun fillSources() {
        if (bind.sourceBox.childCount > 0) return
        val ctx = requireContext()
        val inf = LayoutInflater.from(ctx)
        try { GkdSourceStore.init(ctx) } catch (_: Exception) {}
        val list = try { GkdSourceStore.sources() } catch (_: Exception) { emptyList() }
        if (list.isEmpty()) {
            val hint = android.widget.TextView(ctx).apply {
                text = "暂无内置社区规则源"
                setTextColor(ctx.themeColor(MR.attr.colorOnSurfaceVariant))
                textSize = 13f
                setBackgroundResource(R.drawable.bg_card)
                setPadding(dp(16), dp(16), dp(16), dp(16))
            }
            bind.sourceBox.addView(hint, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            return
        }
        list.forEach { s ->
            val card = ItemGkdSourceBinding.inflate(inf, bind.sourceBox, false)
            card.srcName.text = s.name
            card.srcMeta.text = "${s.author} · ${s.ruleCount} 条 · 快照 ${s.updatedAt}" +
                (if (s.bundled) " · 内置" else " · 在线")
            card.srcDesc.text = s.description
            card.srcRepo.text = s.repoUrl
            card.srcSwitch.isChecked = runCatching { GkdSourceStore.isEnabled(s.id) }.getOrDefault(false)
            card.srcSwitch.setOnCheckedChangeListener { _, on ->
                if (bindingSwitches) return@setOnCheckedChangeListener
                GkdSourceStore.setEnabled(ctx, s.id, on)
                Toast.makeText(ctx, "${s.name} 已${if (on) "启用" else "停用"}", Toast.LENGTH_SHORT).show()
                paintMeta()
                paintHomeStats()
            }
            card.srcRepo.setOnClickListener {
                try {
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(s.repoUrl)))
                } catch (_: Exception) {
                    Toast.makeText(ctx, s.repoUrl, Toast.LENGTH_SHORT).show()
                }
            }
            sourceSwitches.add(s.id to card.srcSwitch)
            bind.sourceBox.addView(card.root)
        }
    }

    private fun syncSources() {
        sourceSwitches.forEach { (id, sw) ->
            val on = runCatching { GkdSourceStore.isEnabled(id) }.getOrDefault(false)
            if (sw.isChecked != on) sw.isChecked = on
        }
    }

    // ---------------- 应用 ----------------

    private fun refreshExcludedApps() {
        if (_b == null) return
        val ctx = requireContext()
        val inf = LayoutInflater.from(ctx)
        val excluded = Prefs.featureOff("gkd").toList().sorted()
        bind.excludedBox.removeAllViews()
        bind.appsEmpty.visibility = if (excluded.isEmpty()) View.VISIBLE else View.GONE
        excluded.forEach { pkg ->
            val row = ItemExcludedAppBinding.inflate(inf, bind.excludedBox, false)
            row.exName.text = appLabel(pkg)
            row.exPkg.text = pkg
            row.exRestore.setOnClickListener {
                Prefs.setFeatureOff("gkd", pkg, false)
                Toast.makeText(ctx, "已恢复 ${row.exName.text}", Toast.LENGTH_SHORT).show()
                refreshExcludedApps()
                paintIgnoreHint()
                paintHomeStats()
            }
            bind.excludedBox.addView(row.root)
        }
    }

    private fun appLabel(pkg: String): String = try {
        val pm = requireContext().packageManager
        pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
    } catch (_: Exception) {
        pkg
    }

    // ---------------- 设置 ----------------

    private fun fillCats() {
        if (bind.catBox.childCount > 0) return
        val ctx = requireContext()
        val px = dp(52)
        val lineColor = ctx.themeColor(MR.attr.colorOutline)
        GkdCats.all.forEachIndexed { i, cat ->
            if (i > 0) {
                val line = View(ctx)
                line.layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 1)
                line.setBackgroundColor(lineColor)
                bind.catBox.addView(line)
            }
            val sw = SwitchMaterial(ctx)
            sw.tag = cat.key
            sw.text = cat.name
            sw.minHeight = px
            sw.setTextColor(ctx.themeColor(MR.attr.colorOnSurface))
            sw.textSize = 16f
            sw.trackTintList = ctx.getColorStateList(R.color.switch_track)
            sw.thumbTintList = ctx.getColorStateList(R.color.switch_thumb)
            sw.setOnCheckedChangeListener { _, on ->
                if (!bindingSwitches) Prefs.setGkdCatOn(cat.key, on)
            }
            bind.catBox.addView(
                sw,
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            )
        }
    }

    private fun syncCats() {
        for (i in 0 until bind.catBox.childCount) {
            val sw = bind.catBox.getChildAt(i) as? SwitchMaterial ?: continue
            val key = sw.tag as? Int ?: continue
            val on = Prefs.gkdCatOn(key)
            if (sw.isChecked != on) sw.isChecked = on
        }
    }

    private fun withSwitchGuard(block: () -> Unit) {
        val prev = bindingSwitches
        bindingSwitches = true
        try {
            block()
        } finally {
            bindingSwitches = prev
        }
    }

    // ---------------- 无障碍 ----------------

    private fun openA11ySettings() {
        startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
    }

    private fun paintA11y() {
        if (_b == null) return
        val ctx = requireContext()
        val on = skipEnabled()
        bind.a11yCard.setBackgroundResource(if (on) R.drawable.bg_card else R.drawable.bg_warn_card)
        bind.a11yTitle.text = if (on) "无障碍已开启" else "无障碍服务未开启"
        bind.a11yDesc.text = if (on) {
            "「kdclash · 跳过引擎」运行中。点此可去系统页确认。"
        } else {
            "需要开启「kdclash · 跳过引擎」无障碍服务，才能自动点击开屏跳过。点这里去系统设置。"
        }
        val titleColor = ctx.themeColor(if (on) MR.attr.colorOnSurface else MR.attr.colorOnErrorContainer)
        val descColor = ctx.themeColor(if (on) MR.attr.colorOnSurfaceVariant else MR.attr.colorOnErrorContainer)
        bind.a11yTitle.setTextColor(titleColor)
        bind.a11yDesc.setTextColor(descColor)
        bind.a11yIcon.setImageTintList(android.content.res.ColorStateList.valueOf(
            ctx.themeColor(if (on) MR.attr.colorPrimary else MR.attr.colorOnErrorContainer)
        ))
    }

    private fun skipEnabled(): Boolean {
        val flat = Settings.Secure.getString(requireContext().contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: return false
        val want = requireContext().packageName + "/" + WuadSkipService::class.java.name
        return flat.split(':').any { it.equals(want, true) || it.endsWith(WuadSkipService::class.java.simpleName) }
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    companion object {
        private const val KEY_TAB = "gkd_tab"
        private const val TAB_HOME = 0
        private const val TAB_SUBS = 1
        private const val TAB_APPS = 2
        private const val TAB_SETTINGS = 3
    }
}
