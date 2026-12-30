package dev.zheyue

import dev.zheyue.data.*
import dev.zheyue.engine.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

/** 同时验证用户手选、订阅分组和 IP 保护三条路径互不覆盖。 */
class RoutingPolicyTest {
    private val raw = """
        proxies:
          - { name: A, type: http, server: 127.0.0.1, port: 18181 }
        proxy-providers:
          More:
            type: inline
            payload:
              - { name: B, type: socks5, server: 127.0.0.1, port: 18182 }
          External: {type: http, url: https://example.invalid/ignored }
        proxy-groups:
          - { name: Exit, type: select, proxies: [Auto, B, DIRECT] }
          - { name: Auto, type: url-test, proxies: [A], use: [More], interval: 1, url: https://example.invalid/ignored }
          - { name: LoopA, type: select, proxies: [LoopB] }
          - { name: LoopB, type: select, proxies: [LoopA] }
        rule-providers:
          Local:
            type: inline
            behavior: domain
            payload: ['+.example.org',www.example.net]
        rules:
          - PROCESS-NAME,app,DIRECT
          - RULE-SET,Local,Exit
          - IP-CIDR6,2001:db8::/32,REJECT,no-resolve
          - DOMAIN,direct.example.org,DIRECT
          - MATCH,B
        dns:
          fake-ip-filter: ['+.example.org','*.lan','RULE-SET,remote']
        script: bad
        external-controller: 0.0.0.0:9090
    """.trimIndent()
    private val profile=Subscription.parse(raw,"本地","",false)

    /** 组内联成员按依赖拓扑排序，远程集合和环路有说明，默认不启用订阅策略。 */
    @Test fun inlineRules() {
        val policy=profile.policy
        assertEquals(listOf("A","B"),profile.nodes.map { it.name })
        assertEquals(listOf("Auto","Exit"),policy.groups.map { it.name })
        assertEquals(300,policy.groups.first().interval)
        assertEquals(listOf("A","B"),policy.groups.first().members)
        assertTrue(profile.warnings.any { it.contains("PROCESS-NAME") })
        assertTrue(profile.warnings.any { it.contains("外部节点") })
        assertTrue(profile.warnings.any { it.contains("2 个策略组") })
        assertEquals(3,policy.targets.size)
        val base=coreConfig(profile,Prefs(),true)
        assertFalse(base.has("external-controller"))
        assertEquals(1,base.getJSONArray("proxy-groups").length())
        assertTrue("DOMAIN-SUFFIX,example.org,GLOBAL" in profile.rules)
        assertEquals("MATCH,GLOBAL",profile.rules.last())
        assertTrue("IP-CIDR6,2001:db8::/32,REJECT,no-resolve" in profile.rules)
        assertEquals(listOf("+.example.org","*.lan"),base.getJSONObject("dns").getJSONArray("fake-ip-filter").strings())
    }

    /** 展示顺序不受拓扑排序影响，同一组内节点只出现一次。组间沿用同一节点实例。 */
    @Test fun sectionsAndSearch() {
        val other = Subscription.parse("http://127.0.0.1:18183#首尔%2001","测试","",false).current
        val p=profile.copy(nodes=profile.nodes+other)
        val sections=p.sections()
        assertEquals(listOf("Exit","Auto","未分组"),sections.map { it.title })
        assertEquals(listOf("A","B"),sections.first().nodes.map { it.name })
        assertSame(sections[0].nodes[1],sections[1].nodes[1])
        assertEquals(listOf(other),sections.last().nodes)
        assertEquals(listOf("Auto"),sections.searchSections(" auTO ").map { it.title })
        assertEquals(listOf("B","B"),sections.searchSections("B").flatMap { it.nodes }.map { it.name })
        assertEquals(listOf(other),sections.searchSections("kr").flatMap { it.nodes })
        assertTrue(sections.searchSections("DIRECT").isEmpty())
        assertTrue(p.copy(policy=RoutingPolicy()).sections().isEmpty())
        val stored=decodeVault(Vault(listOf(p),p.id).encode()).current!!
        assertEquals(sections,stored.sections())
    }

