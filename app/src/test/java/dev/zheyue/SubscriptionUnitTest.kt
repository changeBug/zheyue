package dev.zheyue

import dev.zheyue.data.*
import dev.zheyue.engine.coreConfig
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.util.Base64

class SubscriptionUnitTest {
    private val source = """
        mixed-port: 7890
        external-controller: 0.0.0.0:1984
        allow-lan: true
        proxies:
          - { name: 🇯🇵 东京 01, type: ss, server: example.com, port: 8443, cipher: aes-128-gcm, password: sample }
          - { name: 美国 02, type: http, server: example.net, port: 3128 }
        rules:
          - GEOIP,CN,DIRECT
          - DOMAIN-SUFFIX,example.com,MyProxy
          - MATCH,MyProxy
    """.trimIndent()

    /** 配置不能开放监听或设置控制接口，合法规则保留。 */
    @Test fun isolated() {
        val p = Subscription.parse(source,"Test","",true)
        val root = coreConfig(p, Prefs(),true)
        assertFalse(root.has("mixed-port"))
        assertFalse(root.has("external-controller"))
        assertFalse(root.getBoolean("allow-lan"))
        assertEquals("ctl.sock",root.getString("external-controller-unix"))
        assertEquals(3,root.getJSONObject("tun").getInt("file-descriptor"))
        assertFalse(p.auto)
        assertTrue("GEOIP,CN,DIRECT" in p.rules)
        assertTrue("DOMAIN-SUFFIX,example.com,GLOBAL" in p.rules)
        assertEquals("MATCH,GLOBAL",p.rules.last())
    }

    /** 重启与更新保持原有选择，已删除的收藏不会复活。 */
    @Test fun selectedAndFavorite() {
        val p = Subscription.parse(source,"测试","https://example.org/sub",true)
            .copy(selected="美国 02",favorites=setOf("美国 02","已移除"))
        val next = Subscription.parse(source,p.title,p.url,p.auto,p)
        assertEquals(p.id,next.id)
        assertEquals("美国 02",next.current.name)
        assertEquals(setOf("美国 02"),next.favorites)
        val v = Vault(listOf(next),next.id)
        assertEquals(v,decodeVault(v.encode()))
        assertEquals(next.selected,coreConfig(next,Prefs(),false).getJSONArray("proxies").getJSONObject(0).getString("name"))
    }

    /** 未经允许的明文和带内嵌账号的链接不可下载。 */
    @Test fun urlValidation() {
        assertTrue(Subscription.valid("https://example.org/sub?id=1"))
        assertFalse(Subscription.valid("http://example.org/"))
        assertFalse(Subscription.valid("https://user:pass@example.org/"))
        assertFalse(Subscription.valid("file:///etc/hosts"))
        assertFalse(Subscription.valid(""))
    }

    /** 输入无法通过校验时不产生半份配置。 */
    @Test fun invalid() {
        listOf("","proxies: []","invalid URI",source.replace("美国 02","GLOBAL"),
            source.replace("8443","65537"),source.replace("美国 02","🇯🇵 东京 01"),
            "proxies: [!!java.lang.Object {}]").forEach {
            assertTrue(runCatching { Subscription.parse(it,"坏配置","",false) }.isFailure)
        }
    }

    /** 确保 VLESS、SS 和 WS 参数不会被错误解码。 */
    @Test fun links() {
        val password = Base64.getEncoder().encodeToString("aes-128-gcm:demo".toByteArray())
        val raw = "ss://$password@example.org:8080#Tokyo+1\nvless://sample@example.org:443?type=ws&security=tls&path=%2Fa#Singapore"
        val p = Subscription.parse(Base64.getEncoder().encodeToString(raw.toByteArray()),"测试","",false)
        assertEquals(2,p.nodes.size)
        assertEquals("Tokyo+1",p.current.name)
        assertEquals("JP",p.current.country)
        assertEquals("SG",p.nodes.last().country)
        assertEquals("/a",JSONObject(p.nodes.last().config).getJSONObject("ws-opts").getString("path"))
    }

    /** 基础格式及 DNS 输入边界。 */
    @Test fun display() {
        assertTrue(validDns("1.1.1.1"))
        assertTrue(validDns(""))
        assertFalse(validDns("0.0.0.0"))
        assertFalse(validDns("1.1.1.999"))
        assertFalse(validDns("1.02.3.4"))
        assertEquals("25:00:05",duration(90005))
        assertEquals("1.00" to "MB",human(1048576))
        assertEquals("NL",countryOf("荷兰·阿姆斯特丹"))
        assertEquals("JP",countryOf("🇯🇵 Japan"))
        assertEquals("",countryOf("临时线路"))
    }
}
