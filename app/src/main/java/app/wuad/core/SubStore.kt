package app.wuad.core

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

data class SubItem(
    val id: String,
    var name: String,
    var url: String,
    /** 最近一次成功拉取时间（epoch millis，0=从未更新） */
    var updatedAt: Long = 0,
    /** 订阅到期时间（epoch 秒，0=未知） */
    var expireAt: Long = 0,
    /** 已用流量（upload + download，字节） */
    var usedBytes: Long = 0,
    /** 总流量（字节，0=未知） */
    var totalBytes: Long = 0
)

/** SubItem 与持久化 JSON 的互转（旧数据缺字段时补默认 0，向后兼容）。 */
object SubItemJson {
    fun toJson(item: SubItem): JSONObject = JSONObject()
        .put("id", item.id)
        .put("name", item.name)
        .put("url", item.url)
        .put("updatedAt", item.updatedAt)
        .put("expireAt", item.expireAt)
        .put("usedBytes", item.usedBytes)
        .put("totalBytes", item.totalBytes)

    fun fromJson(o: JSONObject, index: Int = 0): SubItem = SubItem(
        id = o.optString("id", "s-$index"),
        name = o.optString("name"),
        url = o.optString("url"),
        updatedAt = o.optLong("updatedAt", 0L).coerceAtLeast(0L),
        expireAt = o.optLong("expireAt", 0L).coerceAtLeast(0L),
        usedBytes = o.optLong("usedBytes", 0L).coerceAtLeast(0L),
        totalBytes = o.optLong("totalBytes", 0L).coerceAtLeast(0L)
    )

    fun listToJson(items: List<SubItem>): String {
        val arr = JSONArray()
        items.forEach { arr.put(toJson(it)) }
        return arr.toString()
    }

    fun listFromJson(raw: String?): List<SubItem> {
        if (raw.isNullOrBlank()) return emptyList()
        val out = ArrayList<SubItem>()
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                out.add(fromJson(arr.getJSONObject(i), i))
            }
        } catch (_: Exception) {
        }
        return out
    }
}

object SubStore {
    private lateinit var app: Context
    private val items = ArrayList<SubItem>()

    fun init(ctx: Context) {
        app = ctx.applicationContext
        load()
    }

    fun all(): List<SubItem> = synchronized(items) { items.toList() }

    fun add(name: String, url: String): SubItem? {
        val u = url.trim()
        if (!u.startsWith("http://") && !u.startsWith("https://")) return null
        val item = SubItem("s-" + UUID.randomUUID().toString().take(8), name.trim().ifEmpty { "订阅" }, u)
        synchronized(items) { items.add(item) }
        persist()
        return item
    }

    fun edit(id: String, name: String, url: String): Boolean {
        val u = url.trim()
        if (!u.startsWith("http://") && !u.startsWith("https://")) return false
        val hit = synchronized(items) { items.find { it.id == id } } ?: return false
        hit.name = name.trim().ifEmpty { hit.name }
        hit.url = u
        persist()
        return true
    }

    fun delete(id: String) {
        synchronized(items) { items.removeAll { it.id == id } }
        persist()
    }

    fun ids(): List<String> = all().map { it.id }

    /**
     * 设为主配置：把该订阅移到列表首位并持久化；Prefs.subUrl 指向首位订阅（其余订阅不删除，合并行为不变）。
     */
    fun setPrimary(id: String): Boolean {
        synchronized(items) {
            val hit = items.find { it.id == id } ?: return false
            items.remove(hit)
            items.add(0, hit)
        }
        persist()
        return true
    }

    /** 供 SubFetch 更新元数据后保存（item 可能是副本，按 id 同步回内存列表再落盘）。 */
    fun persistMeta(item: SubItem) {
        synchronized(items) {
            val hit = items.find { it.id == item.id }
            if (hit != null && hit !== item) {
                hit.updatedAt = item.updatedAt
                hit.expireAt = item.expireAt
                hit.usedBytes = item.usedBytes
                hit.totalBytes = item.totalBytes
            }
        }
        save()
    }

    /** 持久化当前订阅列表与元数据。 */
    fun save() {
        if (!::app.isInitialized) return
        persist()
    }

    private fun load() {
        items.clear()
        val raw = app.getSharedPreferences("wuad", Context.MODE_PRIVATE).getString("subs", "")
        items.addAll(SubItemJson.listFromJson(raw))
        if (items.isEmpty()) {
            val legacy = Prefs.subUrl.trim()
            if (legacy.startsWith("http")) {
                items.add(SubItem("sub", "默认订阅", legacy))
                persist()
            }
        }
        // 旧数据没有 updatedAt：用已下载的 provider 文件修改时间回填（没有文件则保持 0 = 从未更新）。
        var backfilled = false
        val dir = ClashConfig.workDir(app)
        items.forEach { s ->
            if (s.updatedAt == 0L) {
                val f = File(dir, "providers/${s.id}.yaml")
                if (f.exists()) {
                    s.updatedAt = f.lastModified()
                    backfilled = true
                }
            }
        }
        if (backfilled) persist()
        if (items.isNotEmpty()) Prefs.subUrl = items.first().url
    }

    private fun persist() {
        val snapshot = synchronized(items) { items.toList() }
        app.getSharedPreferences("wuad", Context.MODE_PRIVATE).edit()
            .putString("subs", SubItemJson.listToJson(snapshot))
            .apply()
        Prefs.subUrl = snapshot.firstOrNull()?.url ?: ""
    }
}
