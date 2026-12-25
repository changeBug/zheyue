package dev.zheyue

import dev.zheyue.data.*
import dev.zheyue.ui.latencyColor
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** 不依赖系统桌面或真实配置，覆盖名称裁剪、缓存升级和测速状态。 */
class WidgetInfoTest {
    /** 200 和 500 毫秒进入下一档，超时与高延迟同色，两套主题均独立取色。 */
    @Test fun latencyThresholds() {
        for (dark in listOf(false,true)) {
            assertEquals(latencyColor(1,dark),latencyColor(199,dark))
            assertNotEquals(latencyColor(199,dark),latencyColor(200,dark))
            assertEquals(latencyColor(200,dark),latencyColor(499,dark))
            assertNotEquals(latencyColor(499,dark),latencyColor(500,dark))
            assertEquals(latencyColor(500,dark),latencyColor(-1,dark))
            assertNotEquals(latencyColor(500,dark),latencyColor(500,!dark))
        }
    }

    private val source = """
        proxies:
          - { name: '美国·洛杉矶｜ABC-01｜SS', type: http, server: example.com, port: 8080 }
          - { name: '🇯🇵 大阪 02', type: http, server: example.net, port: 8080 }
    """.trimIndent()

    /** 只压缩显示名，不改变内核和测速查找所用的原名。 */
    @Test fun compactLabel() {
        val profile = Subscription.parse(source,"示例","",false)
        val first = profile.current
        val info = widgetInfo(profile,mapOf(first.name to 328),null,false)
        assertEquals("洛杉矶 01",info.name)
        assertEquals("美国·洛杉矶｜ABC-01｜SS",info.fullName)
        assertEquals("US",info.country)
        assertEquals(328,info.latency)
        assertEquals("台北 109",compactNodeLabel("台湾·台北 | 109 | SS",true))
        assertEquals("线路 A",compactNodeLabel("线路 A",false))
        assertEquals("线路·一",compactNodeLabel("线路·一",false))
    }

    /** 节点切换时不携带旧节点数据，未测速、失败、成功、历史值均需区分。 */
    @Test fun separateStates() {
        val p = Subscription.parse(source,"测试","",false)
        val next = p.copy(selected=p.nodes.last().name)
        val info = widgetInfo(next,mapOf(p.selected to 260),p.selected,false)
        assertNull(info.latency)
        assertFalse(info.probing)
        assertEquals("大阪 02",info.name)
        assertEquals("JP",info.country)
        assertTrue(widgetInfo(next,emptyMap(),next.selected,false).probing)
        assertEquals("未测速",latencyText(null,false,Phase.Idle,false))
        assertEquals("测速中…",latencyText(22,true,Phase.Running,false))
        assertEquals("延迟 120 ms",latencyText(120,false,Phase.Running,false))
        assertEquals("上次 120 ms",latencyText(120,false,Phase.Idle,false))
        assertEquals("超时",latencyText(-1,false,Phase.Running,false))
        assertEquals("上次超时",latencyText(-1,false,Phase.Idle,false))
        assertEquals("添加订阅",widgetInfo(null,emptyMap(),null,false).name)
    }

    /** 本机已有的旧版加密数据解密后仍可解析，不需要重新导入；更新后丢弃旧线路缓存。 */
    @Test fun upgradeAndExpiry() {
        val p = Subscription.parse(source,"测试","",false)
        val instant = 500000000L
        val cache = mapOf(p.selected to LatencySample(126,instant))
        val vault = Vault(listOf(p.copy(measurements=cache)),p.id)
        val saved = decodeVault(vault.encode()).current!!
        assertEquals(126,saved.recentDelays(instant+3500)[p.selected])
        assertTrue(saved.recentDelays(instant-1).isEmpty())
        assertTrue(saved.recentDelays(instant+86400000L).isEmpty())
        val legacy = JSONObject(vault.encode().decodeToString())
        legacy.getJSONArray("profiles").getJSONObject(0).remove("measurements")
        assertEquals(p,decodeVault(legacy.toString().toByteArray()).current)
        assertTrue(Subscription.parse(source,"测试","",false,saved).measurements.isEmpty())
    }
}