    /** 常见地区筛选、协议排除、自动导入和节点集合的边界与内核声明保持一致。 */
    @Test fun regionAndProtocolFilters() {
        val input="""
            proxies:
              - {name: JP 02, type: http, server: example.org, port: 1212}
              - {name: JP 01, type: socks5, server: example.org, port: 1213}
              - {name: 台湾, type: http, server: example.org, port: 1214}
              - {name: 香港, type: http, server: example.org, port: 1215}
            proxy-providers:
              Source:
                type: inline
                payload:
                  - { name: JP 03, type: http, server: example.org, port: 1216 }
                  - { name: 香港备用, type: socks5, server: example.org, port: 1217 }
            proxy-groups:
              - {name: 日本, type: url-test, include-all: true, filter: '(?i)^jp', exclude-filter: '02'}
              - {name: 端口, type: select, include-all-proxies: true, filter: 'JP', default-selected: JP 02, disable-udp: true}
              - {name: 香港组, type: fallback, include-all: true, filter: '香港|JP', exclude-type: 'Http'}
              - {name: 集合, type: load-balance, include-all-providers: true, filter: '港'}
              - {name: 手选组, type: select, proxies: [日本, DIRECT], use: [Source], filter: 'JP'}
              - {name: 空组, type: select, include-all: true, filter: '巴西'}
              - {name: 无效, type: select, include-all: true, filter: '['}
              - {name: 备用, type: select, include-all: true, filter: '巴西', empty-fallback: 香港}
            rules: [ 'MATCH,手选组' ]
        """.trimIndent()
        val p=Subscription.parse(input,"区域","",false)
        val groups=p.policy.displayGroups.associateBy { it.name }
        assertEquals(listOf("JP 01","JP 03"),groups.getValue("日本").members)
        assertEquals(listOf("JP 01","JP 02"),groups.getValue("端口").members)
        assertEquals(listOf("JP 01","香港备用"),groups.getValue("香港组").members)
        assertEquals(listOf("香港备用"),groups.getValue("集合").members)
        assertEquals(listOf("日本","DIRECT","JP 03"),groups.getValue("手选组").members)
        assertEquals(listOf("香港"),groups.getValue("备用").members)
        assertTrue(p.warnings.any { it.startsWith("2 个策略组") })
        val manual=groups.getValue("端口")
        assertEquals("JP 02",manual.selection(null))
        assertEquals("JP 01",manual.selection("JP 01"))
        assertTrue(manual.config(null,"").getBoolean("disable-udp"))
        assertEquals("JP 02",manual.config(null,"").getJSONArray("proxies").getString(0))
        assertEquals(p,decodeVault(Vault(listOf(p),p.id).encode()).current)
    }

    /** 手选组和全局自动选择的启停仅由当前生效模式决定，后台结果不能覆盖分组。 */
    @Test fun modePriority() {
        val p=profile.copy(policy=profile.policy.copy(enabled=true),autoSelect=true)
        val global=Prefs(mode=Mode.Global)
        val direct=Prefs(mode=Mode.Direct)
        assertTrue(p.usesPolicy(Prefs()))
        assertFalse(p.usesAutomatic(Prefs()))
        assertTrue(p.usesAutomatic(global))
        assertFalse(p.usesAutomatic(direct))
        assertFalse(p.usesPolicy(Prefs(protectIp=true)))
        assertEquals("直连",p.connectionLabel(direct))
        assertEquals("A",p.connectionLabel(global))
        assertEquals("订阅策略 · 按规则分流",p.connectionLabel(Prefs()))
    }

    /** 恢复组名、指定组选择，订阅指定的测试 URL、脚本和控制端口均不会启用。 */
    @Test fun customRouting() {
        val p=profile.copy(policy=profile.policy.copy(enabled=true,choices=mapOf("Exit" to "B")))
        val c=coreConfig(p,Prefs(),true)
        val rules=c.getJSONArray("rules").strings()
        assertTrue("DOMAIN-SUFFIX,example.org,Exit" in rules)
        assertTrue("DOMAIN,www.example.net,Exit" in rules)
        assertTrue("DOMAIN,direct.example.org,DIRECT" in rules)
        assertEquals("MATCH,B",rules.last())
        val groups=c.getJSONArray("proxy-groups")
        assertEquals(3,groups.length())
        assertEquals("B",groups.getJSONObject(2).getJSONArray("proxies").getString(0))
        assertFalse(c.toString().contains("example.invalid"))
        assertTrue(groups.getJSONObject(1).getString("url") in DelayProbe.targets)
        assertEquals(1,coreConfig(p,Prefs(),false).getJSONArray("proxy-groups").length())
        val saved=Vault(listOf(p),p.id)
        assertEquals(saved,decodeVault(saved.encode()))
        assertEquals(p.policy,Subscription.parse(raw,"本地","",false,p).policy)
    }

