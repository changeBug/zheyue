package dev.zheyue.data

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

enum class Mode(val label: String) { Rule("规则"), Global("全局"), Direct("直连") }
enum class Appearance(val label: String) { Light("浅色"), Dark("深色"), System("跟随系统") }
enum class Phase { Idle, Starting, Running, Stopping }

/** 配置中仅保存经过白名单筛选的出站字段，显示名与内核选择键分离。 */
data class Node(val name: String, val config: String) {
    val country = countryOf(name)
    val label = name.replace(Regex("[\\x{1F1E6}-\\x{1F1FF}]{2}"), "").trim().ifEmpty { name }
}

data class Profile(
    val id: String, val title: String, val url: String, val schedule: UpdateSchedule, val updated: Long,
    val nodes: List<Node>, val rules: List<String>, val selected: String, val favorites: Set<String> = emptySet(),
    val measurements: Map<String,LatencySample> = emptyMap(),
    val nodeDns: Map<String,List<String>> = emptyMap(),
    val usage: SubscriptionUsage? = null, val autoSelect: Boolean = false,
    val needsRefresh: Boolean = false, val nodeServers: List<String> = emptyList(),
    val warnings: List<String> = emptyList(), val policy: RoutingPolicy = RoutingPolicy()
) {
    val auto get() = url.isNotBlank() && schedule.enabled
    val current = nodes.find { it.name == selected } ?: nodes.first()

    /** 分组分流只在规则模式生效，其他模式保留组内选择供切回时使用。 */
    fun usesPolicy(prefs: Prefs) = policy.enabled && !prefs.protectIp && prefs.effectiveMode==Mode.Rule

    /** 全局自动择优和订阅组自带的测速不能同时改变出口。 */
    fun usesAutomatic(prefs: Prefs) = autoSelect && !usesPolicy(prefs) && prefs.effectiveMode!=Mode.Direct

    /** 多出口和直连没有单一代理节点，通知不能误报为已通过手动线路连接。 */
    fun connectionLabel(prefs: Prefs) = when {
        usesPolicy(prefs) -> "订阅策略 · 按规则分流"
        prefs.effectiveMode==Mode.Direct -> "直连"
        else -> current.label
    }

    /** 冷启动只恢复近期样本。时间回拨或隔日旧数据不当成本次测速。 */
    fun recentDelays(now: Long = System.currentTimeMillis()): Map<String,Int> =
        measurements.filterValues { now - it.at in 0L until 86_400_000L }.mapValues { it.value.ms }
}

/** 失败原因用独立的负值保存，未知则没有样本。 */
data class LatencySample(val ms: Int, val at: Long)
const val TIMEOUT = -1
const val CONNECTION_FAILED = -2
const val INVALID_RESPONSE = -3

/** 所有延迟展示共用同一套结果分类，避免连接拒绝也被误报为超时。 */
fun latencyValue(ms: Int): String = when (ms) {
    CONNECTION_FAILED -> "连接失败"
    INVALID_RESPONSE -> "检测失败"
    TIMEOUT -> "超时"
    else -> if (ms>0) "$ms ms" else "未测速"
}

// 单独标记测速口径。只清除不兼容的缓存，保留订阅、选中节点和收藏等所有用户数据。
private const val DELAY_METHOD = "unified-https-204-v1"

data class Vault(val profiles: List<Profile> = emptyList(), val active: String = "") {
    val current get() = profiles.find { it.id == active } ?: profiles.firstOrNull()
}

