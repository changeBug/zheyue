package dev.zheyue.ui

import android.content.Context
import android.content.Intent
import dev.zheyue.engine.independentService
import android.content.pm.PackageManager
import android.os.Process
import android.printservice.PrintService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.text.Collator

private val printerCategory=DeviceApp("局域网打印","打印机 无线打印 Print")

/** 对厂商拒绝查询、刚刚卸载及无法独立分流的服务单独跳过，不影响其他应用。 */
private fun PackageManager.serviceEntry(pkg: String, ownUid: Int, printer: Boolean): LocalApp? {
    return try {
        val info=independentService(pkg,ownUid) ?: return null
        val title=runCatching { info.loadLabel(this).toString() }.getOrNull().orEmpty().ifBlank { pkg }
        if (printer) LocalApp(pkg,title,device=printerCategory)
        else LocalApp(pkg,title,extra=pkg !in interconnectServices)
    } catch (_: PackageManager.NameNotFoundException) {
        null
    } catch (_: SecurityException) {
        null
    }
}

/** 只识别要求系统绑定权限的标准打印服务，避免把普通同名 Intent 当作打印机。 */
private fun PackageManager.printPackages(): Set<String> = try {
    queryIntentServices(Intent(PrintService.SERVICE_INTERFACE),0)
        .mapNotNull { it.serviceInfo }
        .filter { it.exported && it.permission=="android.permission.BIND_PRINT_SERVICE" }
        .mapTo(mutableSetOf()) { it.packageName }
} catch (_: SecurityException) {
    emptySet()
}

/** 仅在编辑名单时本地查询。按包名去重，桌面应用保留启动器显示名。 */
internal suspend fun routingApps(context: Context, saved: Set<String>, more: Boolean): List<LocalApp> = withContext(Dispatchers.IO) {
    val pm=context.packageManager
    val query=Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
    val printers=pm.printPackages()
    val result=linkedMapOf<String,LocalApp>()
    for (item in pm.queryIntentActivities(query,0)) {
        val pkg=item.activityInfo.packageName
        if (pkg==context.packageName || pkg in result) continue
        val title=runCatching { item.loadLabel(pm).toString() }.getOrDefault(pkg)
        result[pkg]=if (pkg in printers) LocalApp(pkg,title,device=printerCategory)
            else LocalApp(pkg,title)
    }
    val candidates=linkedSetOf<String>()
    candidates.addAll(interconnectServices.keys)
    candidates.addAll(printers)
    candidates.addAll(saved)
    // 扩展查询只在用户主动展开后执行。Android 11 起只返回调用者可见的包。
    if (more) {
        val extra=try { pm.getInstalledApplications(0) } catch (_: SecurityException) { emptyList() }
        extra.filter { it.enabled && Process.isApplicationUid(it.uid) }.mapTo(candidates) { it.packageName }
    }
    for (pkg in candidates) {
        ensureActive()
        if (pkg==context.packageName || pkg in result) continue
        pm.serviceEntry(pkg,context.applicationInfo.uid,pkg in printers)?.let { result[pkg]=it }
    }
    result.values.sortedWith(compareBy(Collator.getInstance()) { it.title })
}
