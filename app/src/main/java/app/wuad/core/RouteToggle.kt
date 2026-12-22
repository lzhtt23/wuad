package app.wuad.core

import android.content.Context
import android.content.Intent

/** 兼容旧调用点的包装：实际协调全部交给 [NetworkSwitch]。 */
object RouteToggle {
    /** 分流开关：只改 VPN 目标状态，DNS / 模式接管由状态机决定。 */
    fun apply(ctx: Context, on: Boolean): Intent? = NetworkSwitch.setVpn(ctx, on)

    fun sync(ctx: Context): Intent? = NetworkSwitch.sync(ctx)
}
