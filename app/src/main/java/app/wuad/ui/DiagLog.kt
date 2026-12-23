package app.wuad.ui

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Process
import android.widget.Toast
import app.wuad.BuildConfig
import app.wuad.R
import app.wuad.core.DnsSubStore
import app.wuad.core.DnsUpStore
import app.wuad.core.EventStore
import app.wuad.core.GkdSourceStore
import app.wuad.core.NetworkSwitch
import app.wuad.core.Prefs
import app.wuad.core.RuleStore
import app.wuad.vpn.WuadVpnService
import java.io.BufferedReader
import java.io.InputStreamReader
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 诊断日志：汇总设备/版本、运行状态、应用事件（EventStore）与 logcat 快照，
 * 生成一份纯文本，供真机上「复制全部 / 分享」提交 bug。
 * 全部只读，不打印订阅 URL 等敏感字段；任何一段读取失败都降级为一行说明，不抛到界面。
 */
object DiagLog {
    private const val MAX_EVENTS = 400
    private const val LOGCAT_TIMEOUT_MS = 5000L
    private const val LOGCAT_MAX_LINES = 600
    private const val LOGCAT_MAX_BYTES = 120 * 1024
    private const val TOTAL_MAX_BYTES = 200 * 1024
    private const val END_MARK = "===== END DIAGNOSTIC LOG ====="

    /** 在后台线程调用：生成完整诊断日志文本。 */
    fun build(ctx: Context): String {
        val sb = StringBuilder()
        sb.append("===== kdclash 诊断日志 =====\n")
        val now = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
        sb.append("时间: ").append(now).append('\n')
        sb.append("应用: ").append(BuildConfig.VERSION_NAME).append(" (").append(BuildConfig.VERSION_CODE).append(")\n")
        sb.append("设备: ").append(safeText { Build.MANUFACTURER }).append(' ').append(safeText { Build.MODEL }).append('\n')
        sb.append("Android: ").append(safeText { Build.VERSION.RELEASE }).append(" (SDK ").append(Build.VERSION.SDK_INT).append(")\n")
        sb.append("ABI: ").append(safeText { Build.SUPPORTED_ABIS?.take(2)?.joinToString(", ") ?: "未知" }).append('\n')

        sb.append("\n--- 运行状态 ---\n")
        appendState(sb)

        // 先给 logcat 预留 40KB，其余空间给应用事件。
        val usedBeforeEvents = sb.toString().toByteArray(Charsets.UTF_8).size
        val reserveForLogcat = 40 * 1024
        val eventsBudget = (TOTAL_MAX_BYTES - usedBeforeEvents - reserveForLogcat - 160).coerceAtLeast(4096)

        sb.append("\n--- 应用事件（EventStore，最多 ").append(MAX_EVENTS).append(" 条）---\n")
        sb.append(buildEvents(eventsBudget))

        sb.append("\n--- 系统日志（logcat -d -v time -t 1500）---\n")
        val usedBeforeLogcat = sb.toString().toByteArray(Charsets.UTF_8).size
        val logcatBudget = (TOTAL_MAX_BYTES - usedBeforeLogcat - END_MARK.toByteArray(Charsets.UTF_8).size - 8).coerceAtLeast(0)
        val logcat = captureLogcat()
        sb.append(fitUtf8(logcat, logcatBudget)).append('\n')

        sb.append(END_MARK).append('\n')
        return sb.toString()
    }

    private fun appendState(sb: StringBuilder) {
        sb.append(line("网络状态 state") { NetworkSwitch.state().name })
        sb.append(line("期望状态 desired") { NetworkSwitch.desired().name })
        sb.append(line("VPN 服务 running") { if (WuadVpnService.running.get()) "true" else "false" })
        sb.append(line("Prefs.dnsOn") { Prefs.dnsOn.toString() })
        sb.append(line("Prefs.routeOn") { Prefs.routeOn.toString() })
        sb.append(line("Prefs.guardPaused") { Prefs.guardPaused.toString() })
        sb.append(line("Prefs.vpnWanted") { Prefs.vpnWanted.toString() })
        sb.append(line("Prefs.mode") { Prefs.mode })
        sb.append(line("Prefs.dnsUpstream") { Prefs.dnsUpstream })
        sb.append(line("Prefs.dnsUpId") { Prefs.dnsUpId })
        sb.append(line("DNS 上游名称") {
            val id = Prefs.dnsUpId
            DnsUpStore.all().firstOrNull { it.id == id }?.let { "${it.name}${if (it.preset) "（预置）" else ""}" }
                ?: "未匹配到已选上游"
        })
        sb.append(line("DNS 过滤订阅（启用/全部）") {
            "${DnsSubStore.enabled().size}/${DnsSubStore.all().size}"
        })
        sb.append(line("Prefs.skipOn") { Prefs.skipOn.toString() })
        sb.append(line("GKD 预置规则") {
            "on=${RuleStore.gkdPresetOn()} count=${RuleStore.gkdPresetCount()}"
        })
        sb.append(line("GKD 社区源（启用/全部）") {
            val all = GkdSourceStore.sources()
            "${all.count { GkdSourceStore.isEnabled(it.id) }}/${all.size}"
        })
    }