    /** 保护模式不改变原配置，规则模式保留拒绝动作且无直连，按应用例外暂停。 */
    @Test fun protectedMode() {
        val p=profile.copy(policy=profile.policy.copy(enabled=true))
        for (mode in Mode.entries) {
            val original=Prefs(mode=mode,fakeIp=false,appRouting=AppRouting.legacy(setOf("org.example")))
            val strict=original.copy(protectIp=true)
            val c=coreConfig(p,strict,true)
            assertEquals(if (mode==Mode.Rule) "rule" else "global",c.getString("mode"))
            val rules=c.getJSONArray("rules").strings()
            assertFalse(rules.any { ",DIRECT" in it })
            assertTrue(rules.any { ",REJECT" in it })
            assertEquals(listOf("MATCH,GLOBAL","MATCH,REJECT"),rules.takeLast(2))
            assertEquals(1,c.getJSONArray("proxy-groups").length())
            assertEquals("fake-ip",c.getJSONObject("dns").getString("enhanced-mode"))
            assertFalse(c.getJSONObject("dns").has("fake-ip-filter"))
            assertEquals(AppMode.All,strict.effectiveApps.mode)
            assertTrue(strict.effectiveApps.selectedPackages().isEmpty())
            assertEquals(original,strict.copy(protectIp=false))
            assertTrue(coreConfig(p,original,true).getJSONArray("rules").strings().any { ",DIRECT" in it })
        }
    }

    /** 初次择优、阈值去抖、失败切走、全部不可用与部分样本。 */
    @Test fun automatic() {
        assertEquals("B",AutomaticChoice.best(profile,mapOf("A" to 120,"B" to 119),true))
        assertEquals("A",AutomaticChoice.best(profile,mapOf("A" to 120,"B" to 71)))
        assertEquals("B",AutomaticChoice.best(profile,mapOf("A" to 120,"B" to 70)))
        assertEquals("B",AutomaticChoice.best(profile,mapOf("A" to TIMEOUT,"B" to 999)))
        assertNull(AutomaticChoice.best(profile,mapOf("A" to TIMEOUT,"B" to CONNECTION_FAILED,"C" to 1)))
        val p=profile.copy(nodes=List(155) { Node("N$it","{}") },selected="N3")
        val checked = (0..2).flatMap { i -> AutomaticChoice.batch(p,i).also { assertTrue(p.current in it && it.size==64) } }
        assertEquals(155,checked.distinct().size)
    }

    /** 控制器失败、返回状态不符和超时不能显示为同一原因。 */
    @Test fun failures() = runBlocking {
        assertEquals("连接失败",latencyValue(DelayProbe.measure { _,_ -> throw ControllerException(503) }))
        assertEquals("超时",latencyValue(DelayProbe.measure { _,_ -> throw ControllerException(504) }))
        assertEquals("检测失败",latencyValue(DelayProbe.measure { _,_ -> INVALID_RESPONSE }))
    }

    /** 只补测零星失败，整批不可用时不再延长一轮等待。 */
    @Test fun retryLimit() {
        val few=mapOf("A" to 120,"B" to TIMEOUT)
        assertEquals(listOf("B"),AutomaticChoice.retries(profile.nodes,few).map { it.name })
        val original=profile.copy(nodeDns=mapOf("example.org" to listOf("223.5.5.5")),autoSelect=true)
        val probe=AutomaticChoice.probeProfile(original,AutomaticChoice.retries(original.nodes,few))
        assertEquals(listOf("B"),probe.nodes.map { it.name })
        assertEquals("B",probe.selected)
        assertEquals("A",original.selected)
        assertEquals(original.nodeDns,probe.nodeDns)
        assertTrue(probe.policy.groups.isEmpty())
        assertFalse(probe.autoSelect)
        assertEquals("B",coreConfig(probe,Prefs(),false).getJSONArray("proxies").getJSONObject(0).getString("name"))
        assertTrue(AutomaticChoice.retries(profile.nodes,mapOf("A" to TIMEOUT,"B" to CONNECTION_FAILED)).isEmpty())
        assertTrue(AutomaticChoice.retries(profile.nodes,mapOf("A" to 90,"B" to 111)).isEmpty())
    }

    /** 常见 YAML 模板展开后可复用，循环引用不能绕过体积限制。 */
    @Test fun aliasBounds() {
        val merged = """
            base: &common { type: http, server: example.org, port: 8443 }
            proxies:
              - { <<: *common, name: first }
              - { <<: *common, name: second }
        """.trimIndent()
        val p = Subscription.parse(merged,"配置","",false)
        assertEquals(2,p.nodes.size)
        val cycle = "loop: &self [*self]\nproxies: [{name: A, type: http, server: example.org, port: 8080}]"
        assertTrue(runCatching { Subscription.parse(cycle,"配置","",false) }.isFailure)
        val lines = "http://example.org:8080#A\nsocks://example.net:1080#A"
        assertEquals(listOf("A","A (2)"),Subscription.parse(lines,"配置","",false).nodes.map { it.name })
    }
}
