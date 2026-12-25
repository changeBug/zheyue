package dev.zheyue

import android.app.Instrumentation
import android.os.Bundle
import androidx.test.platform.app.InstrumentationRegistry
import dev.zheyue.data.*
import dev.zheyue.engine.*
import kotlinx.coroutines.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.util.Base64

/** 用例只指向本机回环或保留地址。只验证已打包内核的实际解析与选择，不宣称真实线路可达。 */
class CompatibilityTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val app = inst.targetContext
    private val identity = "00000000-0000-4000-8000-000000000001"

    /** 仅读取用例标签，忽略内核错误原文。 */
    private fun report(line: String) {
        inst.sendStatus(0,Bundle().apply { putString(Instrumentation.REPORT_KEY_STREAMRESULT,"\n$line\n") })
    }

    /** 只用静态虚构数据生成 YAML，端口均位于测试包的回环地址。 */
    private fun examples(): Map<String,String> {
        val privateSample = Base64.getEncoder().encodeToString(ByteArray(32) { 7 })
        val publicSample = Base64.getEncoder().encodeToString(ByteArray(32) { 9 })
        return linkedMapOf(
            "ss" to "cipher: aes-128-gcm, password: sample",
            "ssr" to "cipher: aes-128-cfb, password: sample, protocol: origin, obfs: plain",
            "socks5" to "udp: true",
            "http" to "tls: true",
            "vmess" to "uuid: $identity, alterId: 0, cipher: auto",
            "vless" to "uuid: $identity, tls: true, servername: sample.example.org",
            "trojan" to "password: sample, sni: sample.example.org",
            "anytls" to "password: sample, sni: sample.example.org",
            "tuic" to "uuid: $identity, password: sample, alpn: [h3]",
            "hysteria" to "up: 10 Mbps, down: 20 Mbps, auth-str: sample",
            "hysteria2" to "password: sample, ports: '21401,21402'",
            "wireguard" to "ip: 10.23.0.2, private-key: $privateSample, public-key: $publicSample, udp: true",
            "snell" to "version: 3, psk: sample",
            "mieru" to "transport: TCP, username: sample, password: sample",
            "shadowquic" to "username: sample, password: sample, sni: sample.example.org",
            "gost-relay" to "username: sample, password: sample",
            "trusttunnel" to "username: sample, password: sample, sni: sample.example.org",
            "sudoku" to "key: sample, aead-method: chacha20-poly1305",
            "ssh" to "username: sample, password: sample"
        )
    }

    /** 同一内核依次重载样例，确保每项都确实出现在内核代理表中。 */
    @Test fun protocols() = runBlocking(Dispatchers.IO) {
        check(app.packageName=="dev.zheyue.lab")
        val errors = mutableListOf<String>()
        val examples = examples()
        Core(app,app.filesDir.resolve("formats")).use { core ->
            core.start(Fixture.profile(),Prefs())
            for ((type,options) in examples) {
                val label="test-$type"
                try {
                    val fixture=Subscription.parse("proxies:\n  - {name: $label, type: $type, server: 127.0.0.1, port: 21401, $options}","格式","",false)
                    core.replace(fixture,Mode.Rule)
                    check(core.api.call("/proxies/$label").getString("name")==label)
                } catch (e: Exception) { errors.add("$type/${e.javaClass.simpleName}") }
            }
        }
        report("协议装载 ${examples.size-errors.size}/${examples.size} 错误=$errors")
        assertTrue(errors.toString(),errors.isEmpty())
    }

    /** 检查应用可配置的 DNS 地址族和协议。加载时不查询域名。 */
    @Test fun dns() = runBlocking(Dispatchers.IO) {
        val endpoints=listOf("1.1.1.1","[2606:4700:4700::1111]","udp://8.8.8.8:53","tcp://1.1.1.1",
            "tls://dns.google","quic://dns.adguard-dns.com","https://dns.alidns.com/dns-query","https://doh.pub/dns-query#h3=true",
            "223.5.5.5,119.29.29.29","tls://1.1.1.1,https://dns.google/dns-query")
        val errors=mutableListOf<Int>()
        for ((i,server) in endpoints.withIndex()) {
            val loaded = runCatching {
                check(validDns(server))
                Core(app,app.filesDir.resolve("dns-$i")).use {
                    it.start(Fixture.profile(),Prefs(dns=server))
                    check(it.api.call("/configs").getBoolean("ipv6"))
                }
            }
            if (loaded.isFailure) errors.add(i)
        }
        report("DNS 装载 ${endpoints.size-errors.size}/${endpoints.size} 错误=$errors")
        assertTrue(errors.toString(),errors.isEmpty())
    }

    /** 让真实内核验证规则与组之间的引用、策略覆盖和保护模式，测试自身不创建网卡。 */
    @Test fun groups() = runBlocking(Dispatchers.IO) {
        val source = """
            proxies:
              - {name: A, type: http, server: 127.0.0.1, port: 21401}
              - {name: B, type: socks5, server: 127.0.0.1, port: 21402}
            proxy-groups:
              - {name: Choose, type: select, proxies: [A, B, Auto, Standby, Even, DIRECT]}
              - {name: Auto, type: url-test, proxies: [A, B], interval: 360, tolerance: 40}
              - {name: Standby, type: fallback, proxies: [A, B]}
              - {name: Even, type: load-balance, proxies: [A, B], strategy: round-robin}
            rules:
              - DOMAIN,example.org,DIRECT
              - DOMAIN-SUFFIX,invalid,REJECT
              - MATCH,Choose
        """.trimIndent()
        val original=Subscription.parse(source,"测试","",false)
        val p=original.copy(policy=original.policy.copy(enabled=true,choices=mapOf("Choose" to "B")))
        Core(app,app.filesDir.resolve("groups")).use { core ->
            core.start(original,Prefs())
            val c=coreConfig(p,Prefs(),true)
            c.remove("tun")
            val payload=c.toString().replace("\\/","/")
            core.api.call("/configs?force=false","PUT",JSONObject().put("payload",payload),timeout=8000)
            val table=core.api.call("/proxies").getJSONObject("proxies")
            assertEquals("B",table.getJSONObject("Choose").getString("now"))
            assertEquals("URLTest",table.getJSONObject("Auto").getString("type"))
            assertEquals("Fallback",table.getJSONObject("Standby").getString("type"))
            assertEquals("LoadBalance",table.getJSONObject("Even").getString("type"))
            val rules=core.api.call("/rules").getJSONArray("rules")
            assertEquals("Choose",rules.getJSONObject(rules.length()-1).getString("proxy"))
            core.replace(p,Mode.Global)
            assertEquals("global",core.api.call("/configs").getString("mode").lowercase())
        }
        Unit
    }
}
