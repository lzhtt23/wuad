package app.wuad.ui

import android.content.Context
import android.util.TypedValue
import android.view.View
import androidx.annotation.AttrRes

/** 从当前主题解析颜色（支持 Material You 动态取色与日夜切换）。 */
fun Context.themeColor(@AttrRes attr: Int): Int {
    val tv = TypedValue()
    return if (theme.resolveAttribute(attr, tv, true)) {
        if (tv.resourceId != 0) getColor(tv.resourceId) else tv.data
    } else 0
}

fun View.themeColor(@AttrRes attr: Int): Int = context.themeColor(attr)

fun View.dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

/** 模式切换后需要刷新状态的页面。 */
interface NetworkAware {
    fun onNetworkChanged()
}