/** 影响路由的偏好在下次连接生效，视觉偏好立即使用。 */
data class Prefs(
    val theme: Appearance = Appearance.System, val mode: Mode = Mode.Rule,
    val haptic: Boolean = true, val reduced: Boolean = false, val undo: Boolean = true,
    val reconnect: Boolean = true, val dns: String = "", val fakeIp: Boolean = true,
    val appRouting: AppRouting = AppRouting(), val protectIp: Boolean = false,
    val showIdle: Boolean = true, val plainNotification: Boolean = false,
    val showControls: Boolean = true,
    val appReminder: Boolean = true,
    val autoProbe: Boolean = true, val probeOnReturn: Boolean = false,
    val recordDiagnostics: Boolean = true, val ipv4Compatibility: Boolean = true
) {
    // 保护期间保留原偏好，关闭后恢复用户的模式和分应用例外。
    val effectiveMode get() = if (protectIp && mode == Mode.Direct) Mode.Global else mode
    val effectiveApps get() = if (protectIp) AppRouting() else appRouting
}
data class FlowInfo(
    val id: String, val host: String, val app: String, val network: String, val node: String,
    val start: Long, val down: Long, val up: Long, val rule: String
)
data class Rate(val down: Long = 0, val up: Long = 0)
data class Session(
    val phase: Phase = Phase.Idle, val start: Long = 0, val elapsed: Long = 0,
    val down: Long = 0, val up: Long = 0, val samples: List<Rate> = emptyList(),
    val flows: List<FlowInfo> = emptyList(), val counts: List<Int> = emptyList(),
    val alwaysOn: Boolean? = null, val lockdown: Boolean? = null,
    val appliedApps: AppliedApps? = null
)
data class Notice(val text: String, val undo: String? = null, val profile: String? = null, val time: Long = System.nanoTime())

/** 优先使用原始旗帜，其次识别城市与国家，未知位置不推测。 */
fun countryOf(name: String): String {
    Regex("[\\x{1F1E6}-\\x{1F1FF}]{2}").find(name)?.value?.let { flag ->
        return flag.codePoints().toArray().map { (it - 0x1F1E6 + 65).toChar() }.joinToString("")
    }
    return regions.entries.firstOrNull { it.value.containsMatchIn(name) }?.key ?: ""
}

private val regions = mapOf(
    "JP" to "日本|东京|大阪|東京|Japan|Tokyo|Osaka|NRT|KIX", "HK" to "香港|Hong ?Kong|HKG",
    "TW" to "台湾|台灣|台北|Taiwan|Taipei|TPE", "SG" to "新加坡|狮城|Singapore|新国",
    "KR" to "韩国|韓國|首尔|首爾|Seoul|Korea|ICN", "US" to "美国|美國|美西|美东|洛杉矶|西雅图|纽约|圣何塞|United States|Los Angeles|Seattle|LAX|USA",
    "GB" to "英国|英國|伦敦|London|UK|LHR|Britain", "CN" to "中国|北京|上海|广州|深圳|China",
    "DE" to "德国|法兰克福|Germany|Frankfurt", "CA" to "加拿大|温哥华|Canada", "FR" to "法国|巴黎|France",
    "AU" to "澳大利亚|澳洲|悉尼|Australia", "NL" to "荷兰|Amsterdam", "IN" to "印度|India",
    "RU" to "俄罗斯|莫斯科|Russia", "TR" to "土耳其|Turkey", "MY" to "马来西亚|Malaysia",
    "MO" to "澳门|Macau", "TH" to "泰国|曼谷|Thailand", "VN" to "越南|Vietnam", "PH" to "菲律宾|Philippines",
    "BR" to "巴西|Brazil", "ID" to "印尼|印度尼西亚|Indonesia", "CH" to "瑞士|Switzerland",
    "IT" to "意大利|Italy", "ES" to "西班牙|Spain", "AR" to "阿根廷|Argentina"
).mapValues { (code, pattern) -> Regex("(?<![A-Za-z])$code(?![A-Za-z])|$pattern", RegexOption.IGNORE_CASE) }

/** 自定义 DNS 与导入时使用相同的地址解析器，用户可明确选择局域网地址。 */
fun validDns(value: String) = DnsEndpoint.custom(value)!=null

