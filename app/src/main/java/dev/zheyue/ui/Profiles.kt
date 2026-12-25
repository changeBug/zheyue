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

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import java.text.SimpleDateFormat
import java.util.*

/** 订阅卡保持常用动作直接可见，编辑、删除和本地导入放在次级菜单。 */
@Composable fun Profiles(store: Store, vault: Vault, scheduleId: String?, openSchedule: (String?) -> Unit) {
    var menu by remember { mutableStateOf(false) }
    var target by remember { mutableStateOf<Profile?>(null) }
    var editing by remember { mutableStateOf<Profile?>(null) }
    var dialog by remember { mutableStateOf(ProfileDialog.Manage) }
    val changing by store.switching.collectAsStateWithLifecycle()
    val updating by store.updating.collectAsStateWithLifecycle()
    val session by store.session.collectAsStateWithLifecycle()
    val choose: (Profile,ProfileDialog) -> Unit = { profile,state -> target=profile; dialog=state }
    var title by remember { mutableStateOf("") }
    var url by remember { mutableStateOf("") }
    var schedule by remember { mutableStateOf(UpdateSchedule()) }
    var saving by remember { mutableStateOf(false) }
    val busy by store.busy.collectAsStateWithLifecycle()
    val scroll = rememberScrollState()
    val scope = rememberCoroutineScope()
    val keyboard = LocalSoftwareKeyboardController.current
    val file = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) store.action {
            val stream = store.app.contentResolver.openInputStream(uri) ?: throw InputError("无法读取文件")
            val raw = stream.bufferedReader().use { input ->
                val output = StringBuilder()
                val buffer = CharArray(8192)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    if (output.length + count > Subscription.LIMIT) throw InputError("文件超过 4 MB")
                    output.append(buffer,0,count)
                }
                output.toString()
            }
            store.import(title.ifBlank { "本地配置" },"",false,raw)
        }
    }
    val clear: () -> Unit = { title=""; url=""; editing=null; schedule=UpdateSchedule() }
    val edit: (Profile?) -> Unit = { item ->
        editing=item; title=item?.title.orEmpty(); url=item?.url.orEmpty(); schedule=item?.schedule ?: UpdateSchedule()
        scope.launch { scroll.animateScrollTo(scroll.maxValue) }
    }
    // 空 ID 表示尚未提交的表单。地址与名称始终留在内存中，不写入系统状态。
    if (scheduleId!=null) {
        val profile=vault.profiles.find { it.id==scheduleId }
        if (scheduleId.isNotEmpty() && profile==null) {
            val loaded by store.loaded.collectAsStateWithLifecycle()
            if (loaded) LaunchedEffect(scheduleId) { openSchedule(null) }
            return
        }
        SchedulePage(store,profile?.title ?: title.ifBlank { "新订阅" },profile?.schedule ?: schedule,
            back={ openSchedule(null) }) { draft ->
            if (profile!=null) {
                store.saveSchedule(profile.id,draft)
                if (editing?.id==profile.id) {
                    editing=store.vault.value.profiles.find { it.id==profile.id }
                    schedule=editing?.schedule ?: draft
                }
            } else schedule=draft
            openSchedule(null)
        }
        return
    }
    Column(Modifier.fillMaxWidth().verticalScroll(scroll)) {
        Header("订阅") {
            Box {
                IconAction(Mark.Plus,"添加配置",circle=true) { menu=true }
                if (menu) Panel("添加配置",Mark.Plus,{ menu=false }) {
                    MenuLine(Mark.Globe,"订阅链接","使用 HTTPS 链接导入和更新") { menu=false; edit(null) }
                    Line()
                    MenuLine(Mark.File,"导入本地文件","Clash YAML、JSON 或节点链接列表") { menu=false; file.launch(arrayOf("*/*")) }
                }
            }
        }
        vault.profiles.sortedByDescending { it.id == vault.current?.id }.forEach { p ->
            key(p.id) {
                ProfileCard(p,p.id==vault.current?.id,updating==p.id,busy || changing,
                    schedule={ openSchedule(p.id) },more={ choose(p,ProfileDialog.Manage) },use={ choose(p,ProfileDialog.Use) }) {
                    store.action { store.import(p.title,p.url,p.auto,old=p) }
                }
                Spacer(Modifier.height(18.dp))
            }
        }
        if (vault.profiles.any { it.url.isNotBlank() }) {
            Box(Modifier.fillMaxWidth().padding(bottom=17.dp),contentAlignment=Alignment.Center) {
                Label("每个订阅可单独设置更新周期",13,palette.muted)
            }
        }
        Sheet {
            Column(Modifier.padding(horizontal=19.dp,vertical=17.dp)) {
                Row(verticalAlignment=Alignment.CenterVertically) {
                    Label(if (editing==null) "添加订阅" else "编辑订阅",23,bold=true,modifier=Modifier.weight(1f))
                    if (editing!=null) Label("取消",16,palette.blue,modifier=Modifier.tap("取消编辑",action=clear).padding(5.dp))
                }
                Spacer(Modifier.height(16.dp))
                Label("订阅名称",16,bold=true)
                Spacer(Modifier.height(8.dp))
                Field(title,"个人线路") { title=it.take(48) }
                Spacer(Modifier.height(14.dp))
                Label("订阅链接",16,bold=true)
                Spacer(Modifier.height(8.dp))
                Field(url,"粘贴 HTTPS 订阅链接",secure=true,url=true) { url=it.trim().take(8192) }
                val valid = remember(url) { Subscription.valid(url) }
                Row(Modifier.height(36.dp),verticalAlignment=Alignment.CenterVertically) {
                    if (url.isEmpty()) {
                        Row(Modifier.tap("导入本地文件") { file.launch(arrayOf("*/*")) },verticalAlignment=Alignment.CenterVertically) {
                            Glyph(Mark.File,palette.blue,16)
                            Label("  或从本地文件导入",14,palette.blue)
                        }
                    } else {
                        Box(Modifier.size(17.dp).background(if (valid) Color(0xFF21A968) else palette.red,CircleShape),contentAlignment=Alignment.Center) {
                            Glyph(if (valid) Mark.Check else Mark.Close,Color.White,13,2.6f)
                        }
                        Spacer(Modifier.width(7.dp))
                        Label(if (valid) "链接格式正确" else "请输入 HTTPS 链接",14,palette.muted)
                    }
                }
                Spacer(Modifier.height(7.dp))
                Line()
                ScheduleRow(schedule) { keyboard?.hide(); openSchedule("") }
                Line()
                Spacer(Modifier.height(17.dp))
                Primary(if (editing==null) "导入订阅" else "保存并更新",saving) {
                    keyboard?.hide()
                    if (!valid) store.message("请输入有效的 HTTPS 订阅链接")
                    else if (!busy) {
                        val name = title
                        val link = url
                        val refresh = schedule
                        val old = editing
                        saving=true
                        store.action {
                            try {
                                store.import(name,link,refresh.enabled,old=old,plan=refresh)
                                withContext(Dispatchers.Main) {
                                    if (url == link && title == name) clear()
                                    scope.launch { scroll.animateScrollTo(0) }
                                }
                            } finally { withContext(Dispatchers.Main) { saving=false } }
                        }
                    }
                }
                Spacer(Modifier.height(15.dp))
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.Center,verticalAlignment=Alignment.CenterVertically) {
                    Glyph(Mark.Lock,palette.muted,15)
                    Label("  配置仅保存在本机",14,palette.muted)
                }
            }
        }
        Spacer(Modifier.height(16.dp))
    }
    target?.let { item ->
        val close: () -> Unit = { target=null }
        val active = item.id==vault.current?.id
        val running = session.phase==Phase.Running
        when (dialog) {
            ProfileDialog.Manage -> Panel(item.title,Mark.Layers,close,cancel="完成") {
                if (!active) {
                    MenuLine(Mark.Play,"使用此订阅") { dialog=ProfileDialog.Use }
                    Line()
                }
                if (item.url.isNotBlank()) {
                    MenuLine(Mark.Pen,"编辑订阅") { edit(item); close() }
                    Line()
                }
                MenuLine(Mark.Filter,"订阅策略","${item.policy.groups.size} 个策略组 · ${if (item.policy.enabled) "已启用" else "跟随首页"}") {
                    dialog=ProfileDialog.Policy
                }
                Line()
                MenuLine(Mark.File,"配置详情",if (item.needsRefresh) "请刷新以补齐节点 DNS 和套餐信息"
                    else if (item.warnings.isEmpty()) "节点、规则与 DNS" else "${item.warnings.size} 项兼容说明") {
                    dialog=ProfileDialog.Details
                }
                Line()
                MenuLine(Mark.Trash,"删除订阅",danger=true) { dialog=ProfileDialog.Delete }
            }
            ProfileDialog.Use -> Panel("切换订阅",Mark.Layers,close,"确认使用",{
                store.changeProfile(item.id,expectedUpdate=item.updated); close()
            },enabled=!changing && !busy && !active) {
                Label("确认使用「${item.title}」？",17,lines=4)
                Spacer(Modifier.height(5.dp))
                Note(if (running) "当前连接将切换至新节点，已有连接会重新建立。" else "切换后使用此订阅的节点和规则，VPN 保持断开。")
                if (item.needsRefresh) Note("该订阅来自旧版本，建议先刷新以获取节点专用 DNS。",dangerText())
            }
            ProfileDialog.Delete -> Panel("删除订阅",Mark.Trash,close,"删除",{
                store.changeProfile(item.id,true,item.updated); close()
            },destructive=true,enabled=!changing && !(active && running)) {
                Label("从本机移除「${item.title}」？",17,lines=4)
                Note(if (active && running) "请先断开 VPN 或切换订阅。" else "该订阅的节点、收藏和测速记录会一起删除。",dangerText())
            }
            ProfileDialog.Details -> ProfileDetails(item,close)
            ProfileDialog.Policy -> PolicyDialog(store,item,close)
        }
    }
}

