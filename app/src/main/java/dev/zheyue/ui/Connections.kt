package dev.zheyue.ui

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.interaction.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.foundation.text.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.platform.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.input.*
import androidx.compose.ui.text.style.*
import androidx.compose.ui.unit.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.zheyue.*
import dev.zheyue.data.*
import kotlinx.coroutines.*

/** 活动连接、速率和趋势取自同一份内核快照，不落盘保存浏览记录。 */
@Composable fun Connections(store: Store) {
    val session by store.session.collectAsStateWithLifecycle()
    var query by rememberSaveable { mutableStateOf("") }
    var filterOpen by remember { mutableStateOf(false) }
    var filter by rememberSaveable { mutableStateOf("") }
    var open by rememberSaveable { mutableStateOf("") }
    val items = session.flows.filter { flow ->
        (filter.isEmpty() || flow.network==filter) &&
            (flow.host.contains(query.trim(),true) || flow.app.contains(query.trim(),true) || flow.node.contains(query.trim(),true))
    }
    Column {
        Header("连接") {
            Box {
                IconAction(Mark.Filter,"按协议筛选",if (filter.isEmpty()) palette.ink else palette.blue,true) { filterOpen=true }
                if (filterOpen) Panel("按协议筛选",Mark.Filter,{ filterOpen=false }) {
                    listOf("","TCP","UDP").forEachIndexed { index,option ->
                        if (index>0) Line()
                        MenuLine(Mark.Pulse,option.ifEmpty { "全部协议" },selectedItem=filter==option) {
                            filter=option; filterOpen=false
                        }
                    }
                }
            }
        }
        Sheet {
            Row(Modifier.padding(horizontal=21.dp,vertical=17.dp),verticalAlignment=Alignment.CenterVertically) {
                Column(Modifier.weight(.44f)) {
                    Label("活跃连接",17,palette.muted,true)
                    Label(session.flows.size.toString(),43,bold=true)
                }
                Box(Modifier.weight(.56f)) { Traffic(session.counts.map { Rate(it.toLong(),0) },64.dp,true) }
            }
        }
        Spacer(Modifier.height(16.dp))
        Field(query,"搜索域名或应用",search=true) { query=it }
        Spacer(Modifier.height(16.dp))
        if (items.isEmpty()) Empty(if (query.isNotBlank() || filter.isNotEmpty()) "没有匹配的连接" else "当前没有活跃连接")
        else Sheet {
            LazyColumn(contentPadding=PaddingValues(vertical=4.dp)) {
                itemsIndexed(items,key={ _,flow -> flow.id }) { i,flow ->
                    if (i>0) Line(16)
                    ConnectionItem(flow,open==flow.id,{ open=if (open==flow.id) "" else flow.id }) {
                        store.action {
                            val core = store.live ?: throw InputError("连接已结束")
                            core.api.disconnect(flow.id)
                            store.message("已断开此连接")
                        }
                    }
                }
            }
        }
    }
}

/** 按内核唯一 ID 展开，连接排序变化时详情不会错位。 */
@Composable private fun ConnectionItem(flow: FlowInfo, expanded: Boolean, show: () -> Unit, close: () -> Unit) {
    val angle = animateFloatAsState(if (expanded) 90f else 0f,tween(motion(210)),label="详情箭头")
    val ms = motion(240)
    Column {
        Row(Modifier.fillMaxWidth().heightIn(min=54.dp).tap("查看连接",scale=.985f,action=show)
            .padding(horizontal=17.dp),verticalAlignment=Alignment.CenterVertically) {
            Glyph(Mark.Globe,palette.ink,22)
            Spacer(Modifier.width(12.dp))
            Label(flow.host,16,bold=true,modifier=Modifier.weight(1f))
            if (!expanded) Label(flow.node,13,palette.muted,modifier=Modifier.widthIn(max=90.dp))
            Spacer(Modifier.width(9.dp))
            Box(Modifier.graphicsLayer { rotationZ=angle.value }) { Glyph(Mark.Chevron,palette.muted,18) }
        }
        AnimatedVisibility(expanded,enter=expandVertically(tween(ms))+fadeIn(tween(ms)),exit=shrinkVertically(tween(ms))+fadeOut(tween(ms))) {
            Column(Modifier.padding(horizontal=20.dp)) {
                Info(Mark.Apps,"应用",flow.app.ifEmpty { "系统未提供" })
                Info(Mark.Layers,"协议",flow.network)
                Info(Mark.Nodes,"节点",flow.node,flag=countryOf(flow.node))
                Info(Mark.Time,"持续时间",duration(((System.currentTimeMillis()-flow.start)/1000).coerceAtLeast(0)))
                val (down,du) = human(flow.down)
                val (up,uu) = human(flow.up)
                Info(Mark.Down,"下载","$down $du")
                Info(Mark.Up,"上传","$up $uu")
                Spacer(Modifier.height(10.dp))
                Line()
                Box(Modifier.fillMaxWidth().height(51.dp).tap("断开此连接",action=close),contentAlignment=Alignment.Center) {
                    Label("断开此连接",17,palette.red)
                }
            }
        }
    }
}

/** 连接字段统一对齐。 */
@Composable private fun Info(mark: Mark, title: String, value: String, flag: String = "") {
    Row(Modifier.fillMaxWidth().heightIn(min=36.dp),verticalAlignment=Alignment.CenterVertically) {
        Glyph(mark,palette.muted,18)
        Label("  $title",15,palette.muted,modifier=Modifier.width(98.dp))
        Spacer(Modifier.weight(1f))
        if (flag.isNotEmpty()) { Flag(flag,19); Spacer(Modifier.width(8.dp)) }
        Label(value,15,modifier=Modifier.widthIn(max=177.dp),align=TextAlign.End)
    }
}
