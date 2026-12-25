package dev.zheyue.data

/** 桌面只拿显示行与测速结果，不将密钥、地址或内核参数交给桌面进程。 */
data class WidgetInfo(val name: String, val fullName: String, val country: String, val latency: Int?, val probing: Boolean)

private val separators = Regex("[｜|]")
private val numberSuffix = Regex("""^(?:[A-Za-z]{1,10}[\s_-]*)?(\d{1,5})$""")

/** 保留城市和真实线路编号，省去由国旗表达的国家以及尾部的协议。节点选择仍使用原始名称。 */
internal fun compactNodeLabel(label: String, hasFlag: Boolean): String {
    val pieces = label.split(separators).map(String::trim).filter { it.isNotBlank() }
    val first = pieces.firstOrNull() ?: return label
    val city = if (hasFlag) first.substringAfter('·').trim().ifEmpty { first } else first
    val id = pieces.drop(1).firstNotNullOfOrNull { numberSuffix.matchEntire(it)?.groupValues?.get(1) }
    return if (id != null && !city.endsWith(id)) "$city $id" else if (pieces.size > 1 && id == null) label else city
}

/** 只取所选节点的测速，避免切换时沿用另一个节点的数值。 */
fun widgetInfo(profile: Profile?, delays: Map<String,Int>, activeProbe: String?, testing: Boolean): WidgetInfo {
    val node = profile?.current ?: return WidgetInfo("添加订阅","添加订阅","",null,false)
    val ms = delays[node.name]
    val compact = compactNodeLabel(node.label,node.country.isNotEmpty())
    return WidgetInfo(compact,node.label,node.country,ms,activeProbe == node.name || (testing && ms == null))
}

/** 离线时标明历史结果；从未测过不显示虚构数值。 */
fun latencyText(ms: Int?, probing: Boolean, phase: Phase, compact: Boolean): String = when {
    probing || phase == Phase.Starting -> "测速中…"
    ms == null -> "未测速"
    ms <= 0 -> if (phase == Phase.Running || compact) latencyValue(ms) else "上次${latencyValue(ms)}"
    compact -> "$ms ms"
    phase == Phase.Running -> "延迟 $ms ms"
    else -> "上次 $ms ms"
}
