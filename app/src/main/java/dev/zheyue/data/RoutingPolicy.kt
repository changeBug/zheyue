package dev.zheyue.data

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/** 策略组只保存成员、算法和节奏。测速目标由本机提供，远程配置不能指定额外的访问地址。 */
data class PolicyGroup(
    val name: String, val type: String, val members: List<String>,
    val interval: Int, val tolerance: Int, val strategy: String = "consistent-hashing",
    val originalIndex: Int = 0, val defaultSelected: String? = null, val disableUdp: Boolean = false
) {
    /** 显式手选优先于订阅默认值，失效的默认值由首个有效成员接替。 */
    fun selection(choice: String?) = choice?.takeIf { it in members } ?: defaultSelected?.takeIf { it in members } ?: members.first()

    /** 将所选成员放到第一位，保证首次加载和再次连接的结果一致。 */
    fun config(choice: String?, testUrl: String): JSONObject {
        val selected = if (type=="select") {
            val head=selection(choice)
            listOf(head)+members.filterNot { it==head }
        } else members
        return JSONObject().put("type",type).put("name",name).put("proxies",JSONArray(selected)).apply {
            if (disableUdp) put("disable-udp",true)
            if (type!="select") {
                put("url",testUrl).put("interval",interval).put("lazy",true).put("expected-status","204").put("timeout",5000)
                if (type=="url-test") put("tolerance",tolerance)
                if (type=="load-balance") put("strategy",strategy)
            }
        }
    }

    /** 组名与类型分开显示，用户可以判断该组会不会额外测速。 */
    val label get() = when(type) {
        "url-test" -> "自动选择"
        "fallback" -> "故障转移"
        "load-balance" -> "负载均衡"
        else -> "手动选择"
    }
}

/** 普通模式始终以首页节点作为出口。用户显式选择订阅策略时才恢复规则里的具体组名。 */
data class RoutingPolicy(
    val groups: List<PolicyGroup> = emptyList(), val targets: Map<Int,String> = emptyMap(),
    val enabled: Boolean = false, val choices: Map<String,String> = emptyMap(),
    val fakeIpFilter: List<String> = emptyList()
) {
    /** 执行顺序按依赖排序，展示顺序与原始订阅保持一致。 */
    val displayGroups get() = groups.sortedBy { it.originalIndex }

    /** 原订阅更新时移除已不存在的组与成员，不能把旧名称套到别的订阅上。 */
    fun inherit(old: RoutingPolicy?): RoutingPolicy {
        if (old==null) return this
        val valid = old.choices.filter { (name,value) ->
            groups.any { it.type=="select" && it.name==name && value in it.members }
        }
        return copy(enabled=old.enabled && targets.isNotEmpty(),choices=valid)
    }

    /** 实际代理目标不做全局字符串替换，避免误改域名中的 GLOBAL 字样。 */
    fun rules(base: List<String>): List<String> = if (!enabled) base else base.mapIndexed { index, rule ->
        val target = targets[index] ?: return@mapIndexed rule
        val parts = rule.split(',').toMutableList()
        val at = if (parts.first()=="MATCH") 1 else 2
        if (parts.getOrNull(at)=="GLOBAL") parts[at]=target
        parts.joinToString(",")
    }

    /** 加密区只保存提取过的结构。 */
    fun encode() = JSONObject().put("groups",JSONArray(groups.map { group ->
        JSONObject().put("name",group.name).put("type",group.type).put("members",JSONArray(group.members))
            .put("interval",group.interval).put("tolerance",group.tolerance).put("strategy",group.strategy)
            .put("originalIndex",group.originalIndex).put("defaultSelected",group.defaultSelected).put("disableUdp",group.disableUdp)
    })).put("targets",JSONObject().apply { targets.forEach { (i,v) -> put(i.toString(),v) } })
        .put("choices",JSONObject(choices)).put("enabled",enabled).put("filter",JSONArray(fakeIpFilter))

    companion object {
        /** 兼容旧版未保存分组的配置。 */
        fun decode(json: JSONObject?): RoutingPolicy {
            if (json==null) return RoutingPolicy()
            val entries = json.getJSONArray("groups")
            val groups = (0 until entries.length()).map { i ->
                val g = entries.getJSONObject(i)
                PolicyGroup(g.getString("name"),g.getString("type"),g.getJSONArray("members").strings(),
                    g.getInt("interval"),g.getInt("tolerance"),g.getString("strategy"),g.optInt("originalIndex",0),
                    g.optString("defaultSelected").takeIf { it.isNotEmpty() },g.optBoolean("disableUdp"))
            }
            val targets = json.getJSONObject("targets")
            val choices = json.getJSONObject("choices")
            return RoutingPolicy(groups,targets.keys().asSequence().associate { it.toInt() to targets.getString(it) },
                json.optBoolean("enabled"),choices.keys().asSequence().associateWith { choices.getString(it) },
                json.optJSONArray("filter")?.strings().orEmpty())
        }
    }
}

