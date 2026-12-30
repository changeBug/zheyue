package dev.zheyue.data

/** 仅描述默认物理链路的配置，不把有路由等同于有回包。 */
internal enum class NetworkFamily { Unknown, IPv4, IPv6, Dual, Nat64, Partial }

/** 一次建立使用同一份参数。只有用户显式要求兼容时才缩小应用侧地址族。 */
data class TunnelPlan(val directV4: Boolean=false, val compatibility: Boolean=false, val mtu: Int=1500)

/** 网络标识和 DNS 只用于内存比较，不能序列化到诊断日志。 */
internal data class NetworkPath(
    val handle: Long, val v4: Boolean, val v6: Boolean,
    val otherV6: Boolean=false, val nat64: Boolean=false,
    val dns: Set<String> = emptySet(), val mtu: Int=0
) {
    val family get() = when {
        nat64 -> NetworkFamily.Nat64
        v4 && v6 -> NetworkFamily.Dual
        v6 -> NetworkFamily.IPv6
        otherV6 -> NetworkFamily.Partial
        v4 -> NetworkFamily.IPv4
        else -> NetworkFamily.Unknown
    }

    /** 仅确定为纯 IPv4 时使用专用直连解析。异常或缺失的 MTU 维持原值。 */
    fun plan(compatibility: Boolean): TunnelPlan {
        val only4=family==NetworkFamily.IPv4
        return TunnelPlan(only4,only4 && compatibility,if (mtu>=1280) minOf(mtu,1500) else 1500)
    }
}

/** 回调上报顺序由系统决定。新默认网络先占位，等待相同网络的能力与链路信息到齐。 */
internal class NetworkTracker {
    private var current: Long?=null
    private var physical=false
    private var pending: NetworkPath?=null
    private var since=0L

    /** 不重复清空同一网络已收到的属性。 */
    @Synchronized fun available(handle: Long) {
        if (handle==current) return
        current=handle
        physical=false
        pending=null
    }

    /** 旧网络的断开不能清空已经上线的新网络。 */
    @Synchronized fun lost(handle: Long) {
        if (handle==current) {
            current=null
            pending=null
            physical=false
        }
    }

    /** 忽略 VPN 自身与信号、验证状态等无关更新。 */
    @Synchronized fun capability(handle: Long, usable: Boolean, now: Long) {
        if (current!=handle || physical==usable) return
        physical=usable
        since=now
    }

    /** 相同内容不延长等待，避免频繁属性通知令状态一直不稳定。 */
    @Synchronized fun changed(path: NetworkPath, now: Long) {
        if (path.handle!=current || path==pending) return
        pending=path
        since=now
    }

    /** 路由交接过程中不提交不完整的中间状态。 */
    @Synchronized fun stable(now: Long, settleMs: Long=900): NetworkPath? =
        pending?.takeIf { physical && (it.v4 || it.v6 || it.nat64) && now-since>=settleMs }
}

/** 按破坏性从低到高处理。缓存刷新不会清除 Fake-IP 池。 */
internal enum class PathAction { None, Flush, Reset, Rebuild }

/** 每个隧道独立保留已处理的快照，重连开关关闭时不打断任何现有连接。 */
internal class PathMonitor(initial: NetworkPath?, private val plan: TunnelPlan, private val compatibility: Boolean) {
    private var previous=initial

    /** 第一次回调只建立基线。若启动时超时且配置不同，补做一次适配。 */
    fun accept(next: NetworkPath, reconnect: Boolean): PathAction {
        val old=previous
        val target=next.plan(compatibility)
        val switched=old!=null && old.handle!=next.handle
        val familyChanged=old!=null && old.family!=next.family
        // 单独的 MTU 变化留到下次建网生效，避免系统探测过程中反复拆除隧道。
        if (reconnect && (target.directV4!=plan.directV4 || target.compatibility!=plan.compatibility ||
                switched && target.mtu!=plan.mtu)) return PathAction.Rebuild
        // 冷却期间重建请求可能延迟。只在可原地完成时提交基线，确保再次采样不漏掉 MTU 变化。
        previous=next
        if (reconnect && (switched || familyChanged)) return PathAction.Reset
        if (old!=null && (switched || familyChanged || old.dns!=next.dns)) return PathAction.Flush
        return PathAction.None
    }
}
