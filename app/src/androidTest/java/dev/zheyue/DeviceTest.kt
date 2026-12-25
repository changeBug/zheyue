package dev.zheyue

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.VpnService
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import dev.zheyue.data.*
import dev.zheyue.engine.TunnelService
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket

class DeviceTest {
    private val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Zheyue
    private val store = app.store

    /** 取系统实际生成的图标，确认在系统蒙版下的轮廓。 */
    @Test fun icon() {
        val drawable = app.packageManager.getApplicationIcon(app.packageName)
        val image = Bitmap.createBitmap(432,432,Bitmap.Config.ARGB_8888)
        drawable.setBounds(0,0,432,432)
        drawable.draw(Canvas(image))
        app.filesDir.resolve("icon.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG,100,it) }
    }

    /** 测试数据只保存在隔离测试包的 Keystore 中。 */
    @Test fun seed() = runBlocking(Dispatchers.IO) {
        check(app.packageName == "dev.zheyue.lab")
        store.ready.await()
        val p = Fixture.profile()
        val data = Vault(listOf(p.copy(favorites=setOf(p.selected))),p.id)
        Storage(app).write(data)
        assertEquals(data,Storage(app).read())
        store.vault.value = data
    }

    /** 打开标准 Android VPN 确认界面，由用户批准。 */
    @Test fun consent() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { it.connect() }
            runBlocking { withTimeout(180000) { store.session.first { it.phase == Phase.Running } } }
            TunnelService.request(app,false)
            runBlocking { withTimeout(8000) { store.session.first { it.phase == Phase.Idle } } }
        }
    }

    /** 要求真实网卡、独立测试 UID、HTTP CONNECT、双向数据及连接统计都成功。 */
    @Test fun roundTrip() = runBlocking(Dispatchers.IO) {
        check(app.packageName == "dev.zheyue.lab" && VpnService.prepare(app) == null)
        store.ready.await()
        store.preference { it.copy(mode=Mode.Rule) }
        check(store.vault.value.current!!.url.isBlank())
        // 此用例的本地代理只接受一次连接，独占它来核对指定的双向数据。
        store.allowWidgetProbes = false
        store.diagnostic = { android.util.Log.i("LabTun",it) }
        val port = org.json.JSONObject(store.vault.value.current!!.current.config).getInt("port")
        ServerSocket(port,1,InetAddress.getByName("127.0.0.1")).use { listener ->
            listener.soTimeout = 12000
            try {
                foreground()
                TunnelService.request(app,true)
                check(withTimeoutOrNull(8500) { store.session.first { it.phase == Phase.Running } } != null) { store.notice.value?.text ?: "服务未就绪" }
                launchProbe(false)
                listener.accept().use { peer ->
                    peer.soTimeout = 6500
                    val input = peer.getInputStream().bufferedReader()
                    val output = peer.getOutputStream()
                    assertTrue(input.readLine().startsWith("CONNECT 192.0.2.8:443"))
                    while (!input.readLine().isNullOrEmpty()) Unit
                    output.write("HTTP/1.1 200 Connection Established\r\n\r\n".toByteArray())
                    assertEquals("ZHEYUE TEST",input.readLine())
                    output.write("OK\n".toByteArray())
                    assertEquals("ROUNDTRIP",input.readLine())
                    val s = withTimeout(4000) { store.session.first { it.flows.isNotEmpty() && it.up > 0 && it.down > 0 } }
                    assertEquals("192.0.2.8",s.flows.first().host)
                    store.live!!.api.disconnect(s.flows.first().id)
                    assertNull(input.readLine())
                }
            } finally {
                store.allowWidgetProbes = true
                TunnelService.request(app,false)
                withTimeout(8000) { store.session.first { it.phase == Phase.Idle } }
            }
        }
        Unit
    }
}
