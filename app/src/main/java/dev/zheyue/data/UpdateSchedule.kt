package dev.zheyue.data

import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.util.Locale

enum class UpdateCycle(val title: String) {
    Launch("启动应用时"), Daily("每天"), Weekly("每周"), Monthly("每月"), Manual("仅手动更新")
}

const val WEEKDAYS = "一二三四五六日"

/** 星期按 ISO 周一到周日排列。日期 0 表示月末，切换周期保留各自的选项。 */
data class UpdateSchedule(
    val cycle: UpdateCycle = UpdateCycle.Daily,
    val minute: Int = 480,
    val weekday: Int = 1,
    val day: Int = 1,
    val since: Long = 0
) {
    init {
        require(minute in 0..1439 && weekday in 1..7 && day in 0..31)
    }
    val enabled get() = cycle != UpdateCycle.Manual
    val timed get() = enabled && cycle != UpdateCycle.Launch
    val time get() = String.format(Locale.ROOT,"%02d:%02d",minute/60,minute%60)
    val dateLabel get() = if (day==0) "最后一天" else "${day}日"
    val label get() = when (cycle) {
        UpdateCycle.Daily -> "每天 $time"
        UpdateCycle.Weekly -> "每周${WEEKDAYS[weekday-1]} $time"
        UpdateCycle.Monthly -> "每月$dateLabel $time"
        UpdateCycle.Launch -> "仅启动应用时"
        UpdateCycle.Manual -> cycle.title
    }

    /** 以保存计划和最近一次成功下载中较新的时间为起点，错过多期只补一次。 */
    fun nextAfter(updated: Long, zone: ZoneId = ZoneId.systemDefault()): Long? {
        if (!timed) return null
        val after = Instant.ofEpochMilli(maxOf(since,updated))
        val today = after.atZone(zone).toLocalDate()
        val clock = LocalTime.of(minute/60,minute%60)
        /** 从当地日历重新生成候选时间，短月不影响下个月，夏令时重叠只取首次。 */
        fun candidate(date: LocalDate): Instant {
            val slot = when (cycle) {
                UpdateCycle.Weekly -> date.plusDays((weekday-date.dayOfWeek.value).toLong())
                UpdateCycle.Monthly -> date.withDayOfMonth(if (day==0) date.lengthOfMonth() else minOf(day,date.lengthOfMonth()))
                else -> date
            }
            return slot.atTime(clock).atZone(zone).toInstant()
        }
        val first = candidate(today)
        if (first > after) return first.toEpochMilli()
        return candidate(when (cycle) {
            UpdateCycle.Weekly -> today.plusWeeks(1)
            UpdateCycle.Monthly -> today.plusMonths(1)
            else -> today.plusDays(1)
        }).toEpochMilli()
    }

    /** 不包含订阅地址，可同时用于保存编辑页草稿。 */
    fun encode(): JSONObject = JSONObject().put("cycle",cycle.name).put("minute",minute)
        .put("weekday",weekday).put("day",day).put("since",since)

    companion object {
        val manual = UpdateSchedule(UpdateCycle.Manual)

        /** 旧版已关闭的订阅不自行开启。未知模式和损坏字段回退到手动更新。 */
        fun decode(data: JSONObject?, auto: Boolean = true): UpdateSchedule {
            if (!auto) return manual
            if (data==null) return UpdateSchedule()
            return runCatching {
                UpdateSchedule(UpdateCycle.valueOf(data.getString("cycle")),data.getInt("minute"),
                    data.getInt("weekday"),data.getInt("day"),data.optLong("since",0))
            }.getOrDefault(manual)
        }
    }
}

/** 仅由主界面进入前台消费启动事件，应用被组件或后台任务唤醒不算打开。 */
class EntryGate {
    private var opened = false
    data class Event(val launch: Boolean, val probe: Boolean)

    /** 即使本次关闭测速也记录已启动，避免恢复默认后切回前台误测。 */
    @Synchronized fun enter(prefs: Prefs): Event {
        val first = !opened
        opened = true
        return Event(first,prefs.autoProbe && (first || prefs.probeOnReturn))
    }
}