/** 显式解析可离线执行的规则和策略组，不使用任意远程脚本、文件或外部控制配置。 */
internal object PolicyReader {
    private val types = setOf("select","url-test","fallback","load-balance")
    private val builtins = setOf("DIRECT","REJECT","REJECT-DROP")
    private val allowed = setOf("GEOIP","DOMAIN","DOMAIN-SUFFIX","DOMAIN-KEYWORD","IP-CIDR","IP-CIDR6","DST-PORT","SRC-PORT","NETWORK")
    private val domainFilter = Regex("""(?:[+*]\.)?[a-zA-Z0-9_-]+(?:\.[a-zA-Z0-9_-]+)*""")
    private val knownUnsupported = setOf("PROCESS-NAME","PROCESS-PATH","GEOSITE","RULE-SET","AND","OR","NOT","DOMAIN-REGEX","SUB-RULE")
    private const val MAX_RULES = 32_768

    /** 遍历时只接纳成员已经就绪的组，丢弃悬空与循环依赖并报告，避免整份配置不能载入。 */
    private fun groups(raw: List<*>, nodeTypes: Map<String,String>, providers: Map<String,List<String>>, warnings: MutableList<String>): List<PolicyGroup> {
        if (raw.size>128) throw InputError("策略组超过 128 个，请先精简订阅")
        val names=nodeTypes.keys
        val catalog=GroupCatalog(nodeTypes,providers,raw)
        val pending = linkedMapOf<String,PolicyGroup>()
        var count = 0
        for ((index,item) in raw.withIndex()) {
            val g = item as? Map<*,*> ?: continue
            val name = (g["name"] as? String)?.trim() ?: continue
            val type = (g["type"] as? String)?.lowercase() ?: continue
            if (name.isEmpty() || name.length>200 || name.any { it.isISOControl() || it==',' } ||
                name in names || name in pending || name.uppercase(Locale.ROOT) in builtins + listOf("GLOBAL","PASS","COMPATIBLE","DNS") ||
                type !in types) continue
            val members=catalog.members(g) ?: continue
            count += members.size
            if (count>32768) throw InputError("策略组成员过多，请先精简订阅")
            val interval = (g["interval"]?.toString()?.toIntOrNull() ?: 300).coerceIn(300,86400)
            val tolerance = (g["tolerance"]?.toString()?.toIntOrNull() ?: 50).coerceIn(0,5000)
            val strategy = g["strategy"]?.toString()?.takeIf { it in listOf("consistent-hashing","round-robin","sticky-sessions") } ?: "consistent-hashing"
            val default=(g["default-selected"] as? String)?.takeIf { type=="select" && it in members }
            pending[name] = PolicyGroup(name,type,members,interval,tolerance,strategy,index,default,g["disable-udp"]==true)
        }
        val known = (names+builtins).toMutableSet()
        val result = mutableListOf<PolicyGroup>()
        while (pending.isNotEmpty()) {
            val ready = pending.values.filter { g -> g.members.all { it in known } }
            if (ready.isEmpty()) break
            for (group in ready) {
                result.add(group)
                pending.remove(group.name)
                known.add(group.name)
            }
        }
        if (result.size!=raw.size) warnings.add("${raw.size-result.size} 个策略组依赖外部资源、过滤条件或不支持的成员，未加载")
        return result
    }

