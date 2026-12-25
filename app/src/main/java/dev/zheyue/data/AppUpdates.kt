package dev.zheyue.data

import android.content.Context
import dev.zheyue.BuildConfig
import dev.zheyue.UpdateInstaller
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.io.File

/** 下载和校验分离，只有 Ready 状态允许调起系统安装。 */
internal enum class UpdateStage { Offer, Downloading, Verifying, Ready, Failed }

internal data class UpdatePrompt(val release:AppRelease, val manual:Boolean,
    val stage:UpdateStage=UpdateStage.Offer, val bytes:Long=0, val file:File?=null)

/** 进程内只有一个下载任务，页面重建和系统授权往返不重复下载。 */
internal class AppUpdates(private val context:Context, private val scope:CoroutineScope,
    private val installedCode:Int=BuildConfig.VERSION_CODE,
    private val installedName:String=BuildConfig.VERSION_NAME,
    private val route:()->okhttp3.OkHttpClient?={ null },
    private val latest:suspend ()->AppRelease={ GitHubUpdates.latest(route()) }) {
    private val directory=File(context.cacheDir,"apk-updates")
    private val current=MutableStateFlow<UpdatePrompt?>(null)
    val prompt=current.asStateFlow()
    private val checking=MutableStateFlow(false)
    val opening=checking.asStateFlow()
    private var request:Deferred<AppRelease?>?=null
    private var automatic:Job?=null
    private var transfer:Job?=null
    // 重新启动后清理上一轮安装或意外退出留下的文件。首个下载等待清理完成。
    private val cleanup=scope.launch(Dispatchers.IO) { directory.listFiles()?.forEach { it.delete() } }

    /** 自动检查和手动检查复用同一个请求，网络异常不会干扰代理。 */
    @Synchronized private fun query():Deferred<AppRelease?> {
        request?.takeIf { it.isActive }?.let { return it }
        return scope.async(Dispatchers.IO) {
            try { latest() }
            catch (e:CancellationException) { throw e }
            catch (_:Exception) { null }
        }.also { request=it }
    }

    /** 只在前台打开时查询。返回系统设置或安装界面时保留已有进度。 */
    fun opened(remind:Boolean,connectedNow:Boolean=false) {
        // 直连请求可能尚在等待超时。已连接后立即走当前节点，避免继续复用直连请求。
        if (connectedNow && current.value==null) {
            automatic?.cancel()
            request=null
        }
        if (current.value!=null || automatic?.isActive==true) return
        checking.value=true
        automatic=scope.launch(Dispatchers.Main.immediate) {
            try {
                val release=query().await()
                if (remind && release!=null && release.newerThan(installedCode,installedName))
                    current.compareAndSet(null,UpdatePrompt(release,false))
            } finally { checking.value=false }
        }
    }

    /** 关闭自动提醒后仍可以主动检查、下载。null 表示已转入更新弹窗。 */
    suspend fun manual():String? {
        val release=query().await() ?: return "暂时无法读取 GitHub 版本信息，请稍后重试"
        if (!release.newerThan(installedCode,installedName))
            return "当前已是最新版本 v${BuildConfig.VERSION_NAME}"
        current.update { it?.copy(manual=true) ?: UpdatePrompt(release,true) }
        return null
    }

    /** 只接受当前弹窗的操作。取消后晚到的回调不能重新打开旧弹窗。 */
    fun download(requireVpn:Boolean=false) {
        val offer=current.value ?: return
        if (offer.stage !in listOf(UpdateStage.Offer,UpdateStage.Failed)) return
        val active=offer.copy(stage=UpdateStage.Downloading,bytes=0)
        if (!current.compareAndSet(offer,active)) return
        transfer=scope.launch(Dispatchers.IO) {
            var temp:File?=null
            var retained=false
            try {
                cleanup.join()
                check(directory.isDirectory || directory.mkdirs())
                val file=File.createTempFile("zheyue-", ".apk",directory)
                temp=file
                val job=coroutineContext.job
                val client=route()
                if (requireVpn) checkNotNull(client)
                GitHubUpdates.download(active.release,file,client) { bytes ->
                    current.update { state ->
                        if (job.isActive && state?.stage==UpdateStage.Downloading) state.copy(bytes=bytes) else state
                    }
                }
                ensureActive()
                current.update { state -> if (job.isActive) state?.copy(stage=UpdateStage.Verifying) else state }
                UpdateInstaller.verify(context,file,active.release)
                ensureActive()
                val verifying=current.value
                if (job.isActive && verifying?.stage==UpdateStage.Verifying)
                    retained=current.compareAndSet(verifying,verifying.copy(stage=UpdateStage.Ready,file=file))
            } catch (e:CancellationException) { throw e }
            catch (_:Exception) {
                current.update { state -> if (isActive) state?.copy(stage=UpdateStage.Failed) else state }
            } finally { if (!retained) temp?.delete() }
        }
    }

    /** 主动关闭或取消时回收临时文件，已安装版本下次启动也会清扫缓存。 */
    fun dismiss() {
        transfer?.cancel()
        val file=current.value?.file
        current.value=null
        if (file!=null) scope.launch(Dispatchers.IO) { file.delete() }
    }
}
