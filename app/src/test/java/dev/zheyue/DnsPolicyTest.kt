package dev.zheyue

import dev.zheyue.data.*
import dev.zheyue.engine.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** 固化曾丢失节点专用 DNS 的回归场景。仅用 example.org 测试，不携带任何真实订阅密钥。 */
class DnsPolicyTest {
    private val source="""
        proxies:
          - { name: A, type: hy2, server: hk.line.example.org, port: 443, ip-version: ipv6-prefer, password: sample }
          - { name: B, type: tuic, server: a.jp.line.example.org, port: 443, token: sample }
          - { name: C, type: anytls, server: line.example.org, port: 443, password: sample }
          - { name: D, type: http, server: notline.example.org, port: 80 }
          - { name: E, type: http, server: 192.0.2.35, port: 80 }
        dns:
          enable: true
          nameserver: [https://dns.google/dns-query]
          proxy-server-nameserver: [tls://dns.quad9.net, tcp://9.9.9.9]
          nameserver-policy:
            '+.line.example.org': ['https://dns.example.org:2096/query#skip-cert-verify=true', 'https://dns2.example.org/dns-query']
            '*.line.example.org': 'https://single.example.org/query'
            'a.jp.line.example.org': tls://specific.example.org
            '+.unrelated.example.org': 'https://unrelated.example.org/resolver'
          proxy-server-nameserver-policy:
            'hk.line.example.org': 'quic://forced.example.org'
    """.trimIndent()

    /** 专用策略优先、精确域名优先、不外溢到普通网页，重启后仍然一致。 */
    @Test fun resolverPriority() {
        val profile=Subscription.parse(source,"DNS","",false)
        assertEquals(3,profile.nodeDns.size)
        assertEquals(listOf("quic://forced.example.org"),profile.nodeDns["hk.line.example.org"])
        assertEquals(listOf("tls://specific.example.org"),profile.nodeDns["a.jp.line.example.org"])
        assertEquals(listOf("https://dns.example.org:2096/query","https://dns2.example.org/dns-query"),profile.nodeDns["line.example.org"])
        assertEquals(listOf("tls://dns.quad9.net","tcp://9.9.9.9"),profile.nodeServers)
        val vault=Vault(listOf(profile),profile.id)
        assertEquals(vault,decodeVault(vault.encode()))
        for (tun in listOf(false,true)) {
            val core=coreConfig(profile,Prefs(dns="1.1.1.1"),tun)
            val dns=core.getJSONObject("dns")
            assertEquals(listOf("1.1.1.1"),dns.getJSONArray("nameserver").strings())
            assertEquals(profile.nodeServers,dns.getJSONArray("proxy-server-nameserver").strings())
            assertFalse(dns.has("nameserver-policy"))
            assertFalse(dns.toString().contains("skip-cert-verify"))
            assertTrue(dns.getBoolean("ipv6") && core.getBoolean("ipv6"))
            assertEquals("ipv6-prefer",core.getJSONArray("proxies").getJSONObject(0).getString("ip-version"))
            assertEquals(profile.nodeDns,NodeDns.decode(dns.getJSONObject("proxy-server-nameserver-policy")))
        }
    }

    /** 支持多种上游，排除本机管理端口、用户信息、非 DNS 请求、本地域名与不安全的路由片段。 */
    @Test fun addresses() {
        for (sample in listOf("1.1.1.1","8.8.8.8:53","tcp://1.0.0.1:53","tls://dns.google:853",
            "quic://dns.example.org:8853","https://dns.example.org/dns-query#h3=true","[2606:4700:4700::1111]","2001:4860:4860::8888"))
            assertNotNull(sample,DnsEndpoint.normalize(sample))
        for (sample in listOf("127.0.0.1","0.0.0.0","192.168.1.1","http://dns.example.org", "https://u:p@resolver.example.org/path",
            "https://localhost/","https://internal.local/", "https://dns.example.org/?a=b","tcp://[::1]","system://",
            "udp://9.9.9.9:22","tcp://dns.example.org/path","udp://01.1.1.1","https://10.0.0.1/path","::","fd00::2","224.0.0.1"))
            assertNull(sample,DnsEndpoint.normalize(sample))
        assertTrue(validDns("192.168.1.1, tcp://8.8.8.8"))
        assertFalse(validDns("1.1.1.1,,2.2.2.2"))
        assertFalse(validDns("https://dns.example.org/query#skip-cert-verify=true"))
        assertFalse(validDns("1.2.3.4,2.3.4.5,3.4.5.6,4.5.6.7,5.6.7.8"))
    }

    /** DNS 主机与端口不能递归依赖自己。 */
    @Test fun bootstrap() {
        val p=Subscription.parse(source.replace("enable: true","enable: false"),"本地","",false)
        assertTrue(p.nodeDns.isEmpty() && p.nodeServers.isEmpty())
        val root=coreConfig(p,Prefs(dns="tls://dns.google,https://dns.example.net/query"),false)
        val dns=root.getJSONObject("dns")
        assertEquals(listOf("223.5.5.5","119.29.29.29"),dns.getJSONArray("default-nameserver").strings())
        assertFalse(dns.has("proxy-server-nameserver-policy"))
        assertNull(dns.optJSONArray("nameserver")?.strings()?.firstOrNull { it.startsWith("http:") })
    }
}
