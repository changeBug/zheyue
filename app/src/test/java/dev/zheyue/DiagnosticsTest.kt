package dev.zheyue

import dev.zheyue.data.*
import dev.zheyue.engine.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException

/** 使用临时私有目录和虚构会话，不读真实应用名单、连接或订阅。 */
class DiagnosticsTest {
    @get:Rule val files=TemporaryFolder()

    /** 地址族和异常类别可用于排查，地址、网络标识和内核原文不会写入文件。 */
    @Test fun networkCategories() = withLog { log ->
        val target="2001:db8::1234"
        log.network(NetworkFamily.IPv4,TunnelPlan(directV4=true))
        val flow=FlowInfo("id",target,"name","UDP","DIRECT",0,0,0,"MATCH")
        log.sample(Session(flows=listOf(flow,flow.copy(node="other"))),true)
        log.observe("level=warning [UDP] $target network is unreachable")
        log.observe("level=warning fake DNS record 198.18.0.10 missing")
        val text=log.snapshot()
        assertTrue("默认网络=IPv4" in text && "IPv6地址直连=1 其中UDP=1 未见下载=1" in text)
        assertTrue("网络不可达 协议=UDP" in text && "虚拟地址映射缺失" in text)
        assertFalse(target in text || "198.18" in text || "other" in text)
    }

    /** 统一结束写入队列，测试不遗留后台任务。 */
    private fun withLog(limit: Int=128*1024, test: suspend (DiagnosticLog) -> Unit) = runBlocking {
        val scope=CoroutineScope(SupervisorJob()+Dispatchers.IO)
        try { withTimeout(5000) { test(DiagnosticLog(scope,files.root,true,limit)) } }
        finally { scope.coroutineContext.job.cancelAndJoin() }
    }

    /** 有意将敏感值放进每一个来源，日志只允许汇总和固定类别，错误正文绝不落盘。 */
    @Test fun redactionAndRateLimit() = withLog { log ->
        val secret="SENSITIVE_TEST"
        val flow=FlowInfo(secret,"$secret.example",secret,"TCP",secret,0,0,100,secret)
        val apps=AppliedApps(AppMode.Only,setOf(secret,"other"),setOf(secret))
        log.routing(Prefs(dns=secret),apps,true)
        log.sample(Session(phase=Phase.Running,flows=listOf(flow)),true)
        repeat(20) { log.observe("level=warning msg=\"[TCP] dial $secret https://example.org/$secret i/o timeout\"") }
        log.observe("level=info msg=\"$secret timeout\"")
        log.observe("level=error msg=\"$secret dns resolve failed: no such host\"")
        val text=log.snapshot()
        assertFalse(secret in text)
        assertFalse("example" in text)
        assertTrue("已登记=1/2" in text)
        assertTrue("仅上传=1" in text && "用户标记异常" in text)
        assertEquals(1,text.lineSequence().count { "连接超时" in it })
        assertTrue("DNS 解析失败" in text)
    }

    /** 关闭后停止新事件，清空不能在旧排队写入之前执行。 */
    @Test fun disableClearAndResume() = withLog { log ->
        log.event(VpnEvent.Start)
        log.enable(false)
        log.event(VpnEvent.Stop)
        log.observe("level=warning timeout")
        assertTrue("启动 VPN" in log.snapshot())
        assertFalse("断开 VPN" in log.snapshot())
        log.clear()
        assertEquals("",log.snapshot())
        log.enable(true)
        repeat(15) { log.event(VpnEvent.Manual) }
        log.clear()
        log.event(VpnEvent.Reconnected)
        val last=log.snapshot()
        assertTrue("已重新连接" in last)
        assertFalse("一键重连" in last)
    }

