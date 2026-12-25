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

/** 搜索和收藏过滤保留选中项的真实状态，长列表按需创建节点行。 */
@Composable fun Nodes(store: Store, profile: Profile?, subscribe: () -> Unit) {
    var query by rememberSaveable(profile?.id) { mutableStateOf("") }
    val hasSections = profile?.policy?.groups?.isNotEmpty()==true
    val tabs = if (hasSections) listOf("全部","分组","收藏") else listOf("全部","收藏")
    var filter by rememberSaveable(profile?.id,hasSections) { mutableStateOf("全部") }
    val tab = filter.takeIf { it in tabs } ?: "全部"
    val progress by store.progress.collectAsStateWithLifecycle()
    val testing=progress!=null
    var ascending by rememberSaveable { mutableStateOf(true) }
    val delays by store.delays.collectAsStateWithLifecycle()
    val prefs by store.prefs.collectAsStateWithLifecycle()
    val grouped = profile?.usesPolicy(prefs)==true
    var showGroups by remember(profile?.id,profile?.updated) { mutableStateOf(false) }
    if (showGroups && profile!=null) PolicyDialog(store,profile) { showGroups=false }
    val ranking=progress?.ranking ?: delays
    val list = remember(profile?.nodes,profile?.favorites,query,tab,ranking,ascending) {
        if (tab=="分组") emptyList() else profile?.nodes.orEmpty().filter {
            (tab!="收藏" || it.name in profile!!.favorites) && it.matchesSearch(query.trim())
        }.byLatency(ranking,ascending)
    }
    Column {
        Header("节点") {
            if (profile!=null) {
                Row(Modifier.height(48.dp).semantics {
                    stateDescription=if (ascending) "延迟从低到高" else "延迟从高到低"
                }.tap("切换延迟排序") { ascending=!ascending }.padding(horizontal=8.dp),
                    verticalAlignment=Alignment.CenterVertically) {
                    Label("延迟",15,palette.blue,true)
                    Glyph(if (ascending) Mark.Up else Mark.Down,palette.blue,16)
                }
                Spacer(Modifier.width(6.dp))
            }
            val round=progress
            Row(Modifier.height(48.dp).tap(if (testing) "停止测速" else "测速") { store.measure() }.padding(horizontal=5.dp),
                verticalAlignment=Alignment.CenterVertically) {
                if (round==null) {
                    Glyph(Mark.Speed,palette.blue,24)
                    Spacer(Modifier.width(7.dp))
                    Label("测速",17,palette.blue,true)
                } else {
                    Label(if (round.retrying) round.label else round.count,15,palette.blue,true)
                    Spacer(Modifier.width(6.dp))
                    Box(contentAlignment=Alignment.Center) {
                        CircularProgressIndicator(progress={ round.fraction },
                            modifier=Modifier.size(21.dp),color=palette.blue,trackColor=palette.blue.copy(.16f),strokeWidth=2.dp)
                        Box(Modifier.size(8.dp).background(palette.blue,RoundedCornerShape(2.dp)))
                    }
                }
            }
        }
        Field(query,if (tab=="分组") "搜索分组或节点" else "搜索节点",search=true) { query=it }
        Spacer(Modifier.height(15.dp))
        Segment(tabs,tabs.indexOf(tab)) { filter=tabs[it] }
        Spacer(Modifier.height(17.dp))
        if (profile!=null && tab=="全部" && query.isBlank()) {
            Sheet {
                if (grouped) {
                    Row(Modifier.padding(horizontal=18.dp,vertical=5.dp)) {
                        MenuLine(Mark.Filter,"订阅策略","${profile.policy.groups.size} 个策略组 · 按目标分流") { showGroups=true }
                    }
                } else AutoRow(profile,delays[profile.selected],progress?.includes(profile.selected)==true) { store.automatic(profile.id,!profile.autoSelect) }
            }
            Spacer(Modifier.height(14.dp))
        }
        if (tab=="分组" && profile!=null) {
            GroupedNodes(store,profile,query,grouped,delays,progress,ranking,ascending) { showGroups=true }
        } else if (list.isEmpty()) {
            Empty(when {
                profile == null -> "添加订阅后，节点将显示在这里"
                query.isNotBlank() -> "没有匹配的节点"
                else -> "点按节点右侧的星标即可收藏"
            },if (profile==null) "添加订阅" else null,subscribe)
        } else {
            Sheet {
                LazyColumn(contentPadding=PaddingValues(vertical=3.dp)) {
                    // 把位置纳入键，避免重排后列表跟随旧首行滚走，导致最快节点在屏幕外。
                    itemsIndexed(list,key={ index,node -> "$index:${node.name}" }) { i,node ->
                        if (i>0) Line(16)
                        NodeItem(node,profile!!.current.name==node.name && !grouped,node.name in profile.favorites,delays[node.name],progress,
                            { store.measureTarget(profile,ProbeTarget.Single(node.name)) },
                            { if (grouped) showGroups=true else store.choose(node.name,expected=profile.id) },
                            { store.choose(node.name,star=true,expected=profile.id) })
                    }
                    item { Spacer(Modifier.height(3.dp)) }
                }
            }
        }
    }
}

