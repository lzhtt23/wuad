package app.wuad.core

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicBoolean

/** 内置 GKD 规则源（离线快照）元数据。 */
data class GkdSource(
    val id: String,
    val name: String,
    val author: String,
    val repoUrl: String,
    val description: String,
    val ruleCount: Int,
    val updatedAt: String,
    val license: String,
    val bundled: Boolean
)

/**
 * 纯逻辑：解析快照、按启用集合合并、规则 id 加源前缀。可在 JVM 单测里直接验证。
 */
object GkdSourceLogic {
    fun readItem(o: JSONObject, preset: Boolean, fallbackId: String): GkdItem {
        return GkdItem(
            o.optString("id", fallbackId),
            o.optString("pkg"),
            o.optString("app"),
            o.optString("group"),
            o.optString("match"),
            preset,
            o.optBoolean("enabled", false),
            activity = o.optString("activity"),
            action = o.optString("action", "click"),
            delay = o.optInt("delay", 0),
            matchTime = o.optInt("matchTime", 0),
            actionMaximum = o.optInt("actionMaximum", 0),
            resetMatch = o.optString("resetMatch"),
            excludeActivity = o.optString("excludeActivity"),
            excludeMatch = o.optString("excludeMatch"),
            andMatch = o.optString("andMatch"),
            disableIfGroup = o.optString("disableIfGroup"),
            matchAnyApp = o.optBoolean("matchAnyApp", o.optString("pkg") == "*"),
            matchLauncher = o.optBoolean("matchLauncher", false),
            matchSystemApp = o.optBoolean("matchSystemApp", false),
            denyApps = o.optString("denyApps"),
            allowApps = o.optString("allowApps"),
            ruleKey = o.optInt("ruleKey", 0),
            preKeys = o.optString("preKeys")
        )
    }

    /** 解析 GkdParser.toCompact 产出的紧凑 JSON；prefix 非空时给每条规则 id 加 "<prefix>:"。 */
    fun readCompact(raw: String, preset: Boolean, prefix: String? = null): List<GkdItem> {
        val root = JSONObject(raw)
        val arr = root.optJSONArray("rules") ?: return emptyList()
        val out = ArrayList<GkdItem>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val id = o.optString("id", "r-$i")
            val full = if (!prefix.isNullOrBlank() && !id.startsWith("$prefix:")) "$prefix:$id" else id
            out.add(readItem(o, preset, full).copy(id = full))
        }
        return out
    }

    /**
     * 多源合并：只取启用集合中的源；规则 id 统一带 "<sourceId>:" 前缀并去重。
     */
    fun merge(perSource: List<Pair<String, List<GkdItem>>>, enabled: Set<String>): List<GkdItem> {
        val out = ArrayList<GkdItem>()
        val seen = HashSet<String>()
        for ((id, items) in perSource) {
            if (id !in enabled) continue
            for (it in items) {
                val rid = if (it.id.startsWith("$id:")) it.id else "$id:${it.id}"
                if (!seen.add(rid)) continue
                out.add(it.copy(id = rid))
            }
        }
        return out
    }

    /** 解析 assets/gkd/sources.json 的 sources 数组。 */
    fun metadata(raw: String): List<GkdSource> {
        val root = try { JSONObject(raw) } catch (_: Exception) { return emptyList() }
        val arr = root.optJSONArray("sources") ?: return emptyList()
        val out = ArrayList<GkdSource>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val id = o.optString("id")
            if (id.isBlank()) continue
            out.add(
                GkdSource(
                    id = id,
                    name = o.optString("name", id),
                    author = o.optString("author", ""),
                    repoUrl = o.optString("repoUrl", ""),
                    description = o.optString("description", ""),
                    ruleCount = o.optInt("ruleCount", 0),
                    updatedAt = o.optString("updatedAt", ""),
                    license = o.optString("license", ""),
                    bundled = o.optBoolean("bundled", true)
                )
            )
        }
        return out
    }
}