    /** 两段文件超过上限后淘汰旧内容，最新事件仍完整且顺序正确。 */
    @Test fun boundedRotation() = withLog(230) { log ->
        log.event(VpnEvent.Start)
        repeat(40) { log.event(VpnEvent.Available) }
        log.event(VpnEvent.Manual)
        log.event(VpnEvent.Reconnected)
        val content=log.snapshot()
        assertFalse("请求启动 VPN" in content)
        assertTrue(content.indexOf("一键重连") in 0 until content.indexOf("已重新连接"))
        assertTrue(content.toByteArray().size<=460)
        assertEquals(2,files.root.listFiles()!!.size)
        assertTrue(files.root.listFiles()!!.all { it.length()<=230 })
    }

    /** 同一分组和模式下也能手动重连，收到重复请求只清理一次现有任务。 */
    @Test fun manualReconnect() = runBlocking {
        val apps=AppliedApps(AppMode.Only,setOf("demo"),setOf("demo"))
        val prefs=MutableStateFlow(Prefs(appRouting=AppRouting(AppMode.Only,AppSelection(apps.requested))))
        val reconnect=MutableStateFlow(false)
        var cleanup=0
        val ready=CompletableDeferred<Unit>()
        withTimeout(2000) {
            val watcher=launch {
                untilAppRoutingChanges(prefs,apps,reconnect) {
                    try { ready.complete(Unit); awaitCancellation() }
                    finally { cleanup++ }
                }
            }
            ready.await()
            assertTrue(watcher.isActive)
            reconnect.value=true
            reconnect.value=true
            watcher.join()
        }
        assertEquals(1,cleanup)
        assertTrue(apps.matches(prefs.value.effectiveApps))
        assertEquals(Mode.Rule,prefs.value.mode)
    }

    /** 服务监控层接收到内核退出原因，不被协程取消包装吞掉。 */
    @Test fun propagatesCoreFailure() = runBlocking {
        val prefs=MutableStateFlow(Prefs())
        val error=runCatching {
            withTimeout(2000) {
                untilAppRoutingChanges(prefs,null) { throw TunnelFault(VpnEvent.CoreExit) }
            }
        }.exceptionOrNull()
        assertEquals(VpnEvent.CoreExit,(error as TunnelFault).reason)
    }

    /** 失败必须连续，还需单独核验控制接口。统计解析和 HTTP 状态异常不能触发重启。 */
    @Test fun confirmLocalFailure() {
        val health=TunnelHealth()
        repeat(2) { assertNull(health.failure { error("尚未达到阈值") }) }
        health.success()
        var probes=0
        repeat(9) { assertNull(health.failure { probes++; true }) }
        assertEquals(3,probes)
        repeat(3) { assertNull(health.failure { throw ControllerException(500) }) }
        repeat(3) { assertNull(health.failure { throw IllegalArgumentException() }) }
        repeat(2) { assertNull(health.failure { false }) }
        assertEquals(VpnEvent.TunLost,health.failure { false })
        repeat(2) { assertNull(health.failure { null }) }
        assertEquals(VpnEvent.CoreUnavailable,health.failure { throw IOException() })
    }

    /** 用户停止、撤销授权与协程取消不能被误判为内核故障。 */
    @Test(expected=CancellationException::class) fun explicitCancelWins() {
        val health=TunnelHealth()
        repeat(2) { health.failure { null } }
        health.failure { throw CancellationException("已停止") }
    }

    /** 应用主动关停不进入服务的故障重试分支。 */
    @Test fun deliberateShutdown() {
        val health=TunnelHealth()
        for (reason in listOf(VpnEvent.CoreExit,VpnEvent.TunLost,VpnEvent.CoreUnavailable)) {
            assertTrue(runCatching { health.confirm(reason,true) }.exceptionOrNull() is InputError)
            assertEquals(reason,(runCatching { health.confirm(reason,false) }.exceptionOrNull() as TunnelFault).reason)
        }
    }

    /** 同一服务内启动成功不会重置五分钟保护窗口。 */
    @Test fun preventRestartLoop() {
        val health=TunnelHealth()
        assertTrue(health.allowRecovery(700))
        health.success()
        assertFalse(health.allowRecovery(701))
        assertFalse(health.allowRecovery(300699))
        assertTrue(health.allowRecovery(300700))
    }
}
