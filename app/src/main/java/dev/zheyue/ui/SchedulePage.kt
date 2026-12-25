package dev.zheyue.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import org.json.JSONObject
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import dev.zheyue.Store
import dev.zheyue.data.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** 仅控制进入应用时的整轮测速，关掉再开启仍沿用上一次的频率。 */
@Composable internal fun ProbeSettings(store: Store, prefs: Prefs) {
    Row(Modifier.fillMaxWidth().heightIn(min=44.dp),verticalAlignment=Alignment.CenterVertically) {
        Label("节点测速",17,palette.muted,true,Modifier.weight(1f).padding(start=7.dp))
        Row(Modifier.heightIn(min=44.dp).tap("恢复默认") {
            store.preference { it.copy(autoProbe=true,probeOnReturn=false) }
            store.message("已恢复为仅启动应用时测速")
        }.padding(horizontal=7.dp),verticalAlignment=Alignment.CenterVertically) {
            Glyph(Mark.Undo,palette.blue,16)
            Label(" 恢复默认",14,palette.blue)
        }
    }
    Sheet {
        Column(Modifier.padding(horizontal=18.dp).animateContentSize(tween(motion(210)))) {
            SwitchRow("自动测速",prefs.autoProbe,Mark.Speed) { on -> store.preference { it.copy(autoProbe=on) } }
            if (prefs.autoProbe) {
                Line()
                ChoiceRow("仅启动应用时",!prefs.probeOnReturn,"完全退出后再打开，测速一次。",true) {
                    store.preference { it.copy(probeOnReturn=false) }
                }
                Line()
                ChoiceRow("每次回到前台",prefs.probeOnReturn,"启动应用或从后台切回时都测速。") {
                    store.preference { it.copy(probeOnReturn=true) }
                }
            }
        }
    }
    Hint(if (prefs.autoProbe) "切换底部标签不会重复测速。" else "已关闭自动测速，仍可在节点页手动测速。")
}

/** 统一的单选行，辅助功能同时读出选中状态和说明。 */
@Composable private fun ChoiceRow(title: String, checked: Boolean, detail: String?=null, badge: Boolean=false,
                                  choose: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min=if (detail==null) 54.dp else 73.dp)
        .semantics { selected=checked }.tap(title,role=Role.RadioButton,action=choose)
        .padding(vertical=10.dp),verticalAlignment=Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end=8.dp)) {
            Row(verticalAlignment=Alignment.CenterVertically) {
                Label(title,16,if (checked) palette.blue else palette.ink,true,Modifier.weight(1f,false),2)
                if (badge) Label("默认",11,palette.blue,true,Modifier.padding(start=7.dp)
                    .background(palette.blue.copy(.14f),RoundedCornerShape(6.dp)).padding(horizontal=7.dp,vertical=2.dp))
            }
            if (detail!=null) Label(detail,13,palette.muted,modifier=Modifier.padding(top=5.dp),lines=3)
        }
        AppCheck(checked)
    }
}

/** 卡片外的提示允许随系统字号换行。 */
@Composable private fun Hint(text: String) {
    Label(text,13,palette.muted,modifier=Modifier.padding(start=7.dp,end=7.dp,top=9.dp),lines=4)
}

/** 订阅列表和导入表单共用同一入口。 */
@Composable internal fun ScheduleRow(plan: UpdateSchedule, click: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min=51.dp).tap("自动更新",action=click)
        .padding(vertical=6.dp),verticalAlignment=Alignment.CenterVertically) {
        Glyph(Mark.Time,palette.muted,18)
        Label("自动更新",14,modifier=Modifier.padding(start=9.dp,end=6.dp))
        Box(Modifier.weight(1f),contentAlignment=Alignment.CenterEnd) {
            Label(plan.label,14,palette.blue,lines=2)
        }
        Glyph(Mark.Chevron,palette.faint,18)
    }
}

/** 草稿与生效计划分开。返回放弃更改，保存后由调用者决定是否立即落盘。 */
@Composable internal fun SchedulePage(store: Store, title: String, initial: UpdateSchedule, back: () -> Unit,
                                      save: suspend (UpdateSchedule) -> Unit) {
    val saver=remember {
        Saver<UpdateSchedule,String>(save={ it.encode().toString() },restore={ UpdateSchedule.decode(JSONObject(it)) })
    }
    var plan by rememberSaveable(stateSaver=saver) { mutableStateOf(initial) }
    var saving by remember { mutableStateOf(false) }
    val close: () -> Unit={ if (!saving) back() }
    BackHandler(onBack=close)
    Column(Modifier.fillMaxSize()) {
        RoutingHeader("订阅更新","保存",close,!saving) {
            val draft=plan
            saving=true
            store.action {
                withContext(Dispatchers.Main) {
                    try { save(draft) } finally { saving=false }
                }
            }
        }
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom=24.dp)) {
            Row(Modifier.padding(horizontal=6.dp,vertical=10.dp),verticalAlignment=Alignment.CenterVertically) {
                Box(Modifier.size(45.dp).background(palette.blue.copy(.10f),RoundedCornerShape(14.dp)),
                    contentAlignment=Alignment.Center) { Glyph(Mark.Layers,palette.blue,27) }
                Column(Modifier.padding(start=12.dp)) {
                    Label(title,18,bold=true,lines=2)
                    Label("仅对当前订阅生效",13,palette.muted,modifier=Modifier.padding(top=3.dp))
                }
            }
            Spacer(Modifier.height(14.dp))
            GroupTitle("更新周期")
            Sheet {
                Column(Modifier.padding(horizontal=17.dp)) {
                    UpdateCycle.entries.forEach { cycle ->
                        if (cycle!=UpdateCycle.Launch) Line()
                        ChoiceRow(cycle.title,plan.cycle==cycle,
                            if (cycle==UpdateCycle.Launch) "完全退出后再打开时更新一次。" else null) {
                            plan=plan.copy(cycle=cycle)
                        }
                    }
                }
            }
            if (plan.timed) {
                Spacer(Modifier.height(20.dp))
                GroupTitle("更新时间")
                CalendarOptions(plan) { plan=it }
            }
            Spacer(Modifier.height(12.dp))
            Sheet {
                Row(Modifier.padding(horizontal=17.dp,vertical=13.dp),verticalAlignment=Alignment.CenterVertically) {
                    Glyph(Mark.Refresh,palette.blue,18)
                    Label(when (plan.cycle) {
                        UpdateCycle.Manual -> "仅在手动刷新时更新"
                        UpdateCycle.Launch -> "仅启动应用时更新一次"
                        else -> plan.label+" 更新"
                    },14,palette.muted,modifier=Modifier.padding(start=10.dp),lines=2)
                }
            }
            if (plan.timed) Hint("按手机本地时间更新，系统可能会稍有延迟。")
            if (plan.enabled) Hint("正在使用的订阅会等断开 VPN 或切换订阅后再更新。")
        }
    }
}

