package dev.zheyue

import androidx.test.platform.app.InstrumentationRegistry
import dev.zheyue.data.*
import dev.zheyue.engine.*
import kotlinx.coroutines.*
import okhttp3.Request
import org.json.JSONObject
import org.junit.Test
import org.junit.Assert.*
import java.net.Socket

/** 闭环验证更新入口随机绑定、身份验证和代理路径，不读取个人订阅。 */
class UpdateRouteTest {
    /** 在独立进程内重载本地样例，检查匿名连接被拒绝、带认证连接进入指定组。 */
    @Test fun localListener()=runBlocking(Dispatchers.IO) {
        val app=InstrumentationRegistry.getInstrumentation().targetContext
        val route=UpdateRoute()
        val profile=Fixture.profile()
        Core(app,app.filesDir.resolve("route-test")) { line ->
            route.observe(line)
        }.use { core ->
            core.start(profile,Prefs())
            val config=route.configure(coreConfig(profile,Prefs(),false))
            val json=config.toString().replace("\\/","/")
            core.api.call("/configs?force=false","PUT",JSONObject().put("payload",json),timeout=10000)
            delay(550)
            val client=checkNotNull(route.client)
            Socket().use { socket ->
                socket.soTimeout=3000
                socket.connect(client.proxy!!.address())
                socket.getOutputStream().write("CONNECT example.org:443 HTTP/1.1\r\nHost: example.org:443\r\n\r\n".toByteArray())
                val result=socket.getInputStream().bufferedReader().readLine().orEmpty()
                assertTrue(result,result.contains("407"))
            }
            val request=Request.Builder().url("https://example.org/").build()
            // 样例上游仅指向本机未监听的端口，认证后会出现连接失败，不能返回 407。
            val message=runCatching { client.newCall(request).execute().use { it.code.toString() } }
                .exceptionOrNull()?.message.orEmpty()
            assertFalse(message,message.contains("407"))
            route.close()
        }
    }
}
