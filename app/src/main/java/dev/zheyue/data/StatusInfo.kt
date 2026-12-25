package dev.zheyue.data

/** 临时结果与订阅版本绑定，切换或重载之后不能再显示上一份套餐提示。 */
data class PlanResult(val id: String, val revision: Long, val text: String)

/** 通知快照仅含供展示的值和不透明的本地编号，避免订阅链接和配置进入系统通知。 */
internal data class StatusInfo(
    val id: String?, val revision: Long, val phase: Phase, val start: Long, val managed: Boolean,
    val node: String, val country: String, val delay: Int?, val probing: Boolean,
    val remaining: String?, val expiry: String?, val exhausted: Boolean, val remote: Boolean,
    val refreshing: Boolean, val feedback: String?, val plain: Boolean, val keep: Boolean, val endpoint: Boolean,
    val controls: Boolean
) {
    val running get() = phase==Phase.Running
    val state get() = when (phase) {
        Phase.Idle -> "未连接"
        Phase.Starting -> "连接中"
        Phase.Running -> "已连接"
        Phase.Stopping -> "断开中"
    }
    val action get() = when {
        phase==Phase.Idle -> "开启代理"
        managed -> "管理 VPN"
        phase==Phase.Starting -> "取消连接"
        phase==Phase.Stopping -> "断开中"
        else -> "断开代理"
    }
    val detail get() = when {
        phase==Phase.Idle && endpoint -> "已选节点"
        !running || !endpoint -> ""
        probing -> "测速中"
        delay!=null -> latencyValue(delay)
        else -> "未测速"
    }
    val plan get() = listOfNotNull(remaining?.let { "剩余 $it" },expiry?.let { "$it 到期" }).joinToString(" · ")
    val title get() = "$state · $node"
    val summary get() = plan.ifEmpty { feedback ?: detail.ifEmpty { "折跃 VPN" } }
}

/** 只有单一活动代理才显示实测延迟。两项套餐字段独立判断，不为缺失的字段造值。 */
internal fun statusInfo(profile: Profile?, prefs: Prefs, session: Session, delays: Map<String,Int>,
    probe: String?, testing: Boolean, refreshing: String?, result: PlanResult?): StatusInfo {
    // 开关关闭时在快照源头移除所有订阅信息，节点、延迟或套餐变动也不触发更新。
    val p=profile.takeIf { prefs.showControls }
    val endpoint=p!=null && !p.usesPolicy(prefs) && prefs.effectiveMode!=Mode.Direct
    val current=p?.current?.takeIf { endpoint }
    val label=when {
        p==null -> "添加订阅"
        current!=null -> compactNodeLabel(current.label,current.country.isNotEmpty())
        else -> p.connectionLabel(prefs)
    }
    val latency=current?.takeIf { session.phase==Phase.Running }?.let { delays[it.name] }
    val waiting=current!=null && session.phase==Phase.Running && (probe==current.name || testing && latency==null)
    val usage=p?.usage
    val busy=p!=null && refreshing==p.id
    return StatusInfo(p?.id,p?.updated ?: 0,session.phase,session.start,session.alwaysOn==true,
        label,current?.country.orEmpty(),latency,waiting,usage?.remainingText,usage?.expiryDate(),usage?.exhausted==true,
        !p?.url.isNullOrEmpty(),busy,result?.takeIf { !busy && it.id==p?.id && it.revision==p.updated }?.text,
        prefs.plainNotification,prefs.showControls && prefs.showIdle,endpoint,prefs.showControls)
}
