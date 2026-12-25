package dev.zheyue.engine

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.io.IOException
import dev.zheyue.data.*

/** 所有测试地址均由应用指定。禁止让订阅控制额外请求的目标。 */
internal object DelayProbe {
    val targets = listOf(
        "https://cp.cloudflare.com/generate_204",
        "https://www.gstatic.com/generate_204",
        "https://www.google.com/generate_204",
        "https://www.youtube.com/generate_204"
    )
    private const val TOTAL_TIMEOUT_MS = 10_000L

    /** 正常时只测首选地址。备用站逐个尝试，采用第一个有效结果，取消操作立即向上传递。 */
    suspend fun measure(request: suspend (String, Int) -> Int): Int =
        withTimeoutOrNull(TOTAL_TIMEOUT_MS) {
            var failure = TIMEOUT
            for ((index, url) in targets.withIndex()) {
                currentCoroutineContext().ensureActive()
                // 优先给主站留出完整的连接时间；任一节点的总耗时受外层超时约束。
                val timeoutMs = when (index) { 0 -> 3500; 1 -> 2400; else -> 1900 }
                val ms = try { request(url,timeoutMs) }
                catch (e: ControllerException) {
                    when (e.status) {
                        503 -> CONNECTION_FAILED
                        504 -> TIMEOUT
                        else -> INVALID_RESPONSE
                    }
                } catch (_: IOException) { TIMEOUT }
                if (ms > 0) return@withTimeoutOrNull ms
                // 不声称知道混合错误的具体网络原因，仅在所有站点都超时时显示超时。
                if (ms == INVALID_RESPONSE || ms == CONNECTION_FAILED) failure = ms
            }
            failure
        } ?: TIMEOUT

    /** Mihomo 的 delay 接口在状态码不符合预期时也可能有耗时。必须核对该地址的独立历史。 */
    fun verifiedDelay(proxy: JSONObject, url: String, measured: Int): Int {
        val state = proxy.optJSONObject("extra")?.optJSONObject(url) ?: return -1
        if (measured <= 0 || !state.optBoolean("alive")) return -1
        val history = state.optJSONArray("history") ?: return -1
        val last = history.optJSONObject(history.length()-1) ?: return -1
        return if (last.optInt("delay") == measured) measured else -1
    }
}
