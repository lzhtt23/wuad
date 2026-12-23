package app.wuad.core

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

data class ProxyNode(
    val name: String,
    val type: String,
    val now: Boolean,
    var delay: Int = 0
)

/** 代理页分组：GLOBAL / PROXY（节点选择）/ AUTO（自动选择）。 */
data class ProxyGroup(
    val key: String,
    val name: String,
    val type: String,
    val now: String,
    val nodes: List<ProxyNode>
)

data class LiveConn(
    val id: String,
    val host: String,
    val rule: String,
    val chain: String,
    val network: String = "",
    val process: String = "",
    val destPort: String = "",
    val uid: Int = 0,
    val srcIp: String = "",
    val srcPort: Int = 0,
    val dstIp: String = "",
    val inbound: String = ""
)

object MihomoApi {
    const val BASE = "http://127.0.0.1:19090"

    fun alive(): Boolean = try {
        get("/version").contains("version")
    } catch (_: Exception) {
        false
    }

    fun shutdown() {
        try { open("POST", "/shutdown", "{}", 800, 800) } catch (_: Exception) {}
    }

    fun setMode(mode: String) {
        patch("/configs", JSONObject().put("mode", mode).toString())
        if (mode == "global") {
            // 全局模式 GLOBAL 的成员是 DIRECT/REJECT/AUTO/PROXY（不含真实节点名）：
            // 必须让 GLOBAL 指向 PROXY，实际出口才跟随 PROXY 当前节点；失败不影响 setMode 语义。
            try {
                val g = JSONObject(get("/proxies")).optJSONObject("proxies")?.optJSONObject("GLOBAL") ?: return
                val target = globalModeTarget(g.optString("now"), jsonStringList(g.optJSONArray("all")))
                if (target != null) trySelect("GLOBAL", target)
            } catch (_: Exception) {
            }
        }
    }

    fun activeGroup(mode: String? = null): String {
        val m = mode ?: try { Prefs.mode } catch (_: Exception) { "rule" }
        return if (m == "global") "GLOBAL" else "PROXY"
    }

    fun groupNow(): Pair<String, List<ProxyNode>> = try {
        groupOf(activeGroup())
    } catch (_: Exception) {
        groupOf("PROXY")
    }

    /** 分流关着也从本地订阅文件列节点，跟 FLClash 一样。 */
    fun visibleNodes(): Pair<String, List<ProxyNode>> {
        if (alive()) {
            try {
                val live = liveVisible()
                if (live.first.isNotBlank()) remember(live.first)
                if (live.second.any { it.name != "AUTO" && it.name != "DIRECT" }) return live
            } catch (_: Exception) {
            }
        }
        val now = SubFetch.selectedNow()
        return now to SubFetch.catalog(now)
    }

    private fun liveVisible(): Pair<String, List<ProxyNode>> {
        val (now, proxy) = groupNow()
        val seen = LinkedHashSet<String>()
        val out = ArrayList<ProxyNode>()
        fun add(n: ProxyNode, keepShell: Boolean) {
            if (!keepShell && isShell(n.name, n.type)) return
            if (seen.add(n.name)) out.add(n.copy(now = n.name == now))
        }
        proxy.forEach { add(it, it.name == "AUTO" || it.name == "DIRECT") }
        try {
            groupOf("AUTO").second.forEach { add(it, false) }
        } catch (_: Exception) {
        }
        providerNodes().forEach { add(it, false) }
        return now to out
    }

    private fun remember(name: String) {
        if (name.isBlank()) return
        try { Prefs.node = name } catch (_: Exception) {}
    }

