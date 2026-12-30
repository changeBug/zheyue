package dev.zheyue

import android.net.VpnService
import androidx.test.platform.app.InstrumentationRegistry
import dev.zheyue.data.*
import dev.zheyue.engine.TunnelService
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket

/** 仅限独立实验包和已授权测试环境，只使用回环代理与文档保留目的地址。 */
class TunnelPolicyTest {
    private val app=InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Zheyue
    private val store=app.store

    /** 请求来自独立 UID 的探针。以双向载荷和代理收取的目标地址验证真实数据面。 */
    private fun echo(p: Profile, v6: Boolean) {
        val port=JSONObject(p.current.config).getInt("port")
        ServerSocket(port,2,InetAddress.getByName("127.0.0.1")).use { listener ->
            listener.soTimeout=9500
            launchProbe(false,ipv6=v6)
            listener.accept().use { socket ->
                socket.soTimeout=6000
                val input=socket.getInputStream().bufferedReader()
                val output=socket.getOutputStream()
                val header=input.readLine()
                val ip=if (v6) "[2001:db8::8]" else "192.0.2.8"
                check(header.startsWith("CONNECT $ip:443")) { "测试目的地址族不符" }
                while (!input.readLine().isNullOrEmpty()) Unit
                output.write("HTTP/1.1 200 Connection Established\r\n\r\n".toByteArray())
                assertEquals("ZHEYUE TEST",input.readLine())
                output.write("OK\n".toByteArray())
                assertEquals("ROUNDTRIP",input.readLine())
            }
        }
    }

    /** 让实际流量依次经过嵌套的默认成员、手选成员、全局出口，最后恢复订阅策略。 */
    @Test fun nestedGroups() = runBlocking(Dispatchers.IO) {
        check(app.packageName=="dev.zheyue.lab" && VpnService.prepare(app)==null)
        store.ready.await()
        val saved=store.vault.value
        val initial=store.prefs.value
        val input="""
            proxies:
              - {name: Default, type: http, server: 127.0.0.1, port: 21641}
              - {name: JP-A, type: http, server: 127.0.0.1, port: 21642}
              - {name: JP-B, type: http, server: 127.0.0.1, port: 21643}
            proxy-groups:
              - {name: Parent, type: select, proxies: [Region, DIRECT]}
              - {name: Region, type: select, include-all: true, filter: '(?i)^jp-', default-selected: JP-B}
            rules: ['MATCH,Parent']
        """.trimIndent()
        val source=Subscription.parse(input,"嵌套测试","",false)
        val item=source.copy(policy=source.policy.copy(enabled=true))
        try {
            store.vault.value=Vault(listOf(item),item.id)
            store.prefs.value=Prefs(mode=Mode.Rule)
            store.allowWidgetProbes=false
            foreground()
            TunnelService.request(app,true)
            val running=withTimeout(12000) { store.session.first { it.phase==Phase.Running } }
            val core=store.live!!
            assertEquals("Region",core.api.call("/proxies/Parent").getString("now"))
            assertEquals("JP-B",core.api.call("/proxies/Region").getString("now"))
            echo(item.copy(selected="JP-B"),false)
            delay(430)
            store.policy(item,true,mapOf("Region" to "JP-A")).join()
            assertEquals("JP-A",core.api.call("/proxies/Region").getString("now"))
            assertEquals("Default",store.vault.value.current!!.selected)
            echo(item.copy(selected="JP-A"),true)
            delay(430)
            store.mode(Mode.Global).join()
            echo(item,false)
            delay(430)
            store.mode(Mode.Rule).join()
            echo(item.copy(selected="JP-A"),false)
            assertEquals(running.start,store.session.value.start)
            assertEquals("JP-A",Storage(app).read().current!!.policy.choices["Region"])
        } finally {
            TunnelService.request(app,false)
            withTimeout(12000) { store.session.first { it.phase==Phase.Idle } }
            store.prefs.value=initial
            Storage(app).save(initial)
            Storage(app).write(saved)
            store.vault.value=saved
            store.allowWidgetProbes=true
        }
        Unit
    }

    /** 原始规则要求直接访问。保护开启后必须走所选节点；不中断系统网卡，原地切换并模拟失败回滚。 */
    @Test fun switchAndRollback() = runBlocking(Dispatchers.IO) {
        check(app.packageName=="dev.zheyue.lab" && VpnService.prepare(app)==null)
        store.ready.await()
        val saved=store.vault.value
        val initial=store.prefs.value
        val a=Fixture.profile().copy(rules=listOf("MATCH,DIRECT"))
        val b=Fixture.profile().copy(title="第二份",selected="大阪 02",rules=listOf("MATCH,DIRECT"))
        val bad=Fixture.profile().copy(title="损坏的测试配置",rules=listOf("NOT-A-VALID-RULE"))
        try {
            store.vault.value=Vault(listOf(a,b,bad),a.id)
            // 此用例专门验证在物理 IPv4 下经代理发送 IPv6 字面地址，显式退出兼容模式。
            store.prefs.value=Prefs(mode=Mode.Rule,protectIp=true,ipv4Compatibility=false,appRouting=AppRouting.legacy(setOf("dev.zheyue.lab.test")))
            store.allowWidgetProbes=false
            foreground()
            TunnelService.request(app,true)
            val running=withTimeout(12000) { store.session.first { it.phase==Phase.Running } }
            val core=store.live!!
            assertFalse(core.api.call("/rules").toString().contains("DIRECT"))
            echo(a,false)
            delay(430)
            store.changeProfile(b.id,expectedUpdate=b.updated).join()
            check(store.vault.value.active==b.id) { store.notice.value?.text ?: "没有切到第二份订阅" }
            assertEquals("大阪 02",core.api.call("/proxies/GLOBAL").getString("now"))
            assertEquals(running.start,store.session.value.start)
            echo(b,true)
            delay(430)
            store.changeProfile(bad.id).join()
            assertEquals(b.id,store.vault.value.active)
            assertEquals(b.id,Storage(app).read().active)
            assertEquals(running.start,store.session.value.start)
            assertTrue(store.live===core)
            echo(b,false)
            delay(430)
            store.mode(Mode.Direct).join()
            assertEquals("rule",core.api.call("/configs").getString("mode").lowercase())
            store.mode(Mode.Global).join()
            assertEquals("global",core.api.call("/configs").getString("mode").lowercase())
        } finally {
            TunnelService.request(app,false)
            withTimeout(12000) { store.session.first { it.phase==Phase.Idle } }
            store.prefs.value=initial
            Storage(app).save(initial)
            Storage(app).write(saved)
            store.vault.value=saved
            store.allowWidgetProbes=true
        }
        Unit
    }
}