/** 固定单位分隔，图表布局不受系统语言的小数符号影响。 */
fun human(bytes: Long): Pair<String, String> {
    var amount = bytes.coerceAtLeast(0).toDouble()
    val units = listOf("B","KB","MB","GB","TB")
    var i = 0
    while (amount >= 1024 && i < units.lastIndex) { amount /= 1024; i++ }
    return (if (i == 0 || amount >= 100) "%.0f" else if (amount >= 10) "%.1f" else "%.2f")
        .format(Locale.US, amount) to units[i]
}

/** 连接时长可超过一天，不按时区或日期截断。 */
fun duration(seconds: Long) = "%02d:%02d:%02d".format(Locale.US, seconds / 3600, seconds / 60 % 60, seconds % 60)

/** 读取 JSON 数组时只返回字符串项。 */
fun JSONArray.strings() = (0 until length()).map { getString(it) }

/** 显式序列化本地格式，原始订阅文件不另行落盘。 */
fun Vault.encode(): ByteArray {
    val entries = JSONArray()
    profiles.forEach { p ->
        val samples = JSONArray()
        p.measurements.forEach { (name,value) ->
            samples.put(JSONArray().put(name).put(value.ms).put(value.at))
        }
        entries.put(JSONObject().put("id", p.id).put("title", p.title).put("url", p.url)
            .put("auto", p.auto).put("schedule",p.schedule.encode()).put("updated", p.updated).put("nodes", JSONArray(p.nodes.map { it.config }))
            .put("rules", JSONArray(p.rules)).put("selected", p.selected).put("favorites", JSONArray(p.favorites))
            .put("measurements",samples).put("nodeDns",NodeDns.encode(p.nodeDns))
            .put("usage",p.usage?.encode()).put("autoSelect",p.autoSelect)
            .put("nodeServers",JSONArray(p.nodeServers)).put("warnings",JSONArray(p.warnings))
            .put("policy",p.policy.encode())
            .put("needsRefresh",p.needsRefresh))
    }
    return JSONObject().put("version",1).put("delayMethod",DELAY_METHOD)
        .put("profiles",entries).put("active",active).toString().toByteArray()
}

/** 仅恢复当前已知格式，版本不符不允许覆盖。 */
fun decodeVault(bytes: ByteArray): Vault {
    val root = JSONObject(bytes.decodeToString())
    check(root.getInt("version") == 1)
    val sameMethod = root.optString("delayMethod") == DELAY_METHOD
    val list = root.getJSONArray("profiles")
    return Vault((0 until list.length()).map { i ->
        val p = list.getJSONObject(i)
        // 旧版计入了首次连接时间，不能与统一延迟混用，即使在 24 小时之内也需重新测量。
        val samples = if (sameMethod) p.optJSONArray("measurements") ?: JSONArray() else JSONArray()
        val cache = buildMap {
            for (j in 0 until samples.length()) {
                val row = samples.optJSONArray(j) ?: continue
                val name = row.optString(0)
                val ms = row.optInt(1,0)
                if (name.isNotEmpty() && (ms in INVALID_RESPONSE..TIMEOUT || ms > 0))
                    put(name,LatencySample(ms,row.optLong(2,0)))
            }
        }
        Profile(p.getString("id"), p.getString("title"), p.getString("url"),
            UpdateSchedule.decode(p.optJSONObject("schedule"),p.getString("url").isNotBlank() && (p.optBoolean("auto") || p.has("schedule"))),
            p.getLong("updated"), p.getJSONArray("nodes").strings().map { Node(JSONObject(it).getString("name"),it) },
            p.getJSONArray("rules").strings(), p.getString("selected"), p.getJSONArray("favorites").strings().toSet(),cache,
            NodeDns.decode(p.optJSONObject("nodeDns")),SubscriptionUsage.decode(p.optJSONObject("usage")),
            p.optBoolean("autoSelect"),p.optBoolean("needsRefresh",!p.has("nodeDns") && p.getString("url").isNotEmpty()),
            NodeDns.servers(p.optJSONArray("nodeServers")?.strings()),p.optJSONArray("warnings")?.strings().orEmpty(),
            RoutingPolicy.decode(p.optJSONObject("policy")))
    }, root.getString("active"))
}
