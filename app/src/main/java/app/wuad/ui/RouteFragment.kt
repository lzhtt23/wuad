package app.wuad.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import app.wuad.R
import app.wuad.core.MihomoApi
import app.wuad.core.MihomoEngine
import app.wuad.core.SubFetch
import app.wuad.core.SubItem
import app.wuad.core.SubStore
import app.wuad.databinding.FragRouteBinding
import app.wuad.databinding.ItemConfigCardBinding
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import com.google.android.material.R as MR

/**
 * FlClash 风格「配置」页：远程配置卡片列表（名称 / 到期徽标 / 流量或「远程」/ 相对更新时间 / 当前勾选 / 更新转圈）。
 * 顶栏：排序与批量更新、资源、添加；卡片点击设为主配置，长按更新 / 编辑 / 复制 / 置顶 / 删除。
 */
class RouteFragment : Fragment(), NetworkAware {
    private var _b: FragRouteBinding? = null
    private val bind get() = _b!!
    private val adapter = ConfigAdapter()
    private val updating = HashSet<String>()
    private var sortMode = SORT_DEFAULT
    private var busyAll = false

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _b = FragRouteBinding.inflate(inflater, container, false)
        return bind.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        SubStore.init(requireContext())
        bind.configList.layoutManager = LinearLayoutManager(requireContext())
        bind.configList.adapter = adapter
        adapter.onClick = { id -> setPrimary(id) }
        adapter.onLongClick = { item -> showItemMenu(item) }
        bind.btnAdd.setOnClickListener { showAddDialog() }
        bind.btnSort.setOnClickListener { showSortDialog() }
        bind.btnResources.setOnClickListener { startActivity(Intent(requireContext(), ResourcesActivity::class.java)) }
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
        val all = try { SubStore.all() } catch (_: Exception) { emptyList() }
        val sorted = when (sortMode) {
            SORT_NAME -> all.sortedBy { it.name.lowercase() }
            SORT_UPDATED -> all.sortedWith(compareByDescending<SubItem> { it.updatedAt }.thenBy { it.name.lowercase() })
            else -> all
        }
        val primaryId = all.firstOrNull()?.id.orEmpty()
        adapter.submit(sorted, primaryId, updating, busyAll)
        val empty = sorted.isEmpty()
        bind.cfgEmpty.visibility = if (empty) View.VISIBLE else View.GONE
        bind.configList.visibility = if (empty) View.GONE else View.VISIBLE
    }

    private fun setPrimary(id: String) {
        Thread {
            val ok = try { SubStore.setPrimary(id) } catch (_: Exception) { false }
            if (ok && MihomoEngine.running) {
                try { MihomoApi.updateSub() } catch (_: Exception) {}
            }
            Handler(Looper.getMainLooper()).post {
                if (_b == null) return@post
                refresh()
                toast(if (ok) "已设为当前配置" else "切换失败")
            }
        }.start()
    }

    private fun updateOne(item: SubItem) {
        if (updating.contains(item.id)) return
        updating.add(item.id)
        refresh()
        Thread {
            val n = try { SubFetch.pull(item) } catch (_: Exception) { -1 }
            if (n >= 0 && MihomoEngine.running) {
                try { MihomoApi.updateSub() } catch (_: Exception) {}
            }
            Handler(Looper.getMainLooper()).post {
                updating.remove(item.id)
                if (_b == null) return@post
                refresh()
                toast(if (n >= 0) "已更新 ${item.name}（$n 个节点）" else "更新失败：${item.name}")
            }
        }.start()
    }

    private fun updateAll() {
        if (busyAll) return
        val all = try { SubStore.all() } catch (_: Exception) { emptyList() }
        if (all.isEmpty()) {
            toast("还没有配置")
            return
        }
        busyAll = true
        updating.addAll(all.map { it.id })
        refresh()
        Thread {
            var ok = 0
            all.forEach { item ->
                val n = try { SubFetch.pull(item) } catch (_: Exception) { -1 }
                if (n >= 0) ok++
            }
            if (ok > 0 && MihomoEngine.running) {
                try { MihomoApi.updateSub() } catch (_: Exception) {}
            }
            Handler(Looper.getMainLooper()).post {
                busyAll = false
                updating.clear()
                if (_b == null) return@post
                refresh()
                toast("更新完成：$ok/${all.size} 个配置")
            }
        }.start()
    }

    private fun showSortDialog() {
        val items = arrayOf("按名称排序", "按更新时间排序（最新在前）", "恢复默认顺序（添加顺序）", "更新全部配置")
        AlertDialog.Builder(requireContext())
            .setTitle("排序与管理")
            .setItems(items) { _, which ->
                when (which) {
                    0 -> { sortMode = SORT_NAME; refresh() }
                    1 -> { sortMode = SORT_UPDATED; refresh() }
                    2 -> { sortMode = SORT_DEFAULT; refresh() }
                    3 -> updateAll()
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun showItemMenu(item: SubItem) {
        val items = arrayOf("更新此配置", "编辑名称与 URL", "复制订阅链接", "设为主配置（置顶）", "删除")
        AlertDialog.Builder(requireContext())
            .setTitle(item.name)
            .setItems(items) { _, which ->
                when (which) {
                    0 -> updateOne(item)
                    1 -> showEditDialog(item)
                    2 -> copyLink(item.url)
                    3 -> setPrimary(item.id)
                    4 -> confirmDelete(item)
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun copyLink(url: String) {
        val cm = requireContext().getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        cm?.setPrimaryClip(ClipData.newPlainText("kdclash 订阅链接", url))
        toast("订阅链接已复制")
    }

    private fun confirmDelete(item: SubItem) {
        AlertDialog.Builder(requireContext())
            .setTitle("删除配置")
            .setMessage("确定删除「${item.name}」？")
            .setPositiveButton("删除") { _, _ ->
                Thread {
                    try { SubStore.delete(item.id) } catch (_: Exception) {}
                    if (MihomoEngine.running) {
                        try { MihomoApi.updateSub() } catch (_: Exception) {}
                    }
                    Handler(Looper.getMainLooper()).post {
                        if (_b == null) return@post
                        refresh()
                        toast("已删除 ${item.name}")
                    }
                }.start()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun showAddDialog() {
        val ctx = requireContext()
        val name = inputBox(ctx, "名称（例如 主力）", "")
        val url = inputBox(ctx, "订阅地址 https://…", "", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
        val box = dialogBox(ctx, listOf(name, url))
        AlertDialog.Builder(ctx)
            .setTitle("添加配置")
            .setView(box)
            .setPositiveButton("添加") { _, _ ->
                val item = SubStore.add(name.text.toString(), url.text.toString())
                if (item == null) {
                    toast("订阅得是 http/https 地址")
                    return@setPositiveButton
                }
                refresh()
                toast("已添加 ${item.name}，长按卡片可更新")
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun showEditDialog(item: SubItem) {
        val ctx = requireContext()
        val name = inputBox(ctx, "名称", item.name)
        val url = inputBox(ctx, "订阅地址", item.url, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
        val box = dialogBox(ctx, listOf(name, url))
        AlertDialog.Builder(ctx)
            .setTitle("编辑配置")
            .setView(box)
            .setPositiveButton("保存") { _, _ ->
                if (SubStore.edit(item.id, name.text.toString(), url.text.toString())) {
                    if (MihomoEngine.running) {
                        try { MihomoApi.updateSub() } catch (_: Exception) {}
                    }
                    refresh()
                    toast("已保存")
                } else {
                    toast("订阅地址得是 http/https")
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun inputBox(ctx: Context, hint: String, value: String, inputType: Int = InputType.TYPE_CLASS_TEXT): EditText =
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

    private fun dialogBox(ctx: Context, fields: List<EditText>): LinearLayout =
        LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(8), dp(22), dp(4))
            fields.forEachIndexed { i, e ->
                addView(e, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = if (i == 0) dp(8) else dp(10)
                })
            }
        }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
    private fun toast(s: String) = Toast.makeText(requireContext(), s, Toast.LENGTH_SHORT).show()

    // ---------- 适配器 ----------

    private class ConfigAdapter : RecyclerView.Adapter<ConfigAdapter.VH>() {
        private var rows: List<SubItem> = emptyList()
        private var primaryId: String = ""
        private var updating: Set<String> = emptySet()
        private var busyAll = false
        var onClick: (String) -> Unit = {}
        var onLongClick: (SubItem) -> Unit = {}

        fun submit(v: List<SubItem>, primaryId: String, updating: Set<String>, busyAll: Boolean) {
            rows = v
            this.primaryId = primaryId
            this.updating = updating.toSet()
            this.busyAll = busyAll
            notifyDataSetChanged()
        }

        override fun getItemCount(): Int = rows.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
            VH(ItemConfigCardBinding.inflate(LayoutInflater.from(parent.context), parent, false))

        override fun onBindViewHolder(holder: VH, position: Int) {
            val item = rows[position]
            val ctx = holder.itemView.context
            holder.b.cfgName.text = item.name
            holder.b.cfgSub.text = subLine(item)
            holder.b.cfgTime.text = relativeTime(item.updatedAt)
            val loading = busyAll || updating.contains(item.id)
            val primary = item.id == primaryId
            holder.b.cfgLoading.visibility = if (loading) View.VISIBLE else View.GONE
            holder.b.cfgCheck.visibility = if (!loading && primary) View.VISIBLE else View.GONE
            if (item.expireAt > 0) {
                holder.b.cfgExpire.visibility = View.VISIBLE
                holder.b.cfgExpire.text = dateOf(item.expireAt)
            } else {
                holder.b.cfgExpire.visibility = View.GONE
            }
            holder.itemView.setOnClickListener { onClick(item.id) }
            holder.itemView.setOnLongClickListener {
                onLongClick(item)
                true
            }
        }

        private fun subLine(item: SubItem): String {
            if (item.totalBytes > 0) {
                return "${fmtBytes(item.usedBytes)} / ${fmtBytes(item.totalBytes)}"
            }
            return "远程"
        }

        class VH(val b: ItemConfigCardBinding) : RecyclerView.ViewHolder(b.root)

        companion object {
            fun fmtBytes(b: Long): String {
                if (b <= 0) return "0 B"
                val gb = b / 1073741824.0
                if (gb >= 1.0) return trim(gb) + "GB"
                val mb = b / 1048576.0
                if (mb >= 1.0) return trim(mb) + "MB"
                val kb = b / 1024.0
                if (kb >= 1.0) return trim(kb) + "KB"
                return "$b B"
            }

            private fun trim(v: Double): String =
                if (v >= 100) String.format(Locale.US, "%.0f", v)
                else String.format(Locale.US, "%.1f", v).removeSuffix(".0")

            fun relativeTime(ts: Long): String {
                if (ts <= 0) return "从未更新"
                val diff = System.currentTimeMillis() - ts
                if (diff < 0) return "刚刚"
                val min = diff / 60000
                return when {
                    min < 1 -> "刚刚"
                    min < 60 -> "$min 分钟前"
                    min < 1440 -> "${min / 60} 小时前"
                    min < 43200 -> "${min / 1440} 天前"
                    min < 525600 -> "${min / 43200} 个月前"
                    else -> "${min / 525600} 年前"
                }
            }

            fun dateOf(epochSec: Long): String =
                SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(epochSec * 1000L))
        }
    }

    companion object {
        private const val SORT_DEFAULT = 0
        private const val SORT_NAME = 1
        private const val SORT_UPDATED = 2
    }
}
