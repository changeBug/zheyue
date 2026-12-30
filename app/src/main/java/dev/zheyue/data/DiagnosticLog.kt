package dev.zheyue.data

import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.File
import java.time.OffsetDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/** 文件只接受固定事件、布尔值与计数，禁止把异常正文、域名或配置写入日志。 */
internal enum class VpnEvent(val label: String) {
    Start("请求启动 VPN"), SystemStart("系统请求启动 VPN"), Stop("请求断开 VPN"),
    Revoked("系统撤销 VPN 授权"), End("VPN 已停止"), Running("VPN 已连接"),
    StartFailed("VPN 启动或运行失败"), ForegroundDenied("系统拒绝前台服务"),
    Establish("建立虚拟网卡"), StartCore("启动内核"), ScopeChange("应用范围改变，重建连接"),
    Manual("用户点击一键重连"), Reconnected("已重新连接"), RouteChange("切换线路或订阅"),
    Available("默认网络可用或发生切换"), Lost("默认网络断开"),
    Reconfigure("出口能力变化，重新适配隧道"), DnsFlush("已请求刷新 DNS 缓存"), FlushFailed("刷新 DNS 缓存失败"),
    FakeMissing("虚拟地址映射缺失"),
    NetworkReset("网络变动，已清理旧连接"), ResetFailed("网络变动，清理旧连接失败"),
    StatsFailed("读取连接统计失败"), StatsBack("连接统计已恢复"), CoreExit("内核进程退出"),
    CoreUnavailable("内核控制接口持续无响应"), TunLost("内核报告虚拟网卡未启用"),
    Recover("尝试自动恢复"), Limit("短时间内重复异常，停止自动恢复"),
    Enabled("开启本地诊断"), Mark("用户标记异常"),
    Timeout("连接超时"), Dns("DNS 解析失败"), Refused("连接被拒绝"),
    Reset("连接被重置"), Tls("TLS 握手异常"), Unreachable("网络不可达")
}

