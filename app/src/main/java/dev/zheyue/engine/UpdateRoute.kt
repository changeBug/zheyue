package dev.zheyue.engine

import okhttp3.Credentials
import okhttp3.OkHttpClient
import org.json.JSONArray
import org.json.JSONObject
import java.net.InetSocketAddress
import java.net.Proxy
import java.util.UUID
import java.util.concurrent.TimeUnit

/** 折跃自身必须排除在系统 VPN 外。仅更新客户端通过内核的本机 HTTP CONNECT 入口使用已选节点。 */
internal class UpdateRoute {
    private val password=UUID.randomUUID().toString()
    @Volatile var client:OkHttpClient?=null
        private set

    /** 由内核绑定随机空闲端口，避免预选端口再释放的竞争，凭据只在本次内核生命周期内有效。 */
    fun configure(config:JSONObject):JSONObject {
        val user=JSONObject().put("username","update").put("password",password)
        val http=JSONObject().put("name","zheyue-update").put("type","http")
            .put("listen","127.0.0.1").put("port","0").put("proxy","GLOBAL")
            .put("users",JSONArray().put(user))
        return config.put("listeners",JSONArray().put(http))
    }

    /** 从内核启动事件中提取实际端口。认证只用于本机 CONNECT，不写入 GitHub 请求头。 */
    fun observe(line:String) {
        val marker="HTTP[zheyue-update] proxy listening at: 127.0.0.1:"
        if (!line.contains(marker)) return
        val port=line.substringAfter(marker).takeWhile(Char::isDigit).toIntOrNull() ?: return
        if (port !in 1..65535) return
        val auth=Credentials.basic("update",password)
        client=OkHttpClient.Builder().followSslRedirects(false)
            .connectTimeout(12,TimeUnit.SECONDS).readTimeout(40,TimeUnit.SECONDS)
            .proxy(Proxy(Proxy.Type.HTTP,InetSocketAddress("127.0.0.1",port)))
            .proxyAuthenticator { _, response ->
                if (response.request.header("Proxy-Authorization")!=null) null
                else response.request.newBuilder().header("Proxy-Authorization",auth).build()
            }.build()
    }

    /** 结束隧道时同时终止此节点上的未完成请求，不能偷偷退回直连。 */
    fun close() {
        client?.dispatcher?.cancelAll()
        client?.connectionPool?.evictAll()
        client=null
    }
}
