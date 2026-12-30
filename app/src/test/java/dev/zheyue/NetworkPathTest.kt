package dev.zheyue

import dev.zheyue.data.*
import dev.zheyue.engine.coreConfig
import dev.zheyue.engine.protectedRules
import org.junit.Assert.*
import org.junit.Test

/** 用虚构链路和单调时间重放交接，不依赖设备是否实际联网。 */
class NetworkPathTest {
    private val wifi=NetworkPath(1,true,false,dns=setOf("192.0.2.1"))
    private val cell=NetworkPath(2,true,true)
    private val profile=Subscription.parse("""
        proxies:
          - { name: A, type: http, server: node.example.org, port: 443, ip-version: ipv6-prefer }
    """.trimIndent(),"测试","",false)

    /** 未知、局部 IPv6、NAT64 和双栈出口都不触发 IPv4 限制。 */
    @Test fun preserveOtherFamilies() {
        for (path in listOf(cell,cell.copy(v4=false),wifi.copy(v4=false),wifi.copy(nat64=true),wifi.copy(otherV6=true))) {
            assertEquals(TunnelPlan(),path.plan(true))
        }
        assertEquals(TunnelPlan(directV4=true),wifi.plan(false))
        assertTrue(wifi.plan(true).compatibility)
        assertTrue(Prefs().ipv4Compatibility)
    }

    /** 迟到的旧网络属性、丢失回调和 VPN 自身都无法代替物理默认网络。 */
    @Test fun lateAndVirtualCallbacks() {
        val tracker=NetworkTracker()
        tracker.available(1)
        tracker.changed(wifi,0)
        tracker.capability(1,false,1)
        assertNull(tracker.stable(1500))
        tracker.available(2)
        tracker.capability(2,true,1600)
        tracker.changed(cell,1700)
        tracker.changed(wifi,1900)
        tracker.capability(1,true,2000)
        tracker.lost(1)
        tracker.changed(cell,2200)
        assertNull(tracker.stable(2599))
        assertEquals(cell,tracker.stable(2600))
        tracker.lost(2)
        assertNull(tracker.stable(5000))
    }

    /** 路由未到齐以及短暂失联后原网恢复都不删除会话。 */
    @Test fun incompleteAndReturn() {
        val tracker=NetworkTracker()
        val monitor=PathMonitor(cell,cell.plan(false),false)
        tracker.available(2)
        tracker.capability(2,true,0)
        tracker.changed(cell.copy(v4=false,v6=false),1)
        assertNull(tracker.stable(2000))
        tracker.changed(cell,2100)
        tracker.lost(2)
        tracker.available(2)
        tracker.changed(cell,2400)
        tracker.capability(2,true,2500)
        assertEquals(PathAction.None,monitor.accept(tracker.stable(3500)!!,true))
    }

    /** 首次观察、单改 DNS、同族交接和异族切换按影响范围逐级处理。 */
    @Test fun stableActions() {
        val monitor=PathMonitor(null,TunnelPlan(),false)
        assertEquals(PathAction.None,monitor.accept(cell,true))
        val changed=cell.copy(dns=wifi.dns)
        assertEquals(PathAction.Flush,monitor.accept(changed,true))
        val other=changed.copy(handle=3)
        assertEquals(PathAction.Reset,monitor.accept(other,true))
        assertEquals(PathAction.None,monitor.accept(other,true))
        assertEquals(PathAction.Rebuild,monitor.accept(wifi,true))
        assertEquals(PathAction.Rebuild,PathMonitor(wifi,wifi.plan(true),true).accept(cell,true))
    }

    /** 尊重关闭重连，在重新允许重连后纠正尚未生效的地址族。 */
    @Test fun disabledReconnect() {
        val monitor=PathMonitor(cell,cell.plan(true),true)
        assertEquals(PathAction.Flush,monitor.accept(wifi,false))
        assertEquals(PathAction.None,monitor.accept(wifi,false))
        assertEquals(PathAction.Rebuild,monitor.accept(wifi,true))
    }

    /** 物理 MTU 只能在安全范围内降低网卡值，未知或异常值不触发缩小。 */
    @Test fun boundedMtu() {
        for (raw in listOf(0,512,1279,1600,9000)) assertEquals(1500,cell.copy(mtu=raw).plan(false).mtu)
        val smaller=cell.copy(mtu=1380)
        val monitor=PathMonitor(cell,cell.plan(false),false)
        assertEquals(PathAction.None,monitor.accept(smaller,true))
        repeat(2) { assertEquals(PathAction.Rebuild,monitor.accept(smaller.copy(handle=4),true)) }
        assertEquals(PathAction.None,monitor.accept(cell,true))
        assertEquals(1380,coreConfig(profile,Prefs(),true,smaller.plan(false)).getJSONObject("tun").getInt("mtu"))
    }

    /** 直连解析的地址族过滤不会污染已有参数、业务 AAAA、节点、订阅规则或独立测速。 */
    @Test fun scopedDirectDns() {
        val prefs=Prefs(dns="1.1.1.1,https://dns.example.org/dns-query#h3=true")
        val normal=coreConfig(profile,prefs,true)
        val plan=wifi.plan(false)
        val core=coreConfig(profile,prefs,true,plan)
        val dns=core.getJSONObject("dns")
        assertEquals(listOf("1.1.1.1#disable-ipv6=true","https://dns.example.org/dns-query#h3=true&disable-ipv6=true"),
            dns.getJSONArray("direct-nameserver").strings())
        dns.remove("direct-nameserver")
        assertEquals(normal.toString(),core.toString())
        assertFalse(coreConfig(profile,prefs,false,plan).getJSONObject("dns").has("direct-nameserver"))
        assertFalse(coreConfig(profile,prefs.copy(protectIp=true),true,plan).getJSONObject("dns").has("direct-nameserver"))
    }

    /** 兼容模式只缩小应用侧网卡，节点本身仍可按配置解析。 */
    @Test fun optInCompatibility() {
        val core=coreConfig(profile,Prefs(ipv4Compatibility=true),true,wifi.plan(true))
        assertTrue(core.getBoolean("ipv6"))
        assertFalse(core.getJSONObject("dns").getBoolean("ipv6"))
        assertEquals("",core.getJSONObject("dns").getString("fake-ip-range6"))
        assertEquals(0,core.getJSONObject("tun").getJSONArray("inet6-address").length())
        assertEquals("ipv6-prefer",core.getJSONArray("proxies").getJSONObject(0).getString("ip-version"))
    }

    /** 模拟不支持 UDP 时跳过选择组，必须仍有拒绝项。显式的最终拒绝保持不变。 */
    @Test fun skipUnsupportedUdp() {
        for (source in listOf(emptyList(),listOf("MATCH,DIRECT"),listOf("MATCH,GLOBAL"))) {
            val rules=protectedRules(source)
            assertEquals("MATCH,GLOBAL",rules.first())
            assertEquals("MATCH,REJECT",rules.first { it!="MATCH,GLOBAL" })
        }
        assertEquals(listOf("MATCH,REJECT"),protectedRules(listOf("MATCH,REJECT")))
    }
}
