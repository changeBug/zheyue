package dev.zheyue

import dev.zheyue.data.*
import dev.zheyue.engine.DelayProbe
import dev.zheyue.engine.coreConfig
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

/** 所有站点结果由本地假数据给出，确保异常和失败分支可以稳定复现。 */
class DelayProbeTest {
    private val profile = Subscription.parse(
        "unified-delay: false\nproxies:\n  - { name: A, type: http, server: example.org, port: 443 }",
        "测试","https://example.org/sub",true
    )

    /** 手动测速和已连接内核采用相同的计时口径，外部订阅没有权限覆盖。 */
    @Test fun unifiedInBothCores() {
        for (tun in listOf(false,true)) assertTrue(coreConfig(profile,Prefs(),tun).getBoolean("unified-delay"))
        assertEquals(DelayProbe.targets.size,DelayProbe.targets.toSet().size)
        assertTrue(DelayProbe.targets.size >= 4 && DelayProbe.targets.all { it.startsWith("https://") })
    }

    /** 首站成功只发一站，优先保留首个有效结果，包括真实的高延迟。 */
    @Test fun firstSuccessWins() = runBlocking {
        val calls = mutableListOf<String>()
        val result = DelayProbe.measure { site,_ -> calls += site; if (calls.size == 1) 777 else 40 }
        assertEquals(777,result)
        assertEquals(DelayProbe.targets.take(1),calls)
    }

    /** 逐一检查不可达、错误响应和无效数值都能回退，失败站的时间不加进最终数值。 */
    @Test fun recoversAtEachPosition() = runBlocking {
        for (i in DelayProbe.targets.indices) {
            val calls = mutableListOf<String>()
            val ms = DelayProbe.measure { url,timeout ->
                assertTrue(timeout in 1..4500)
                calls += url
                when {
                    url == DelayProbe.targets[i] -> 219
                    calls.size == 1 -> throw IOException("模拟超时")
                    calls.size == 2 -> -1
                    else -> 0
                }
            }
            assertEquals(219,ms)
            assertEquals(DelayProbe.targets.take(i+1),calls)
        }
        assertEquals(-1,DelayProbe.measure { _,_ -> throw IOException() })
    }

    /** 用户取消后不会继续探测下一个站点。 */
    @Test fun cancellationPropagates() = runBlocking {
        val ready = CompletableDeferred<Unit>()
        var calls = 0
        val task = launch {
            DelayProbe.measure { _,_ -> calls++; ready.complete(Unit); awaitCancellation() }
        }
        ready.await()
        task.cancelAndJoin()
        assertEquals(1,calls)
    }

    /** 响应不符合预期、过期、来自其他站点时，主接口给出的正数也不能采纳。 */
    @Test fun independentHistory() {
        val site = DelayProbe.targets.first()
        val state = JSONObject().put("alive",true)
            .put("history",JSONArray().put(JSONObject().put("delay",35)).put(JSONObject().put("delay",201)))
        val data = JSONObject().put("extra",JSONObject().put(site,state))
        assertEquals(201,DelayProbe.verifiedDelay(data,site,201))
        assertEquals(-1,DelayProbe.verifiedDelay(data,site,35))
        assertEquals(-1,DelayProbe.verifiedDelay(data,DelayProbe.targets.last(),201))
        state.put("alive",false)
        assertEquals(-1,DelayProbe.verifiedDelay(data,site,201))
        assertEquals(-1,DelayProbe.verifiedDelay(JSONObject(),site,201))
    }

    /** 只丢弃旧口径的延迟；原有订阅、配置、收藏和新缓存可以原样恢复。 */
    @Test fun upgradeKeepsProfile() {
        val original = profile.copy(favorites=setOf(profile.selected))
        val cached = original.copy(measurements=mapOf(original.selected to LatencySample(865,5000)))
        val vault = Vault(listOf(cached),cached.id)
        assertEquals(vault,decodeVault(vault.encode()))
        val old = JSONObject(vault.encode().decodeToString())
        old.remove("delayMethod")
        assertEquals(original,decodeVault(old.toString().toByteArray()).current)
        old.put("delayMethod","future")
        assertEquals(original,decodeVault(old.toString().toByteArray()).current)
    }
}
