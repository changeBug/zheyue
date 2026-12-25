package dev.zheyue

import dev.zheyue.data.*
import org.junit.Assert.*
import org.junit.Test

/** 通知和控制中心使用同一份会话，连接阶段、缺失套餐和策略切换均不得产生错误动作。 */
class StatusInfoTest {
    private val gb=1L shl 30
    private val usage=SubscriptionUsage(6*gb,60*gb,500*gb,null,expiryNote="2027-01-22")
    private val profile=Profile("one","测试","https://example.invalid/private",UpdateSchedule.manual,123L,
        listOf(Node("东京 01","{}")),listOf("MATCH,GLOBAL"),"东京 01",usage=usage)

    /** 提供固定快照，不依赖真机时间、网络或订阅。 */
    private fun info(p:Profile?=profile, phase:Phase=Phase.Running, prefs:Prefs=Prefs(), managed:Boolean=false,
                     busy:String?=null, result:PlanResult?=null) =
        statusInfo(p,prefs,Session(phase,12,alwaysOn=managed),mapOf("东京 01" to 38),null,false,busy,result)

    /** 只在运行中显示当前延迟，关闭后仍提供明确的重连入口。 */
    @Test fun states() {
        assertEquals("断开代理",info().action)
        assertEquals("38 ms",info().detail)
        assertEquals("JP",info().country)
        assertEquals("已选节点",info(phase=Phase.Idle).detail)
        assertEquals("开启代理",info(phase=Phase.Idle).action)
        assertEquals("取消连接",info(phase=Phase.Starting).action)
        assertEquals("断开中",info(phase=Phase.Stopping).action)
        assertEquals("管理 VPN",info(managed=true).action)
        assertFalse(info().toString().contains("private"))
        assertFalse(info(null).remote)
    }

    /** 关闭卡片后不再携带节点和套餐，也不改变原有的待机偏好。 */
    @Test fun visibility() {
        val prefs=Prefs(showControls=false)
        val minimal=info(prefs=prefs)
        assertTrue(minimal.running)
        assertFalse(minimal.controls || minimal.keep || minimal.remote)
        assertTrue(minimal.plan.isEmpty())
        assertFalse(minimal.toString().contains("东京"))
        assertEquals(minimal,info(null,prefs=prefs))
        assertFalse(info(phase=Phase.Idle,prefs=prefs).keep)
        assertTrue(info(phase=Phase.Idle,prefs=prefs.copy(showControls=true)).keep)
        assertFalse(info(phase=Phase.Idle,prefs=Prefs(showIdle=false)).keep)
    }

    /** 缺失项收起，真正的零流量保留警告。 */
    @Test fun plan() {
        assertEquals("剩余 434 GB · 2027-01-22 到期",info().plan)
        assertEquals("剩余 434 GB",info(profile.copy(usage=usage.copy(expiryNote=null))).plan)
        assertEquals("2027-01-22 到期",info(profile.copy(usage=usage.copy(total=null))).plan)
        val local=info(profile.copy(usage=null,url=""))
        assertTrue(local.plan.isEmpty())
        assertFalse(local.remote)
        assertTrue(info(profile.copy(usage=usage.copy(total=gb))).exhausted)
    }

    /** 规则组与直连不冒充单出口。 */
    @Test fun policy() {
        val grouped=info(profile.copy(policy=RoutingPolicy(enabled=true)))
        assertEquals("订阅策略 · 按规则分流",grouped.node)
        assertTrue(grouped.detail.isEmpty() && grouped.country.isEmpty())
        assertNull(grouped.delay)
        assertEquals("直连",info(prefs=Prefs(mode=Mode.Direct)).node)
    }

    /** 旧订阅和上个版本的反馈不可污染当前通知。 */
    @Test fun feedback() {
        val result=PlanResult("one",123,"已更新")
        assertEquals("已更新",info(result=result).feedback)
        assertNull(info(result=result.copy(id="two")).feedback)
        assertNull(info(result=result.copy(revision=125L)).feedback)
        assertNull(info(busy="one",result=result).feedback)
        assertFalse(info(busy="two").refreshing)
    }
}