private enum class ProfileDialog { Manage, Use, Delete, Details, Policy }

/** 只有存在的数据才展示。超额时条形封顶、数值保留实际用量。 */
@Composable private fun Quota(usage: SubscriptionUsage) {
    val text = usage.summary()
    val date = usage.expiryDate()
    if (text.isBlank() && date==null) return
    val tint = when {
        usage.exhausted -> dangerText()
        (usage.fraction ?: 0f)>=.9f -> if (palette.dark) Color(0xFFFFB650) else Color(0xFF995000)
        else -> palette.blue
    }
    Column(Modifier.fillMaxWidth().padding(start=18.dp,end=18.dp,bottom=17.dp)) {
        @OptIn(ExperimentalLayoutApi::class)
        FlowRow(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween,verticalArrangement=Arrangement.spacedBy(4.dp)) {
            if (text.isNotBlank()) Label(text,13,if (usage.exhausted) tint else palette.muted,true,Modifier.padding(end=6.dp),2)
            if (date!=null) Label("$date 到期",13,palette.muted,lines=2)
        }
        usage.fraction?.let { fraction ->
            Spacer(Modifier.height(9.dp))
            val value by animateFloatAsState(fraction,tween(motion(320)),label="已用流量")
            Box(Modifier.fillMaxWidth().height(5.dp).clip(CircleShape).background(tint.copy(.13f)).progressSemantics(fraction)) {
                Box(Modifier.fillMaxHeight().fillMaxWidth(value.coerceIn(0f,1f)).background(tint,CircleShape))
            }
            if (usage.exhausted) Note("套餐流量已用完",tint)
        }
    }
}

