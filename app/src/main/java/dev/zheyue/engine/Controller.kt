package dev.zheyue.engine

import android.net.LocalSocket
import android.net.LocalSocketAddress
import dev.zheyue.data.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import okio.buffer
import okio.source
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.time.Instant
import kotlinx.coroutines.suspendCancellableCoroutine

data class Snapshot(val down: Long, val up: Long, val flows: List<FlowInfo>)

/** 只暴露内核返回码，响应正文有可能包含节点凭据。 */
internal class ControllerException(val status: Int) : IOException("本机内核返回 $status")

/** 只连接应用私有套接字，不开放 TCP 管理端口。 */
class Controller(private val socket: File, context: android.content.Context) {
    private val owners = Owners(context)
    /** 使用短连接，处理 Go HTTP 服务的定长与分块响应，限定最大读取量。 */
    fun call(path: String, method: String = "GET", body: JSONObject? = null, timeout: Int = 2500,
             channel: LocalSocket = LocalSocket()): JSONObject {
        channel.use { local ->
            local.connect(LocalSocketAddress(socket.path,LocalSocketAddress.Namespace.FILESYSTEM))
            local.soTimeout = timeout
            val bytes = body?.toString()?.toByteArray() ?: byteArrayOf()
            val headers = "$method $path HTTP/1.1\r\nHost: localhost\r\nConnection: close\r\n" +
                "Content-Type: application/json\r\nContent-Length: ${bytes.size}\r\n\r\n"
            local.outputStream.apply { write(headers.toByteArray()+bytes); flush() }
            val stream = local.inputStream.source().buffer()
            val status = stream.readUtf8LineStrict().split(' ')[1].toInt()
            var chunked = false
            var size: Long? = null
            while (true) {
                val line = stream.readUtf8LineStrict()
                if (line.isEmpty()) break
                if (line.startsWith("Transfer-Encoding:",true)) chunked = line.contains("chunked",true)
                if (line.startsWith("Content-Length:",true)) size = line.substringAfter(':').trim().toLong()
            }
            if (status !in 200..299) throw ControllerException(status)
            if (status == 204) return JSONObject()
            val max = 16L * 1024 * 1024
            val data = okio.Buffer()
            when {
                chunked -> while (true) {
                    val count = stream.readUtf8LineStrict().substringBefore(';').trim().toLong(16)
                    if (count == 0L) break
                    require(count in 1..(max - data.size))
                    stream.readFully(data,count)
                    stream.readUtf8LineStrict()
                }
                size != null -> { require(size in 0..max); stream.readFully(data,size) }
                else -> while (data.size < max && stream.read(data,8192) != -1L) Unit
            }
            return JSONObject(data.readUtf8())
        }
    }

    /** 切换后再读取内核确认结果。 */
    fun select(name: String) {
        call("/proxies/GLOBAL","PUT",JSONObject().put("name",name))
        check(call("/proxies/GLOBAL").getString("now") == name)
    }

    /** 修改运行中的路由模式。 */
    fun mode(mode: Mode) {
        call("/configs","PATCH",JSONObject().put("mode",mode.name.lowercase()))
    }

    /** 手动测速和当前节点自动检测共用统一延迟、备用站顺序与状态校验。 */
    suspend fun delayMs(name: String): Int = DelayProbe.measure { url,timeoutMs ->
        delayAt(name,url,timeoutMs)
    }

    /** 一次请求独占一个控制套接字。取消时及时中断本机读操作，避免继续尝试备用地址。 */
    private suspend fun probeCall(path: String, timeout: Int): JSONObject = suspendCancellableCoroutine { continuation ->
        val channel = LocalSocket()
        continuation.invokeOnCancellation { runCatching { channel.shutdownInput() } }
        continuation.resumeWith(runCatching { call(path,timeout=timeout,channel=channel) })
    }

    /** 只使用内核报告的请求耗时。额外状态校验走本机 Unix Socket，不再访问外部网站。 */
    internal suspend fun delayAt(name: String, target: String, timeoutMs: Int): Int {
        require(target in DelayProbe.targets)
        val proxy = "http://localhost/proxies/".toHttpUrl().newBuilder().addPathSegment(name).build()
        val url = proxy.newBuilder().addPathSegment("delay").addQueryParameter("url",target)
            .addQueryParameter("timeout",timeoutMs.toString()).addQueryParameter("expected","204").build()
        val ms = probeCall(url.encodedPath + "?" + url.encodedQuery,timeoutMs+500).optInt("delay")
        if (ms <= 0) return INVALID_RESPONSE
        val verified = DelayProbe.verifiedDelay(probeCall(proxy.encodedPath,1000),target,ms)
        return if (verified>0) verified else INVALID_RESPONSE
    }

    /** 仅关闭已展示且 ID 合法的单条连接。 */
    fun disconnect(id: String) {
        require(id.matches(Regex("[0-9a-fA-F-]{36}")))
        call("/connections/$id","DELETE")
    }

    /** 从快照提取展示字段，连接数据仅保留在内存中。 */
    fun snapshot(): Snapshot {
        val json = call("/connections")
        val arr = json.optJSONArray("connections") ?: JSONArray()
        val flows = (0 until arr.length()).map { i ->
            val obj = arr.getJSONObject(i)
            val info = obj.getJSONObject("metadata")
            FlowInfo(obj.getString("id"), info.optString("host").ifBlank { info.optString("destinationIP") },
                info.optString("process").ifBlank { owners.lookup(obj.getString("id"),info) }, info.optString("network").uppercase(),obj.optJSONArray("chains")?.optString(0).orEmpty(),
                runCatching { Instant.parse(obj.getString("start")).toEpochMilli() }.getOrDefault(System.currentTimeMillis()),
                obj.optLong("download"),obj.optLong("upload"),obj.optString("rule"))
        }
        return Snapshot(json.optLong("downloadTotal"),json.optLong("uploadTotal"),flows)
    }
}