/** 周和月共用时间选择器，切换频率不重置已选的时间。 */
@Composable private fun CalendarOptions(plan: UpdateSchedule, change: (UpdateSchedule) -> Unit) {
    var date by rememberSaveable { mutableStateOf(false) }
    var clock by rememberSaveable { mutableStateOf(false) }
    Sheet {
        Column(Modifier.padding(horizontal=17.dp).animateContentSize(tween(motion(190)))) {
            if (plan.cycle==UpdateCycle.Weekly) {
                Label("星期",16,modifier=Modifier.padding(top=15.dp,bottom=10.dp))
                Row(Modifier.fillMaxWidth().padding(bottom=11.dp),horizontalArrangement=Arrangement.spacedBy(5.dp)) {
                    WEEKDAYS.forEachIndexed { index, text ->
                        DayButton(text.toString(),"星期$text",plan.weekday==index+1,Modifier.weight(1f)) {
                            change(plan.copy(weekday=index+1))
                        }
                    }
                }
                Line()
            }
            if (plan.cycle==UpdateCycle.Monthly) {
                Row(Modifier.fillMaxWidth().heightIn(min=54.dp).tap("选择日期") { date=true },
                    verticalAlignment=Alignment.CenterVertically) {
                    Label("日期",16,modifier=Modifier.weight(1f))
                    Label(plan.dateLabel,16,palette.blue,true)
                    Glyph(Mark.Chevron,palette.faint,18)
                }
                Line()
            }
            Row(Modifier.fillMaxWidth().heightIn(min=56.dp).tap("选择时间") { clock=true },
                verticalAlignment=Alignment.CenterVertically) {
                Glyph(Mark.Time,palette.muted,19)
                Label("时间",16,modifier=Modifier.weight(1f).padding(start=11.dp))
                Label(plan.time,16,palette.blue,true,Modifier.background(palette.blue.copy(.10f),RoundedCornerShape(11.dp))
                    .padding(horizontal=20.dp,vertical=7.dp))
            }
        }
    }
    if (date) MonthPicker(plan.day,{ date=false }) { change(plan.copy(day=it)); date=false }
    if (clock) ClockPicker(plan.minute,{ clock=false }) { change(plan.copy(minute=it)); clock=false }
}

/** 整个网格单元均可点击，圆形背景只用于表达选中状态。 */
@Composable private fun DayButton(label: String, description: String, checked: Boolean, modifier: Modifier, select: () -> Unit) {
    Box(modifier.heightIn(min=46.dp).semantics { selected=checked; contentDescription=description }
        .tap(description,role=Role.RadioButton,action=select),contentAlignment=Alignment.Center) {
        Box(Modifier.size(38.dp).background(if (checked) palette.blue else palette.field,CircleShape),
            contentAlignment=Alignment.Center) { Label(label,14,if (checked) Color.White else palette.ink,checked) }
    }
}

/** 允许指定固定日期或最后一天，提前说明没有对应日期时的处理规则。 */
@Composable private fun MonthPicker(day: Int, close: () -> Unit, select: (Int) -> Unit) {
    Panel("每月更新日期",Mark.Time,close) {
        repeat(5) { row ->
            Row(Modifier.fillMaxWidth()) {
                repeat(7) { col ->
                    val number=row*7+col+1
                    if (number>31) Spacer(Modifier.weight(1f))
                    else DayButton("$number","${number}日",number==day,Modifier.weight(1f)) { select(number) }
                }
            }
        }
        Line()
        ChoiceRow("最后一天",day==0) { select(0) }
        Note("当月没有所选日期时，在当月最后一天更新。")
    }
}

/** 使用 24 小时制选择本地时间，确认前不改变外层草稿。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable private fun ClockPicker(minute: Int, close: () -> Unit, select: (Int) -> Unit) {
    val state=rememberTimePickerState(minute/60,minute%60,true)
    Panel("更新时间",Mark.Time,close,"确定",{ select(state.hour*60+state.minute) }) {
        Box(Modifier.fillMaxWidth(),contentAlignment=Alignment.Center) { TimeInput(state) }
    }
}
