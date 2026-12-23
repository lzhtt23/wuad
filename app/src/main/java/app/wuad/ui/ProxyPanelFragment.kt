package app.wuad.ui

import android.content.Context
import android.graphics.Rect
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.view.HapticFeedbackConstants
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import app.wuad.R
import app.wuad.core.MihomoApi
import app.wuad.core.MihomoEngine
import app.wuad.core.Prefs
import app.wuad.core.ProxyGroup
import app.wuad.core.ProxyNode
import app.wuad.databinding.FragProxyBinding
import app.wuad.databinding.ItemProxyNodeBinding
import com.google.android.material.R as MR

/**
 * FlClash 风格「代理」页：顶栏胶囊工具条（搜索 / 定位 / 一键测速）+ 圆形溢出菜单、横向分组胶囊、
 * 两列节点卡片网格（名称/类型/延迟/SelectionBadge 勾），点击节点乐观切换（去抖、失败回滚、无成功 Toast），
 * 卡片按压为 ink 墨迹 + Haptic + Sparkle（PressFeedbackLayout），点击延迟单独测速。
 */
class ProxyPanelFragment : Fragment(), NetworkAware {
    private var _b: FragProxyBinding? = null
    private val bind get() = _b!!

    private val adapter = NodeAdapter()
    private var groups: List<ProxyGroup> = emptyList()
    private var selectedKey = "PROXY"
    private var query = ""
    private var sortMode = SORT_DEFAULT
    private var hideTimeout = false
    private var loading = false
    private var refreshQueued = false
    private var searchOpen = false

    // 乐观选择：groupKey -> 立即显示/提交的节点名；待内核确认后由刷新结果替换。
    private val optimisticNow = HashMap<String, String>()
    private val pickSeqByGroup = HashMap<String, Int>()
    private val pickRunnables = HashMap<String, Runnable>()
    private var pickSeq = 0
    private val pickHandler = Handler(Looper.getMainLooper())

    // 一键测速全部节点
    private var isTestingAll = false
    private var testingKey = ""

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _b = FragProxyBinding.inflate(inflater, container, false)
        return bind.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        bind.nodeGrid.layoutManager = GridLayoutManager(requireContext(), 2)
        bind.nodeGrid.adapter = adapter
        bind.nodeGrid.addItemDecoration(GridSpacing(dp(6)))
        bind.nodeGrid.setHasFixedSize(false)

        adapter.onPick = { key, name -> pick(key, name) }
        adapter.onDelay = { name -> testOne(name) }

