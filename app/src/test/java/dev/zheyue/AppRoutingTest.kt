package dev.zheyue

import dev.zheyue.data.*
import org.junit.Assert.*
import org.junit.Test

/** 单独选择和多个组共存时，用包名集合断言实际交给系统的范围。 */
class AppRoutingTest {
    private val gpt=AppGroup("g","GPT",setOf("chat","play"))
    private val games=AppGroup("s","游戏",setOf("play","steam"))
    private val both=AppRouting(AppMode.Only).saveGroup(gpt).saveGroup(games)

    /** 旧版有名单就保持原有绕过行为；无名单默认全部代理。 */
    @Test fun upgrade() {
        assertEquals(AppMode.All,AppRouting.decode(null,emptySet()).mode)
        val old=AppRouting.decode(null,setOf("old"))
        assertEquals(AppMode.Bypass,old.mode)
        assertEquals(setOf("old"),old.selectedPackages())
        assertEquals(AppMode.Only,AppRouting.decode("broken",emptySet()).mode)
    }

    /** 组内共享的应用去重，取消两组后保留手动选中的那个应用。 */
    @Test fun overlap() {
        assertEquals(setOf("chat","play","steam"),both.selectedPackages())
        val manual=both.select(both.selection.copy(packages=setOf("play")))
        val one=manual.select(manual.selection.toggle("g"))
        assertEquals(setOf("play","steam"),one.selectedPackages())
        assertEquals(setOf("play"),one.select(one.selection.toggle("s")).selectedPackages())
    }

    /** 两套名单独立，共享定义更新，改名不丢失勾选。 */
    @Test fun editAndDelete() {
        val bypass=both.copy(mode=AppMode.Bypass).select(AppSelection(setOf("browser"),setOf("g")))
        assertEquals(bypass,AppRouting.decode(bypass.encode(),setOf("old")))
        val renamed=bypass.saveGroup(gpt.copy(name="AI",packages=setOf("new")))
        assertEquals(setOf("browser","new"),renamed.selectedPackages())
        assertEquals(setOf("play","steam","new"),renamed.copy(mode=AppMode.Only).selectedPackages())
        val removed=renamed.removeGroup("g")
        assertEquals(setOf("browser"),removed.selectedPackages())
        assertEquals(setOf("s"),removed.only.groupIds)
        assertTrue(removed.bypass.groupIds.isEmpty())
        assertTrue(removed.copy(mode=AppMode.All).selectedPackages().isEmpty())
    }

    /** 接入范围和首页出站模式正交，保护期间暂停名单，退出后恢复。 */
    @Test fun privacy() {
        for (mode in Mode.entries) {
            val prefs=Prefs(mode=mode,appRouting=both)
            assertEquals(both,prefs.effectiveApps)
            val strict=prefs.copy(protectIp=true)
            assertEquals(AppMode.All,strict.effectiveApps.mode)
            assertEquals(both,strict.copy(protectIp=false).effectiveApps)
        }
    }

    /** 连接中修改名单时仍展示旧网卡真正接管的包，过滤掉已卸载应用。 */
    @Test fun home() {
        val active=AppliedApps(AppMode.Only,both.selectedPackages(),setOf("play","chat"))
        assertEquals(3,homeAppScope(both,null)!!.packages.size)
        assertFalse(homeAppScope(both,active)!!.pending)
        val pending=homeAppScope(AppRouting(),active)!!
        assertTrue(pending.pending && pending.activeOnly)
        assertEquals(active.registered,pending.packages)
        assertNull(homeAppScope(AppRouting(),null))
        assertNull(homeAppScope(both.copy(mode=AppMode.Bypass),null))
        assertTrue(homeAppScope(both,AppliedApps(AppMode.All,emptySet(),emptySet()))!!.pending)
    }
}