    /** 内联规则集在原位置展开，保留先后顺序。不下载订阅额外指定的文件。 */
    private fun expand(parts: List<String>, sets: Map<*,*>): List<List<String>> {
        if (parts.firstOrNull()!="RULE-SET" || parts.size !in 3..4) return listOf(parts)
        val source = sets[parts[1]] as? Map<*,*> ?: return listOf(parts)
        if (source["type"]!="inline") return listOf(parts)
        val data = source["payload"] as? List<*> ?: return listOf(parts)
        if (data.size>MAX_RULES) throw InputError("内联规则集过大")
        return data.map { line ->
            val body = (line as? String)?.trim().orEmpty()
            val rule = when (source["behavior"]) {
                "domain" -> when {
                    body.startsWith("+.") -> listOf("DOMAIN-SUFFIX",body.drop(2))
                    body.contains('*') || body.startsWith('.') -> listOf("UNSUPPORTED",body)
                    else -> listOf("DOMAIN",body)
                }
                "ipcidr" -> listOf(if (':' in body) "IP-CIDR6" else "IP-CIDR",body)
                "classical" -> body.split(',').map(String::trim)
                else -> return listOf(parts)
            }
            if (rule.size!=2 || rule.any { ',' in it }) listOf("UNSUPPORTED") else rule + parts.drop(2)
        }
    }

    /** 记录实际生效的规则位置，未使用订阅策略时兼容旧版手选语义。 */
    fun read(map: Map<*,*>, nodeTypes: Map<String,String>, providers: Map<String,List<String>>, local: List<String>,
             warnings: MutableList<String>, old: RoutingPolicy?): Pair<List<String>,RoutingPolicy> {
        val groups = groups((map["proxy-groups"] as? List<*>).orEmpty(),nodeTypes,providers,warnings)
        val known = nodeTypes.keys + groups.map { it.name }
        val result = local.toMutableList()
        val targets = linkedMapOf<Int,String>()
        val omitted = linkedMapOf<String,Int>()
        val sets = map["rule-providers"] as? Map<*,*> ?: emptyMap<Any,Any>()
        val lines = (map["rules"] as? List<*>).orEmpty()
        var missing = 0
        var limit = 4*1024*1024
        loop@for (line in lines) {
            if (line !is String) continue
            val parts = line.split(',').map(String::trim)
            for (p in expand(parts,sets)) {
                if (result.size>=MAX_RULES) throw InputError("规则超过 32768 条，请精简订阅")
                val type = p.first().uppercase(Locale.ROOT)
                val end = type=="MATCH" && p.size==2
                if (!end && (type !in allowed || p.size !in 3..4 || p[1].isBlank() ||
                        p.size==4 && p[3]!="no-resolve" || p[1].any(Char::isISOControl))) {
                    val category = if (type in knownUnsupported) type else "其他"
                    omitted[category] = (omitted[category] ?: 0)+1
                    continue
                }
                val intended = p[if (end) 1 else 2]
                val target = when (intended) {
                    in builtins,"GLOBAL" -> intended
                    in known -> { targets[result.size]=intended; "GLOBAL" }
                    else -> { missing++; "GLOBAL" }
                }
                val rule = if (end) "MATCH,$target" else "$type,${p[1]},$target" + if (p.getOrNull(3)=="no-resolve") ",no-resolve" else ""
                limit -= rule.length + intended.length
                if (limit<0) throw InputError("展开的规则过大，请精简订阅")
                result.add(rule)
                if (end) break@loop
            }
        }
        if (!result.lastOrNull().orEmpty().startsWith("MATCH,")) result.add("MATCH,GLOBAL")
        if (omitted.isNotEmpty()) warnings.add("未支持的规则 " + omitted.entries.joinToString("、") { "${it.key} ${it.value} 条" })
        if (missing>0) warnings.add("$missing 条规则的目标不可用，改用当前节点")
        val dns = map["dns"] as? Map<*,*>
        val filters = (dns?.get("fake-ip-filter") as? List<*>)?.filterIsInstance<String>().orEmpty()
        val supported = if (dns?.get("fake-ip-filter-mode") in listOf(null,"blacklist"))
            filters.filter { it.length<=253 && it.matches(domainFilter) }.distinct().take(512) else emptyList()
        if (filters.size>supported.size) warnings.add("部分 Fake-IP 过滤条件未加载")
        val policy = RoutingPolicy(groups,targets,fakeIpFilter=supported).inherit(old)
        return result to policy
    }
}