/** 分组浏览与是否启用订阅路由相互独立。长列表由同一个 LazyColumn 处理，避免嵌套滚动。 */
@Composable private fun GroupedNodes(store: Store, profile: Profile, query: String, grouped: Boolean,
    delays: Map<String,Int>, progress: ProbeProgress?, ranking: Map<String,Int>, ascending: Boolean, policy: () -> Unit) {
    val sections = remember(profile.nodes,profile.policy.groups) { profile.sections() }
    val ranked=remember(sections,ranking,ascending) { sections.rankedGroups(ranking,ascending) }
    val visible=remember(ranked,query) { ranked.map { it.first }.searchSections(query) }
    val summaries=remember(ranked) { ranked.associateBy { it.first.group?.name } }
    var open by rememberSaveable(profile.id,profile.updated,query) {
        mutableStateOf(if (query.isBlank()) null else visible.firstOrNull()?.group?.name.orEmpty())
    }
    var selecting by remember(profile.id,profile.updated) { mutableStateOf<Pair<PolicyGroup,Node>?>(null) }
    if (visible.isEmpty()) {
        Empty("没有匹配的分组或节点")
        return
    }
    val members=remember(visible,open,ranking,ascending) {
        visible.firstOrNull { it.group?.name.orEmpty()==open }?.nodes.orEmpty().byLatency(ranking,ascending)
    }
    LazyColumn(Modifier.fillMaxWidth(),contentPadding=PaddingValues(bottom=8.dp)) {
        item("section-actions") {
            Row(Modifier.fillMaxWidth().padding(horizontal=5.dp).heightIn(min=44.dp),verticalAlignment=Alignment.CenterVertically) {
                Label(if (grouped) "正在按订阅策略分流" else "按订阅分组浏览",14,palette.muted,modifier=Modifier.weight(1f),lines=2)
                Box(Modifier.heightIn(min=48.dp).tap("管理订阅策略",action=policy).padding(horizontal=7.dp),contentAlignment=Alignment.Center) {
                    Label("订阅策略",15,palette.blue,true)
                }
            }
        }
        visible.forEachIndexed { index,section ->
            val group=section.group
            val key=group?.name.orEmpty()
            val expanded=open==key && section.nodes.isNotEmpty()
            val current = when {
                !grouped -> profile.selected
                group?.type=="select" -> group.selection(profile.policy.choices[group.name])
                else -> null
            }
            item("header:$key") {
                if (index>0) Spacer(Modifier.height(12.dp))
                val (full,fastest)=summaries.getValue(group?.name)
                GroupHeader(full,expanded,fastest,progress,measure={
                    store.measureTarget(profile,ProbeTarget.Group(group?.name))
                }) {
                    if (section.nodes.isEmpty()) policy()
                    else open=if (expanded) null else key
                }
            }
            // 只给展开的分组排序，订阅策略中的成员顺序和默认选项保持不变。
            if (expanded) itemsIndexed(members,key={ index,node -> "member:$index:${key.length}:$key:${node.name}" }) { i,node ->
                val last=i==section.nodes.lastIndex
                val shape=if (last) RoundedCornerShape(bottomStart=22.dp,bottomEnd=22.dp) else RectangleShape
                Column(Modifier.fillMaxWidth().background(palette.card,shape)) {
                    Line(16)
                    NodeItem(node,current==node.name,node.name in profile.favorites,delays[node.name],progress,
                        { store.measureTarget(profile,ProbeTarget.Single(node.name)) },{
                        when {
                            !grouped -> store.choose(node.name,expected=profile.id)
                            group?.type=="select" && node.name in group.members -> selecting=group to node
                            else -> policy()
                        }
                    },{ store.choose(node.name,star=true,expected=profile.id) })
                    if (last) Spacer(Modifier.height(4.dp))
                }
            }
        }
    }
    selecting?.let { (group,node) ->
        Panel("切换组内节点",Mark.Nodes,{ selecting=null },"确认切换",{
            store.policy(profile,true,profile.policy.choices+(group.name to node.name))
            selecting=null
        }) {
            Label("将「${group.name}」切换到「${node.label}」？",17,lines=5)
            Note("其他策略组的选择保持不变，已有连接会重新建立。")
        }
    }
}