        bind.btnSearch.setOnClickListener { toggleSearch() }
        bind.btnLocate.setOnClickListener { locateCurrent() }
        bind.btnTestAll.setOnClickListener { testGroupDelay() }
        bind.btnMore.setOnClickListener { showOverflow() }
        bind.searchBox.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable?) {
                query = s?.toString()?.trim().orEmpty()
                applyFilter()
            }
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
        })
        selectedKey = if (Prefs.mode == "global") "GLOBAL" else "PROXY"
        resetTestUi()
        refreshGroups()
    }

    override fun onResume() {
        super.onResume()
        refreshGroups()
    }

    override fun onNetworkChanged() {
        refreshGroups()
    }

    override fun onDestroyView() {
        pickHandler.removeCallbacksAndMessages(null)
        pickRunnables.clear()
        pickSeqByGroup.clear()
        optimisticNow.clear()
        isTestingAll = false
        testingKey = ""
        _b = null
        super.onDestroyView()
    }

    // ---------- 数据 ----------

    private fun refreshGroups() {
        if (_b == null) return
        if (loading) {
            refreshQueued = true
            return
        }
        loading = true
        if (groups.isEmpty()) bind.groupInfo.text = "正在读取节点…"
        Thread {
            val list = try { MihomoApi.proxyGroups() } catch (_: Exception) { emptyList() }
            Handler(Looper.getMainLooper()).post {
                loading = false
                if (_b == null) return@post
                groups = list
                // 已落地的乐观值让位于内核刷新结果；仍有在途切换的分组保留乐观值直到其结果返回。
                optimisticNow.keys.toList().forEach { key ->
                    if (!pickSeqByGroup.containsKey(key)) optimisticNow.remove(key)
                }
                if (groups.none { it.key == selectedKey }) {
                    selectedKey = groups.firstOrNull { it.key == "PROXY" }?.key
                        ?: groups.firstOrNull()?.key.orEmpty()
                }
                rebuildChips()
                applyFilter()
                if (refreshQueued) {
                    refreshQueued = false
                    refreshGroups()
                }
            }
        }.start()
    }

    private fun currentGroup(): ProxyGroup? =
        groups.firstOrNull { it.key == selectedKey } ?: groups.firstOrNull()

    private fun shownNowOf(g: ProxyGroup): String = optimisticNow[g.key] ?: g.now

    private fun rebuildChips() {
        val ctx = requireContext()
        bind.groupChips.removeAllViews()
        groups.forEach { g ->
            val chip = TextView(ctx).apply {
                text = g.name
                textSize = 15f
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                setTextColor(ContextCompat.getColorStateList(ctx, R.color.chip_text))
                background = ContextCompat.getDrawable(ctx, R.drawable.bg_group_chip)
                isSelected = g.key == selectedKey
                setPadding(dp(16), dp(9), dp(16), dp(9))
                isAllCaps = false
                contentDescription = "分组 ${g.name}"
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = dp(8) }
                setOnClickListener {
                    if (selectedKey != g.key) {
                        performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                        selectedKey = g.key
                        rebuildChips()
                        applyFilter()
                    }
                }
            }
            bind.groupChips.addView(chip)
        }
        bind.groupChips.post {
            if (_b == null) return@post
            // 让选中的分组胶囊滚动到可见区域
            val idx = groups.indexOfFirst { it.key == selectedKey }
            val child = bind.groupChips.getChildAt(idx)
            if (child != null) {
                val parent = bind.groupChips.parent as? android.widget.HorizontalScrollView
                parent?.smoothScrollTo((child.left - dp(20)).coerceAtLeast(0), 0)
            }
        }
    }

    private fun applyFilter() {
        if (_b == null) return
        val g = currentGroup()
        if (g == null) {
            adapter.submit(emptyList(), "", "", false)
            bind.groupInfo.text = ""
            showEmpty(true, "还没有代理节点", "去「配置」添加订阅后即可选择节点。")
            return
        }
        var list = g.nodes.filter { query.isBlank() || it.name.contains(query, ignoreCase = true) }
        if (hideTimeout) list = list.filter { it.delay >= 0 }
        list = when (sortMode) {
            SORT_DELAY -> list.sortedWith(
                compareBy<ProxyNode>({ if (it.delay > 0) it.delay else Int.MAX_VALUE }, { it.name.lowercase() })
            )
            SORT_NAME -> list.sortedBy { it.name.lowercase() }
            else -> list
        }
        val shownNow = shownNowOf(g)
        val testing = isTestingAll && g.key == testingKey
        adapter.submit(list, shownNow, g.key, testing)
        val parts = ArrayList<String>()
        parts.add("${g.name} · ${list.size} 个节点")
        if (shownNow.isNotBlank()) parts.add("当前 $shownNow")
        if (query.isNotBlank()) parts.add("搜索「$query」")
        if (hideTimeout) parts.add("已隐藏超时")
        if (testing) parts.add("正在测试全部节点延迟…")
        bind.groupInfo.text = parts.joinToString(" · ")
        if (list.isEmpty()) {
            when {
                g.nodes.isEmpty() -> showEmpty(
                    true, "还没有代理节点",
                    if (Prefs.dnsOn) "去「配置」添加订阅；当前 DNS-only 仍可正常拦截广告。" else "去「配置」添加订阅后即可选择节点。"
                )
                query.isNotBlank() -> showEmpty(true, "没有匹配的节点", "换个关键词，或清空搜索框查看全部节点。")
                else -> showEmpty(true, "已隐藏超时节点", "在右上角菜单关闭「隐藏超时节点」，或重新测试延迟。")
            }
        } else {
            showEmpty(false, "", "")
        }
    }

    private fun showEmpty(show: Boolean, title: String, desc: String) {
        bind.proxyEmpty.visibility = if (show) View.VISIBLE else View.GONE
        bind.nodeGrid.visibility = if (show) View.GONE else View.VISIBLE
        if (show) {
            bind.emptyTitle.text = title
            bind.emptyDesc.text = desc
        }
    }

    // ---------- 交互 ----------

    private fun toggleSearch() {
        searchOpen = !searchOpen
        bind.searchBox.visibility = if (searchOpen) View.VISIBLE else View.GONE
        val imm = requireContext().getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        if (searchOpen) {
            bind.searchBox.requestFocus()
            bind.searchBox.postDelayed({ imm?.showSoftInput(bind.searchBox, InputMethodManager.SHOW_IMPLICIT) }, 120)
        } else {
            if (query.isNotEmpty()) {
                bind.searchBox.setText("")
            }
            imm?.hideSoftInputFromWindow(bind.searchBox.windowToken, 0)
            bind.searchBox.clearFocus()
        }
    }

    private fun locateCurrent() {
        val g = currentGroup()
        if (g == null) {
            toast("还没有代理节点")
            return
        }
        val now = shownNowOf(g).ifBlank { g.nodes.firstOrNull { it.now }?.name.orEmpty() }
        val pos = adapter.positionOf(now)
        if (pos >= 0) {
            (bind.nodeGrid.layoutManager as? GridLayoutManager)?.scrollToPositionWithOffset(pos, dp(8))
            toast("已定位到 ${if (now.isNotBlank()) now else "当前节点"}")
        } else {
            toast(if (now.isBlank()) "当前分组没有已选节点" else "当前节点不在筛选结果里")
        }
    }

    /**
     * FlClash `changeProxyDebounce` + 乐观更新：
     * 1) 立刻把分组选中名切到 [name]（徽标/当前文案同步、无等待），并去抖约 100ms 合并快速连点；
     * 2) 后台调用 `selectInGroup`，仅接受该分组最新一次请求的结果（旧结果丢弃）；
     * 3) 成功：不弹 Toast，刷新内核分组；VPN 未运行仅提示「已记下 X，启动 VPN 后生效」；
     * 4) 失败：撤销乐观值回滚到原选中节点并提示「切换失败：X」。
     */
    private fun pick(groupKey: String, name: String) {
        val g = groups.firstOrNull { it.key == groupKey } ?: return
        val shownNow = optimisticNow[groupKey] ?: g.now
        if (shownNow == name) return
        val seq = ++pickSeq
        pickSeqByGroup[groupKey] = seq
        optimisticNow[groupKey] = name
        applyFilter()

        pickRunnables.remove(groupKey)?.let { pickHandler.removeCallbacks(it) }
        val run = Runnable {
            pickRunnables.remove(groupKey)
            Thread({
                val ok = try { MihomoApi.selectInGroup(groupKey, name) } catch (_: Exception) { false }
                Handler(Looper.getMainLooper()).post {
                    if (pickSeqByGroup[groupKey] != seq) return@post
                    pickSeqByGroup.remove(groupKey)
                    if (_b == null) return@post
                    if (ok) {
                        if (!MihomoEngine.running) toast("已记下 $name，启动 VPN 后生效")
                        refreshGroups()
                    } else {
                        optimisticNow.remove(groupKey)
                        applyFilter()
                        toast("切换失败：$name")
                        refreshGroups()
                    }
                }
            }, "proxy-pick").start()
        }
        pickRunnables[groupKey] = run
        pickHandler.postDelayed(run, PICK_DEBOUNCE_MS)
    }

    private fun testOne(name: String) {
        if (!MihomoEngine.running) {
            toast("VPN 没开，先在仪表盘打开 VPN 全隧道再测速")
            return
        }
        Thread {
            val d = try { MihomoApi.delay(name) } catch (_: Exception) { -1 }
            Handler(Looper.getMainLooper()).post {
                if (_b == null) return@post
                adapter.updateDelay(name, d)
            }
        }.start()
    }

    private fun resetTestUi() {
        if (_b == null) return
        bind.btnTestAll.isEnabled = true
        bind.btnTestAll.alpha = 1f
        bind.testProgress.visibility = View.GONE
    }

    /** 顶栏一键测速：测试当前分组全部节点延迟。 */
    private fun testGroupDelay() {
        if (isTestingAll) return
        val g = currentGroup()
        if (g == null || g.nodes.isEmpty()) {
            toast("当前分组没有节点")
            return
        }
        if (!MihomoEngine.running) {
            toast("VPN 没开，先在仪表盘打开 VPN 全隧道再测速")
            return
        }
        bind.btnTestAll.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
        val key = g.key
        isTestingAll = true
        testingKey = key
        bind.btnTestAll.isEnabled = false
        bind.btnTestAll.alpha = 0.2f
        bind.testProgress.visibility = View.VISIBLE
        applyFilter()
        Thread({
            val map = try { MihomoApi.groupDelay(key) } catch (_: Exception) { emptyMap() }
            Handler(Looper.getMainLooper()).post {
                isTestingAll = false
                testingKey = ""
                if (_b == null) return@post
                resetTestUi()
                if (map.isEmpty()) {
                    toast("测速失败：内核没响应")
                } else if (currentGroup()?.key == key) {
                    adapter.applyDelays(map)
                }
                applyFilter()
            }
        }, "proxy-delay-all").start()
    }

    private fun showOverflow() {
        val popup = PopupMenu(requireContext(), bind.btnMore)
        val m = popup.menu
        m.add(0, MENU_SORT_DEFAULT, 0, "排序：默认").apply { isCheckable = true; isChecked = sortMode == SORT_DEFAULT }
        m.add(0, MENU_SORT_DELAY, 1, "排序：延迟").apply { isCheckable = true; isChecked = sortMode == SORT_DELAY }
        m.add(0, MENU_SORT_NAME, 2, "排序：名称").apply { isCheckable = true; isChecked = sortMode == SORT_NAME }
        m.add(0, MENU_HIDE_TIMEOUT, 3, "隐藏超时节点").apply { isCheckable = true; isChecked = hideTimeout }
        m.add(0, MENU_DELAY_GROUP, 4, "测试当前组延迟")
        m.add(0, MENU_REFRESH, 5, "刷新节点")
        m.add(0, MENU_ALL_NODES, 6, "全部节点页")
        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                MENU_SORT_DEFAULT -> { sortMode = SORT_DEFAULT; applyFilter() }
                MENU_SORT_DELAY -> { sortMode = SORT_DELAY; applyFilter() }
                MENU_SORT_NAME -> { sortMode = SORT_NAME; applyFilter() }
                MENU_HIDE_TIMEOUT -> { hideTimeout = !hideTimeout; applyFilter() }
                MENU_DELAY_GROUP -> testGroupDelay()
                MENU_REFRESH -> refreshGroups()
                MENU_ALL_NODES -> startActivity(android.content.Intent(requireContext(), NodesActivity::class.java))
            }
            true
        }
        popup.show()
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
    private fun toast(s: String) = Toast.makeText(requireContext(), s, Toast.LENGTH_SHORT).show()

    // ---------- 网格间距 ----------

    private class GridSpacing(private val half: Int) : RecyclerView.ItemDecoration() {
        override fun getItemOffsets(outRect: Rect, view: View, parent: RecyclerView, state: RecyclerView.State) {
            outRect.set(half, half, half, half)
        }
    }

    // ---------- 适配器 ----------

    private class NodeAdapter : RecyclerView.Adapter<NodeAdapter.VH>() {
        private var rows: List<ProxyNode> = emptyList()
        private var now: String = ""
        private var groupKey: String = "PROXY"
        private var testing: Boolean = false
        var onPick: (String, String) -> Unit = { _, _ -> }
        var onDelay: (String) -> Unit = {}

        fun submit(v: List<ProxyNode>, nowName: String, key: String, testingNow: Boolean) {
            rows = v
            now = nowName
            groupKey = key
            testing = testingNow
            notifyDataSetChanged()
        }

        fun positionOf(name: String): Int {
            if (name.isBlank()) return -1
            return rows.indexOfFirst { it.name == name }
        }

        fun updateDelay(name: String, d: Int) {
            val i = rows.indexOfFirst { it.name == name }
            if (i < 0) return
            rows[i].delay = d
            notifyItemChanged(i)
        }

        fun applyDelays(map: Map<String, Int>) {
            var changed = false
            rows.forEach { n ->
                val d = map[n.name] ?: return@forEach
                if (n.delay != d) {
                    n.delay = d
                    changed = true
                }
            }
            if (changed) notifyDataSetChanged()
        }

        override fun getItemCount(): Int = rows.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
            VH(ItemProxyNodeBinding.inflate(LayoutInflater.from(parent.context), parent, false))

        override fun onBindViewHolder(holder: VH, position: Int) {
            val n = rows[position]
            val ctx = holder.itemView.context
            // FlClash 选中完全以分组当前选中名为准（含乐观值），不整卡变色。
            val selected = if (now.isNotBlank()) n.name == now else n.now
            holder.b.nodeName.text = n.name
            holder.b.nodeType.text = n.type.ifBlank { "代理" }
            holder.b.nodeCheck.visibility = if (selected) View.VISIBLE else View.GONE
            val pendingDelay = testing && n.delay <= 0
            holder.b.nodeDelay.text = when {
                pendingDelay -> "测速中…"
                n.delay > 0 -> "${n.delay} ms"
                n.delay < 0 -> "超时"
                else -> "测速"
            }
            holder.b.nodeDelay.setTextColor(
                when {
                    pendingDelay -> ctx.themeColor(MR.attr.colorOnSurfaceVariant)
                    n.delay in 1..200 -> ctx.getColor(R.color.success)
                    n.delay > 200 -> ctx.getColor(R.color.warn)
                    n.delay < 0 -> ctx.getColor(R.color.danger)
                    else -> ctx.themeColor(MR.attr.colorOnSurfaceVariant)
                }
            )
            holder.itemView.setOnClickListener { onPick(groupKey, n.name) }
            holder.b.nodeDelay.setOnClickListener {
                onDelay(n.name)
            }
        }

        class VH(val b: ItemProxyNodeBinding) : RecyclerView.ViewHolder(b.root)
    }

    companion object {
        private const val SORT_DEFAULT = 0
        private const val SORT_DELAY = 1
        private const val SORT_NAME = 2
        private const val MENU_SORT_DEFAULT = 1
        private const val MENU_SORT_DELAY = 2
        private const val MENU_SORT_NAME = 3
        private const val MENU_HIDE_TIMEOUT = 4
        private const val MENU_DELAY_GROUP = 5
        private const val MENU_REFRESH = 6
        private const val MENU_ALL_NODES = 7
        private const val PICK_DEBOUNCE_MS = 100L
    }
}
