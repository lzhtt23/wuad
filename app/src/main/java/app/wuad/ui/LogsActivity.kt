package app.wuad.ui

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.ViewGroup
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import app.wuad.R
import app.wuad.core.DnsProbe
import app.wuad.core.EventStore
import app.wuad.core.WuadEvent
import app.wuad.databinding.ActivityLogsBinding
import app.wuad.databinding.DialogDiagLogBinding
import app.wuad.databinding.ItemLogBinding
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class LogsActivity : AppCompatActivity() {
    private lateinit var bind: ActivityLogsBinding
    private var filter = "all"
    private var currentRows: List<WuadEvent> = emptyList()
    private var diagDialog: AlertDialog? = null
    private var diagBusy = false
    private val pulse = Handler(Looper.getMainLooper())
    private val tick = object : Runnable {
        override fun run() {
            paint()
            pulse.postDelayed(this, 1000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        bind = ActivityLogsBinding.inflate(layoutInflater)
        setContentView(bind.root)
        bind.list.layoutManager = LinearLayoutManager(this)
        bind.list.adapter = LogAdapter()
        bind.filter.setOnCheckedChangeListener { _, id ->
            filter = when (id) {
                bind.fDns.id -> "dns"
                bind.fClick.id -> "click"
                bind.fConn.id -> "conn"
                else -> "all"
            }
            paint()
        }
        when (intent.getStringExtra("filter")) {
            "dns" -> bind.fDns.isChecked = true
            "click" -> bind.fClick.isChecked = true
            "conn" -> bind.fConn.isChecked = true
        }
        bind.btnProbe.setOnClickListener {
            bind.btnProbe.isEnabled = false
            Thread {
                val msg = try {
                    DnsProbe.run(this)
                } catch (e: Exception) {
                    e.message ?: "诊断失败"
                }
                Handler(Looper.getMainLooper()).post {
                    bind.btnProbe.isEnabled = true
                    paint()
                    Toast.makeText(this, msg.take(80), Toast.LENGTH_LONG).show()
                }
            }.start()
        }
        bind.btnClear.setOnClickListener {
            EventStore.clear()
            paint()
        }
        bind.btnCopyList.setOnClickListener { copyCurrentList() }
        bind.rowDiag.setOnClickListener { openDiag() }
    }

    override fun onResume() {
        super.onResume()
        paint()
        pulse.postDelayed(tick, 1000)
    }

    override fun onPause() {
        pulse.removeCallbacks(tick)
        super.onPause()
    }

    override fun onDestroy() {
        diagDialog?.dismiss()
        diagDialog = null
        super.onDestroy()
    }

    private fun paint() {
        EventStore.refreshFromDisk()
        val rows = EventStore.all().filter {
            when (filter) {
                "all" -> true
                "click" -> EventStore.inClickTab(it) && it.t >= EventStore.dayStart()
                else -> it.kind == filter
            }
        }
        currentRows = rows
        (bind.list.adapter as LogAdapter).submit(rows)
        bind.hint.text = when (filter) {
            "dns" -> if (rows.isEmpty()) {
                "这才是广告拦截。要出现「REJECT 域名」。启动/隧道在「全部」里。"
            } else {
                val top = EventStore.todayTop("dns", 5).joinToString(" · ") { "${it.first} ${it.second}" }
                "今日拦截 ${EventStore.today("dns")}。标题前面是应用名。Top：$top"
            }
            "click" -> if (rows.isEmpty()) {
                "今日还没有跳过。点上开会出现「点击 淘宝」，跟首页同一条数。"
            } else {
                "今日跳过 ${rows.size}，跟首页同一口径。"
            }
            "conn" -> if (rows.isEmpty()) {
                "没有连接记录：请求多半死在解析。浏览器 ERR_NAME_NOT_RESOLVED 就是这个。点「诊断解析」。"
            } else {
                "连接 ${rows.size} 条。标题最前面是应用名，内核自己的请求标成「内核」。"
            }
            else -> "SYS 启动，DNS 拦截/失败，连接才是放行。解析失败不会出现连接。点「诊断解析」。"
        }
    }

    // ---------- 诊断日志窗口 ----------

    private fun openDiag() {
        if (diagBusy || isFinishing || isDestroyed) return
        diagBusy = true
        bind.rowDiag.isEnabled = false
        bind.rowDiag.alpha = 0.6f
        bind.diagAction.text = getString(R.string.diag_log_generating)
        Thread {
            var text: String? = null
            var err = "未知错误"
            try {
                text = DiagLog.build(applicationContext)
            } catch (t: Throwable) {
                err = t.message ?: t.javaClass.simpleName
            }
            runOnUiThread {
                diagBusy = false
                if (isFinishing || isDestroyed) return@runOnUiThread
                bind.rowDiag.isEnabled = true
                bind.rowDiag.alpha = 1f
                bind.diagAction.text = getString(R.string.diag_log_view)
                val t = text
                if (t == null) {
                    Toast.makeText(this, getString(R.string.diag_log_failed, err), Toast.LENGTH_LONG).show()
                } else {
                    showDiagDialog(t)
                }
            }
        }.start()
    }

    private fun showDiagDialog(logText: String) {
        if (isFinishing || isDestroyed) return
        diagDialog?.dismiss()
        val db = DialogDiagLogBinding.inflate(layoutInflater)
        db.diagText.text = logText
        val dlg = MaterialAlertDialogBuilder(this)
            .setView(db.root)
            .setCancelable(true)
            .create()
        db.btnDiagClose.setOnClickListener { dlg.dismiss() }
        db.btnDiagCopy.setOnClickListener { DiagLog.copy(this, logText) }
        db.btnDiagShare.setOnClickListener { DiagLog.share(this, logText) }
        dlg.setOnDismissListener { if (diagDialog === dlg) diagDialog = null }
        dlg.setOnShowListener {
            applyDiagDialogSize(dlg)
            db.diagText.scrollTo(0, 0)
        }
        diagDialog = dlg
        dlg.show()
        applyDiagDialogSize(dlg)
    }

    private fun applyDiagDialogSize(dlg: AlertDialog) {
        val w = dlg.window ?: return
        val dm = resources.displayMetrics
        val edge = (16 * dm.density).toInt()
        val minWidth = (280 * dm.density).toInt()
        val maxWidth = (560 * dm.density).toInt()
        val width = (dm.widthPixels - edge * 2).coerceAtLeast(minWidth).coerceAtMost(maxWidth)
        val height = (dm.heightPixels * 0.82f).toInt()
        w.setBackgroundDrawableResource(android.R.color.transparent)
        w.setLayout(width, height)
    }

    private fun filterLabel(): String = when (filter) {
        "dns" -> "DNS"
        "click" -> "点击"
        "conn" -> "连接"
        else -> "全部"
    }

    private fun copyCurrentList() {
        val rows = currentRows
        if (rows.isEmpty()) {
            Toast.makeText(this, R.string.diag_list_empty, Toast.LENGTH_SHORT).show()
            return
        }
        val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
        val sb = StringBuilder()
        sb.append("===== kdclash 应用事件（筛选：").append(filterLabel()).append("，共 ").append(rows.size).append(" 条）=====\n")
        sb.append("时间: ").append(fmt.format(Date())).append('\n')
        for (e in rows) {
            sb.append(fmt.format(Date(e.t))).append(" [").append(e.kind.uppercase(Locale.US)).append("] ")
                .append(e.title).append(" | ").append(e.sub).append('\n')
        }
        sb.append("===== END APPLICATION EVENTS =====\n")
        DiagLog.copyList(this, sb.toString())
    }

    private class LogAdapter : RecyclerView.Adapter<LogAdapter.VH>() {
        private var rows: List<WuadEvent> = emptyList()
        fun submit(v: List<WuadEvent>) {
            rows = v
            notifyDataSetChanged()
        }
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val b = ItemLogBinding.inflate(LayoutInflater.from(parent.context), parent, false)
            return VH(b)
        }
        override fun onBindViewHolder(holder: VH, position: Int) {
            val e = rows[position]
            holder.b.tag.text = e.kind.uppercase() + " · " + EventStore.clock(e.t)
            holder.b.title.text = e.title
            holder.b.sub.text = e.sub
        }
        override fun getItemCount() = rows.size
        class VH(val b: ItemLogBinding) : RecyclerView.ViewHolder(b.root)
    }
}