/** 组标题以订阅原名为主，类型和真实节点数为辅助信息。 */
@Composable private fun GroupHeader(section: NodeSection, expanded: Boolean, fastest: Int?,
    progress: ProbeProgress?, measure: () -> Unit, toggle: () -> Unit) {
    val icon=when (section.group?.type) {
        "url-test" -> Mark.Pulse
        "fallback" -> Mark.Refresh
        "load-balance" -> Mark.Nodes
        else -> Mark.Layers
    }
    val angle by animateFloatAsState(if (expanded) 90f else 0f,tween(motion(190)),label="展开分组")
    val shape=if (expanded) RoundedCornerShape(topStart=22.dp,topEnd=22.dp) else corners
    val name=section.title
    val action=if (section.nodes.isEmpty()) "查看策略" else if (expanded) "收起分组" else "展开分组"
    // 只绘制圆角底色。展开时不动态切换硬件图层的裁剪路径，兼容旧版 MIUI 的渲染器。
    Row(Modifier.fillMaxWidth().semantics {
        contentDescription="$action $name"
        stateDescription=if (expanded) "已展开" else "已收起"
    }.tap("$action $name",scale=.986f,action=toggle).background(palette.card,shape)
        .heightIn(min=77.dp).padding(horizontal=16.dp,vertical=11.dp),
        verticalAlignment=Alignment.CenterVertically) {
        Box(Modifier.size(41.dp).background(palette.blue.copy(.1f),RoundedCornerShape(13.dp)),contentAlignment=Alignment.Center) {
            Glyph(icon,palette.blue,23)
        }
        Spacer(Modifier.width(13.dp))
        Column(Modifier.weight(1f).padding(end=6.dp)) {
            Label(name,17,bold=true,lines=2)
            Spacer(Modifier.height(3.dp))
            Label("${section.label} · ${section.nodes.size} 个节点",13,palette.muted,lines=2)
        }
        val active=progress?.target==ProbeTarget.Group(section.group?.name)
        if (section.nodes.isNotEmpty()) {
            Column(horizontalAlignment=Alignment.End) {
                if (active) Label(progress!!.count,13,palette.blue,true)
                else if (fastest!=null) {
                    Label("最快\n$fastest ms",13,Color(latencyColor(fastest,palette.dark)),true,
                        lines=2,align=TextAlign.End)
                }
            }
            ProbeButton("测速分组 $name",progress==null,active,measure)
        }
        Box(Modifier.rotate(angle)) { Glyph(Mark.Chevron,if (expanded) palette.blue else palette.faint,19,2.2f) }
    }
}

