package dev.zheyue.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.*
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.*
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged
import dev.zheyue.Store
import dev.zheyue.data.*
import java.util.UUID

private const val SINGLE="single"
private const val NEW="new"
private val draftSaver=Saver<AppRouting,String>(save={ it.encode() },restore={ AppRouting.decode(it,emptySet()) })

/** 整页使用独立草稿。子页完成只合并到草稿，主页面保存才一次性写入本机偏好。 */
@Composable internal fun AppRoutingPage(store: Store, prefs: Prefs, close: () -> Unit) {
    var draft by rememberSaveable(stateSaver=draftSaver) { mutableStateOf(prefs.appRouting) }
    var editor by rememberSaveable { mutableStateOf("") }
    var discard by remember { mutableStateOf(false) }
    var generation by remember { mutableIntStateOf(0) }
    val keyboard=LocalSoftwareKeyboardController.current
    val lockdown by remember(store) { store.session.map { it.lockdown==true }.distinctUntilChanged() }.collectAsState(false)
    LifecycleResumeEffect(Unit) {
        generation++
        onPauseOrDispose { }
    }
    // 开关只控制列表展示，不写进代理配置。已选后台包在下次进入时按包名单独读取。
    var more by rememberSaveable { mutableStateOf(false) }
    // 收起后仅补查当前草稿中的包，无需在每次回到前台时继续读取扩展列表。
    var retained by rememberSaveable { mutableStateOf(emptyArray<String>()) }
    val saved=remember(draft,retained) { draft.savedPackages()+retained }
    val apps by produceState<List<LocalApp>?>(null,generation,more,saved) {
        value=try { routingApps(store.app,saved,more) } catch (_: SecurityException) { emptyList() }
    }
    val installed=remember(apps) { apps.orEmpty().mapTo(hashSetOf()) { it.pkg } }
    val selected=remember(draft) { draft.selectedPackages() }
    val canSave=draft.mode!=AppMode.Only || selected.any { it in installed }
    val back: () -> Unit = {
        keyboard?.hide()
        if (editor.isNotEmpty()) editor=""
        else if (draft!=prefs.appRouting) discard=true
        else close()
    }
    BackHandler(onBack=back)
    val duration=motion(210)
    AnimatedContent(editor,transitionSpec={
        val direction=if (targetState.isEmpty()) -1 else 1
        (slideInHorizontally(tween(duration)) { direction*it/8 }+fadeIn(tween(duration)))
            .togetherWith(fadeOut(tween(duration/2))).using(null)
    },label="分组编辑") { target ->
        Column(Modifier.fillMaxSize().padding(horizontal=15.dp)) {
            if (target.isEmpty()) {
                RoutingHeader("分应用代理","保存",back,canSave) {
                    keyboard?.hide()
                    val active=store.session.value
                    val reconnect=active.phase==Phase.Running && active.appliedApps?.matches(draft)==false
                    store.preference { it.copy(appRouting=draft) }
                    close()
                    store.message(if (reconnect) "名单已保存，正在重连 VPN" else "分应用设置已保存")
                }
                RoutingOptions(draft,selected.size,canSave,apps!=null,lockdown,
                    change={ draft=it },edit={ editor=it })
            } else {
                val original=draft.groups.find { it.id==target }
                val single=target==SINGLE
                val chosen=if (single) draft.selection.packages else original?.packages.orEmpty()
                ApplicationEditor(single,original,chosen,apps,draft.groups,more,{ value,current ->
                    more=value
                    if (!value) retained=current.toTypedArray()
                },back,
                    done={ name,packages ->
                        draft=if (single) draft.select(draft.selection.copy(packages=packages))
                        else draft.saveGroup(AppGroup(original?.id ?: UUID.randomUUID().toString(),name,packages))
                        back()
                    },remove={ draft=draft.removeGroup(target); back() })
            }
        }
    }
    if (discard) Panel("放弃本次更改？",Mark.Undo,{ discard=false },"放弃更改",close,
        destructive=true,cancel="继续编辑") { Note("分组和名单尚未保存，退出后会恢复之前的设置。") }
}

/** 顶栏保持返回和完成按钮可见，内容滚动时仍可提交。 */
@Composable internal fun RoutingHeader(title: String, action: String, back: () -> Unit, enabled: Boolean, save: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min=70.dp),verticalAlignment=Alignment.CenterVertically) {
        Box(Modifier.size(48.dp).tap("返回",action=back).semantics { contentDescription="返回" },
            contentAlignment=Alignment.CenterStart) {
            Box(Modifier.rotate(180f)) { Glyph(Mark.Chevron,side=24,weight=2.3f) }
        }
        Label(title,23,bold=true,modifier=Modifier.weight(1f),lines=2)
        Box(Modifier.heightIn(min=48.dp).tap(action,enabled,action=save).padding(horizontal=7.dp),contentAlignment=Alignment.Center) {
            Label(action,17,if (enabled) palette.blue else palette.faint,true)
        }
    }
}

