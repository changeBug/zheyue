package dev.zheyue

import androidx.test.platform.app.InstrumentationRegistry
import dev.zheyue.data.*
import dev.zheyue.engine.Core
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

/** 数据仅存在于测试 APK，全部指向本机回环测试服务。 */
object Fixture {
    val names = listOf("东京 01","大阪 02","新加坡 01","新加坡 02","首尔 01","洛杉矶 01","伦敦 01")
    /** 提供与基准图同名的节点，让测试不依赖个人订阅。 */
    fun profile() = Subscription.parse("proxies:\n" + names.mapIndexed { index, name ->
        "  - { name: '$name', type: http, server: 127.0.0.1, port: ${21341+index} }"
    }.joinToString("\n"),"个人线路","",false)
}

class CoreTest {
    /** 验证实际二进制及其控制接口；不创建 VPN，也不发往外部网络。 */
    @Test fun controlPlane() = runBlocking(Dispatchers.IO) {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val p = Fixture.profile()
        Core(app,app.filesDir.resolve("check")) { android.util.Log.i("LabCore",it) }.use { core ->
            core.start(p,Prefs())
            assertTrue(core.alive())
            assertTrue(core.api.call("/configs").getBoolean("unified-delay"))
            // 精确比较运行中内核的版本，避免将前缀相同的其他版本视作匹配。
            val runningVersion = core.api.call("/version").getString("version")
            assertEquals("v${BuildConfig.MIHOMO}", runningVersion)
            android.util.Log.i("LabCore", "Mihomo $runningVersion")
            core.api.select("大阪 02")
            core.api.mode(Mode.Global)
            assertEquals("global",core.api.call("/configs").getString("mode").lowercase())
            assertEquals(0L,core.api.snapshot().down)
        }
    }
}