/** 直接使用和刷新各自拥有独立按钮，管理入口不会与二者争抢触控区域。 */
@Composable private fun ProfileCard(profile: Profile,active: Boolean,updating: Boolean,disabled: Boolean,
    schedule: () -> Unit,more: () -> Unit,use: () -> Unit,refresh: () -> Unit) {
    val green = Color(0xFF0D844D)
    val time = if (System.currentTimeMillis()-profile.updated < 60000) "刚刚更新"
        else SimpleDateFormat("MM/dd HH:mm",Locale.CHINA).format(Date(profile.updated))
    Sheet {
        Row(Modifier.fillMaxWidth().heightIn(min=if (profile.usage==null) 100.dp else 87.dp)
            .padding(start=16.dp,end=8.dp),verticalAlignment=Alignment.CenterVertically) {
            Row(Modifier.weight(1f).heightIn(min=82.dp).semantics { contentDescription="管理订阅 ${profile.title}" }
                .tap("管理订阅",scale=.985f,action=more).padding(vertical=11.dp),verticalAlignment=Alignment.CenterVertically) {
                Box(Modifier.size(48.dp).background(palette.blue.copy(.11f),RoundedCornerShape(14.dp)),contentAlignment=Alignment.Center) {
                    Glyph(Mark.Layers,palette.blue,29,1.95f)
                }
                Spacer(Modifier.width(11.dp))
                Column {
                    Row(verticalAlignment=Alignment.CenterVertically) {
                        if (active) { Box(Modifier.size(8.dp).background(Color(0xFF20B76E),CircleShape)); Spacer(Modifier.width(6.dp)) }
                        Label(profile.title,18,bold=true,modifier=Modifier.weight(1f,fill=false),lines=2)
                        if (active) Label("使用中",12,Color.White,true,Modifier.padding(start=7.dp).background(green,CircleShape).padding(horizontal=7.dp,vertical=3.dp))
                    }
                    Spacer(Modifier.height(6.dp))
                    Label("${profile.nodes.size} 个节点  │  $time",13,palette.muted,lines=2)
                }
            }
            if (!active) {
                val name = "使用订阅 ${profile.title}"
                Box(Modifier.size(48.dp).semantics { contentDescription=name }
                    .tap(name,!disabled,.86f,action=use),contentAlignment=Alignment.Center) {
                    Box(Modifier.size(33.dp).background(if (disabled) palette.faint else Color(0xFF0066F5),CircleShape),contentAlignment=Alignment.Center) {
                        Glyph(Mark.Play,Color.White,17,1.3f,true)
                    }
                }
            }
            if (profile.url.isNotBlank()) RefreshAction("刷新订阅 ${profile.title}",updating,!disabled,refresh=refresh)
            else if (active) IconAction(Mark.Chevron,"管理本地配置",palette.muted,onClick=more)
        }
        profile.usage?.let { Quota(it) }
        if (profile.url.isNotBlank()) {
            Line(17)
            Box(Modifier.padding(horizontal=17.dp)) { ScheduleRow(profile.schedule,schedule) }
        }
        if (profile.needsRefresh) {
            Line(16)
            Row(Modifier.fillMaxWidth().heightIn(min=48.dp).tap("更新旧版配置",!disabled,action=refresh)
                .padding(horizontal=17.dp,vertical=6.dp),verticalAlignment=Alignment.CenterVertically) {
                Label("刷新以获取节点 DNS 和套餐信息",14,palette.blue,modifier=Modifier.weight(1f),lines=3)
                Glyph(Mark.Chevron,palette.blue,17)
            }
        }
    }
}

