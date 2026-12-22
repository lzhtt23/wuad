package app.wuad.core

object HostlistParse {
    /** 解析结果：blocked 为净拦截域名（已剔除例外），exceptions 为例外域名。 */
    data class Parsed(val blocked: Set<String>, val exceptions: Set<String>)

    private val HOSTS_PREFIXES = setOf(
        "0.0.0.0", "127.0.0.1", "::", "::1", "::0", "0:0:0:0:0:0:0:0", "0:0:0:0:0:0:0:1"
    )

    fun host(line: String): String? {
        return parseBlockLine(line)
    }

    /**
     * 解析 AdGuard / hosts / 纯域名混合名单：
     * - `||domain^`、`0.0.0.0 domain`、`domain` 视为拦截；
     * - `@@||domain^` 视为例外（自身不拦截，并从拦截集合里剔除该域及其子域）；
     * - `!` `#` `[` 开头的注释/头、`$` 修饰规则、通配符 `*`、正则 `/.../`、路径规则一律忽略。
     */
    fun parseList(lines: Iterable<String>): Parsed {
        val blocked = HashSet<String>()
        val exceptions = HashSet<String>()
        for (raw in lines) {
            if (isIgnored(raw)) continue
            val s = raw.trim()
            if (s.startsWith("@@")) {
                parseException(s)?.let { exceptions.add(it) }
            } else {
                parseBlockLine(s)?.let { blocked.add(it) }
            }
        }
        if (exceptions.isNotEmpty()) {
            blocked.removeAll { host ->
                exceptions.any { host == it || host.endsWith(".$it") }
            }
        }
        return Parsed(blocked, exceptions)
    }

    fun parseList(lines: Sequence<String>): Parsed = parseList(lines.asIterable())

    fun parseException(raw: String): String? {
        val s = raw.trim()
        if (!s.startsWith("@@")) return null
        if (isIgnored(s)) return null
        val rest = s.removePrefix("@@").trim()
        return when {
            rest.startsWith("||") -> adblockDomain(rest.removePrefix("||"))
            rest.startsWith("|") -> null
            else -> domainOf(rest)
        }
    }

    private fun isIgnored(raw: String): Boolean {
        val s = raw.trim()
        if (s.isEmpty()) return true
        if (s.startsWith("!") || s.startsWith("#") || s.startsWith("[") || s.startsWith(";")) return true
        // 修饰规则（$third-party 等）、元素隐藏规则、正则规则
        if (s.contains('$') || s.contains('*') || s.contains("##") || s.contains("#@#") ||
            s.contains("#?#") || s.contains("#$#") || s.contains("#%#")
        ) return true
        return false
    }

    private fun parseBlockLine(raw: String): String? {
        val s = raw.trim()
        if (isIgnored(s) || s.startsWith("@@")) return null
        if (s.startsWith("||")) return adblockDomain(s.removePrefix("||"))
        if (s.startsWith("|") || s.startsWith("/") || s.contains('^')) return null
        val body = s.substringBefore('#').trim()
        if (body.isEmpty()) return null
        val parts = body.split(Regex("\\s+"))
        return if (parts.size == 1) {
            domainOf(parts[0])
        } else if (parts.size == 2 && parts[0] in HOSTS_PREFIXES) {
            domainOf(parts[1])
        } else {
            null
        }
    }

    private fun adblockDomain(body: String): String? {
        var d = body
        if (d.endsWith("|")) d = d.dropLast(1)
        // `||domain^` 只接受以 ^ 结束的纯域名；`||domain^|` 也接受
        if (!d.endsWith("^")) return null
        d = d.dropLast(1)
        if (d.contains('/') || d.contains('^') || d.contains('|')) return null
        return domainOf(d)
    }

    private fun domainOf(raw: String?): String? {
        val h = raw?.trim()?.trim('.')?.lowercase() ?: return null
        if (h.isEmpty() || h == "localhost") return null
        if (!h.contains('.')) return null
        if (h.any { it.isWhitespace() || it in "*/^$|:@#?&=%+\\" }) return null
        return h
    }
}
