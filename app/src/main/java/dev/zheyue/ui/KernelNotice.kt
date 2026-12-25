package dev.zheyue.ui

import android.content.Intent
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.*
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import dev.zheyue.BuildConfig
import dev.zheyue.Store
import dev.zheyue.data.KernelRelease

/** 每次打开只显示一次。勾选后关闭弹窗会持久保存，不影响后续检查。 */
@Composable internal fun KernelNotice(store: Store, release: KernelRelease, dismiss: () -> Unit) {
    var mute by rememberSaveable(release.version) { mutableStateOf(false) }
    Panel("发现新版内核",Mark.Layers,{
        if (mute) store.preference { it.copy(kernelReminder=false) }
        dismiss()
    },cancel="知道了") {
        ReleaseSummary(release)
        Note("请联系开发者适配并重新打包折跃，当前版本可继续使用。")
        Row(Modifier.fillMaxWidth().heightIn(min=48.dp).semantics { toggleableState=ToggleableState(mute) }
            .tap("不再弹出",role=Role.Checkbox) { mute=!mute },verticalAlignment=Alignment.CenterVertically) {
            AppCheck(mute)
            Label("不再弹出",15,modifier=Modifier.padding(start=10.dp))
        }
        if (mute) Note("可在「设置 → 内核与版本」中恢复提醒。")
    }
}

/** 首页和手动检查共用相同摘要，原文仅允许打开 Mihomo 官方指定版本页面。 */
@Composable internal fun ReleaseSummary(release: KernelRelease) {
    val context=LocalContext.current
    Row(verticalAlignment=Alignment.CenterVertically) {
        Label("Mihomo  v${BuildConfig.MIHOMO}",15,palette.muted,modifier=Modifier.weight(1f,fill=false),lines=2)
        Glyph(Mark.Chevron,palette.faint,19)
        Label("v${release.version}",16,palette.blue,true,lines=2)
    }
    Spacer(Modifier.height(12.dp))
    Line()
    Spacer(Modifier.height(12.dp))
    Label("本次更新",16,bold=true)
    if (release.notes.isEmpty()) Note("暂无可提取的摘要，请查看官方发布说明。")
    for (line in release.notes) {
        Row(Modifier.padding(top=8.dp)) {
            Label("•",15,palette.blue,true)
            Label(line,14,modifier=Modifier.padding(start=9.dp),lines=5)
        }
    }
    Row(Modifier.fillMaxWidth().heightIn(min=46.dp).tap("官方发布说明") {
        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW,release.url.toUri())) }
            .onFailure { android.widget.Toast.makeText(context,"没有可用的浏览器",android.widget.Toast.LENGTH_SHORT).show() }
    },verticalAlignment=Alignment.CenterVertically) {
        Label("官方发布说明",14,palette.blue,true)
        Glyph(Mark.Chevron,palette.blue,16)
    }
}
