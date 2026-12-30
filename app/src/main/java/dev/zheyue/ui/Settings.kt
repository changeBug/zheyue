package dev.zheyue.ui

import android.content.Intent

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


/** 视觉、网络与交互分组按已确认的原型排列。 */
@Composable fun Settings(store: Store, prefs: Prefs, openRouting: () -> Unit) {
    var dialog by rememberSaveable { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    val activity = androidx.activity.compose.LocalActivity.current
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        Header("设置")
        GroupTitle("外观")
        Sheet {
            Row(Modifier.fillMaxWidth().padding(horizontal=7.dp,vertical=15.dp)) {
                Appearance.entries.forEach { choice ->
                    val active = prefs.theme == choice
                    Column(Modifier.weight(1f).semantics { selected=active }.tap(choice.label,role=Role.RadioButton) {
                        store.preference { it.copy(theme=choice) }
                    },horizontalAlignment=Alignment.CenterHorizontally) {
                        Preview(choice)
                        Spacer(Modifier.height(10.dp))
                        Row(verticalAlignment=Alignment.CenterVertically) {
                            Box(Modifier.size(18.dp).background(if (active) palette.blue else Color.Transparent,CircleShape)
                                .border(1.3.dp,if (active) palette.blue else palette.faint,CircleShape),contentAlignment=Alignment.Center) {
                                if (active) Glyph(Mark.Check,Color.White,14,2.5f)
                            }
                            Label(" ${choice.label}",14,bold=active)
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(14.dp))
        GroupTitle("网络")
        Sheet {
            Column(Modifier.padding(horizontal=18.dp)) {
                Option(Mark.Shield,"IP 防泄漏",if (prefs.protectIp) "已开启" else "关闭") { dialog="privacy" }
                Line()
                Option(Mark.Apps,"分应用代理",if (prefs.protectIp) "保护中" else prefs.appRouting.mode.title) {
                    if (prefs.protectIp) dialog="privacy" else openRouting()
                }
                Line()
                Option(Mark.Globe,"DNS 设置") { dialog="dns" }
                Line()
                SwitchRow("网络切换时重连",prefs.reconnect,Mark.Refresh) { value -> store.preference { it.copy(reconnect=value) } }
            }
        }
        Spacer(Modifier.height(14.dp))
        ProbeSettings(store,prefs)
        Spacer(Modifier.height(14.dp))
        GroupTitle("交互")
        Sheet {
            Column(Modifier.padding(horizontal=18.dp)) {
                SwitchRow("触感反馈",prefs.haptic,Mark.Phone) { value -> store.preference { it.copy(haptic=value) } }
                Line()
                SwitchRow("减少动态效果",prefs.reduced,Mark.Spark) { value -> store.preference { it.copy(reduced=value) } }
                Line()
                SwitchRow("切换节点后可撤销",prefs.undo,Mark.Undo) { value -> store.preference { it.copy(undo=value) } }
            }
        }
        Spacer(Modifier.height(24.dp))
        Sheet {
            Column(Modifier.padding(horizontal=18.dp)) {
                Option(Mark.Power,"通知与快捷开关") { dialog="status" }
                Line()
                Option(Mark.Home,"添加桌面小组件") { dialog="widget" }
                Line()
                Option(Mark.File,"诊断日志",if (prefs.recordDiagnostics) "已开启" else "关闭") { dialog="logs" }
            }
        }
        Spacer(Modifier.height(18.dp))
        GroupTitle("版本与更新")
        Sheet {
            Column(Modifier.padding(horizontal=18.dp)) {
                SwitchRow("首页应用更新提醒",prefs.appReminder,Mark.Spark) { enabled ->
                    if (!enabled) store.appUpdates.dismiss()
                    store.preference { it.copy(appReminder=enabled) }
                }
                Line()
                var checking by remember { mutableStateOf(false) }
                Option(Mark.Refresh,"检查更新",if (checking) "检查中…" else "v${BuildConfig.VERSION_NAME}") {
                    if (!checking) {
                        checking=true
                        scope.launch {
                            try { store.appUpdates.manual()?.let { store.message(it) } }
                            finally { checking=false }
                        }
                    }
                }
            }
        }
        Box(Modifier.fillMaxWidth().padding(vertical=14.dp),contentAlignment=Alignment.Center) {
            Label("Mihomo v${BuildConfig.MIHOMO}  ·  IP 地区库 ${BuildConfig.GEO_DATE}",13,palette.muted,lines=2)
        }
    }
    val context = LocalContext.current
    when (dialog) {
        "logs" -> DiagnosticPanel(store,prefs) { dialog="" }
        "status" -> StatusSettings(store,prefs) { dialog="" }
        "privacy" -> PrivacyPanel(store,prefs) { dialog="" }
        "widget" -> Panel("桌面小组件",Mark.Home,{ dialog="" },"添加到桌面",{
                dialog=""
                val before = PowerWidget.installedIds(context)
                val pending = PowerWidget.pin(context)
                scope.launch {
                    if (pending) delay(2400)
                    if ((PowerWidget.installedIds(context) - before).isNotEmpty()) store.message("已添加桌面开关")
                    else if (!pending || activity?.hasWindowFocus() == true) store.message("长按桌面空白处 → 添加小部件 → 折跃 · VPN 开关")
                }
            }) {
                Label("点按圆形开关即可连接或断开。首次使用需确认系统的 VPN 请求。点按节点名打开折跃。",15,lines=6)
                Spacer(Modifier.height(10.dp))
                Label("卡片显示当前节点和延迟。连接、切换节点或网络时自动测一次，断开时显示上次结果。",14,palette.muted,lines=6)
                Spacer(Modifier.height(12.dp))
                Label("如果桌面没有弹出添加窗口，请长按桌面空白处，进入小组件或安卓小部件，选择「折跃 · VPN 开关」。",14,palette.muted,lines=6)
                if (android.os.Build.MANUFACTURER.equals("Xiaomi",true)) {
                    Spacer(Modifier.height(12.dp))
                    Label("澎湃 OS / MIUI",14,bold=true)
                    Label("如果锁屏后经常断开，可在应用信息里检查省电策略。",14,palette.muted,lines=5)
                    TextButton(onClick={
                        val details = Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            android.net.Uri.fromParts("package",context.packageName,null))
                        runCatching { context.startActivity(details) }.onFailure { store.message("请长按折跃图标进入应用信息") }
                    }) { Label("查看应用信息",14,palette.blue) }
                }
        }
        "dns" -> DnsDialog(prefs,{ dialog="" }) { server,fake,compatibility ->
            store.preference { it.copy(dns=server,fakeIp=fake,ipv4Compatibility=compatibility) }
            store.message("DNS 设置将在下次连接时生效")
            dialog=""
        }
    }
}

/** 使用同一套结构分别绘制亮色、暗色及系统二分预览。 */
@Composable private fun Preview(theme: Appearance) {
    Canvas(Modifier.size(80.dp,98.dp).clip(RoundedCornerShape(13.dp)).border(.6.dp,palette.line,RoundedCornerShape(13.dp))) {
        val w = size.width
        val h = size.height
        for (darkMode in listOf(false,true)) {
            if (darkMode && theme==Appearance.Light || !darkMode && theme==Appearance.Dark) continue
            val path = Path().apply {
                moveTo(0f,0f); lineTo(w,0f); lineTo(w,h); lineTo(0f,h); close()
                if (darkMode && theme==Appearance.System) {
                    reset(); moveTo(w,0f); lineTo(w,h); lineTo(0f,h); close()
                }
            }
            clipPath(path) {
                drawRect(if (darkMode) Color(0xFF22252D) else Color(0xFFF1F4FA))
                val dim = if (darkMode) Color(0xFF474C58) else Color(0xFFD5DEED)
                val shine = if (darkMode) Color(0xFF707681) else Color(0xFFC3D4EF)
                drawRoundRect(shine,Offset(.12f*w,.1f*h),Size(.25f*w,.06f*h),CornerRadius(10f))
                drawRoundRect(dim,Offset(.12f*w,.21f*h),Size(.75f*w,.08f*h),CornerRadius(10f))
                drawRoundRect(Color(0xFF087CFF),Offset(.12f*w,.36f*h),Size(.46f*w,.08f*h),CornerRadius(12f))
                repeat(3) {
                    val y = (.58f+it*.15f)*h
                    drawCircle(shine,.052f*w,Offset(.17f*w,y))
                    drawRoundRect(dim,Offset(.29f*w,y-.033f*h),Size(.57f*w,.066f*h),CornerRadius(10f))
                }
            }
        }
    }
}

/** 分组标题保持与卡片内边距一致。 */
@Composable internal fun GroupTitle(label: String) {
    Label(label,17,palette.muted,true,Modifier.padding(start=7.dp,bottom=9.dp))
}

/** 网络设置二级入口。 */
@Composable private fun Option(icon: Mark,title: String, value: String = "", click: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min=54.dp).tap(title,action=click),verticalAlignment=Alignment.CenterVertically) {
        if (icon == Mark.Globe) Label("DNS",10,palette.muted,true,Modifier.border(1.4.dp,palette.muted,RoundedCornerShape(4.dp)).padding(1.dp))
        else Glyph(icon,palette.muted,21)
        Label(title,16,modifier=Modifier.weight(1f).padding(start=10.dp))
        if (value.isNotBlank()) Label(value,14,if (value=="已开启") palette.blue else palette.muted,modifier=Modifier.padding(end=4.dp))
        Glyph(Mark.Chevron,palette.faint,19)
    }
}

/** 在用户主动进入后才打开系统 VPN 设置，保留此前的规则和应用选择。 */
@Composable private fun PrivacyPanel(store: Store,prefs: Prefs,dismiss: () -> Unit) {
    val session by store.session.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val on = prefs.protectIp
    val blocked = session.phase!=Phase.Idle
    Panel("IP 防泄漏",Mark.Shield,dismiss,if (on) "关闭保护" else "开启保护",{
        store.protect(!on); dismiss()
    },enabled=!blocked) {
        Label("连接期间",16,bold=true)
        Note("保护开启后，所有应用接入 VPN，暂停分应用名单和订阅策略组。关闭保护后恢复原有选择。规则和全局仍可用，直连规则改走所选节点，拒绝规则保留。局域网设备可能无法访问。")
        Note("保护适用于接入 VPN 的应用。订阅更新、节点和 DNS 上游仍可能看到来源 IP，登录账号也可能识别你。")
        if (blocked) Note("请先断开 VPN 再更改本项。",dangerText())
        Spacer(Modifier.height(10.dp))
        Line()
        Spacer(Modifier.height(12.dp))
        Label("断线时",16,bold=true)
        Note("要在断线时阻止联网，请在系统中同时开启「始终开启 VPN」和「阻止未使用 VPN 的连接」。")
        val state = when (session.lockdown) {
            true -> "系统已启用断线阻断"
            false -> if (session.alwaysOn==true) "已常开，未开启断线阻断" else "系统未开启断线阻断"
            null -> "请在系统设置中确认状态"
        }
        MenuLine(Mark.Lock,"系统 VPN 设置",state) {
            val intent = Intent(android.provider.Settings.ACTION_VPN_SETTINGS)
            runCatching { context.startActivity(intent) }.onFailure {
                dismiss()
                store.message("请在系统设置中搜索 VPN，打开折跃的连接设置")
            }
        }
    }
}

/** 自定义输入支持多个地址，证书检查与内核上游的协议保持一致。 */
@Composable private fun DnsDialog(prefs: Prefs, dismiss: () -> Unit, save: (String,Boolean,Boolean) -> Unit) {
    var input by remember { mutableStateOf(prefs.dns) }
    var compatibility by remember { mutableStateOf(prefs.ipv4Compatibility) }
    var fake by remember { mutableStateOf(prefs.fakeIp) }
    val valid = remember(input) { validDns(input) }
    Panel("DNS 设置",Mark.Globe,dismiss,"保存",{ save(input,fake,compatibility) },enabled=valid) {
        Label("自定义上游",16,bold=true)
        Spacer(Modifier.height(9.dp))
        Field(input,"留空使用默认 DNS",url=true) { input=it.trimStart().take(2048) }
        Spacer(Modifier.height(6.dp))
        if (!valid) Note("地址无效。请填写 IP 或有效的 DNS 地址，多个地址用逗号分隔。",dangerText())
        Note("支持 IPv4、IPv6、UDP、TCP、DoH、DoT 和 DoQ，最多 4 个地址。留空默认使用阿里和腾讯的加密 DNS。")
        Note("节点专用解析只对代理服务器生效。修改将在下次连接时生效。")
        Spacer(Modifier.height(10.dp))
        Line()
        if (prefs.protectIp) Note("IP 防泄漏开启期间使用 Fake-IP。")
        else SwitchRow("Fake-IP",fake) { fake=it }
        Note("Fake-IP 用于域名分流，无法单独隐藏公网 IP。")
        SwitchRow("IPv4 兼容模式",compatibility) { compatibility=it }
        Note("默认开启。仅在纯 IPv4 网络下让应用使用 IPv4，减少图片加载失败。如需通过代理访问纯 IPv6 地址，可关闭后重连。")
    }
}
