package dev.zheyue.engine

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.VpnService
import dev.zheyue.data.*
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

/** 只使用一类 Android 过滤器。仅选模式下折跃本身不在名单中，其余模式显式排除自身避免回环。 */
internal fun VpnService.Builder.applyAppRouting(routing: AppRouting, context: Context): AppliedApps {
    val own=context.packageName
    val pm=context.packageManager
    val only=routing.mode==AppMode.Only
    if (!only) addDisallowedApplication(own)
    val requested=routing.selectedPackages()
    val registered=mutableSetOf<String>()
    for (pkg in requested) {
        if (pkg.isBlank() || pkg==own) continue
        try {
            // 部分系统延迟到建立隧道才解析包名，不能把 Builder 接收字符串视为安装证明。
            val info=pm.getApplicationInfo(pkg,0)
            if (info.flags and ApplicationInfo.FLAG_INSTALLED==0 || info.uid==context.applicationInfo.uid) continue
            if (only) addAllowedApplication(pkg) else addDisallowedApplication(pkg)
            registered.add(pkg)
        } catch (_: PackageManager.NameNotFoundException) {
            // 应用可能在保存后被卸载。保留分组定义，重装后下次连接自动恢复。
        }
    }
    // Android 空白名单会接管所有应用，必须在 establish 之前终止，不能悄悄扩大范围。
    if (only && registered.isEmpty()) throw InputError("没有可代理的应用，请在分应用代理中重新选择")
    return AppliedApps(routing.mode,requested,registered)
}

/** 仅在服务持有网卡时监听已保存的范围。首个值也参与比较，覆盖建网过程中保存的变更。 */
internal suspend fun untilAppRoutingChanges(prefs: StateFlow<Prefs>, applied: AppliedApps?,
    reconnect: StateFlow<Boolean> = MutableStateFlow(false), collect: suspend () -> Unit) = coroutineScope {
    val statistics = launch { collect() }
    combine(prefs,reconnect) { current,requested ->
        requested || applied?.matches(current.effectiveApps)==false
    }.first { it }
    // 等待统计、节点探测等子任务退出。用户主动停止时取消信号会直接传到外层，禁止重启。
    statistics.cancelAndJoin()
}
