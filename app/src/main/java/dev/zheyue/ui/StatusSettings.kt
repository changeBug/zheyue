package dev.zheyue.ui

import android.Manifest
import android.app.StatusBarManager
import android.content.ComponentName
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import androidx.lifecycle.compose.LifecycleResumeEffect
import dev.zheyue.*
import dev.zheyue.data.Prefs
import dev.zheyue.data.Phase
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged

/** 兼容没有添加磁贴请求窗口的系统。只有用户明确点按才打开权限页或请求添加。 */
@Composable internal fun StatusSettings(store: Store, prefs: Prefs, dismiss: () -> Unit) {
    val activity=LocalActivity.current ?: return
    val status=(activity.application as Zheyue).status
    var allowed by remember { mutableStateOf(status.enabled()) }
    val hidden by status.dismissedState.collectAsState()
    val active by remember(store) { store.session.map { it.phase!=Phase.Idle }.distinctUntilChanged() }
        .collectAsState(initial=false)
    var low by remember { mutableStateOf(status.lowImportance()) }
    var feedback by remember { mutableStateOf("") }
    val guide="从屏幕右上角下拉控制中心，点「编辑」，找到「折跃 VPN」并添加。"
    LifecycleResumeEffect(Unit) {
        allowed=status.enabled()
        low=status.lowImportance()
        status.invalidate()
        onPauseOrDispose { }
    }
    val permission=rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        allowed=status.enabled()
        status.invalidate()
        if (!allowed) feedback="请在系统通知设置中允许折跃发送通知并开启代理控制通道。"
    }
    Panel("通知与快捷开关",Mark.Power,dismiss,cancel="完成") {
        SwitchRow("显示代理通知卡片",prefs.showControls) { value ->
            store.preference { it.copy(showControls=value) }
            if (value) status.dismiss(false)
        }
        if (prefs.showControls) {
            Note("已连接时电源键为蓝色，一键清理会保留卡片。单独划掉不会断开 VPN。")
            if (hidden && (active || prefs.showIdle)) MenuLine(Mark.Refresh,"恢复通知卡片") {
                status.dismiss(false)
            }
            Line()
            SwitchRow("断开后保留通知",prefs.showIdle) { value ->
                store.preference { it.copy(showIdle=value) }
                if (value && !active) status.dismiss(false)
            }
            SwitchRow("使用系统通知样式",prefs.plainNotification) { value -> store.preference { it.copy(plainNotification=value) } }
            Note("卡片被裁剪时可切换系统样式。锁屏时隐藏内容。")
        } else {
            Note("连接时仅保留 VPN 运行提示。如需完全隐藏，请在下方「代理控制通知」中关闭该类别。")
        }
        Line()
        if (!allowed && Build.VERSION.SDK_INT>=33 && activity.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)!=android.content.pm.PackageManager.PERMISSION_GRANTED) {
            MenuLine(Mark.Shield,"允许通知","显示节点、余量与连接开关") {
                permission.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
        MenuLine(Mark.Gear,"系统通知设置",if (allowed) "已允许通知" else "请开启折跃和代理控制通知") {
            val intent=Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE,activity.packageName)
            runCatching { activity.startActivity(intent) }.onFailure { feedback="请长按折跃图标，进入应用信息 → 通知管理。" }
        }
        Line()
        MenuLine(Mark.Layers,"代理控制通知",when {
            !allowed -> "请先允许通知"
            low -> "重要性较低，可能被系统收起"
            else -> "查看系统的通知类别设置"
        }) {
            val intent=Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE,activity.packageName)
                .putExtra(Settings.EXTRA_CHANNEL_ID,status.channelId)
            runCatching { activity.startActivity(intent) }.onFailure { feedback="请在系统通知设置中查看折跃的通知类别。" }
        }
        if (prefs.showControls) Note("澎湃 OS 如将卡片放入「更多通知」，长按折跃卡片，选择「不收纳」。")
        Line()
        MenuLine(Mark.Power,"添加快捷开关","在控制中心直接连接或断开") {
            feedback=guide
            if (Build.VERSION.SDK_INT>=33) runCatching {
                activity.getSystemService(StatusBarManager::class.java).requestAddTileService(
                    ComponentName(activity,VpnTile::class.java),"折跃 VPN",
                    Icon.createWithResource(activity,dev.zheyue.R.drawable.ic_vpn_key),activity.mainExecutor
                ) { result ->
                    feedback=when(result) {
                        StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ADDED -> "快捷开关已添加到控制中心。"
                        StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED -> "控制中心已添加折跃 VPN。"
                        else -> guide
                    }
                }
            } else Toast.makeText(activity,guide,Toast.LENGTH_LONG).show()
        }
        Note(feedback.ifEmpty { guide })
    }
}
