package dev.zheyue.data

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/** 仅比较正式三段版本号，避免把 1.19.9 误认为比 1.19.35 新。 */
internal fun newerKernel(remote: String, installed: String): Boolean {
    val stable=Regex("""[0-9]{1,9}\.[0-9]{1,9}\.[0-9]{1,9}""")
    if (!stable.matches(remote) || !stable.matches(installed)) return false
    val a=remote.split('.').map(String::toInt)
    val b=installed.split('.').map(String::toInt)
    for (i in a.indices) if (a[i]!=b[i]) return a[i]>b[i]
    return false
}

/** 仅接受官方正式版标签，摘要只使用同一响应的变更记录。 */
internal fun parseRelease(body: String): KernelRelease {
    val release=JSONObject(body)
    require(!release.getBoolean("draft") && !release.getBoolean("prerelease"))
    val version=release.getString("tag_name").removePrefix("v")
    require(version.matches(Regex("""[0-9]{1,9}\.[0-9]{1,9}\.[0-9]{1,9}""")))
    return KernelRelease(version,releaseHighlights(release.optString("body")))
}

/** 独立请求不携带本地配置，使用条件请求，每次打开都向官方确认版本。 */
internal object KernelReleases {
    private val client by lazy { OkHttpClient.Builder().callTimeout(10,TimeUnit.SECONDS).followRedirects(false).build() }
    private var cached: Pair<String,KernelRelease>?=null

    /** 仅在 IO 线程执行，服务端确认未变才复用已验证的版本号。 */
    @Synchronized fun latest(): KernelRelease {
        val prior=cached
        val request=Request.Builder().url("https://api.github.com/repos/MetaCubeX/mihomo/releases/latest")
            .header("Accept","application/vnd.github+json").header("User-Agent","Zheyue-Android")
        if (prior!=null) request.header("If-None-Match",prior.first)
        return client.newCall(request.build()).execute().use { response ->
            if (response.code==304 && prior!=null) return@use prior.second
            check(response.isSuccessful)
            val body=response.body ?: error("没有版本信息")
            require(body.source().request(2L*1024*1024).not())
            val version=parseRelease(body.string())
            cached=response.header("ETag")?.let { it to version }
            version
        }
    }
}

/** 自动与手动检查共享正在进行的网络请求，弹窗只属于最近一次前台会话。 */
internal class KernelUpdates(private val scope: CoroutineScope, private val installed: String,
    private val fetch: () -> KernelRelease = KernelReleases::latest) {
    private var pending: Deferred<KernelRelease?>?=null
    private var opening: Job?=null
    private val reminder=MutableStateFlow<KernelRelease?>(null)
    val available=reminder.asStateFlow()

    /** 限流、超时和异常响应只影响本次检查，不影响 VPN。 */
    @Synchronized private fun request(): Deferred<KernelRelease?> {
        pending?.takeIf { it.isActive }?.let { return it }
        return scope.async(Dispatchers.IO) {
            try { fetch() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { null }
        }.also { pending=it }
    }

    /** 首页打开时异步查询，切标签和计时刷新均不重新请求。 */
    fun opened() {
        opening?.cancel()
        reminder.value=null
        opening=scope.launch(Dispatchers.Main.immediate) {
            val version=request().await()
            if (version!=null && newerKernel(version.version,installed)) reminder.value=version
        }
    }

    /** 关闭提醒只对本次打开有效。 */
    fun dismiss() { reminder.value=null }

    /** 设置页手动查询始终给出反馈，不再次弹出对话框。 */
    suspend fun manual(): KernelRelease? = request().await()
}
