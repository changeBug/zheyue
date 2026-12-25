package dev.zheyue.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.*
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.dp
import dev.zheyue.BuildConfig
import dev.zheyue.Store
import dev.zheyue.UpdateInstaller
import dev.zheyue.data.Phase
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import dev.zheyue.data.AppUpdates
import dev.zheyue.data.UpdatePrompt
import dev.zheyue.data.UpdateStage
import java.util.Locale

/** 按十进制 MB 显示大小和下载进度。 */
private fun updateSize(bytes:Long)=String.format(Locale.ROOT,"%.1f MB",bytes/1_000_000.0)

/** 手动检查与首页提醒共用面板，但不继承上一次弹窗的勾选状态。 */
@Composable internal fun AppUpdateNotice(store:Store,prompt:UpdatePrompt,updates:AppUpdates=store.appUpdates,connect:(()->Unit)?=null) {
    val context=LocalContext.current
    val release=prompt.release
    val stage=prompt.stage
    var mute by rememberSaveable(release.code,prompt.manual) { mutableStateOf(false) }
    var warning by rememberSaveable(release.code) { mutableStateOf("") }
    val session by store.session.collectAsState()
    val vault by store.vault.collectAsState()
    val connected=session.phase==Phase.Running
    val useVpn=connect!=null && (connected || vault.current!=null)
    var waiting by rememberSaveable(release.code) { mutableStateOf(false) }
    // 只有用户点「连接并下载」才发起连接。失败、拒绝授权或超时时不直连下载。
    LaunchedEffect(waiting) {
        if (!waiting) return@LaunchedEffect
        val active=withTimeoutOrNull(30000) {
            store.session.first { it.phase==Phase.Running }
        }
        waiting=false
        if (active!=null) updates.download(requireVpn=true)
        else warning="VPN 未连接，请检查授权或切换节点后重试。"
    }
    val running=stage==UpdateStage.Downloading || stage==UpdateStage.Verifying
    val ready=stage==UpdateStage.Ready

    /** 用户在系统页授权后返回，继续提交同一个已校验的包。 */
    fun install() {
        warning=""
        runCatching {
            val file=checkNotNull(updates.prompt.value?.file)
            context.startActivity(UpdateInstaller.install(context,file))
        }.onFailure { warning="安装包不可用或系统安装器未响应，请关闭后重新检查。" }
    }
    val permission=rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (context.packageManager.canRequestPackageInstalls()) install()
        else warning="仍未获得安装权限。可再次点击「安装更新」前往系统设置。"
    }

    /** 首页选择不再提醒后，关闭与下载都会持久保存这项偏好。 */
    fun saveMute() {
        if (!prompt.manual && mute) store.preference { it.copy(appReminder=false) }
    }
    val action=if (waiting) null else if (useVpn && !connected && !running && !ready) "连接并下载" else when(stage) {
        UpdateStage.Offer -> "立即下载"
        UpdateStage.Failed -> "重新下载"
        UpdateStage.Ready -> "安装更新"
        else -> null
    }
    Panel("发现新版折跃",Mark.Spark,{
        saveMute()
        updates.dismiss()
    },action,{
        saveMute()
        warning=""
        if (!ready && useVpn && !connected) {
            waiting=true
            if (session.phase==Phase.Idle) connect?.invoke()
        } else if (!ready) updates.download(requireVpn=useVpn)
        else if (context.packageManager.canRequestPackageInstalls()) install()
        else runCatching { permission.launch(UpdateInstaller.permission(context)) }
            .onFailure { warning="请在系统设置中允许折跃安装应用，然后重试。" }
    },cancel=when {
        waiting -> "取消等待"
        running -> "取消下载"
        ready -> "关闭"
        mute -> "关闭"
        else -> "稍后提醒"
    }) {
        Row(verticalAlignment=Alignment.CenterVertically) {
            Label("v${BuildConfig.VERSION_NAME}",15,palette.muted)
            Glyph(Mark.Chevron,palette.faint,19)
            Label("v${release.version}",16,palette.blue,true)
            Spacer(Modifier.weight(1f))
            Label(updateSize(release.size),13,palette.muted)
        }
        Spacer(Modifier.height(12.dp))
        Line()
        Spacer(Modifier.height(12.dp))
        if (running || ready) {
            val fraction=(prompt.bytes.toFloat()/release.size).coerceIn(0f,1f)
            Row(verticalAlignment=Alignment.CenterVertically) {
                Label(when(stage) {
                    UpdateStage.Ready -> "安装包校验通过"
                    UpdateStage.Verifying -> "正在校验安装包"
                    else -> "正在下载"
                },16,bold=true,modifier=Modifier.weight(1f))
                Label("${prompt.bytes*100/release.size}%",16,palette.blue,true)
            }
            LinearProgressIndicator(progress={ fraction },modifier=Modifier.fillMaxWidth().padding(vertical=12.dp).height(7.dp),
                color=palette.blue,trackColor=palette.field)
            Label("${updateSize(prompt.bytes)} / ${updateSize(release.size)}",13,palette.muted)
            if (ready) Note("由系统确认覆盖安装，保留订阅和设置。正在使用的 VPN 会暂时断开。")
            if (warning.isNotBlank()) Note(warning)
            Spacer(Modifier.height(12.dp))
        }
        if (!ready && useVpn) Note(when {
            waiting -> "正在连接 VPN，连接成功后自动下载…"
            connected -> "更新文件通过当前 VPN 节点下载。"
            else -> "将先开启 VPN，再通过所选节点下载。取消下载不会断开 VPN。"
        })
        if (!ready && warning.isNotBlank()) Note(warning)
        if (stage==UpdateStage.Failed) Note("下载或校验失败，未安装任何文件。请检查网络和剩余空间后重试。")
        Label("本次更新",16,bold=true)
        for (line in release.notes) {
            Row(Modifier.padding(top=8.dp)) {
                Label("•",15,palette.blue,true)
                Label(line,14,modifier=Modifier.padding(start=9.dp),lines=8)
            }
        }
        if (stage==UpdateStage.Offer && !prompt.manual) {
            Row(Modifier.fillMaxWidth().heightIn(min=48.dp).semantics { toggleableState=ToggleableState(mute) }
                .tap("不再提醒",role=Role.Checkbox) { mute=!mute },verticalAlignment=Alignment.CenterVertically) {
                AppCheck(mute)
                Label("不再提醒",15,modifier=Modifier.padding(start=10.dp))
            }
            if (mute) Note("在「设置 → 首页应用更新提醒」中可恢复提醒。")
        }
    }
}