/** 复用原型中的蓝色勾选圆点，关闭状态可使用空心圆或留白。 */
@Composable internal fun AppCheck(checked: Boolean, outline: Boolean=true) {
    val fill by animateColorAsState(if (checked) palette.blue else Color.Transparent,tween(motion(150)),label="应用勾选")
    Box(Modifier.size(21.dp).background(fill,CircleShape)
        .border(1.45.dp,if (!checked && outline) palette.faint else Color.Transparent,CircleShape),
        contentAlignment=Alignment.Center) {
        if (checked) Glyph(Mark.Check,Color.White,15,2.6f)
    }
}

/** 三种范围互斥，已保存的组和手工选择在切换时保留。 */
@Composable private fun RoutingOptions(draft: AppRouting, count: Int, canSave: Boolean, loaded: Boolean,
    lockdown: Boolean, change: (AppRouting) -> Unit, edit: (String) -> Unit) {
    val selection=draft.selection
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom=24.dp)) {
        GroupTitle("代理模式")
        Sheet {
            for (mode in AppMode.entries) {
                val picked=mode==draft.mode
                if (mode!=AppMode.All) {
                    Line(18)
                }
                Row(Modifier.fillMaxWidth().heightIn(min=56.dp).semantics { selected=picked }
                    .tap(mode.title,role=Role.RadioButton) { change(draft.copy(mode=mode)) }
                    .padding(horizontal=18.dp,vertical=8.dp),verticalAlignment=Alignment.CenterVertically) {
                    val icon=when (mode) { AppMode.All -> Mark.Globe; AppMode.Only -> Mark.Apps; AppMode.Bypass -> Mark.Hidden }
                    Glyph(icon,if (picked) palette.blue else palette.muted)
                    Label(mode.title,16,if (picked) palette.blue else palette.ink,picked,
                        Modifier.weight(1f).padding(start=13.dp),lines=2)
                    AppCheck(picked,false)
                }
            }
        }
        Spacer(Modifier.height(5.dp))
        Note(when (draft.mode) {
            AppMode.All -> "所有应用都接入 VPN，流量按首页模式处理。"
            AppMode.Only -> "只有选中的应用使用 VPN。"
            AppMode.Bypass -> "选中的应用直连，其余应用使用 VPN。"
        })
        if (draft.mode!=AppMode.All) {
            if (lockdown) Note("系统已阻止非 VPN 连接，未接入 VPN 的应用可能无法联网。",dangerText())
            Spacer(Modifier.height(12.dp))
            Row(Modifier.fillMaxWidth().padding(horizontal=6.dp),verticalAlignment=Alignment.CenterVertically) {
                Label("应用分组",17,bold=true,modifier=Modifier.weight(1f))
                Row(Modifier.heightIn(min=48.dp).tap("新建分组") { edit(NEW) },verticalAlignment=Alignment.CenterVertically) {
                    Glyph(Mark.Plus,palette.blue,19)
                    Label("新建",15,palette.blue,true,Modifier.padding(start=4.dp))
                }
            }
            Sheet {
                if (draft.groups.isEmpty()) MenuLineWithInset("新建分组","例如 GPT、游戏，一起勾选组内应用") { edit(NEW) }
                draft.groups.forEachIndexed { i,group ->
                    if (i>0) Line(18)
                    val checked=group.id in selection.groupIds
                    Row(Modifier.fillMaxWidth().padding(end=5.dp),verticalAlignment=Alignment.CenterVertically) {
                        Row(Modifier.weight(1f).heightIn(min=60.dp).semantics { toggleableState=ToggleableState(checked) }
                            .tap(group.name,role=Role.Checkbox) { change(draft.select(selection.toggle(group.id))) }
                            .padding(start=18.dp,top=8.dp,bottom=8.dp),verticalAlignment=Alignment.CenterVertically) {
                            AppCheck(checked)
                            Label(group.name,16,bold=true,modifier=Modifier.weight(1f).padding(horizontal=12.dp),lines=2)
                            IconStrip(group.packages,2,29)
                        }
                        IconAction(Mark.Pen,"编辑${group.name}",palette.ink) { edit(group.id) }
                    }
                }
            }
            if (count==0 && draft.mode==AppMode.Only) Note("请至少选择一个应用或分组。")
            else if (!canSave && loaded) Note("所选应用均不可用，请重新选择。",dangerText())
            else Note("已选 ${selection.groupIds.size} 个分组，共 $count 个应用。")
            Spacer(Modifier.height(15.dp))
            Sheet {
                MenuLineWithInset("单独选择应用",if (selection.packages.isEmpty()) "" else "已单独勾选 ${selection.packages.size} 个应用") { edit(SINGLE) }
            }
        }
        Spacer(Modifier.height(5.dp))
        Note("保存后，已连接的 VPN 会在代理范围变化时自动重连。")
    }
}

/** 为独立的添加入口保留与列表相同的左右边距。 */
@Composable private fun MenuLineWithInset(title: String, caption: String, click: () -> Unit) {
    Box(Modifier.padding(horizontal=18.dp,vertical=3.dp)) { MenuLine(Mark.Plus,title,caption,click=click) }
}
