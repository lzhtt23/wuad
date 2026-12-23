package app.wuad.ui

import android.content.Intent
import android.os.Bundle
import android.text.InputType
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import app.wuad.R
import app.wuad.core.DnsSub
import app.wuad.core.DnsSubStore
import app.wuad.core.DnsUp
import app.wuad.core.DnsUpStore
import app.wuad.core.NetMode
import app.wuad.core.NetworkSwitch
import app.wuad.core.Prefs
import app.wuad.core.RuleStore
import app.wuad.databinding.FragDnsBinding
import app.wuad.databinding.ItemDnsSubBinding
import app.wuad.databinding.ItemDnsUpBinding
import app.wuad.vpn.WuadVpnService
import com.google.android.material.R as MR
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/**
 * DNS 设置二级页（参考 FlClash 分组设置 / AdGuard DNS 风格）：
 * 状态主卡 → 上游 DNS 单选卡 → 过滤订阅开关卡 → 自定义规则对话框 → 分应用 → DNS 规则与更新（RulesPage 复用 include_rules）。
 */
class DnsFragment : Fragment(), NetworkAware {
    private var _b: FragDnsBinding? = null
    private val bind get() = _b!!
    private lateinit var rules: RulesPage
    private var bindingSwitches = false

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _b = FragDnsBinding.inflate(inflater, container, false)
        return bind.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        bindingSwitches = true
        DnsUpStore.init(requireContext())
        DnsSubStore.init(requireContext())
        RuleStore.init(requireContext())
        rules = RulesPage(this, bind.rules, "dns")
        rules.attach()

        bind.swDns.setOnCheckedChangeListener { _, on ->
            if (bindingSwitches) return@setOnCheckedChangeListener
            val prep = NetworkSwitch.setDns(requireContext(), on)
            (activity as? MainActivity)?.applyNetwork(prep)
            toast(if (on) "DNS 去广告开" else "DNS 去广告关")
            onNetworkChanged()
        }

        // 上游 DNS
        bind.btnDnsAdd.setOnClickListener { showUpDialog(null) }
        bind.btnDnsRestore.setOnClickListener {
            DnsUpStore.restorePresets()
            WuadVpnService.reload(requireContext())
            paintUps()
            paintHero()
            toast("预置上游已恢复")
        }

        // 过滤订阅
        bind.btnSubAdd.setOnClickListener { showSubDialog(null) }
        bind.btnSubRestore.setOnClickListener {
            DnsSubStore.restorePresets()
            paintSubs()
            rules.paint()
            paintHero()
            toast("预置订阅已恢复")
        }

        // 自定义规则
        bind.rowCustomBlock.setOnClickListener { showCustomDialog(true) }
        bind.rowCustomAllow.setOnClickListener { showCustomDialog(false) }

