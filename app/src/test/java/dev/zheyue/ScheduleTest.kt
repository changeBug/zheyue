package dev.zheyue

import dev.zheyue.data.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset

/** 用固定时区和虚构数据检查打开应用、日历和升级行为，不访问网络。 */
class ScheduleTest {
    private val daily=UpdateSchedule()
    private val weekly=UpdateSchedule(UpdateCycle.Weekly,weekday=1)
    private val monthly=UpdateSchedule(UpdateCycle.Monthly,day=31)
    private val launch=UpdateSchedule(UpdateCycle.Launch)
    private val text="proxies: [{name: A, type: http, server: example.org, port: 443}]"

    /** 所有字符串都明确写出 UTC 偏移，避免依赖构建主机的时间设置。 */
    private fun instant(value: String)=Instant.parse(value).toEpochMilli()

    /** 默认每个进程只触发一次，切换回前台和恢复默认均不消耗新一轮。 */
    @Test fun coldStartAndReturn() {
        val gate=EntryGate()
        assertEquals(EntryGate.Event(true,true),gate.enter(Prefs()))
        repeat(3) { assertEquals(EntryGate.Event(false,false),gate.enter(Prefs())) }
        val foreground=Prefs(probeOnReturn=true)
        repeat(2) { assertEquals(EntryGate.Event(false,true),gate.enter(foreground)) }
        assertFalse(gate.enter(Prefs()).probe)
        assertTrue(EntryGate().enter(Prefs()).probe)
    }

    /** 关闭自动测速独立于订阅启动刷新，重新开启不会伪造启动。 */
    @Test fun disabledStillOpens() {
        val gate=EntryGate()
        assertEquals(EntryGate.Event(true,false),gate.enter(Prefs(autoProbe=false)))
        assertFalse(gate.enter(Prefs()).probe)
        assertFalse(gate.enter(Prefs(autoProbe=false,probeOnReturn=true)).probe)
        assertNull(launch.nextAfter(0))
        assertNull(UpdateSchedule.manual.nextAfter(0))
    }

    /** 新保存的计划不追补过去的时间，成功下载后计算严格晚于下载时间的下一期。 */
    @Test fun savedAndUpdatedBoundaries() {
        val at=instant("2026-12-07T08:00:00Z")
        assertEquals(at,daily.nextAfter(at-1,ZoneOffset.UTC))
        assertEquals(at+86400000L,daily.nextAfter(at,ZoneOffset.UTC))
        assertEquals(at+86400000L,daily.copy(since=at).nextAfter(1,ZoneOffset.UTC))
        assertEquals(at+7*86400000L,weekly.nextAfter(at,ZoneOffset.UTC))
        assertEquals(at,weekly.nextAfter(at-86400000L,ZoneOffset.UTC))
        assertEquals(at+6*86400000L,weekly.copy(weekday=7).nextAfter(at,ZoneOffset.UTC))
    }

    /** 没有 31 日的月份按最后一天执行，下个月仍然以原始日期为准。 */
    @Test fun monthEnds() {
        val january=instant("2028-01-31T08:00:00Z")
        val leap=instant("2028-02-29T08:00:00Z")
        assertEquals(leap,monthly.nextAfter(january,ZoneOffset.UTC))
        assertEquals(instant("2028-03-31T08:00:00Z"),monthly.nextAfter(leap,ZoneOffset.UTC))
        assertEquals(instant("2027-02-28T08:00:00Z"),monthly.copy(day=0)
            .nextAfter(instant("2027-02-01T00:00:00Z"),ZoneOffset.UTC))
        assertEquals(instant("2027-01-31T08:00:00Z"),monthly.nextAfter(instant("2026-12-31T09:00:00Z"),ZoneOffset.UTC))
    }

    /** 时区变更后仍使用当地八点，夏令时回拨不会在同一天重复触发。 */
    @Test fun localTimeAcrossZones() {
        val at=instant("2026-12-07T00:00:00Z")
        assertEquals(at,daily.nextAfter(at-1,ZoneId.of("Asia/Shanghai")))
        assertEquals(at+8*3600000L,daily.nextAfter(at-1,ZoneOffset.UTC))
        val ny=ZoneId.of("America/New_York")
        assertEquals(instant("2026-11-02T06:30:00Z"),
            daily.copy(minute=90).nextAfter(instant("2026-11-01T05:30:00Z"),ny))
        assertEquals(instant("2026-03-08T07:30:00Z"),
            daily.copy(minute=150).nextAfter(instant("2026-03-08T02:30:00Z"),ny))
    }

    /** 同时保存五个计划，解析新节点时不丢失原订阅的计划。 */
    @Test fun independentSchedules() {
        val modes=listOf(weekly,monthly.copy(day=0),daily.copy(minute=450),launch,UpdateSchedule.manual)
        val profiles=modes.mapIndexed { n,plan ->
            Subscription.parse(text,"示例$n","https://example.org/$n",plan.enabled).copy(schedule=plan.copy(since=123L))
        }
        val data=Vault(profiles,profiles.first().id)
        assertEquals(data,decodeVault(data.encode()))
        for (item in profiles) {
            val fresh=Subscription.parse(text,item.title,item.url,item.auto,item)
            if (item.auto) assertEquals(item.schedule,fresh.schedule)
            else assertFalse(fresh.auto)
        }
        assertEquals("每周一 08:00",weekly.label)
        assertEquals("每天 07:30",modes[2].label)
        assertEquals("每月最后一天 08:00",modes[1].label)
    }

    /** 旧版布尔开关迁移保留关闭选择，损坏字段与本地文件不能开启网络请求。 */
    @Test fun migrateLegacy() {
        val enabled=Subscription.parse(text,"示例","https://example.org/a",true)
        val disabled=enabled.copy(id="off",schedule=UpdateSchedule.manual)
        val local=enabled.copy(id="local",url="")
        val json=JSONObject(Vault(listOf(enabled,disabled,local)).encode().decodeToString())
        val rows=json.getJSONArray("profiles")
        repeat(rows.length()) { rows.getJSONObject(it).remove("schedule") }
        rows.getJSONObject(2).put("auto",true)
        val restored=decodeVault(json.toString().toByteArray()).profiles
        assertEquals(listOf(daily,UpdateSchedule.manual,UpdateSchedule.manual),restored.map { it.schedule })
        assertNull(restored.last().due())
        assertFalse(UpdateSchedule.decode(weekly.encode().put("weekday",9)).enabled)
        assertFalse(UpdateSchedule.decode(daily.encode().put("cycle","other")).enabled)
    }
}
