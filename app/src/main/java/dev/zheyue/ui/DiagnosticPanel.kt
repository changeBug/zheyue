package dev.zheyue.ui

import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.zheyue.BuildConfig
import dev.zheyue.Store
import dev.zheyue.data.Prefs
import kotlinx.coroutines.CancellationException
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/** 导出位置由用户通过系统文件选择器决定，应用不申请共享存储权限。 */
@Composable internal fun DiagnosticPanel(store: Store, prefs: Prefs, dismiss: () -> Unit) {
    val log=store.log
    val failed by log.writeFailed.collectAsStateWithLifecycle()
    var confirm by rememberSaveable { mutableStateOf(false) }
    var preview by rememberSaveable { mutableStateOf(false) }
    var revision by remember { mutableIntStateOf(0) }
    var recent by remember { mutableStateOf<String?>(null) }
    var feedback by remember { mutableStateOf("") }
    val export=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        if (uri!=null) {
            store.action {
                try {
                    val snapshot=log.snapshot()
                    val header="折跃 ${BuildConfig.VERSION_NAME} · Mihomo ${BuildConfig.MIHOMO} · Android API ${Build.VERSION.SDK_INT}\n"
                    val out=checkNotNull(store.app.contentResolver.openOutputStream(uri,"wt"))
                    out.bufferedWriter().use { writer ->
                        writer.write(header)
                        writer.write(snapshot.ifEmpty { "暂无诊断记录\n" })
                    }
                    store.message("诊断日志已导出")
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) { store.message("导出失败，请检查保存位置或剩余空间") }
            }
            dismiss()
        }
    }
    LaunchedEffect(revision) {
        try { recent=log.snapshot().lineSequence().filter { it.isNotBlank() }.toList().takeLast(30).reversed().joinToString("\n\n") }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { feedback="读取失败，请检查存储空间" }
    }
    if (confirm) {
        Panel("清空诊断日志？",Mark.Trash,{ confirm=false },"清空",{
            confirm=false
            store.action {
                log.clear()
                store.message("已清空本机诊断日志")
            }
            dismiss()
        },destructive=true) {
            Note("将删除折跃内的全部诊断记录，已导出的文件不受影响。")
        }
        return
    }
    if (preview) {
        Panel("最近记录",Mark.File,{ preview=false },"刷新",{ revision++ },cancel="返回") {
            Note(recent?.ifEmpty { "暂无诊断记录" } ?: feedback.ifEmpty { "读取中…" })
        }
        return
    }
    Panel("诊断日志",Mark.File,dismiss,"导出日志",{
        val time=LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss",Locale.ROOT))
        try { export.launch("Zheyue-$time.txt") }
        catch (_: Exception) { feedback="无法打开系统文件选择器" }
    },cancel="完成") {
        SwitchRow("记录诊断日志",prefs.recordDiagnostics,Mark.Pulse) { on ->
            store.preference { it.copy(recordDiagnostics=on) }
            feedback=if (on) "已开启本地记录" else "已停止记录，原日志仍可导出"
            revision++
        }
        Note("仅保存在本机，最多 256 KB。记录连接状态、应用数量、网络变化和错误类型，不记录网址、应用名称、节点地址或消息内容。")
        if (failed) Note("写入失败，部分记录可能缺失。",dangerText())
        if (feedback.isNotEmpty()) Note(feedback,palette.blue)
        if (prefs.recordDiagnostics) {
            Line()
            MenuLine(Mark.Time,"标记此刻","遇到转圈或断流时，先标记再重连") {
                val state=store.session.value
                if (state.appliedApps!=null) {
                    log.routing(prefs,state.appliedApps,store.vault.value.current?.usesPolicy(prefs)==true)
                }
                log.sample(state,mark=true)
                feedback="已标记当前连接状态"
                revision++
            }
        }
        Line()
        MenuLine(Mark.File,"查看最近记录","最新 30 条，按时间倒序") { revision++; preview=true }
        Line()
        MenuLine(Mark.Trash,"清空日志",danger=true) { confirm=true }
    }
}
