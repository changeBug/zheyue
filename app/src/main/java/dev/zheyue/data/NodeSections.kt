package dev.zheyue.data

/** 分组是订阅节点的视图，不复制密码、选择状态、收藏和测速缓存。 */
internal data class NodeSection(val group: PolicyGroup?, val nodes: List<Node>) {
    val title get() = group?.name ?: "未分组"
    val label get() = group?.label ?: "其他节点"
}

/** 搜索支持订阅原名、国家代码和节点名中的城市。 */
internal fun Node.matchesSearch(value: String) = value.isEmpty() || name.contains(value,true) || country.equals(value,true)

/** 多层组可以引用同一个节点。一个组内只出现一次，不同组保留各自的成员关系。 */
internal fun Profile.sections(): List<NodeSection> {
    if (policy.groups.isEmpty()) return emptyList()
    val byName = nodes.associateBy { it.name }
    val resolved = mutableMapOf<String,List<Node>>()
    val seen = mutableSetOf<String>()
    // 解析阶段已按依赖顺序排好组，按顺序合并直接成员和嵌套组，不需要递归。
    for (group in policy.groups) {
        val members=linkedMapOf<String,Node>()
        for (name in group.members) {
            val direct=byName[name]
            if (direct!=null) members[name]=direct
            else resolved[name]?.forEach { members[it.name]=it }
        }
        val entries=members.values.toList()
        resolved[group.name]=entries
        seen.addAll(members.keys)
    }
    val rows=policy.displayGroups.map { NodeSection(it,resolved.getValue(it.name)) }
    val other=nodes.filterNot { it.name in seen }
    return if (other.isEmpty()) rows else rows+NodeSection(null,other)
}

/** 组名命中时展示完整分组，否则只展示含匹配节点的组。 */
internal fun List<NodeSection>.searchSections(raw: String): List<NodeSection> {
    val query=raw.trim()
    if (query.isEmpty()) return this
    return mapNotNull { item ->
        if (item.title.contains(query,true)) item
        else item.nodes.filter { it.matchesSearch(query) }.takeIf { it.isNotEmpty() }?.let { item.copy(nodes=it) }
    }
}

/** 测速期间固定上轮顺序，数字实时更新。补测已计数的节点时只更新延迟。 */
internal data class ProbeProgress(val total: Int, val ranking: Map<String,Int>,
    val completed: Int = 0, val retryTotal: Int = 0, val retried: Int = 0) {
    val retrying get() = retryTotal>0
    val count get() = if (retrying) "$retried/$retryTotal" else "$completed/$total"
    val label get() = if (retrying) "补测 $count" else "测速 $count"
    val fraction get() = if (retrying) retried.toFloat()/retryTotal else completed.toFloat()/total

    /** 补测显示单独的进度，不增加本轮节点总数。 */
    fun advance(initial: Boolean) = if (initial) copy(completed=completed+1) else copy(retried=retried+1)
}

/** 稳定排序只改变屏幕上的顺序。同延迟保持订阅顺序，失败和未测节点始终靠后。 */
internal fun List<Node>.byLatency(samples: Map<String,Int>, ascending: Boolean): List<Node> {
    if (samples.isEmpty()) return this
    return sortedBy { node ->
        val ms = samples[node.name]
        when {
            ms==null || ms<=0 -> Long.MAX_VALUE
            ascending -> ms.toLong()
            else -> -ms.toLong()
        }
    }
}
