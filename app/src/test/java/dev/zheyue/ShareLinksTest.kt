package dev.zheyue

import dev.zheyue.data.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.util.Base64

/** 测试使用示例域名和虚构参数，分享链接和 JSON 均不访问外部网络。 */
class ShareLinksTest {
    /** 测试用无填充 URL 安全编码。 */
    private fun b64(text: String) = Base64.getUrlEncoder().withoutPadding().encodeToString(text.toByteArray())
    /** 经过应用统一解析入口，避免只验证转换器。 */
    private fun parse(link: String) = JSONObject(Subscription.parse(link,"示例","",false).current.config)

    /** Hysteria 的两种端口跳跃格式、密码里的符号和 SNI。 */
    @Test fun hysteria() {
        val hy=parse("hy2://a%2Bb%3Ac@hk.example.org:443,8443-8445/?sni=example.org&alpn=h3#HK")
        assertEquals("hysteria2",hy.getString("type"))
        assertEquals("a+b:c",hy.getString("password"))
        assertEquals("443,8443-8445",hy.getString("ports"))
        assertEquals(443,hy.getInt("port"))
        assertEquals("example.org",hy.getString("sni"))
        assertEquals("8000-8010",parse("hysteria2://a@hk.example.org:443/?mport=8000-8010#HK").getString("ports"))
        val v1=parse("hysteria://hk.example.org:3333?auth=demo&peer=t.example.org&upmbps=12&downmbps=68#hy")
        assertEquals("demo",v1.getString("auth-str"))
        assertEquals("68",v1.getString("down"))
    }

    /** TUIC v4 使用 token，v5 使用 UUID 和密码；AnyTLS 兼容显式用户名。 */
    @Test fun newerSchemes() {
        val token=parse("tuic://demo@server.example.org:8443#A")
        assertEquals("demo",token.getString("token"))
        assertFalse(token.has("uuid"))
        val tuic=parse("tuic://test:a%3Ab@server.example.org:443?alpn=h3&udp_relay_mode=native&congestion_control=bbr#B")
        assertEquals("a:b",tuic.getString("password"))
        assertEquals("native",tuic.getString("udp-relay-mode"))
        assertEquals("bbr",tuic.getString("congestion-controller"))
        assertEquals("p+q",parse("anytls://test:p%2Bq@server.example.org:443#C").getString("password"))
        assertEquals("2001:db8::1",parse("socks5h://u:p@[2001:db8::1]:1080#V6").getString("server"))
        assertTrue(parse("https://test:pass@server.example.org:443#D").getBoolean("tls"))
        assertEquals(1010,parse("mierus://test:pass@server.example.org?port=1010&protocol=TCP#M").getInt("port"))
    }

    /** 还原分享链接中的 WS、gRPC、H2、XHTTP 与 HTTPUpgrade 参数。 */
    @Test fun transport() {
        val url="vless://test@server.example.org:443?security=tls&type="
        assertEquals("service",parse(url+"grpc&serviceName=service").getJSONObject("grpc-opts").getString("grpc-service-name"))
        assertEquals("/a",parse(url+"h2&host=example.org&path=%2Fa").getJSONObject("h2-opts").getString("path"))
        assertEquals("auto",parse(url+"xhttp&path=%2Fupload").getJSONObject("xhttp-opts").getString("mode"))
        assertTrue(parse(url+"httpupgrade&host=example.org").getJSONObject("ws-opts").getBoolean("v2ray-http-upgrade"))
        val vm=b64("""{"add":"server.example.org","port":"8443","id":"demo","net":"ws","host":"one.example.org","path":"/demo","tls":"tls"}""")
        assertEquals("one.example.org",parse("vmess://$vm").getJSONObject("ws-opts").getJSONObject("headers").getString("Host"))
        val ss=parse("ss://${b64("aes-128-gcm:demo")}@example.org:443/?plugin=obfs-local%3Bobfs%3Dhttp%3Bobfs-host%3Dwww.example.org#A")
        assertEquals("obfs",ss.getString("plugin"))
        val ssr=b64("example.org:1234:origin:aes-128-cfb:plain:${b64("sample")}/?remarks=${b64("SSR")}")
        assertEquals("SSR",parse("ssr://$ssr").getString("name"))
    }

    /** 混合输入跳过不支持的类型并明确计数，JSON 和 YAML 的关键字段一致。 */
    @Test fun jsonAndMixed() {
        val json="""{"proxies":[{"name":"A","type":"hy2","server":"example.org","port":443,"password":"demo"},{"name":"B","type":"unknown","server":"example.org","port":443}],"dns":{"nameserver-policy":{"+.example.org":"https://dns.example.org/dns-query"}},"rules":["MATCH,A"]}"""
        val p=Subscription.parse(json,"JSON","",false)
        assertEquals(1,p.nodes.size)
        assertTrue(p.warnings.any { it.contains("已跳过 1 个") })
        assertEquals(1,p.nodeDns.size)
        assertEquals("A",p.policy.targets.values.first())
        val mixed=Subscription.parse(b64("fake://bad.example.org#X\nsocks5://server.example.org:1080#Y"),"文本","",false)
        assertEquals("Y",mixed.selected)
        assertEquals(1,mixed.warnings.size)
    }
}