    fun providerNodes(): List<ProxyNode> {
        val want = try { SubStore.ids().toSet() } catch (_: Exception) { emptySet() }
        val root = try {
            JSONObject(get("/providers/proxies"))
        } catch (_: Exception) {
            return emptyList()
        }
        val providers = root.optJSONObject("providers") ?: return emptyList()
        val out = ArrayList<ProxyNode>()
        val keys = providers.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            val p = providers.optJSONObject(key) ?: continue
            if (!isAirportProvider(key, p.optString("vehicleType"), want)) continue
            val arr = p.optJSONArray("proxies") ?: continue
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val name = o.optString("name")
                val type = o.optString("type", "Unknown")
                if (name.isBlank() || isShell(name, type)) continue
                out.add(ProxyNode(name, type, false))
            }
        }
        return out
    }

    fun groupOf(group: String): Pair<String, List<ProxyNode>> {
        val root = JSONObject(get("/proxies"))
        val all = root.getJSONObject("proxies")
        val g = all.optJSONObject(group)
            ?: all.optJSONObject("PROXY")
            ?: return "DIRECT" to listOf(ProxyNode("DIRECT", "Direct", true))
        val now = g.optString("now", "DIRECT")
        val names = g.optJSONArray("all")
        val out = ArrayList<ProxyNode>()
        if (names != null) {
            for (i in 0 until names.length()) {
                val n = names.getString(i)
                val meta = all.optJSONObject(n)
                out.add(ProxyNode(n, meta?.optString("type", "Unknown") ?: "Unknown", n == now))
            }
        }
        if (out.none { it.name == "DIRECT" }) out.add(0, ProxyNode("DIRECT", "Direct", now == "DIRECT"))
        return now to out
    }

    fun select(name: String) {
        remember(name)
        if (!alive()) return
        selectIn("PROXY", name)
        syncGlobal(name)
    }

    /**
     * 纯逻辑：GLOBAL 同步目标的尝试顺序。
     * 优先尝试用户选的 name（仅当 GLOBAL 成员包含它，兼容平铺节点配置）；否则回退 "PROXY"（GLOBAL 指向 PROXY
     * 即跟随 PROXY 当前节点）；GLOBAL 含 AUTO 时再兜底 AUTO。GLOBAL.all 是 DIRECT/REJECT/AUTO/PROXY 时结果只有 PROXY。
     */
    fun globalSyncOrder(name: String, globalAll: List<String>): List<String> {
        val out = ArrayList<String>()
        if (name.isNotBlank() && name in globalAll) out.add(name)
        if ("PROXY" in globalAll) out.add("PROXY")
        if ("AUTO" in globalAll) out.add("AUTO")
        return out.distinct()
    }

    /** 纯逻辑：全局模式需把 GLOBAL 指到 "PROXY" 的条件；已指向 PROXY 或成员不含 PROXY 时返回 null。 */
    fun globalModeTarget(globalNow: String, globalAll: List<String>): String? =
        if ("PROXY" in globalAll && globalNow != "PROXY") "PROXY" else null

    private fun jsonStringList(arr: org.json.JSONArray?): List<String> {
        if (arr == null) return emptyList()
        val out = ArrayList<String>(arr.length())
        for (i in 0 until arr.length()) {
            val s = arr.optString(i)
            if (s.isNotBlank()) out.add(s)
        }
        return out
    }

    /**
     * 同步 GLOBAL：按 globalSyncOrder 依次 PUT /proxies/GLOBAL，成功即停。
     * 真实配置 GLOBAL 成员为 DIRECT/REJECT/AUTO/PROXY，节点名不在其中，因此最终 GLOBAL.now == "PROXY"，
     * 实际出口跟随 PROXY 当前选中的节点。任何异常静默（不影响主选择结果）。
     */
    private fun syncGlobal(name: String) {
        try {
            val g = JSONObject(get("/proxies")).optJSONObject("proxies")?.optJSONObject("GLOBAL") ?: return
            val order = globalSyncOrder(name, jsonStringList(g.optJSONArray("all")))
            for (target in order) {
                if (trySelect("GLOBAL", target)) return
            }
        } catch (_: Exception) {
        }
    }

    /** 只读辅助：从 /proxies 的 PROXY / AUTO 列表里过滤出真实节点名（保留顺序）。 */
    fun realNodesFromProxies(root: JSONObject): List<String> {
        val all = root.optJSONObject("proxies") ?: return emptyList()
        val out = LinkedHashSet<String>()
        for (g in listOf("PROXY", "AUTO")) {
            val arr = all.optJSONObject(g)?.optJSONArray("all") ?: continue
            for (i in 0 until arr.length()) {
                val n = arr.optString(i)
                if (n.isBlank()) continue
                val meta = all.optJSONObject(n) ?: continue
                val type = meta.optString("type", "Unknown")
                if (!isShell(n, type)) out.add(n)
            }
        }
        return out.toList()
    }

    /**
     * 当前可用真实节点名：优先 providerNodes()（file provider 真实节点）；为空再回退 /proxies 的 PROXY/AUTO 列表。
     * 不修改 providerNodes() 既有语义。
     */
    fun availableRealNodes(): List<String> {
        try {
            val fromProviders = providerNodes().map { it.name }.filter { it.isNotBlank() }
            if (fromProviders.isNotEmpty()) return fromProviders.distinct()
        } catch (_: Exception) {
        }
        return try {
            realNodesFromProxies(JSONObject(get("/proxies")))
        } catch (_: Exception) {
            emptyList()
        }
    }

    /**
     * 纯逻辑：决定 PROXY 应选择哪个节点。
     * - 无真实候选 → null（保持现状，PROXY 默认 DIRECT）；
     * - 已选有效真实节点 → 保留；
     * - 已选 "AUTO" / "PROXY"（有效分组选择）→ 保留；
     * - 空白 / DIRECT / REJECT / 其他分组壳 / 不在候选列表 → 选第一个真实节点。
     */
    fun chooseNode(pref: String, candidates: List<String>): String? {
        val real = candidates.filter { it.isNotBlank() && !isShell(it, "") }.distinct()
        if (real.isEmpty()) return null
        val p = pref.trim()
        if (p == "AUTO" || p == "PROXY") return p
        if (p.isNotEmpty() && p !in SHELL_NAMES && p in real) return p
        return real.first()
    }

    /**
     * 节点自愈：按当前 Prefs.node 与可用真实节点，必要时自动选中第一个真实节点并写回 Prefs.node / GLOBAL。
     * 返回应生效的选择（真实节点名 / AUTO / PROXY），没有任何真实节点时返回 null。
     */
    fun healSelection(): String? {
        val pref = try { Prefs.node } catch (_: Exception) { "" }
        val chosen = chooseNode(pref, availableRealNodes()) ?: return null
        if (chosen == "PROXY") return chosen
        try {
            // AUTO 为有效分组选择；真实节点（含自动选出的第一个）都由 select 写 Prefs.node 并同步 GLOBAL
            select(chosen)
        } catch (_: Exception) {
        }
        return chosen
    }

    private val GROUP_ORDER = listOf(
        Triple("GLOBAL", "GLOBAL", "Selector"),
        Triple("PROXY", "节点选择", "Selector"),
        Triple("AUTO", "自动选择", "URLTest")
    )

    /**
     * 代理页分组数据：
     * - mihomo 存活时读 /proxies，按 GLOBAL → PROXY（节点选择）→ AUTO（自动选择）顺序返回存在的分组；
     * - nodes 只保留真实节点（过滤 DIRECT/AUTO/分组壳），delay 取 history 中最后一条正延迟；
     * - now 取分组实际选中的节点，缺失回退 Prefs.node；
     * - 内核未存活时用 SubFetch.catalog() 合成 GLOBAL / 节点选择 / 自动选择。
     */
    fun proxyGroups(): List<ProxyGroup> {
        val prefNode = try { Prefs.node } catch (_: Exception) { "" }
        if (alive()) {
            try {
                val live = parseProxyGroups(JSONObject(get("/proxies")), prefNode)
                if (live.isNotEmpty() && live.any { it.nodes.isNotEmpty() }) return live
            } catch (_: Exception) {
            }
        }
        val now = SubFetch.selectedNow()
        val catalog = try { SubFetch.catalog(now) } catch (_: Exception) { emptyList() }
        return synthGroups(catalog, now)
    }

    /** 纯逻辑：解析 /proxies JSON 为代理页分组。 */
    fun parseProxyGroups(root: JSONObject, prefNode: String = ""): List<ProxyGroup> {
        val all = root.optJSONObject("proxies") ?: return emptyList()
        val out = ArrayList<ProxyGroup>()
        for ((key, title, fallbackType) in GROUP_ORDER) {
            val g = all.optJSONObject(key) ?: continue
            val now = g.optString("now").ifBlank { prefNode }
            val names = g.optJSONArray("all") ?: continue
            val nodes = ArrayList<ProxyNode>()
            val seen = HashSet<String>()
            for (i in 0 until names.length()) {
                val n = names.optString(i)
                if (n.isBlank() || n == key || n == title) continue
                val meta = all.optJSONObject(n)
                val type = meta?.optString("type").orEmpty().ifBlank { "Unknown" }
                if (isShell(n, type)) continue
                if (!seen.add(n)) continue
                nodes.add(ProxyNode(n, type, n == now, historyDelay(meta)))
            }
            out.add(
                ProxyGroup(
                    key = key,
                    name = title,
                    type = g.optString("type").ifBlank { fallbackType },
                    now = now,
                    nodes = nodes
                )
            )
        }
        return out
    }

    /** 纯逻辑：内核未存活时用本地目录合成代理组（GLOBAL / 节点选择 / 自动选择）。 */
    fun synthGroups(catalog: List<ProxyNode>, now: String): List<ProxyGroup> {
        val real = catalog.filter { it.name.isNotBlank() && !isShell(it.name, it.type) }
            .distinctBy { it.name }
            .map { it.copy(now = it.name == now, delay = 0) }
        return listOf(
            ProxyGroup("GLOBAL", "GLOBAL", "Selector", now, real),
            ProxyGroup("PROXY", "节点选择", "Selector", now, real),
            ProxyGroup("AUTO", "自动选择", "URLTest", now, real)
        )
    }

    /** /proxies 里节点 meta.history 的最后一条正 delay；没有则 0。 */
    private fun historyDelay(meta: JSONObject?): Int {
        val arr = meta?.optJSONArray("history") ?: return 0
        for (i in arr.length() - 1 downTo 0) {
            val d = arr.optJSONObject(i)?.optInt("delay", 0) ?: 0
            if (d > 0) return d
        }
        return 0
    }

    /**
     * 在指定分组选节点：写入 Prefs.node；PROXY 必选，GLOBAL 存在时同步选；
     * AUTO（url-test）或 GLOBAL 上点击节点等价于在 PROXY 选中该节点。失败返回 false，不抛异常。
     */
    fun selectInGroup(groupKey: String, name: String): Boolean {
        if (name.isBlank()) return false
        remember(name)
        if (!alive()) return true // 内核未跑：仅持久化选择，下次启动由 Prefs.node 应用
        return try {
            val primary = when (groupKey) {
                "PROXY", "AUTO", "GLOBAL", "" -> trySelect("PROXY", name)
                else -> trySelect(groupKey, name)
            }
            // GLOBAL 存在时同步：节点名不是 GLOBAL 成员则回退指向 PROXY（GLOBAL 分支点击节点也走这里）
            syncGlobal(name)
            primary
        } catch (_: Exception) {
            false
        }
    }

    private fun trySelect(group: String, name: String): Boolean = try {
        selectIn(group, name)
        true
    } catch (_: Exception) {
        false
    }

    /** 分组测速的候选分组顺序（纯逻辑）：GLOBAL → PROXY；AUTO → AUTO 失败回退 PROXY。 */
    fun delayGroupOrder(groupKey: String): List<String> = when (groupKey) {
        "PROXY", "GLOBAL" -> listOf("PROXY")
        "AUTO" -> listOf("AUTO", "PROXY")
        "" -> listOf("PROXY")
        else -> listOf(groupKey, "PROXY")
    }

    /** 对分组测速：返回 节点名→延迟(ms，失败 -1)；内核/接口不可用时返回当前分组节点的 -1 映射。 */
    fun groupDelay(groupKey: String): Map<String, Int> {
        for (g in delayGroupOrder(groupKey)) {
            try {
                return delayGroup(g)
            } catch (_: Exception) {
            }
        }
        val grp = try { proxyGroups().firstOrNull { it.key == groupKey } } catch (_: Exception) { null }
        return grp?.nodes?.associate { it.name to -1 } ?: emptyMap()
    }

    private fun selectIn(group: String, name: String) {
        put("/proxies/${encodeProxy(group)}", JSONObject().put("name", name).toString())
    }

    fun delay(name: String): Int {
        val enc = encodeProxy(name)
        val body = open("GET", "/proxies/$enc/delay?$delayQuery", null, 3000, 12000)
        val n = JSONObject(body).optInt("delay", 0)
        return if (n > 0) n else -1
    }

    /** FLClash 同款：一组并行测速，避免节点名空格被编成 + 后 404。 */
    fun delayGroup(group: String = "PROXY"): Map<String, Int> {
        val enc = encodeProxy(group)
        val body = open("GET", "/group/$enc/delay?$delayQuery", null, 3000, 60000)
        val obj = JSONObject(body)
        val out = LinkedHashMap<String, Int>()
        val keys = obj.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            val n = obj.optInt(k, 0)
            out[k] = if (n > 0) n else -1
        }
        return out
    }

    fun encodeProxy(name: String): String =
        java.net.URLEncoder.encode(name, "UTF-8").replace("+", "%20")

    private val delayQuery: String
        get() = "timeout=8000&url=" + java.net.URLEncoder.encode(
            "https://www.gstatic.com/generate_204",
            "UTF-8"
        )

    fun updateSub(): String {
        val items = try { SubStore.all() } catch (_: Exception) { emptyList() }
        if (items.isEmpty()) throw IllegalStateException("还没添加机场订阅")
        val errs = ArrayList<String>()
        var pulled = 0
        val kernel = alive()
        items.forEach { item ->
            try {
                pulled += SubFetch.pull(item)
            } catch (e: Exception) {
                errs += e.message ?: "失败"
            }
            if (kernel) {
                try {
                    open("PUT", "/providers/proxies/${encodeProxy(item.id)}", "", 4000, 15000)
                } catch (e: Exception) {
                    errs += e.message ?: "内核没吃到文件"
                }
            }
        }
        if (kernel) Thread.sleep(400)
        val n = if (kernel) {
            try { providerNodes().size } catch (_: Exception) { SubFetch.catalogCount() }
        } else {
            SubFetch.catalogCount()
        }
        // 运行中刷新订阅后同样自愈选中节点：旧选择是 DIRECT/REJECT/空白/失效时自动选第一个真实节点。
        if (kernel) {
            try { healSelection() } catch (_: Exception) {}
        }
        if (n > 0) return "订阅已刷新，$n 个节点"
        if (pulled > 0) return "订阅已刷新，$pulled 个节点"
        throw IllegalStateException(
            if (errs.isNotEmpty()) errs.joinToString("；") else "机场没返回 Clash 节点"
        )
    }

    fun isShell(name: String, type: String): Boolean {
        if (name in SHELL_NAMES) return true
        return type.lowercase() in GROUP_TYPES
    }

    private fun isAirportProvider(name: String, vehicle: String, want: Set<String>): Boolean {
        if (name.equals("default", true)) return false
        if (vehicle.equals("Compatible", true)) return false
        return want.isEmpty() || name in want
    }

    private val SHELL_NAMES = setOf("DIRECT", "REJECT", "COMPATIBLE", "PASS", "GLOBAL", "PROXY", "AUTO", "DNS")
    private val GROUP_TYPES = setOf(
        "direct", "reject", "compatible", "pass", "dns",
        "selector", "urltest", "fallback", "loadbalance", "relay"
    )

    fun connections(): List<LiveConn> {
        val root = JSONObject(get("/connections"))
        val arr = root.optJSONArray("connections") ?: return emptyList()
        val out = ArrayList<LiveConn>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val meta = o.optJSONObject("metadata") ?: JSONObject()
            val host = meta.optString("host").ifBlank { meta.optString("destinationIP") }
            if (host.isBlank() || host.startsWith("127.") || host == "::1") continue
            val chains = o.optJSONArray("chains")
            val chain = if (chains != null && chains.length() > 0) chains.getString(0) else ""
            val dstIp = meta.optString("destinationIP")
            val srcPort = meta.optInt("sourcePort", 0).let { if (it > 0) it else meta.optString("sourcePort").toIntOrNull() ?: 0 }
            val dstPort = meta.optString("destinationPort").ifBlank {
                meta.optInt("destinationPort", 0).takeIf { it > 0 }?.toString().orEmpty()
            }
            out.add(
                LiveConn(
                    o.optString("id"),
                    host,
                    o.optString("rule"),
                    chain,
                    meta.optString("network"),
                    meta.optString("process").ifBlank { meta.optString("processPath") },
                    dstPort,
                    meta.optInt("uid", 0),
                    meta.optString("sourceIP"),
                    srcPort,
                    dstIp,
                    meta.optString("type")
                )
            )
            if (ConnLabel.isFakeIp(dstIp) && host.isNotBlank()) AppNames.rememberFakeIp(host, dstIp)
        }
        return out
    }

    fun trafficBytes(): Long {
        val root = JSONObject(get("/connections"))
        return root.optLong("uploadTotal") + root.optLong("downloadTotal")
    }

    fun configs(): JSONObject = JSONObject(get("/configs"))

    fun setInterfaceName(name: String) {
        if (name.isBlank()) return
        patch("/configs", JSONObject().put("interface-name", name).toString())
    }

    fun dnsQuery(name: String, type: String = "A"): String {
        val enc = encodeProxy(name)
        val body = open("GET", "/dns/query?name=$enc&type=$type", null, 2500, 8000)
        val obj = JSONObject(body)
        val status = obj.optInt("Status", -1)
        val ans = obj.optJSONArray("Answer")
        val data = if (ans != null && ans.length() > 0) {
            (0 until ans.length()).joinToString(",") { i ->
                ans.getJSONObject(i).optString("data")
            }
        } else ""
        return if (data.isNotBlank()) data else "Status=$status 无记录"
    }

    private fun get(path: String): String = open("GET", path, null, 2500, 5000)
    private fun put(path: String, body: String): String = open("PUT", path, body, 2500, 8000)
    private fun patch(path: String, body: String): String = open("PATCH", path, body, 2500, 5000)

    private fun open(method: String, path: String, body: String?, connectMs: Int, readMs: Int): String {
        val conn = (URL(BASE + path).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = connectMs
            readTimeout = readMs
            setRequestProperty("Content-Type", "application/json")
            if (body != null) {
                doOutput = true
                outputStream.use { it.write(body.toByteArray()) }
            }
        }
        return try {
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader()?.readText().orEmpty()
            if (code !in 200..299) throw IllegalStateException("HTTP $code $text")
            text
        } finally {
            conn.disconnect()
        }
    }
}
