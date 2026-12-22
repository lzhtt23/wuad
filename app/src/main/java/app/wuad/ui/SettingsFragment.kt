package app.wuad.ui

import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.animation.ObjectAnimator
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.fragment.app.Fragment
import app.wuad.BuildConfig
import app.wuad.core.Prefs
import app.wuad.databinding.FragSettingsBinding

/** 底部 Dock 的「设置」页：主题说明、保活与高级入口、关于。 */
class SettingsFragment : Fragment() {
    private var _b: FragSettingsBinding? = null
    private val bind get() = _b!!
    private var painting = false

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _b = FragSettingsBinding.inflate(inflater, container, false)
        return bind.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        bind.swCheckOnOpen.setOnCheckedChangeListener { _, on ->
            if (painting) return@setOnCheckedChangeListener
            Prefs.checkOnOpen = on
        }
        bind.btnThemeSettings.setOnClickListener {
            startActivity(Intent(Settings.ACTION_DISPLAY_SETTINGS))
        }
        bind.btnGuide.setOnClickListener { startActivity(Intent(requireContext(), GuideActivity::class.java)) }
        bind.btnA11y.setOnClickListener { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
        bind.btnAdvanced.setOnClickListener { startActivity(Intent(requireContext(), SettingsActivity::class.java)) }
        bind.btnRules.setOnClickListener { startActivity(Intent(requireContext(), RulesActivity::class.java)) }
        bind.btnLogs.setOnClickListener { startActivity(Intent(requireContext(), LogsActivity::class.java)) }
        bind.versionLine.text = "kdclash ${BuildConfig.VERSION_NAME}"
        bind.footLine.text = "applicationId ${requireContext().packageName}"
        bind.themeLine.text = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            "跟随系统浅色 / 深色主题；当前设备支持 Material You 壁纸动态取色。"
        } else {
            "跟随系统浅色 / 深色主题；当前设备使用暖橙日 / 夜双调色板。"
        }
    }

    override fun onResume() {
        super.onResume()
        painting = true
        bind.swCheckOnOpen.isChecked = Prefs.checkOnOpen
        painting = false
        bind.root.alpha = 0f
        bind.root.animate().alpha(1f).setDuration(220L).start()
    }

    override fun onDestroyView() {
        _b = null
        super.onDestroyView()
    }
}
