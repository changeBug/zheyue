package dev.zheyue

import androidx.test.platform.app.InstrumentationRegistry
import dev.zheyue.data.*
import dev.zheyue.engine.Core
import kotlinx.coroutines.*
import org.junit.Test
import org.junit.Assume
import java.io.File

class SubscriptionTest {
    /** 地址由测试运行时传入，校验结果只保留计数和延迟。 */
    @Test fun actual() = runBlocking(Dispatchers.IO) {
        val url = InstrumentationRegistry.getArguments().getString("source")
        Assume.assumeTrue(url != null)
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Zheyue
        val store = app.store
        store.ready.await()
        val prev = store.vault.value.profiles.firstOrNull { it.url==url }
        try { store.import("个人线路",url!!,false,old=prev) }
        catch (e: InputError) { throw e }
        catch (e: Exception) { error("下载失败 " + e.javaClass.simpleName) }
        val data = store.vault.value.profiles.first { it.url==url }
        check(data.nodes.isNotEmpty() && data.rules.any { it.startsWith("GEOIP,") })
        store.changeProfile(data.id).join()
        val results = Core(app,File(app.filesDir,"test")).use { core ->
            core.start(data,store.prefs.value)
            coroutineScope {
                data.nodes.map { n -> async { runCatching { core.api.delayMs(n.name) }.getOrDefault(-1) } }.awaitAll()
            }
        }
        android.util.Log.i("LabResult","Count ${data.nodes.size} GEOIP ok; delay ms $results")
        val fastest = results.withIndex().filter { it.value>0 }.minByOrNull { it.value } ?: error("全部节点未通过 HTTPS 204 测试")
        store.choose(data.nodes[fastest.index].name).join()
        check(store.vault.value.current?.selected==data.nodes[fastest.index].name)
    }
}
