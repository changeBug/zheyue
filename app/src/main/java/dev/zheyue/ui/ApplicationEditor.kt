package dev.zheyue.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.*
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.dp
import dev.zheyue.data.AppGroup

/** 新建、编辑和单独勾选共用一个应用列表，退出子页后只提交明确点过完成的内容。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable internal fun ColumnScope.ApplicationEditor(
    single: Boolean, original: AppGroup?, initial: Set<String>, apps: List<LocalApp>?, groups: List<AppGroup>,
    more: Boolean, changeMore: (Boolean,Set<String>) -> Unit, back: () -> Unit, done: (String,Set<String>) -> Unit, remove: () -> Unit
) {
    var name by rememberSaveable { mutableStateOf(original?.name.orEmpty()) }
    var query by rememberSaveable { mutableStateOf("") }
    var members by rememberSaveable { mutableStateOf(initial.toTypedArray()) }
    val chosen=remember(members) { members.toSet() }
    var confirm by remember { mutableStateOf(false) }
    val duplicate=!single && groups.any { it.id!=original?.id && it.name.equals(name.trim(),true) }
    val valid=single || (name.isNotBlank() && chosen.isNotEmpty() && !duplicate)
    val title=when { single -> "单独选择应用"; original==null -> "新建分组"; else -> "编辑分组" }
    RoutingHeader(title,"完成",back,valid) { done(name.trim(),chosen) }

    // 只在进入页面时把已选项放到最前，正在勾选的行不随点击跳动。
    val choices=remember(apps,initial) {
        val available=apps.orEmpty()
        val missing=initial-available.map { it.pkg }.toSet()
        missing.map { LocalApp(it,it,false) } + available.sortedByDescending { it.pkg in initial }
    }
    val duplicates=remember(choices) { choices.groupingBy { it.title }.eachCount().filterValues { it>1 }.keys }
    val results=remember(choices,query,more,chosen) {
        choices.filteredApps(query.trim(),more,chosen)
    }
    val scroll=rememberLazyListState()
    LaunchedEffect(query) { scroll.scrollToItem(0) }
    LazyColumn(Modifier.fillMaxWidth().weight(1f,fill=false),state=scroll,contentPadding=PaddingValues(bottom=15.dp)) {
        if (!single) item("name") {
            GroupTitle("分组名称")
            Field(name,"输入分组名称") { if (it.length<=32) name=it }
            if (duplicate) Note("已有同名分组，请换一个名称。",dangerText())
            Spacer(Modifier.height(16.dp))
        }
        item("search") {
            Row(Modifier.fillMaxWidth().padding(horizontal=5.dp,vertical=10.dp),verticalAlignment=Alignment.CenterVertically) {
                Label(if (single) "应用列表" else "分组成员",17,bold=true,modifier=Modifier.weight(1f))
                Label("已选 ${chosen.size} 个",15,palette.blue)
            }
            Field(query,"搜索应用",search=true) { query=it }
            SwitchRow("显示更多应用和服务",more) { changeMore(it,chosen) }
            if (more) Note("仅列出系统允许查看的应用。可按包名搜索，勾选前请核对服务名称。")
            Spacer(Modifier.height(8.dp))
        }
        if (apps==null || results.isEmpty()) item("empty") {
            Note(when { apps==null -> "正在读取应用…"; query.isNotEmpty() -> "没有匹配的应用"; else -> "未找到可选应用，请检查系统应用列表权限。" })
        } else itemsIndexed(results,key={ _,app -> "pkg:"+app.pkg }) { index,app ->
            // 每行仅在所属边缘进行裁切，长列表保持惰性加载，避免一次读取全部图标。
            val top=if (index==0) 22.dp else 0.dp
            val bottom=if (index==results.lastIndex) 22.dp else 0.dp
            val shape=androidx.compose.foundation.shape.RoundedCornerShape(top,top,bottom,bottom)
            val checked=app.pkg in chosen
            Column(Modifier.fillMaxWidth().clip(shape).background(palette.card)) {
                if (index>0) Box(Modifier.padding(start=67.dp,end=17.dp)) { Line() }
                Row(Modifier.fillMaxWidth().heightIn(min=57.dp).semantics { toggleableState=ToggleableState(checked) }
                    .tap(app.title,role=Role.Checkbox,scale=.99f) {
                        members=(if (checked) chosen-app.pkg else chosen+app.pkg).toTypedArray()
                    }.padding(horizontal=16.dp,vertical=9.dp),verticalAlignment=Alignment.CenterVertically) {
                    AppIcon(app.pkg,37,false)
                    Column(Modifier.weight(1f).padding(horizontal=14.dp)) {
                        Label(app.title,16,lines=2)
                        if (!app.available) Label("当前不可用",12,dangerText())
                        else if (app.device!=null) Label("${app.device.category} · ${app.pkg}",12,palette.muted,lines=2)
                        else if (app.extra || app.title in duplicates) Label(app.pkg,12,palette.muted,lines=2)
                    }
                    AppCheck(checked)
                }
            }
        }
    }
    if (original!=null && !WindowInsets.isImeVisible) {
            Sheet {
                Box(Modifier.fillMaxWidth().heightIn(min=54.dp).tap("删除分组") { confirm=true },contentAlignment=Alignment.Center) {
                    Label("删除分组",16,dangerText(),true)
                }
            }
            Spacer(Modifier.height(16.dp))
    }
    if (confirm && original!=null) Panel("删除分组？",Mark.Trash,{ confirm=false },"删除",remove,destructive=true) {
        Note("将从两套名单中移除「${original.name}」，其他分组与单独选择的应用会保留。")
    }
}
