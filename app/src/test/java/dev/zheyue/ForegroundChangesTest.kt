package dev.zheyue

import dev.zheyue.data.*
import dev.zheyue.engine.untilAppRoutingChanges
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.*
import org.junit.Test

/** 验证排序不会改写策略，以及运行中的服务只在有效范围变化时重建。 */
class ForegroundChangesTest {
    private val nodes=listOf("慢","超时","快","并列","未知","异常").map { Node(it,"{}") }
    private val results=mapOf("快" to 28,"慢" to 216,"并列" to 28,"超时" to TIMEOUT,"异常" to CONNECTION_FAILED)
    private val group=AppGroup("work","工作",setOf("one","two"))
    private val only=AppRouting(AppMode.Only).saveGroup(group)
    private val active=AppliedApps(AppMode.Only,group.packages,group.packages)

    /** 失败和未知值不会因降序跑到前面，同值保留原始顺序。 */
    @Test fun sortBothWays() {
        assertEquals(listOf("快","并列","慢","超时","未知","异常"),nodes.byLatency(results,true).map { it.name })
        assertEquals(listOf("慢","快","并列","超时","未知","异常"),nodes.byLatency(results,false).map { it.name })
        assertSame(nodes,nodes.byLatency(emptyMap(),true))
        assertEquals("慢",nodes.first().name)
    }

    /** 主测和补测各自计数，补测不会出现 36/35。 */
    @Test fun progressAndRetry() {
        var progress=ProbeProgress(35,results)
        repeat(35) { index ->
            progress=progress.advance(true)
            assertEquals("${index+1}/35",progress.count)
        }
        progress=progress.copy(retryTotal=2).advance(false)
        assertEquals("补测 1/2",progress.label)
        assertEquals(35,progress.completed)
        assertEquals(1f,progress.advance(false).fraction)
    }

    /** 展开嵌套组后独立排序，保留原分组及其默认节点。 */
    @Test fun sortedGroups() {
        val inner=PolicyGroup("一","select",listOf("慢","超时","快"),300,50)
        val outer=PolicyGroup("二","select",listOf("并列","一","快"),300,50)
        val p=Profile("id","示例","",false,1L,nodes,emptyList(),"慢",policy=RoutingPolicy(listOf(inner,outer)))
        val sections=p.sections()
        assertEquals(listOf("快","慢","超时"),sections.first().nodes.byLatency(results,true).map { it.name })
        assertEquals(listOf("并列","快","慢","超时"),sections[1].nodes.byLatency(results,true).map { it.name })
        assertEquals("慢",inner.selection(null))
        assertEquals("慢",p.selected)
    }

    /** 重复来源和改名不影响网卡，真正减少成员只结束一轮工作且等待清理。 */
    @Test fun onlyEffectiveChanges() = runBlocking {
        val prefs=MutableStateFlow(Prefs(appRouting=only))
        var closed=0
        val ready=CompletableDeferred<Unit>()
        val task=launch {
            untilAppRoutingChanges(prefs,active) {
                try { ready.complete(Unit); awaitCancellation() } finally { closed++ }
            }
        }
        withTimeout(2000) {
            ready.await()
            val duplicate=only.select(only.selection.copy(packages=setOf("one")))
            prefs.value=Prefs(appRouting=duplicate.saveGroup(group.copy(name="新名称")))
            yield()
            assertTrue(task.isActive)
            prefs.value=Prefs(appRouting=duplicate.saveGroup(group.copy(packages=setOf("one"))))
            task.join()
        }
        assertEquals(1,closed)
    }

    /** 启动中保存也应用最新名单，停止服务不会触发自动重连。 */
    @Test fun startingAndStopping() = runBlocking {
        val prefs=MutableStateFlow(Prefs(appRouting=only.copy(mode=AppMode.Bypass)))
        withTimeout(2000) { untilAppRoutingChanges(prefs,active) { awaitCancellation() } }
        prefs.value=Prefs(appRouting=only)
        var reconnect=false
        val task=launch(start=CoroutineStart.UNDISPATCHED) {
            untilAppRoutingChanges(prefs,active) { awaitCancellation() }
            reconnect=true
        }
        task.cancelAndJoin()
        prefs.value=Prefs()
        assertFalse(reconnect)
    }
}
