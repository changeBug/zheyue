package dev.zheyue

import android.app.Instrumentation
import android.os.Bundle
import androidx.test.platform.app.InstrumentationRegistry
import dev.zheyue.data.*
import dev.zheyue.engine.*
import kotlinx.coroutines.*
import org.json.JSONObject
import okhttp3.HttpUrl.Companion.toHttpUrl
import android.net.ConnectivityManager
import java.net.Inet6Address
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

/** 对照订阅只通过一次性实验包私有输入提供，既不输出原始异常，也不接管手机网络。 */
class ProviderCheckTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val ctx = instrumentation.targetContext
    private val options = InstrumentationRegistry.getArguments()

    /** 只上报脱敏统计、协议和状态码。 */
    private fun report(text: String) {
        instrumentation.sendStatus(0, Bundle().apply {
            putString(Instrumentation.REPORT_KEY_STREAMRESULT,"\n$text\n")
        })
    }

    /** 所有异常转换为预设类别，不把可能携带地址的异常文本写入报告。 */
    private fun category(e: Exception): String {
        val m = e.message.orEmpty()
        return if (m.matches(Regex("本机内核返回 [0-9]{3}"))) m.takeLast(3)
        else e.javaClass.simpleName
    }

    /** 读取用完即删的私有地址，只在 RAM 中保留节点，禁止对个人包执行。 */
    private fun load(): Profile {
        check(ctx.packageName == "dev.zheyue.lab")
        val f = ctx.cacheDir.resolve("subscription-check")
        assumeTrue(f.isFile)
        val url = try { f.readText().trim() } finally { f.delete() }
        val data = try { Subscription.fetch(url) }
        catch (e: Exception) { error("下载异常 ${category(e)}") }
        return try { Subscription.parse(data.body,"诊断",url,false,usage=data.usage).also { p ->
            report("套餐 ${p.usage?.summary()} 剩余=${p.usage?.remainingText} 有到期日=${p.usage?.expiryDate()!=null}")
            report("专用 DNS 对应节点=${p.nodes.count { JSONObject(it.config).optString("server") in p.nodeDns }}")
        } }
        catch (e: Exception) { error("解析异常 ${category(e)}") }
    }

    /** 检查默认物理网络是否有全局 IPv6 和路由，不记录接口、地址或域名。 */
    private fun networkSummary() {
        val cm = ctx.getSystemService(ConnectivityManager::class.java)
        val network = cm.activeNetwork ?: return
        val link = cm.getLinkProperties(network) ?: return
        val v6 = link.linkAddresses.any { it.address is Inet6Address && !it.address.isLinkLocalAddress }
        val route = link.routes.any { it.isDefaultRoute && it.destination.address is Inet6Address }
        report("默认网络 IPv6=$v6 默认路由=$route")
    }

    /** 通过同一内核查询代理服务器的 A 与 AAAA 记录，只输出有效答案计数。 */
    private fun answers(core: Core, node: Node, kind: String): Int {
        val domain = JSONObject(node.config).getString("server")
        val q = "http://localhost/dns/query".toHttpUrl().newBuilder()
            .addQueryParameter("name",domain).addQueryParameter("type",kind).build()
        val result = core.api.call(q.encodedPath+"?"+q.encodedQuery,timeout=5000)
        val rr = result.optJSONArray("Answer") ?: return 0
        return (0 until rr.length()).count { rr.getJSONObject(it).optInt("type")==if (kind=="A") 1 else 28 }
    }

    /** 只修改该实验内核的出站地址族偏好，不影响设备 VPN 或个人配置。 */
    @Test fun compareTransport() = runBlocking(Dispatchers.IO) {
        val p = load()
        networkSummary()
        val subset = p.nodes.groupBy { JSONObject(it.config).getString("type") }.values
            .flatMap { group -> listOf(group.first(),group[group.size/2]) }
        val basic = p.copy(nodes=subset,selected=subset.first().name,nodeDns=emptyMap())
        for (variant in listOf("v4","dual")) {
            val profile = if (variant=="dual") basic else basic.copy(nodes=subset.map {
                it.copy(config=JSONObject(it.config).put("ip-version","ipv4").toString())
            })
            Core(ctx,ctx.filesDir.resolve("compare-$variant")).use { core ->
                core.start(profile,Prefs())
                run {
                    val config = coreConfig(profile,Prefs(),false).put("ipv6",variant=="dual")
                    config.getJSONObject("dns").put("ipv6",variant=="dual")
                    val payload = config.toString().replace("\\/","/")
                    core.api.call("/configs?force=true","PUT",JSONObject().put("payload",payload))
                }
                report("模式=$variant 内核 IPv6=${core.api.call("/configs").getBoolean("ipv6")}")
                coroutineScope {
                    subset.map { node -> async {
                        val a = runCatching { answers(core,node,"A") }.getOrDefault(-1)
                        val aaaa = runCatching { answers(core,node,"AAAA") }.getOrDefault(-1)
                        val r = try { core.api.delayAt(node.name,DelayProbe.targets.first(),5500).toString() }
                            catch (e: Exception) { "err-"+category(e) }
                        report("$variant #${p.nodes.indexOf(node)+1} ${JSONObject(node.config).getString("type")} A=$a AAAA=$aaaa delay=$r")
                    } }.awaitAll()
                }
            }
        }
        Unit
    }

    /** 采样每种协议的代表节点，核对名称编码、状态码和端到端延迟，full 参数可执行整份测速。 */
    @Test fun checkRoutes() = runBlocking(Dispatchers.IO) {
        val fetched = load()
        val p = if (options.getString("plain")=="1") fetched.copy(nodeDns=emptyMap()) else fetched
        report("专用解析数=${p.nodeDns.size}")
        val byProtocol = p.nodes.groupBy { JSONObject(it.config).getString("type") }
        report("节点数=${p.nodes.size} 协议分布=${byProtocol.mapValues { it.value.size }}")
        for ((type,nodes) in byProtocol) {
            val first = JSONObject(nodes.first().config)
            val allowed = listOf("sni","skip-cert-verify","alpn","ports","obfs","udp","client-fingerprint","token","uuid","password","servername","ip-version","tls","network","packet-encoding","congestion-controller","udp-relay-mode","disable-sni","fingerprint")
            val domains = nodes.map { JSONObject(it.config).getString("server") }
            val controls = nodes.count { node -> listOf("+","/","%","?","#","&").any { it in node.name } }
            report("$type 服务器数量=${domains.distinct().size} 域名数=${domains.count { !it.contains(':') && it.any(Char::isLetter) }} 名含特殊字符=$controls 字段=${allowed.filter(first::has)}")
        }
        val core = Core(ctx,ctx.filesDir.resolve("provider-test"))
        core.use {
            try { core.start(p,Prefs()) }
            catch (e: Exception) { error("内核异常 ${category(e)}") }
            val indices = options.getString("indices").orEmpty().split(',').mapNotNull { it.toIntOrNull() }.toSet()
            val subset = when {
                indices.isNotEmpty() -> p.nodes.filterIndexed { i,_ -> i+1 in indices }
                options.getString("full")=="1" -> p.nodes
                else -> byProtocol.values.flatMap { it.take(2) + it.takeLast(1) }.distinct()
            }
            val queue = java.util.concurrent.ConcurrentLinkedQueue(subset)
            val good = AtomicInteger()
            coroutineScope {
                repeat(4) {
                    launch {
                        while (isActive) {
                            val n = queue.poll() ?: break
                            val row = JSONObject(n.config)
                            val failures = mutableListOf<String>()
                            val start = android.os.SystemClock.elapsedRealtime()
                            val ms = DelayProbe.measure { target,timeout ->
                                try {
                                    val result = core.api.delayAt(n.name,target,timeout)
                                    if (result <= 0) failures.add("status")
                                    result
                                } catch (e: CancellationException) { throw e }
                                catch (e: Exception) { failures.add(category(e)); -1 }
                            }
                            if (ms>0) good.incrementAndGet()
                            val used = android.os.SystemClock.elapsedRealtime()-start
                            report("${p.nodes.indexOf(n)+1} ${row.getString("type")} delay=$ms total=$used errors=$failures")
                        }
                    }
                }
            }
            report("成功数=${good.get()}/${subset.size}")
        }
        Unit
    }

    /** 走应用真实的测速、刷新和自动选择路径，只报告统计。测试后恢复之前的实验数据。 */
    @Test fun productionPath() = runBlocking(Dispatchers.IO) {
        val source=load()
        val store=(ctx.applicationContext as Zheyue).store
        store.ready.await()
        val original=store.vault.value
        val p=source.copy(usage=null,schedule=UpdateSchedule.manual)
        val oldPrefs=store.prefs.value
        val disk=Storage(ctx)
        try {
            store.prefs.value=Prefs()
            store.vault.value=Vault(listOf(p),p.id)
            store.delays.value=emptyMap()
            val before=store.vault.value.current!!
            store.refreshPlan(p.id).join()
            val plan=store.vault.value.current!!
            check(plan.copy(usage=null)==before && plan.usage?.remainingText!=null)
            report("独立刷新成功，节点与选择保持不变。组数=${p.policy.groups.size} 路由数=${p.rules.size} 有分组路由=${p.policy.targets.size} 说明=${p.warnings.size}")
            store.automatic(p.id,true).join()
            val complete=withTimeoutOrNull(175000) {
                while (store.isTesting || store.delays.value.size < p.nodes.size) delay(200)
                true
            }
            check(complete==true)
            val current=store.vault.value.current!!
            val samples=store.delays.value
            val successful=samples.values.filter { it>0 }
            check(successful.isNotEmpty() && samples[current.selected]==successful.minOrNull())
            check(disk.read()==store.vault.value)
            val failed=p.nodes.mapIndexedNotNull { i,node -> if ((samples[node.name] ?: 0)<1) i+1 else null }
            report("真实自动选择 ${successful.size}/${samples.size} 最低=${successful.minOrNull()} 中位=${successful.sorted()[successful.size/2]} 失败序号=$failed")
            val fallback=p.nodes.first { it.name!=current.selected && samples.getValue(it.name)>0 }
            store.choose(fallback.name,expected=p.id).join()
            check(!store.vault.value.current!!.autoSelect && store.vault.value.current!!.selected==fallback.name)
            report("手选已退出自动选择，加密存取核对通过")
            // 用正式的策略内容核对内核路由和组成员，移除虚拟网卡配置，不改变手机的网络授权。
            if (p.policy.groups.isNotEmpty()) Core(ctx,ctx.filesDir.resolve("provider-groups")).use { core ->
                core.start(p,Prefs())
                val full=coreConfig(p.copy(policy=p.policy.copy(enabled=true)),Prefs(),true)
                full.remove("tun")
                val payload=full.toString().replace("\\/","/")
                core.api.call("/configs?force=false","PUT",JSONObject().put("payload",payload),timeout=12000)
                val actual=core.api.call("/proxies").getJSONObject("proxies")
                val groups=p.policy.groups.count { actual.has(it.name) }
                val count=core.api.call("/rules").getJSONArray("rules").length()
                report("内核实际加载策略组 $groups/${p.policy.groups.size} 路由 $count/${p.rules.size}")
                check(groups==p.policy.groups.size && count==p.rules.size)
            }
        } finally {
            store.cancelAutomatic()
            store.prefs.value=oldPrefs
            store.vault.value=original
            disk.write(original)
            store.delays.value=original.current?.recentDelays().orEmpty()
            store.notice.value=null
        }
        Unit
    }
}
