package dev.zheyue

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import dev.zheyue.data.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/** 只用实验包和本机回环节点。测试不会创建 VPN 或读取个人版订阅。 */
class EntryDeviceTest {
    @get:Rule val ui=createEmptyComposeRule()
    private val app=(InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Zheyue)
        .also { check(it.packageName=="dev.zheyue.lab") }
    private val store=app.store

    /** 检查两行的视觉顺序，不依赖列表内部的索引。 */
    private fun above(upper:String,lower:String) {
        ui.waitForIdle()
        val first=ui.onNodeWithText(upper).fetchSemanticsNode().boundsInRoot
        val last=ui.onNodeWithText(lower).fetchSemanticsNode().boundsInRoot
        assertTrue("$upper 应在 $lower 上面",first.top<last.top)
    }

    /** 在测速未结束时保留旧排序，结束后全部、组内和收藏支持同样的排序。 */
    @Test fun listAndSettings() {
        foreground()
        ui.waitUntil(10000) { store.loaded.value && !store.isTesting }
        val names=Fixture.names.take(3)
        val group=PolicyGroup("示例分组","select",names,300,50)
        val profile=Fixture.profile().copy(policy=RoutingPolicy(listOf(group)),favorites=names.toSet())
        store.vault.value=Vault(listOf(profile),profile.id)
        val order=mapOf(names[0] to 18,names[1] to 91)
        store.progress.value=ProbeProgress(35,order,2)
        store.delays.value=mapOf(names[0] to 91,names[1] to 18,names[2] to TIMEOUT)
        ui.onNodeWithText("测速 2/35").assertIsDisplayed().performClick()
        ui.onNodeWithText("2/35").assertIsDisplayed()
        above(names[0],names[1])
        store.progress.value=null
        above(names[1],names[0])
        above(names[0],names[2])
        ui.onNodeWithText("分组").performClick()
        ui.onNodeWithContentDescription("展开分组 示例分组").performClick()
        above(names[1],names[0])
        ui.onNodeWithText("延迟").performClick()
        above(names[0],names[1])
        above(names[1],names[2])
        ui.onNodeWithText("收藏").performClick()
        above(names[0],names[1])
        ui.onNodeWithText("延迟").performClick()
        above(names[1],names[0])
        assertEquals(profile.selected,store.vault.value.current?.selected)
        ui.onNodeWithText("设置").performClick()
        ui.onNodeWithText("Mihomo v"+BuildConfig.MIHOMO,substring=true).performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("检查更新").assertIsDisplayed().assertHasClickAction()
        ui.onNodeWithText("首页应用更新提醒").assertIsDisplayed()
        ui.onNodeWithText("检查内核版本").assertDoesNotExist()
    }

    /** 当旧首行变成最后一行，完成测速不应把用户带到列表底部。 */
    @Test fun longListAnchor() {
        foreground()
        ui.waitUntil(10000) { store.loaded.value && !store.isTesting }
        val nodes=List(35) { Node("线路 "+(it+1),"{}") }
        val profile=Fixture.profile().copy(nodes=nodes,selected=nodes.first().name)
        store.vault.value=Vault(listOf(profile),profile.id)
        store.progress.value=ProbeProgress(35,emptyMap(),34)
        store.delays.value=nodes.mapIndexed { index,node -> node.name to 35-index }.toMap()
        ui.onNodeWithText("节点").performClick()
        ui.onNodeWithText("线路 1").assertIsDisplayed()
        store.progress.value=null
        ui.onNodeWithText("线路 35").assertIsDisplayed()
        ui.onNodeWithText("延迟").performClick()
        ui.onNodeWithText("线路 1").assertIsDisplayed()
    }

    /** 真实前后台切换触发一轮，复用同一隔离内核，结束时全部节点有结果且不擅自连接。 */
    @Test fun reenter() {
        val screen=foreground()
        ui.waitUntil(10000) { store.loaded.value && !store.isTesting }
        val profile=Fixture.profile()
        val original=store.vault.value
        val prefs=store.prefs.value
        try {
            store.preference { it.copy(autoProbe=true,probeOnReturn=true) }
            store.vault.value=Vault(listOf(profile),profile.id)
            store.delays.value=emptyMap()
            ui.runOnUiThread { screen.moveTaskToBack(true) }
            ui.waitUntil(6000) { !screen.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED) }
            runBlocking {
                val observed=async(start=CoroutineStart.UNDISPATCHED) {
                    withTimeout(10000) { store.progress.filterNotNull().first() }
                }
                foreground()
                assertEquals(profile.nodes.size,observed.await().total)
            }
            ui.waitUntil(35000) { !store.isTesting && store.delays.value.size==profile.nodes.size }
            assertEquals(Phase.Idle,store.session.value.phase)
            assertEquals(profile.selected,store.vault.value.current?.selected)
            assertEquals(profile.nodes.size,store.vault.value.current?.measurements?.size)
        } finally {
            store.preference { prefs }
            store.vault.value=original
            Storage(app).write(original)
        }
    }
}