/**
 * GKD 内置社区规则源：
 * - lin-arm 默认源沿用 RuleStore 的预置加载与在线更新（开关即 RuleStore.gkdPresetOn）；
 * - 另外三个源是离线快照（assets/gkd/<id>.json），默认关闭，setEnabled 持久化后立刻合并进
 *   RuleStore.gkdVisible() / activeItems()，不影响原有选择器 / 动作引擎。
 */
object GkdSourceStore {
    const val LIN_ARM = "lin-arm"
    private const val PREFS = "wuad-gkd-sources"
    private const val KEY_ENABLED = "enabled"

    private lateinit var app: Context
    private val ready = AtomicBoolean(false)
    private val sources = ArrayList<GkdSource>()
    private val enabled = HashSet<String>()
    private val cache = HashMap<String, List<GkdItem>>()
    /** 源的规则是否使用 GKD 官方 11 分类前缀；否者启用后直接生效，不再按分类过滤。 */
    private val categorized = java.util.concurrent.ConcurrentHashMap<String, Boolean>()

    @Synchronized
    fun init(ctx: Context) {
        if (ready.get()) return
        app = ctx.applicationContext
        load()
        ready.set(true)
    }

    fun sources(): List<GkdSource> = synchronized(this) { sources.toList() }

    fun isEnabled(id: String): Boolean {
        if (id == LIN_ARM) return RuleStore.gkdPresetOn()
        return synchronized(this) { id in enabled && sources.any { it.id == id } }
    }

    /** 持久化开关并让 RuleStore 立即生效。 */
    fun setEnabled(ctx: Context, id: String, on: Boolean) {
        init(ctx)
        if (id == LIN_ARM) {
            RuleStore.init(ctx)
            RuleStore.enableGkd(on)
            return
        }
        synchronized(this) {
            if (sources.none { it.id == id }) return
            if (on) enabled.add(id) else enabled.remove(id)
            app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putStringSet(KEY_ENABLED, HashSet(enabled))
                .apply()
        }
        if (RuleStore.isReady()) {
            RuleStore.reloadCommunity()
        } else {
            try {
                RuleStore.init(ctx)
            } catch (_: Exception) {
            }
        }
    }

    /** RuleStore 用：所有已启用社区源的合并规则（不含 lin-arm，lin-arm 由 RuleStore.gkdPreset 维护）。 */
    internal fun communityRules(): List<GkdItem> {
        if (!ready.get()) return emptyList()
        val ids: Set<String>
        val perSource: List<Pair<String, List<GkdItem>>>
        synchronized(this) {
            ids = enabled.filter { id -> sources.any { it.id == id } }.toSet()
            perSource = sources.filter { it.id != LIN_ARM && it.id in ids }.map { s ->
                s.id to rulesOf(s.id)
            }
        }
        return GkdSourceLogic.merge(perSource, ids)
    }

    private fun rulesOf(id: String): List<GkdItem> = synchronized(cache) {
        cache.getOrPut(id) {
            val raw = app.assets.open("gkd/$id.json").bufferedReader().use { it.readText() }
            val useCats = categorized[id] ?: true
            val rows = GkdSourceLogic.readCompact(raw, preset = useCats, prefix = id)
            if (useCats) rows else rows.map { it.copy(enabled = true) }
        }
    }

    private fun load() {
        sources.clear()
        try {
            val raw = app.assets.open("gkd/sources.json").bufferedReader().use { it.readText() }
            sources.addAll(GkdSourceLogic.metadata(raw))
            val arr = JSONObject(raw).optJSONArray("sources")
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    categorized[o.optString("id")] = o.optBoolean("categorized", true)
                }
            }
        } catch (_: Exception) {
        }
        enabled.clear()
        val saved = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getStringSet(KEY_ENABLED, emptySet()) ?: emptySet()
        enabled.addAll(saved)
    }
}