/** 有界队列串行处理写入、导出和清空。磁盘异常仅影响日志，不影响隧道。 */
internal class DiagnosticLog(scope: CoroutineScope, dir: File, enabled: Boolean,
                             private val partLimit: Int=128*1024) {
    private val current=File(dir,"vpn-events.log")
    private val older=File(dir,"vpn-events.previous.log")
    private val queue=Channel<() -> Unit>(128)
    private val clock=DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss.SSS XXX",Locale.ROOT)
    private val lastWarning=mutableMapOf<VpnEvent,Long>()
    val writeFailed=MutableStateFlow(false)
    @Volatile private var recording=enabled

    init {
        scope.launch(Dispatchers.IO) {
            for (operation in queue) {
                try { operation() }
                catch (_: Exception) { writeFailed.value=true }
            }
        }
    }

    /** 停止记录后不再接收新事件，既有文件可单独导出或清空。 */
    @Synchronized fun enable(value: Boolean) {
        recording=value
        lastWarning.clear()
        if (value) event(VpnEvent.Enabled)
    }

    /** 主线程和内核输出线程均只投递短消息，文件按字节轮换。 */
    @Synchronized private fun append(message: String) {
        if (!recording) return
        val line=OffsetDateTime.now().format(clock)+"  "+message+"\n"
        if (!queue.trySend {
            val bytes=line.toByteArray()
            if (bytes.size<=partLimit) {
                if (current.length()+bytes.size>partLimit) {
                    if (older.exists()) check(older.delete())
                    check(current.renameTo(older))
                }
                current.appendBytes(bytes)
                writeFailed.value=false
            }
        }.isSuccess) writeFailed.value=true
    }

    /** 记录有限的服务生命周期事件。 */
    fun event(value: VpnEvent) = append(value.label)

    /** 名单只记数量差异，区分保存的选择和实际提交给 Android 的范围。 */
    fun routing(prefs: Prefs, apps: AppliedApps?, policy: Boolean) {
        val requested=apps?.requested?.size ?: 0
        val registered=apps?.registered?.size ?: 0
        val mode=apps?.mode?.title ?: "实验范围"
        val dns=if (prefs.fakeIp || prefs.protectIp) "Fake-IP" else "Redir-Host"
        append("分流=${prefs.effectiveMode.label} 范围=$mode 已登记=$registered/$requested 策略组=$policy DNS=$dns")
    }

    /** 仅记录物理网络的类别与实际采用的网卡设置，不写网络标识、地址和 DNS。 */
    fun network(family: NetworkFamily, plan: TunnelPlan) {
        append("默认网络=$family 网卡双栈=${!plan.compatibility} 直连IPv4策略=${plan.directV4} MTU=${plan.mtu}")
    }

    /** 汇总可见的字面地址，不从域名推断地址族，零回包不能单独作为失败依据。 */
    fun sample(session: Session, mark: Boolean=false) {
        if (!recording) return
        val flows=session.flows
        val direct=flows.count { it.node=="DIRECT" }
        val upOnly=flows.count { it.up>0 && it.down==0L }
        val tcp=flows.count { it.network=="TCP" }
        val udp=flows.count { it.network=="UDP" }
        val direct6=flows.filter { it.node=="DIRECT" && ':' in it.host }
        val udp6=direct6.count { it.network=="UDP" }
        val noReply=direct6.count { it.down==0L }
        val prefix=if (mark) VpnEvent.Mark.label else "连接采样"
        append("$prefix 状态=${session.phase} 时长=${session.elapsed}s 活跃=${flows.size} TCP=$tcp UDP=$udp 直连=$direct 仅上传=$upOnly" +
            " IPv6地址直连=${direct6.size} 其中UDP=$udp6 未见下载=$noReply")
    }

    /** 只在内存中识别错误类别。相同错误每 15 秒最多一条，原始行不进队列。 */
    fun observe(line: String) {
        if (!recording || !("level=warning" in line || "level=error" in line)) return
        val category=when {
            "fake DNS record" in line || "fake-ip" in line && "not found" in line -> VpnEvent.FakeMissing
            "dns resolve failed" in line || "no such host" in line || "lookup " in line -> VpnEvent.Dns
            "tls:" in line || "TLS handshake" in line -> VpnEvent.Tls
            "timeout" in line || "deadline exceeded" in line -> VpnEvent.Timeout
            "connection refused" in line -> VpnEvent.Refused
            "connection reset" in line -> VpnEvent.Reset
            "network is unreachable" in line || "no route to host" in line -> VpnEvent.Unreachable
            else -> return
        }
        synchronized(this) {
            val now=System.nanoTime()
            val last=lastWarning[category]
            if (last==null || now-last>=15_000_000_000L) {
                lastWarning[category]=now
                val protocol=when {
                    "[TCP]" in line -> "TCP"
                    "[UDP]" in line -> "UDP"
                    else -> "未知"
                }
                append("${category.label} 协议=$protocol")
            }
        }
    }

    /** 等待此前排队的操作完成，读取和清理均与写入保持同一顺序。 */
    private suspend fun <T> ordered(block: () -> T): T {
        val result=CompletableDeferred<Result<T>>()
        queue.send { result.complete(runCatching(block)) }
        return result.await().getOrThrow()
    }

    /** 按事件顺序取两段日志，返回快照后再执行可能很慢的系统文件写入。 */
    suspend fun snapshot(): String = ordered {
        listOf(older,current).filter { it.isFile }.joinToString("") { it.readText() }
    }

    /** 同时删除两段日志，清空之后新事件仍按用户的开关记录。 */
    suspend fun clear() = ordered {
        for (file in listOf(older,current)) if (file.exists()) check(file.delete())
        synchronized(this) { lastWarning.clear() }
        writeFailed.value=false
    }
}