    private fun buildEvents(budgetBytes: Int): String {
        val out = StringBuilder()
        try {
            EventStore.refreshFromDisk()
            val rows = EventStore.all().take(MAX_EVENTS)
            if (rows.isEmpty()) return "（暂无应用事件）\n"
            val fmt = SimpleDateFormat("HH:mm:ss", Locale.US)
            for (e in rows) {
                val line = "${fmt.format(Date(e.t))} [${e.kind.uppercase(Locale.US)}] ${e.title} | ${e.sub}\n"
                if (out.toString().toByteArray(Charsets.UTF_8).size + line.toByteArray(Charsets.UTF_8).size > budgetBytes) {
                    out.append("…（应用事件过多，已截断）\n")
                    break
                }
                out.append(line)
            }
        } catch (e: Throwable) {
            out.append("应用事件读取失败: ").append(e.javaClass.simpleName).append(": ").append(e.message ?: "").append('\n')
        }
        return out.toString()
    }

    // ---------- logcat ----------

    private data class LogcatResult(val text: String, val error: String?)

    private fun captureLogcat(): String {
        val pid = Process.myPid()
        val first = runLogcat(arrayOf("logcat", "-d", "-v", "time", "-t", "1500", "--pid=$pid"))
        if (first.text.isNotBlank()) return first.text
        val second = runLogcat(arrayOf("logcat", "-d", "-v", "time", "-t", "1500"))
        if (second.text.isNotBlank()) return second.text
        val reason = listOfNotNull(first.error, second.error).distinct().joinToString("; ")
        return "logcat 不可读: " + reason.ifBlank { "无输出（系统可能限制应用读取日志）" }
    }

    private fun runLogcat(args: Array<String>): LogcatResult {
        var proc: java.lang.Process? = null
        try {
            proc = Runtime.getRuntime().exec(args)
            val p = proc
            try { p.outputStream.close() } catch (_: Throwable) {}
            val errBuf = StringBuilder()
            val errThread = Thread {
                try {
                    BufferedReader(InputStreamReader(p.errorStream, Charsets.UTF_8)).use { r ->
                        var n = 0
                        while (n < 40) {
                            val l = r.readLine() ?: break
                            if (errBuf.length < 4096) errBuf.append(l).append('\n')
                            n++
                        }
                    }
                } catch (_: Throwable) {
                }
            }.apply { isDaemon = true; name = "diag-logcat-err"; start() }

            val out = StringBuilder()
            var lines = 0
            var bytes = 0
            var truncated = false
            val timedOut = AtomicBoolean(false)
            val reader = Thread {
                try {
                    BufferedReader(InputStreamReader(p.inputStream, Charsets.UTF_8)).use { r ->
                        while (true) {
                            val l = r.readLine() ?: break
                            val lb = l.toByteArray(Charsets.UTF_8).size + 1
                            if (lines >= LOGCAT_MAX_LINES || bytes + lb > LOGCAT_MAX_BYTES) {
                                truncated = true
                                break
                            }
                            synchronized(out) { out.append(l).append('\n') }
                            lines++
                            bytes += lb
                        }
                    }
                } catch (_: Throwable) {
                }
            }.apply { isDaemon = true; name = "diag-logcat-out"; start() }

            reader.join(LOGCAT_TIMEOUT_MS)
            if (reader.isAlive) {
                timedOut.set(true)
                try { p.destroy() } catch (_: Throwable) {}
                try { reader.join(300) } catch (_: Throwable) {}
            } else {
                try {
                    if (!p.waitFor(300, TimeUnit.MILLISECONDS)) p.destroy()
                } catch (_: Throwable) {}
            }
            try { p.inputStream.close() } catch (_: Throwable) {}
            try { p.errorStream.close() } catch (_: Throwable) {}
            try { p.outputStream.close() } catch (_: Throwable) {}
            try { errThread.join(200) } catch (_: Throwable) {}

            val stderr = errBuf.toString().trim()
            val text = synchronized(out) { out.toString() }.trimEnd()
            return when {
                timedOut.get() -> LogcatResult(
                    (if (text.isNotBlank()) text + "\n" else "") + "logcat 读取超过 ${LOGCAT_TIMEOUT_MS / 1000}s，已中止（内容可能不完整）",
                    null
                )
                text.isNotBlank() -> LogcatResult(
                    text + if (truncated) "\n…（logcat 输出超过 $LOGCAT_MAX_LINES 行 / ${LOGCAT_MAX_BYTES / 1024}KB，已截断）" else "",
                    null
                )
                else -> LogcatResult("", stderr.ifBlank { "logcat 输出为空" })
            }
        } catch (e: Throwable) {
            try { proc?.destroy() } catch (_: Throwable) {}
            return LogcatResult("", "${e.javaClass.simpleName}: ${e.message ?: "无法执行 logcat"}")
        }
    }