/** 规则和全局都可选自动线路，显示实际选中的节点，关闭后保留该线路。 */
@Composable private fun AutoRow(profile: Profile, ms: Int?, testing: Boolean, toggle: () -> Unit) {
    val active = profile.autoSelect
    Row(Modifier.fillMaxWidth().heightIn(min=78.dp).semantics {
        stateDescription=if (active) "已开启" else "已关闭"
        contentDescription="自动选择"
        toggleableState=if (active) androidx.compose.ui.state.ToggleableState.On else androidx.compose.ui.state.ToggleableState.Off
    }.tap("自动选择",role=Role.Switch,scale=.985f,action=toggle).padding(horizontal=18.dp,vertical=10.dp),
        verticalAlignment=Alignment.CenterVertically) {
        Glyph(Mark.Refresh,palette.blue,26,2f)
        Spacer(Modifier.width(14.dp))
        Box(Modifier.width(.7.dp).height(38.dp).background(palette.line))
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f).padding(end=8.dp)) {
            Label("自动选择",17,bold=true,lines=2)
            Spacer(Modifier.height(3.dp))
            if (active) Row(verticalAlignment=Alignment.CenterVertically) {
                Label(profile.current.label,14,palette.muted,modifier=Modifier.weight(1f,fill=false))
                Label(" · ",14,palette.muted)
                if (testing) Label("测速中",14,palette.muted) else Latency(ms,14)
            } else Label("每 5 分钟择优，手选可固定",13,palette.muted,lines=2)
        }
        Toggle(active)
    }
}

/** 独立点击区，不触发外层展开或选路。已有任务只能从页头明确停止。 */
@Composable private fun ProbeButton(label: String,enabled: Boolean,active: Boolean,click: () -> Unit) {
    Box(Modifier.size(44.dp).semantics {
        contentDescription=label
        if (active) stateDescription="测速中"
    }.tap(label,enabled,scale=.82f,action=click),contentAlignment=Alignment.Center) {
        if (active) CircularProgressIndicator(Modifier.size(18.dp),color=palette.blue,strokeWidth=2.dp)
        else Glyph(Mark.Speed,if (enabled) palette.blue else palette.faint,21)
    }
}

/** 测速、收藏与选路各自独立，只有当前检测范围内的节点显示等待标记。 */
@Composable private fun NodeItem(node: Node, active: Boolean, favorite: Boolean, ms: Int?, progress: ProbeProgress?,
    measure: () -> Unit, select: () -> Unit, star: () -> Unit) {
    val scale = animateFloatAsState(if (favorite) 1.12f else 1f,if (reduced) snap() else spring(.39f,390f),label="收藏")
    val alpha by animateFloatAsState(if (active) 1f else 0f,tween(motion(180)),label="选择")
    Row(Modifier.fillMaxWidth().heightIn(min=51.dp).padding(start=8.dp,end=6.dp),verticalAlignment=Alignment.CenterVertically) {
        Row(Modifier.weight(1f).heightIn(min=51.dp).semantics { selected=active }
            .tap(node.label,scale=.982f,action=select),verticalAlignment=Alignment.CenterVertically) {
            Box(Modifier.width(25.dp).alpha(alpha),contentAlignment=Alignment.Center) { Glyph(Mark.Check,palette.blue,21,2.9f) }
            Flag(node.country,31)
            Spacer(Modifier.width(9.dp))
            Label(node.label,16,bold=true,lines=2,modifier=Modifier.weight(1f).padding(end=5.dp,top=5.dp,bottom=5.dp))
            Latency(ms,14,progress?.includes(node.name)==true)
        }
        ProbeButton("测速节点 ${node.label}",progress==null,progress?.target==ProbeTarget.Single(node.name),measure)
        Box(Modifier.size(42.dp).semantics { contentDescription=if (favorite) "取消收藏${node.label}" else "收藏${node.label}" }
            .tap("切换收藏",scale=.79f,action=star).graphicsLayer { scaleX=scale.value; scaleY=scale.value },contentAlignment=Alignment.Center) {
            Glyph(Mark.Star,if (favorite) palette.blue else palette.faint,21,2f,favorite)
        }
    }
}

/** 无内容时只给出与当前任务相关的下一步操作。 */
@Composable fun Empty(message: String, action: String? = null, click: () -> Unit = {}) {
    Sheet {
        Column(Modifier.fillMaxWidth().padding(24.dp),horizontalAlignment=Alignment.CenterHorizontally) {
            Label(message,15,palette.muted,lines=3,align=TextAlign.Center)
            if (action!=null) Box(Modifier.height(45.dp).tap(action,action=click),contentAlignment=Alignment.Center) {
                Label(action,16,palette.blue,true)
            }
        }
    }
}
