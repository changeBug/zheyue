package dev.zheyue.data

import org.json.JSONArray
import org.json.JSONObject

/** 只保存已订阅节点所需的解析器，原始通配规则不会扩展到用户访问的网站。 */
internal object NodeDns {
    /** 仅保存确定的解析器地址，不能让订阅修改本机监听或全局路由。 */
    private fun resolver(text: String) = DnsEndpoint.normalize(text)

    /** 节点域名与 DNS 主机使用同一套边界校验。 */
    private fun domain(value: String) = DnsEndpoint.domain(value)

    /** 既接受单地址，也接受地址数组，限制批量配置的资源消耗。 */
    fun servers(raw: Any?): List<String> {
        val entries = if (raw is List<*>) raw else listOf(raw)
        return entries.asSequence().take(32).filterIsInstance<String>().mapNotNull(::resolver).distinct().take(4).toList()
    }

    /** 仅影响节点主机名。专用服务器优先，未提供时才使用订阅的常规上游。 */
    fun defaults(dns: Map<*,*>?): List<String> {
        if (dns==null || dns["enable"]==false) return emptyList()
        return servers(dns["proxy-server-nameserver"]).ifEmpty { servers(dns["nameserver"]) }
    }

    /** 每条规则只解析一次，大订阅不再为每个节点反复执行域名校验。 */
    private class Rule(val prefix: String, val suffix: String, val servers: List<String>) {
        val rank = suffix.length*4 + when (prefix) { "" -> 1024; "*." -> 2; "." -> 1; else -> 0 }
        private val tail = ".$suffix"

        /** 匹配完整标签，避免将相似后缀的无关域名交给专用解析器。 */
        fun matches(host: String) = when (prefix) {
            "+." -> host == suffix || host.endsWith(tail)
            "*." -> host.endsWith(tail) && host.indexOf('.') == host.length-tail.length
            "." -> host.endsWith(tail)
            else -> host == suffix
        }
    }

    /** 先匹配节点专用策略，再匹配通用策略，精确主机名优先于后缀。限制展开规模和配置体积。 */
    fun extract(dns: Map<*,*>?, nodes: List<Node>): Map<String,List<String>> {
        if (dns == null || dns["enable"]==false) return emptyMap()
        val hosts = nodes.mapNotNull { domain(JSONObject(it.config).optString("server")) }.toSet()
        val result = linkedMapOf<String,List<String>>()
        var budget = 512*1024
        for (key in listOf("proxy-server-nameserver-policy","nameserver-policy")) {
            val policies = dns[key] as? Map<*,*> ?: continue
            val rules = policies.entries.asSequence().take(512).flatMap { (pattern,raw) ->
                val servers = servers(raw)
                if (servers.isEmpty() || pattern !is String) emptySequence()
                else pattern.splitToSequence(',').take(512).mapNotNull {
                    val part = it.trim()
                    val prefix = listOf("+.","*.",".").firstOrNull { p -> part.startsWith(p) }.orEmpty()
                    domain(part.removePrefix(prefix))?.let { name -> Rule(prefix,name,servers) }
                }
            }.take(512).sortedByDescending { it.rank }.toList()
            for (host in hosts) {
                if (host in result) continue
                val found = rules.firstOrNull { it.matches(host) }?.servers ?: continue
                budget -= host.length + found.sumOf { it.length }
                if (budget < 0) throw InputError("节点专用 DNS 配置过大")
                result[host] = found
            }
        }
        return result
    }

    /** 显式保存已筛选的主机与解析器数组，避免在配置中保留规则脚本。 */
    fun encode(entries: Map<String,List<String>>) = JSONObject().apply {
        entries.forEach { (host,servers) -> put(host,JSONArray(servers)) }
    }

    /** 老版配置无此字段，刷新订阅后自然补齐。 */
    fun decode(json: JSONObject?): Map<String,List<String>> = buildMap {
        if (json != null) for (name in json.keys()) {
            val key = domain(name) ?: continue
            val servers = json.optJSONArray(name)?.strings()?.mapNotNull(::resolver)?.take(4).orEmpty()
            if (servers.isNotEmpty()) put(key,servers)
        }
    }
}