    // ---------- 复制 / 分享 ----------

    /** 复制完整诊断日志，Toast 提示。 */
    fun copy(ctx: Context, text: String) {
        copyWithToast(ctx, "kdclash 诊断日志", text, ctx.getString(R.string.diag_log_copied), ctx.getString(R.string.diag_log_copy_failed))
    }

    /** 复制日志页当前筛选出的应用事件列表。 */
    fun copyList(ctx: Context, text: String) {
        copyWithToast(ctx, "kdclash 应用事件", text, ctx.getString(R.string.diag_list_copied), ctx.getString(R.string.diag_log_copy_failed))
    }

    private fun copyWithToast(ctx: Context, label: String, text: String, okMsg: String, failFmt: String) {
        try {
            val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText(label, text))
            Toast.makeText(ctx, okMsg, Toast.LENGTH_SHORT).show()
        } catch (e: Throwable) {
            Toast.makeText(ctx, String.format(failFmt, e.message ?: e.javaClass.simpleName), Toast.LENGTH_SHORT).show()
        }
    }

    /** 通过系统分享面板发送诊断日志文本。 */
    fun share(ctx: Context, text: String) {
        try {
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_SUBJECT, "kdclash 诊断日志")
                putExtra(Intent.EXTRA_TEXT, text)
            }
            val chooser = Intent.createChooser(send, ctx.getString(R.string.diag_log_share_title))
            if (ctx !is Activity) chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            ctx.startActivity(chooser)
        } catch (e: ActivityNotFoundException) {
            Toast.makeText(ctx, R.string.diag_log_share_unavailable, Toast.LENGTH_SHORT).show()
        } catch (e: Throwable) {
            Toast.makeText(ctx, String.format(ctx.getString(R.string.diag_log_failed), e.message ?: e.javaClass.simpleName), Toast.LENGTH_SHORT).show()
        }
    }

    // ---------- 工具 ----------

    private inline fun line(label: String, block: () -> String): String =
        try {
            "$label: ${block()}\n"
        } catch (e: Throwable) {
            "$label: <读取失败: ${e.javaClass.simpleName}: ${e.message ?: ""}>\n"
        }

    private inline fun safeText(block: () -> String): String =
        try { block() } catch (_: Throwable) { "未知" }

    /** 按 UTF-8 字节数截断，避免超出整体 200KB 上限。 */
    private fun fitUtf8(s: String, maxBytes: Int): String {
        if (maxBytes <= 0) return ""
        if (s.toByteArray(Charsets.UTF_8).size <= maxBytes) return s
        var bytes = 0
        val sb = StringBuilder()
        var i = 0
        val suffix = "\n…（超出总大小上限，已截断）"
        val suffixBytes = suffix.toByteArray(Charsets.UTF_8).size + 4
        if (maxBytes <= suffixBytes) return ""
        val limit = maxBytes - suffixBytes
        while (i < s.length) {
            val cp = s.codePointAt(i)
            val chunk = String(Character.toChars(cp))
            val n = chunk.toByteArray(Charsets.UTF_8).size
            if (bytes + n > limit) break
            sb.append(chunk)
            bytes += n
            i += Character.charCount(cp)
        }
        return sb.append(suffix).toString()
    }
}
