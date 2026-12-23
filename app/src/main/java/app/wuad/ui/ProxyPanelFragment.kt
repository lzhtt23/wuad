package app.wuad.ui

import android.content.Context
import android.graphics.Rect
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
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
 * FlClash 风格「代理」页：顶栏胶囊工具条（搜索/定位）+ 圆形溢出菜单、横向分组胶囊、
 * 两列节点卡片网格（名称/类型/延迟/选中勾），点击切换节点、点击延迟单测、菜单测整组延迟。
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
    private var searchOpen = false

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
        _b = null
        super.onDestroyView()
    }

    // ---------- 数据 ----------

    private fun refreshGroups() {
        if (_b == null || loading) return
        loading = true
        if (groups.isEmpty()) bind.groupInfo.text = "正在读取节点…"
        Thread {
            val list = try { MihomoApi.proxyGroups() } catch (_: Exception) { emptyList() }
            Handler(Looper.getMainLooper()).post {
                loading = false
                if (_b == null) return@post
                groups = list
                if (groups.none { it.key == selectedKey }) {
                    selectedKey = groups.firstOrNull { it.key == "PROXY" }?.key
                        ?: groups.firstOrNull()?.key.orEmpty()
                }
                rebuildChips()
                applyFilter()
            }
        }.start()
    }

    private fun currentGroup(): ProxyGroup? =
        groups.firstOrNull { it.key == selectedKey } ?: groups.firstOrNull()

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
            adapter.submit(emptyList(), "", "")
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
        adapter.submit(list, g.now, g.key)
        val parts = ArrayList<String>()
        parts.add("${g.name} · ${list.size} 个节点")
        if (g.now.isNotBlank()) parts.add("当前 ${g.now}")
        if (query.isNotBlank()) parts.add("搜索「$query」")
        if (hideTimeout) parts.add("已隐藏超时")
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
        val now = g.now.ifBlank { g.nodes.firstOrNull { it.now }?.name.orEmpty() }
        val pos = adapter.positionOf(now)
        if (pos >= 0) {
            (bind.nodeGrid.layoutManager as? GridLayoutManager)?.scrollToPositionWithOffset(pos, dp(8))
            toast("已定位到 ${if (now.isNotBlank()) now else "当前节点"}")
        } else {
            toast(if (now.isBlank()) "当前分组没有已选节点" else "当前节点不在筛选结果里")
        }
    }

    private fun pick(groupKey: String, name: String) {
        Thread {
            val ok = try { MihomoApi.selectInGroup(groupKey, name) } catch (_: Exception) { false }
            Handler(Looper.getMainLooper()).post {
                if (_b == null) return@post
                val msg = when {
                    !ok -> "切换失败：$name"
                    MihomoEngine.running -> "已切到 $name"
                    else -> "已记下 $name，启动 VPN 后生效"
                }
                toast(msg)
                refreshGroups()
            }
        }.start()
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

    private fun testGroupDelay() {
        val g = currentGroup() ?: return
        if (!MihomoEngine.running) {
            toast("VPN 没开，先在仪表盘打开 VPN 全隧道再测速")
            return
        }
        val key = g.key
        bind.groupInfo.text = "正在测试 ${g.name} 延迟…"
        Thread {
            val map = try { MihomoApi.groupDelay(key) } catch (_: Exception) { emptyMap() }
            Handler(Looper.getMainLooper()).post {
                if (_b == null) return@post
                if (map.isEmpty()) {
                    toast("测速失败：内核没响应")
                } else {
                    adapter.applyDelays(map)
                    toast("测速结束")
                }
                applyFilter()
            }
        }.start()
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
        var onPick: (String, String) -> Unit = { _, _ -> }
        var onDelay: (String) -> Unit = {}

        fun submit(v: List<ProxyNode>, nowName: String, key: String) {
            rows = v
            now = nowName
            groupKey = key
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
            val selected = n.now || (now.isNotBlank() && n.name == now)
            holder.b.nodeName.text = n.name
            holder.b.nodeType.text = n.type.ifBlank { "代理" }
            holder.b.nodeCheck.visibility = if (selected) View.VISIBLE else View.GONE
            holder.b.nodeDelay.text = when {
                n.delay > 0 -> "${n.delay} ms"
                n.delay < 0 -> "超时"
                else -> "测速"
            }
            holder.b.nodeDelay.setTextColor(
                when {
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
    }
}