        // 分应用
        bind.btnIgnoreApps.setOnClickListener {
            startActivity(Intent(requireContext(), AppsActivity::class.java).putExtra("mode", "dns"))
        }
    }

    override fun onResume() {
        super.onResume()
        bindingSwitches = true
        bind.swDns.isChecked = Prefs.dnsOn && !Prefs.guardPaused
        bindingSwitches = false
        paintHero()
        paintUps()
        paintSubs()
        paintCustom()
        bind.ignoreHint.text = if (Prefs.featureOff("dns").isEmpty()) {
            "默认全部启用去广告。点上面自己关某个 App。"
        } else {
            "已关闭 ${Prefs.featureOff("dns").size} 个应用的去广告。"
        }
        rules.paint()
    }

    override fun onDestroyView() {
        _b = null
        super.onDestroyView()
    }

    override fun onNetworkChanged() {
        if (_b == null) return
        paintHero()
    }

    // ---------------- 状态主卡 ----------------

    private fun paintHero() {
        if (_b == null) return
        val ctx = requireContext()
        val state = NetworkSwitch.state()
        val desired = NetworkSwitch.desired()
        val paused = Prefs.guardPaused
        val active = WuadVpnService.running.get() || Prefs.vpnWanted
        val switching = active && state != desired
        when {
            paused -> {
                bind.dnsPill.text = "已暂停"
                bind.dnsPill.setTextColor(ctx.getColor(R.color.warn))
                bind.dnsHeadline.text = "DNS 去广告已暂停"
                bind.dnsDesc.text = "通知栏暂停中：DNS 与 VPN 均不接管流量。点右上开关或到仪表盘电源按钮即可恢复防护。"
            }
            state == NetMode.VPN_FULL -> {
                bind.dnsPill.text = "VPN 全隧道接管中"
                bind.dnsPill.setTextColor(ctx.themeColor(MR.attr.colorPrimary))
                bind.dnsHeadline.text = "由 mihomo 内核规则接管"
                bind.dnsDesc.text = "VPN 全隧道正在运行，独立 DNS 已暂停；秋风 + anti-AD 广告规则仍由 mihomo 内置 DNS 生效，关闭 VPN 后 DNS 去广告自动接手。"
            }
            state == NetMode.DNS_ONLY -> {
                bind.dnsPill.text = "DNS 接管中"
                bind.dnsPill.setTextColor(ctx.getColor(R.color.success))
                bind.dnsHeadline.text = "本机 DNS 拦截广告"
                bind.dnsDesc.text = "VPN 未开启，DNS-only 隧道独立生效。打开 VPN 全隧道后会自动让位给 mihomo 规则。"
            }
            switching -> {
                bind.dnsPill.text = "正在切换…"
                bind.dnsPill.setTextColor(ctx.getColor(R.color.warn))
                bind.dnsHeadline.text = "正在切换接管模式"
                bind.dnsDesc.text = "等待系统 VPN 授权或网络栈启动完成。"
            }
            else -> {
                bind.dnsPill.text = "未开启"
                bind.dnsPill.setTextColor(ctx.themeColor(MR.attr.colorOnSurfaceVariant))
                bind.dnsHeadline.text = "DNS 去广告"
                bind.dnsDesc.text = "打开右侧开关即可启用 DNS-only 接管，不需要同时开启 VPN。"
            }
        }
        // 暂停态下开关显示为关闭：点开关（on=true）会清掉 guardPaused 并恢复防护。
        val shown = Prefs.dnsOn && !paused
        if (bind.swDns.isChecked != shown) {
            val prev = bindingSwitches
            bindingSwitches = true
            bind.swDns.isChecked = shown
            bindingSwitches = prev
        }
        val ups = DnsUpStore.all()
        val cur = ups.firstOrNull { it.id == Prefs.dnsUpId } ?: ups.firstOrNull { it.url == Prefs.dnsUpstream }
        bind.dnsNow.text = "当前上游：${cur?.name ?: "自定义"} · ${Prefs.dnsUpstream}"
        val subAll = DnsSubStore.all()
        bind.dnsSubSummary.text = "过滤订阅：已启用 ${DnsSubStore.enabled().size} / ${subAll.size} 份 · 预置过滤含秋风广告规则"
    }

    // ---------------- 上游 DNS ----------------

    private fun protoLabel(url: String): String = when {
        url.startsWith("https://", true) -> "DoH"
        url.startsWith("tls://", true) -> "DoT"
        url.startsWith("quic://", true) -> "DoQ"
        else -> "UDP"
    }

    private fun paintUps() {
        if (_b == null) return
        bind.dnsList.removeAllViews()
        val ctx = requireContext()
        val inf = LayoutInflater.from(ctx)
        DnsUpStore.all().forEach { d ->
            val row = ItemDnsUpBinding.inflate(inf, bind.dnsList, false)
            val on = d.id == Prefs.dnsUpId || d.url == Prefs.dnsUpstream
            row.upName.text = d.name
            val tag = when {
                on -> "当前"
                d.preset -> "预置"
                else -> ""
            }
            row.upTag.visibility = if (tag.isEmpty()) View.GONE else View.VISIBLE
            row.upTag.text = tag
            row.upAddr.text = "${d.url} · ${protoLabel(d.url)}"
            row.upRadio.setImageResource(if (on) R.drawable.ic_radio_on else R.drawable.ic_radio_off)
            row.upRadio.imageTintList = android.content.res.ColorStateList.valueOf(
                ctx.themeColor(if (on) MR.attr.colorPrimary else MR.attr.colorOnSurfaceVariant)
            )
            row.root.setOnClickListener {
                DnsUpStore.select(d.id)
                WuadVpnService.reload(ctx)
                paintUps()
                paintHero()
                toast("已选用 ${d.name}")
            }
            row.upMore.setOnClickListener { showUpMenu(row.upMore, d) }
            bind.dnsList.addView(row.root)
        }
    }

    private fun showUpMenu(anchor: View, d: DnsUp) {
        val popup = PopupMenu(requireContext(), anchor)
        popup.menu.add(0, 1, 0, "编辑")
        popup.menu.add(0, 2, 1, "删除")
        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                1 -> showUpDialog(d)
                2 -> confirmDeleteUp(d)
            }
            true
        }
        popup.show()
    }

    private fun confirmDeleteUp(d: DnsUp) {
        val ctx = requireContext()
        if (d.preset) {
            toast("预置上游不可删除，可编辑或恢复预置")
            return
        }
        AlertDialog.Builder(ctx)
            .setTitle("删除上游")
            .setMessage("确定删除「${d.name}」？")
            .setPositiveButton("删除") { _, _ ->
                DnsUpStore.delete(d.id)
                WuadVpnService.reload(ctx)
                paintUps()
                paintHero()
                toast("已删除 ${d.name}")
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun showUpDialog(existing: DnsUp?) {
        val ctx = requireContext()
        val name = inputBox(ctx, if (existing == null) "名称（例如 家里 DoH）" else "名称", existing?.name ?: "")
        val url = inputBox(
            ctx, "地址：223.5.5.5 / https://…/dns-query / tls://…", existing?.url ?: "",
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
        )
        val box = dialogBox(ctx, listOf(name, url))
        MaterialAlertDialogBuilder(ctx)
            .setTitle(if (existing == null) "添加上游 DNS" else "编辑上游 DNS")
            .setView(box)
            .setPositiveButton(if (existing == null) "添加并选用" else "保存") { _, _ ->
                if (existing == null) {
                    val item = DnsUpStore.add(name.text.toString(), url.text.toString())
                    if (item == null) {
                        toast("地址不对")
                        return@setPositiveButton
                    }
                    DnsUpStore.select(item.id)
                    WuadVpnService.reload(ctx)
                    paintUps()
                    paintHero()
                    toast("已添加并选用 ${item.name}")
                } else {
                    if (DnsUpStore.edit(existing.id, name.text.toString(), url.text.toString())) {
                        WuadVpnService.reload(ctx)
                        paintUps()
                        paintHero()
                        toast("已保存")
                    } else {
                        toast("地址不对")
                    }
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    // ---------------- 过滤订阅 ----------------

    private fun shortUrl(url: String): String =
        url.substringAfter("://").let { if (it.length > 56) it.take(53) + "…" else it }

    private fun paintSubs() {
        if (_b == null) return
        val ctx = requireContext()
        val inf = LayoutInflater.from(ctx)
        val list = DnsSubStore.all()
        bind.subHint.text = "已启用 ${DnsSubStore.enabled().size} 份。启停后到下方「DNS 规则与更新」点更新规则合并进过滤；AdRules 默认关。"
        bind.subList.removeAllViews()
        list.forEach { d ->
            val row = ItemDnsSubBinding.inflate(inf, bind.subList, false)
            row.subName.text = d.name
            row.subTag.visibility = View.VISIBLE
            row.subTag.text = when {
                d.preset && d.enabled -> "预置 · 启用"
                d.preset -> "预置"
                d.enabled -> "启用"
                else -> "关闭"
            }
            row.subAddr.text = shortUrl(d.url)
            row.subSwitch.isChecked = d.enabled
            row.subSwitch.setOnCheckedChangeListener { _, on ->
                if (bindingSwitches) return@setOnCheckedChangeListener
                DnsSubStore.setEnabled(d.id, on)
                paintSubs()
                rules.paint()
                paintHero()
                toast("${d.name} 已${if (on) "启用" else "停用"}")
            }
            row.subMore.setOnClickListener { showSubMenu(row.subMore, d) }
            bind.subList.addView(row.root)
        }
    }

    private fun showSubMenu(anchor: View, d: DnsSub) {
        val popup = PopupMenu(requireContext(), anchor)
        popup.menu.add(0, 1, 0, "编辑")
        popup.menu.add(0, 2, 1, "删除")
        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                1 -> showSubDialog(d)
                2 -> confirmDeleteSub(d)
            }
            true
        }
        popup.show()
    }

    private fun confirmDeleteSub(d: DnsSub) {
        val ctx = requireContext()
        if (d.preset) {
            toast("预置只能停用，不能删")
            return
        }
        AlertDialog.Builder(ctx)
            .setTitle("删除过滤订阅")
            .setMessage("确定删除「${d.name}」？")
            .setPositiveButton("删除") { _, _ ->
                DnsSubStore.delete(d.id)
                paintSubs()
                rules.paint()
                paintHero()
                toast("已删除 ${d.name}")
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun showSubDialog(existing: DnsSub?) {
        val ctx = requireContext()
        val name = inputBox(ctx, "名称（例如 AdRules）", existing?.name ?: "")
        val url = inputBox(
            ctx, "https://… 域名列表 / hosts / ||domain^", existing?.url ?: "",
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
        )
        val box = dialogBox(ctx, listOf(name, url))
        MaterialAlertDialogBuilder(ctx)
            .setTitle(if (existing == null) "添加过滤订阅" else "编辑过滤订阅")
            .setView(box)
            .setPositiveButton(if (existing == null) "添加" else "保存") { _, _ ->
                if (existing == null) {
                    val item = DnsSubStore.add(name.text.toString(), url.text.toString())
                    if (item == null) {
                        toast("得是 http/https 订阅地址")
                        return@setPositiveButton
                    }
                    paintSubs()
                    rules.paint()
                    paintHero()
                    toast("已添加，点「DNS 规则与更新」里的更新规则才会拉名单")
                } else {
                    if (DnsSubStore.edit(existing.id, name.text.toString(), url.text.toString())) {
                        paintSubs()
                        rules.paint()
                        toast("已保存")
                    } else {
                        toast("地址不对（需 http/https）")
                    }
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    // ---------------- 自定义规则 ----------------

    private fun paintCustom() {
        if (_b == null) return
        val blocks = Prefs.lines(Prefs.customBlock)
        val allows = Prefs.lines(Prefs.customAllow)
        bind.customBlockSub.text = previewLines(blocks)
        bind.customAllowSub.text = previewLines(allows)
    }

    private fun previewLines(list: List<String>): String {
        if (list.isEmpty()) return "未设置 · 点击编辑"
        return "${list.size} 个 · " + list.take(2).joinToString("、") + if (list.size > 2) " …" else ""
    }

    private fun showCustomDialog(block: Boolean) {
        val ctx = requireContext()
        val box = EditText(ctx).apply {
            hint = if (block) "拦截域名，一行一个" else "放行域名（优先于订阅名单），一行一个"
            setText(if (block) Prefs.customBlock else Prefs.customAllow)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            gravity = android.view.Gravity.TOP
            minLines = 5
            setBackgroundResource(R.drawable.bg_input)
            setTextColor(themeColor(MR.attr.colorOnSurface))
            setHintTextColor(themeColor(MR.attr.colorOnSurfaceVariant))
            textSize = 15f
            setPadding(dp(14), dp(12), dp(14), dp(12))
        }
        val wrapper = LinearLayout(ctx).apply {
            setPadding(dp(22), dp(8), dp(22), dp(4))
            addView(box, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        }
        MaterialAlertDialogBuilder(ctx)
            .setTitle(if (block) "编辑拦截域名" else "编辑放行域名")
            .setView(wrapper)
            .setPositiveButton("保存") { _, _ ->
                RuleStore.init(ctx)
                val text = box.text.toString()
                // 同时传入另一份当前值，避免互相覆盖；replaceCustomDnsFromText 会回写 Prefs 并走 DnsRuleSync。
                if (block) {
                    RuleStore.replaceCustomDnsFromText(text, Prefs.customAllow)
                } else {
                    RuleStore.replaceCustomDnsFromText(Prefs.customBlock, text)
                }
                paintCustom()
                rules.paint()
                toast("自定义域名已保存")
            }
            .setNegativeButton("取消", null)
            .show()
    }

    // ---------------- 对话框工具 ----------------

    private fun inputBox(ctx: android.content.Context, hint: String, value: String, inputType: Int = InputType.TYPE_CLASS_TEXT): EditText =
        EditText(ctx).apply {
            this.hint = hint
            setText(value)
            this.inputType = inputType
            setSingleLine(true)
            setBackgroundResource(R.drawable.bg_input)
            setTextColor(themeColor(MR.attr.colorOnSurface))
            setHintTextColor(themeColor(MR.attr.colorOnSurfaceVariant))
            textSize = 15f
            setPadding(dp(14), dp(12), dp(14), dp(12))
        }

    private fun dialogBox(ctx: android.content.Context, fields: List<View>): LinearLayout =
        LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(8), dp(22), dp(4))
            fields.forEachIndexed { i, v ->
                addView(v, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = if (i == 0) dp(8) else dp(10)
                })
            }
        }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
    private fun toast(s: String) = Toast.makeText(requireContext(), s, Toast.LENGTH_SHORT).show()
}
