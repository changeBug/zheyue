package dev.zheyue

import android.app.Instrumentation
import android.os.Bundle
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import dev.zheyue.data.Prefs
import dev.zheyue.data.Profile
import dev.zheyue.data.Subscription
import dev.zheyue.engine.Core
import dev.zheyue.engine.DelayProbe
import dev.zheyue.engine.coreConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.IOException

/** 在不创建 VPN 的两个独立实验内核里对比同一线路。地址只在运行时传入，不写进配置或报告。 */
class DelayComparisonTest {
    /** 只向仪器调用方返回耗时和测试站序号，不输出订阅地址、节点名或服务器信息。 */
    private fun report(message: String) {
        InstrumentationRegistry.getInstrumentation().sendStatus(0,Bundle().apply {
            putString(Instrumentation.REPORT_KEY_STREAMRESULT,"\n$message\n")
        })
    }

    /** 入口只允许使用实验包，不向个人版读取或写入任何内容。 */
    private fun selectedProfile(): Profile {
        val args = InstrumentationRegistry.getArguments()
        val url = args.getString("source")
        assumeTrue(!url.isNullOrEmpty())
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        check(app.packageName == "dev.zheyue.lab")
        val data = try {
            Subscription.parse(Subscription.download(url!!),"对照测试","",false)
        } catch (e: Exception) { error("测试配置未就绪 " + e.javaClass.simpleName) }
        val index = (args.getString("index")?.toIntOrNull() ?: 1)-1
        return data.copy(selected=data.nodes[index].name)
    }

    /** 模拟前序站点均失败，后续站点使用真实连接、生产超时预算和内核的 204 校验。 */
    @Test fun fallback() = runBlocking(Dispatchers.IO) {
        val p = selectedProfile()
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        Core(app,app.filesDir.resolve("fallback")).use { core ->
            core.start(p,Prefs())
            val results = mutableListOf<Int>()
            for (skip in DelayProbe.targets.indices) {
                val tried = mutableListOf<String>()
                val result = DelayProbe.measure { site,timeout ->
                    tried += site
                    if (tried.size <= skip) throw IOException("测试预设不可用")
                    core.api.delayAt(p.selected,site,timeout)
                }
                assertEquals(DelayProbe.targets.take(tried.size),tried)
                report("模拟前 $skip 站失败，最后请求站点 ${tried.size}，结果 $result ms")
                results += result
            }
            assertTrue("部分站点未完成 HTTPS 复测",results.all { it > 0 })
        }
        Unit
    }

    /** 比较同一节点、同一目标、同一超时，仅改变 unified-delay，交错顺序减弱网络波动影响。 */
    @Test fun compare() = runBlocking(Dispatchers.IO) {
        val p = selectedProfile()
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val prefs = Prefs()
        Core(app,app.filesDir.resolve("cold")).use { cold ->
            Core(app,app.filesDir.resolve("unified")).use { unified ->
                cold.start(p,prefs)
                unified.start(p,prefs)
                val old = coreConfig(p,prefs,false).put("unified-delay",false).toString().replace("\\/","/")
                cold.api.call("/configs?force=true","PUT",JSONObject().put("payload",old))
                assertFalse(cold.api.call("/configs").getBoolean("unified-delay"))
                assertTrue(unified.api.call("/configs").getBoolean("unified-delay"))
                val primary = DelayProbe.targets.first()
                val gstatic = DelayProbe.targets.single { it.contains("www.gstatic.com/") }
                val sites = listOf(gstatic,primary).distinct()
                for (site in sites) {
                    repeat(5) { round ->
                        val pair = listOf(false,true)
                        for (warm in if (round%2 == 0) pair else pair.reversed()) {
                            val core = if (warm) unified else cold
                            val start = SystemClock.elapsedRealtime()
                            val ms = try { core.api.delayAt(p.selected,site,4500) } catch (_: IOException) { -1 }
                            val total = SystemClock.elapsedRealtime()-start
                            report("站点 ${DelayProbe.targets.indexOf(site)+1} 轮次 ${round+1} 统一 $warm 结果 $ms ms 总耗时 $total ms")
                        }
                    }
                }
                for ((n,target) in DelayProbe.targets.withIndex()) {
                    val delay = try { unified.api.delayAt(p.selected,target,4500) } catch (_: IOException) { -1 }
                    report("站点 ${n+1} 独立核验 $delay ms")
                }
                val measured = unified.api.delayMs(p.selected)
                report("生产逻辑 $measured ms")
                assertTrue("所有测速站均未返回有效结果",measured>0)
            }
        }
        Unit
    }
}
