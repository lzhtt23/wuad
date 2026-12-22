package app.wuad.ui

import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.fragment.app.Fragment
import app.wuad.core.DnsProbe
import app.wuad.databinding.FragToolsBinding

/** 网络面板的「工具」页：日志、诊断、Geo / App 分流 / 保活 / 高级设置入口。 */
class ToolsPanelFragment : Fragment() {
    private var _b: FragToolsBinding? = null
    private val bind get() = _b!!

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _b = FragToolsBinding.inflate(inflater, container, false)
        return bind.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        bind.btnLogs.setOnClickListener { startActivity(Intent(requireContext(), LogsActivity::class.java)) }
        bind.btnRules.setOnClickListener { startActivity(Intent(requireContext(), RulesActivity::class.java)) }
        bind.btnGeo.setOnClickListener { startActivity(Intent(requireContext(), ResourcesActivity::class.java)) }
        bind.btnApps.setOnClickListener { startActivity(Intent(requireContext(), AppsActivity::class.java)) }
        bind.btnIgnoreApps.setOnClickListener {
            startActivity(Intent(requireContext(), AppsActivity::class.java).putExtra("mode", "route"))
        }
        bind.btnGuide.setOnClickListener { startActivity(Intent(requireContext(), GuideActivity::class.java)) }
        bind.btnSettings.setOnClickListener { startActivity(Intent(requireContext(), SettingsActivity::class.java)) }
        bind.btnProbeDns.setOnClickListener {
            bind.btnProbeDns.isEnabled = false
            bind.btnProbeDns.text = "诊断中…"
            val appCtx = requireContext().applicationContext
            Thread {
                val msg = try {
                    DnsProbe.run(appCtx)
                } catch (e: Exception) {
                    e.message ?: "诊断失败"
                }
                Handler(Looper.getMainLooper()).post {
                    if (_b == null) return@post
                    bind.btnProbeDns.isEnabled = true
                    bind.btnProbeDns.text = "DNS 连通性诊断"
                    bind.probeResult.text = msg
                    Toast.makeText(requireContext(), msg.lineSequence().firstOrNull().orEmpty().take(80), Toast.LENGTH_LONG).show()
                }
            }.start()
        }
    }

    override fun onDestroyView() {
        _b = null
        super.onDestroyView()
    }
}