/** 显示支持范围和结构统计，永远不显示节点账号、完整 URL 或 DNS 私有路径。 */
@Composable private fun ProfileDetails(item: Profile,dismiss: () -> Unit) {
    Panel("配置详情",Mark.File,dismiss,cancel="完成") {
        val protocols = remember(item.nodes) { item.nodes.groupingBy { org.json.JSONObject(it.config).optString("type") }.eachCount() }
        Label("${item.nodes.size} 个节点",17,bold=true)
        Note(protocols.entries.joinToString("  ·  ") { "${it.key} × ${it.value}" })
        Line()
        Note("内核规则 ${item.rules.size} 条（含本机规则） · 策略组 ${item.policy.groups.size} 个")
        Note("节点 DNS · ${item.nodeDns.size} 个专用域名，${item.nodeServers.size} 个订阅上游")
        Note("未匹配的代理请求使用首页节点。套餐信息以最近一次成功刷新为准。")
        if (item.warnings.isNotEmpty()) {
            Spacer(Modifier.height(10.dp))
            Label("兼容说明",16,bold=true)
            item.warnings.forEach { Note(it) }
        }
    }
}

/** 编辑策略时保留本地草稿，取消操作不改动活动配置。 */
@Composable internal fun PolicyDialog(store: Store,item: Profile,close: () -> Unit) {
    var enabled by remember(item.id) { mutableStateOf(item.policy.enabled) }
    var choices by remember(item.id) { mutableStateOf(item.policy.choices) }
    var picking by remember { mutableStateOf<PolicyGroup?>(null) }
    val prefs by store.prefs.collectAsStateWithLifecycle()
    val current = picking
    if (current!=null) {
        var query by remember { mutableStateOf("") }
        val selected = current.selection(choices[current.name])
        Panel(current.name,Mark.Nodes,{ picking=null },cancel="返回") {
            Field(query,"搜索成员",search=true) { query=it }
            LazyColumn(Modifier.heightIn(max=340.dp)) {
                items(current.members.filter { it.contains(query,true) },key={ it }) { member ->
                    MenuLine(Mark.Nodes,member,selectedItem=selected==member) {
                        choices=choices+(current.name to member); picking=null
                    }
                }
            }
        }
        return
    }
    if (item.policy.targets.isEmpty()) {
        Panel("订阅策略",Mark.Filter,close,cancel="完成") {
            Note("这份配置没有可用的分组路由，代理流量使用首页节点。可在节点页开启自动选择。")
        }
        return
    }
    Panel("订阅策略",Mark.Filter,close,"保存",{
        store.policy(item,enabled,choices); close()
    },enabled=!(prefs.protectIp && enabled)) {
        SwitchRow("使用订阅策略",enabled) { enabled=it }
        Note(if (prefs.protectIp) "IP 防泄漏开启时暂停订阅策略，所有代理请求使用首页节点。"
            else "开启后，规则可按目标切换组或直连。自动组会定时测速，已有连接会重新建立。全局模式使用首页节点。")
        item.policy.displayGroups.forEach { group ->
            Line()
            if (group.type=="select") MenuLine(Mark.Nodes,group.name,group.selection(choices[group.name])) { picking=group }
            else Column(Modifier.padding(vertical=8.dp)) {
                Label(group.name,16,bold=true,lines=2)
                Note("${group.label} · ${group.members.size} 个成员 · ${group.interval} 秒")
            }
        }
    }
}
