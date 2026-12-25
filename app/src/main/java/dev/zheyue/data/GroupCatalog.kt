package dev.zheyue.data

import com.google.re2j.Pattern
import com.google.re2j.PatternSyntaxException

/** 一次导入仅建立一个目录，分组筛选只读取节点名称、协议和已经内联的集合。 */
internal class GroupCatalog(
    private val nodeTypes: Map<String,String>,
    private val providers: Map<String,List<String>>,
    definitions: List<*>
) {
    private val types = buildMap {
        putAll(nodeTypes)
        for (item in definitions) {
            val group=item as? Map<*,*> ?: continue
            val name=(group["name"] as? String)?.trim() ?: continue
            if (name !in nodeTypes) put(name,group["type"].toString())
        }
    }
    private val directNames = (nodeTypes.keys - providers.values.flatten().toSet()).sorted()
    private val providerNames = providers.keys.sorted()
    private var comparisons = 0L

    /** 兼容内核的类型名与用户常写的协议简称，例如 Shadowsocks、ss。 */
    private fun typeKey(value: String): String = when (val key=value.trim().lowercase().replace("-","").replace("_","")) {
        "shadowsocks" -> "ss"
        "shadowsocksr" -> "ssr"
        "selector" -> "select"
        "hy2" -> "hysteria2"
        else -> key
    }

    /** 仅编译 RE2 的常用表达式，拒绝无法保证执行成本的扩展语法，不回退到平台回溯引擎。 */
    private fun patterns(value: Any?): List<Pattern>? {
        if (value==null || value=="") return emptyList()
        if (value !is String || value.length>512) return null
        val parts=value.split('`')
        if (parts.size>8 || parts.any(String::isEmpty)) return null
        return try { parts.map { Pattern.compile(it) } }
        catch (_: PatternSyntaxException) { null }
    }

    /** 正向过滤只匹配自动引入的节点与集合，显式成员按声明保留。排除条件最后作用于全组。 */
    fun members(group: Map<*,*>): List<String>? {
        val include=patterns(group["filter"]) ?: return null
        val exclude=patterns(group["exclude-filter"]) ?: return null
        val excludeType=group["exclude-type"] ?: ""
        if (excludeType !is String || excludeType.length>512) return null
        val excluded=excludeType.split('|').map(::typeKey).filter { it.isNotBlank() }.toSet()
        val all=group["include-all"]==true
        val allDirect=all || group["include-all-proxies"]==true
        val allProviders=all || group["include-all-providers"]==true
        val direct=(group["proxies"] as? List<*>).orEmpty()
        if (direct.any { it !is String }) return null
        val use=if (allProviders) providerNames else (group["use"] as? List<*>).orEmpty()
        if (use.any { it !is String || it !in providers }) return null
        val sources=use.filterIsInstance<String>().distinct().map { providers.getValue(it) }
        // 大量空匹配不能绕开最终成员数量限制。先按候选数量为本次导入设置筛选预算。
        val size=direct.size + sources.sumOf { it.size } + if (allDirect) directNames.size else 0
        comparisons += size.toLong()*(1+include.size+exclude.size)
        if (comparisons>1_000_000L) throw InputError("策略组过滤条件过多，请精简订阅")
        val result=linkedSetOf<String>()
        direct.filterIsInstance<String>().mapTo(result) { it.trim() }
        if (allDirect) directNames.filterTo(result) { name -> include.isEmpty() || include.any { it.matcher(name).find() } }
        for (names in sources) {
            if (include.isEmpty()) result.addAll(names)
            else for (pattern in include) names.filterTo(result) { pattern.matcher(it).find() }
        }
        // 多个来源用反引号指定的筛选顺序合并，保持同一筛选条件下的原始顺序。
        val ordered=if (include.size>1 && sources.size+(if (direct.isNotEmpty() || allDirect) 1 else 0)>1) {
            val byFilter=linkedSetOf<String>()
            for (pattern in include) result.filterTo(byFilter) { pattern.matcher(it).find() }
            byFilter.addAll(result)
            byFilter.toList()
        } else result.toList()
        val filtered=ordered.filterNot { name ->
            exclude.any { it.matcher(name).find() } || (excluded.isNotEmpty() && typeKey(types[name] ?: name) in excluded)
        }
        if (filtered.isNotEmpty()) return filtered
        // 禁止静默回退到直连。订阅明确提供了回退节点时才接受，其他空组由上层提示未加载。
        val fallback=group["empty-fallback"] as? String ?: return null
        return if (fallback in nodeTypes || fallback in setOf("DIRECT","REJECT","REJECT-DROP")) listOf(fallback) else null
    }
}
