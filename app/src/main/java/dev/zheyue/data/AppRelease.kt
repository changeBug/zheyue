package dev.zheyue.data

import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.*
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resumeWithException

/** 仅比较正式三段版本号，避免把 1.19.9 误认为比 1.19.35 新。 */
internal fun newerAppVersion(remote: String, installed: String): Boolean {
    val stable=Regex("""[0-9]{1,9}\.[0-9]{1,9}\.[0-9]{1,9}""")
    if (!stable.matches(remote) || !stable.matches(installed)) return false
    val a=remote.split('.').map(String::toInt)
    val b=installed.split('.').map(String::toInt)
    for (i in a.indices) if (a[i]!=b[i]) return a[i]>b[i]
    return false
}

/** 发布清单只提供版本和摘要，下载地址始终从固定仓库及受限版本号构造。 */
internal data class AppRelease(val version:String, val code:Int, val size:Long, val sha256:String,
                               val notes:List<String>, val source:String) {
    val filename get()="Zheyue-$version-arm64.apk"
    val endpoint get()="$REPO/releases/download/v$version/$filename"
    /** 系统版本号和显示版本都必须向前，拒绝退回旧包或预览版。 */
    fun newerThan(localCode:Int,localVersion:String)=code>localCode && newerAppVersion(version,localVersion)
}

private const val REPO="https://github.com/changeBug/zheyue"
private const val MANIFEST="https://raw.githubusercontent.com/changeBug/zheyue/main/update.json"
private const val CONTENTS="https://api.github.com/repos/changeBug/zheyue/contents/update.json?ref=main"

/** 拒绝异常大小、错误包名、不支持的清单格式和任意下载链接。 */
internal fun parseAppRelease(text:String):AppRelease {
    val obj=JSONObject(text)
    require(obj.getInt("schema")==1 && obj.getString("packageName")=="dev.zheyue")
    val version=obj.getString("versionName")
    require(Regex("""[0-9]{1,9}\.[0-9]{1,9}\.[0-9]{1,9}""").matches(version))
    val code=obj.get("versionCode").toString().toInt()
    val size=obj.get("size").toString().toLong()
    val sha=obj.getString("sha256")
    val source=obj.getString("source")
    require(code>0 && size in 1..128L*1024*1024 && Regex("[0-9a-f]{64}").matches(sha))
    require(source=="release")
    val array=obj.getJSONArray("notes")
    require(array.length() in 1..8)
    val notes=List(array.length()) { i ->
        array.getString(i).trim().also { require(it.length in 1..120 && it.none(Char::isISOControl)) }
    }
    return AppRelease(version,code,size,sha,notes,source)
}

/** 流式读写并计算 SHA-256。即使响应未声明长度，也不能超过清单指定的上限。 */
internal fun writeApk(stream:InputStream, file:File, release:AppRelease, progress:(Long)->Unit) {
    val digest=MessageDigest.getInstance("SHA-256")
    var total=0L
    var percent=0L
    java.nio.file.Files.newOutputStream(file.toPath(),java.nio.file.StandardOpenOption.WRITE,java.nio.file.StandardOpenOption.TRUNCATE_EXISTING).buffered().use { output ->
        val block=ByteArray(64*1024)
        while (true) {
            val count=stream.read(block)
            if (count<0) break
            total+=count
            require(total<=release.size)
            digest.update(block,0,count)
            output.write(block,0,count)
            // 只在整数百分比变化时通知界面，避免每个网络包都触发重绘。
            if (total*100/release.size>percent) {
                percent=total*100/release.size
                progress(total)
            }
        }
    }
    require(total==release.size && digest.digest().joinToString("") { "%02x".format(it) }==release.sha256)
}

/** 不携带订阅或账号信息。允许 GitHub 重定向到 HTTPS 附件服务，禁止降级 HTTP。 */
internal object GitHubUpdates {
    private val client=OkHttpClient.Builder().followSslRedirects(false)
        .connectTimeout(8,TimeUnit.SECONDS).readTimeout(25,TimeUnit.SECONDS).build()

    /** 在 OkHttp 工作线程解析和写入，取消协程时立即关闭网络请求。 */
    private suspend fun <T> request(route:OkHttpClient?,url:String,seconds:Long,read:(ResponseBody)->T):T =
        suspendCancellableCoroutine { continuation ->
            val call=(route ?: client).newCall(Request.Builder().url(url).header("Cache-Control","no-cache").header("User-Agent","Zheyue-Android").build())
            call.timeout().timeout(seconds,TimeUnit.SECONDS)
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object:Callback {
                /** 把网络失败交给调用层决定重试或静默退出。 */
                override fun onFailure(call:Call,e:IOException) { continuation.resumeWithException(e) }

                /** 错误页、被拦截的重定向和部分响应均不可作为更新包使用。 */
                override fun onResponse(call:Call,response:Response) {
                    val result=runCatching {
                        response.use {
                            check(it.code==200 && it.request.url.isHttps)
                            check(continuation.isActive)
                            read(checkNotNull(it.body))
                        }
                    }
                    continuation.resumeWith(result)
                }
            })
        }

    /** 主入口只读取小型清单，原始文件不可用时再尝试仓库内容 API。 */
    suspend fun latest(route:OkHttpClient?=null):AppRelease {
        for (url in listOf(MANIFEST,CONTENTS)) {
            try {
                return request(route,url,if (route==null) 7 else 14) { body ->
                    require(!body.source().request(65537))
                    val text=body.string()
                    if (url==MANIFEST) parseAppRelease(text)
                    else {
                        val base64=JSONObject(text).getString("content").filterNot(Char::isWhitespace)
                        parseAppRelease(String(Base64.getDecoder().decode(base64),Charsets.UTF_8))
                    }
                }
            } catch (e:kotlinx.coroutines.CancellationException) { throw e }
            catch (_:Exception) { /* 仅使用同一个仓库的备用读取方式。 */ }
        }
        throw IOException("暂时无法读取 GitHub 版本信息")
    }

    /** 每次尝试单独使用临时文件，失败或取消后绝不把半包交给安装器。 */
    suspend fun download(release:AppRelease,temp:File,route:OkHttpClient?,progress:(Long)->Unit) {
        request(route,release.endpoint,600) { body ->
            require(body.contentLength()==-1L || body.contentLength()==release.size)
            // 取消回调可能与网络响应同时抵达，禁止重新创建已被清理的临时文件。
            check(temp.exists())
            writeApk(body.byteStream(),temp,release,progress)
        }
    }
}
