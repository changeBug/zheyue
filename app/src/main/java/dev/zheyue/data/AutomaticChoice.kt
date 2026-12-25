package dev.zheyue.data

/** 自动选择只比较同一轮的真实成功样本，失败时绝不回落为 DIRECT。 */
internal object AutomaticChoice {
    const val PERIOD_MS = 300_000L
    const val MARGIN_MS = 50
    private const val BATCH = 64

    /** 网络整体不可用时不重复等待。只为少量失败项补测一轮，上限八条。 */
    fun retries(nodes: List<Node>, samples: Map<String,Int>): List<Node> {
        val failed = nodes.filter { (samples[it.name] ?: 0)<0 }
        val limit = (nodes.size/4).coerceIn(1,8)
        return if (failed.size in 1..limit && samples.values.any { it>0 }) failed else emptyList()
    }

    /** 单独测速和补测只装载目标节点和原解析配置，不带入策略组和周期检查。 */
    fun probeProfile(profile: Profile, targets: List<Node>): Profile {
        require(targets.isNotEmpty())
        return profile.copy(nodes=targets,selected=targets.first().name,rules=listOf("MATCH,GLOBAL"),
            policy=RoutingPolicy(),measurements=emptyMap(),autoSelect=false)
    }

    /** 数据量大时分轮覆盖，始终包含当前节点。手动测速不受自动轮次的数量限制。 */
    fun batch(profile: Profile, round: Int): List<Node> {
        if (profile.nodes.size<=BATCH) return profile.nodes
        val candidates = profile.nodes.filter { it.name!=profile.selected }
        val start = (round.toLong()*(BATCH-1)%candidates.size).toInt()
        return listOf(profile.current)+List(BATCH-1) { candidates[(start+it)%candidates.size] }
    }

    /** 首次选择取最快者，持续运行时只有当前失败或至少快 50 ms 才切换。 */
    fun best(profile: Profile, measured: Map<String,Int>, first: Boolean = false): String? {
        val fastest = profile.nodes.asSequence().filter { (measured[it.name] ?: 0)>0 }
            .minByOrNull { measured.getValue(it.name) } ?: return null
        val current = measured[profile.selected]
        if (!first && current!=null && current>0 && current-measured.getValue(fastest.name)<MARGIN_MS) return profile.selected
        return fastest.name
    }
}
