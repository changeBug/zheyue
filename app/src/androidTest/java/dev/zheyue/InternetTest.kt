package dev.zheyue

import android.content.Intent
import android.net.VpnService
import android.os.Bundle
import android.os.ResultReceiver
import androidx.test.platform.app.InstrumentationRegistry
import dev.zheyue.data.*
import dev.zheyue.engine.TunnelService
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.*
import org.junit.Assert.*

class InternetTest {
    /** 核对外部测试应用收到 HTTPS 204 且内核路由链确实命中本次导入的出口。 */
    @Test fun routed() = runBlocking(Dispatchers.IO) {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Zheyue
        check(app.packageName == "dev.zheyue.lab" && VpnService.prepare(app) == null)
        val store = app.store
        store.ready.await()
        val profile = store.vault.value.current
        Assume.assumeTrue(profile!=null && profile.url.isNotBlank())
        val overseas = InstrumentationRegistry.getArguments().getString("overseas")=="true"
        val routeMode = if (InstrumentationRegistry.getArguments().getString("global")=="true") Mode.Global else Mode.Rule
        store.preference { it.copy(mode=routeMode) }
        store.diagnostic = { line ->
            // 真实订阅调试只记录固定状态，不打印内核原文。
            val status = listOf("Tun adapter listening","child status","panic:","fatal error","shutting down",
                "network is unreachable","timeout","connection refused","no such host","lookup failed")
                .firstOrNull { line.contains(it) }
            if (status!=null) android.util.Log.i("LabResult",status)
        }
        val result = CompletableDeferred<Int>()
        val receiver = object: android.content.BroadcastReceiver() {
            /** 接收探针的 HTTP 状态码。 */
            override fun onReceive(ctx: android.content.Context, intent: Intent) {
                result.complete(intent.getIntExtra("status",-3))
            }
        }
        androidx.core.content.ContextCompat.registerReceiver(app,receiver,android.content.IntentFilter("dev.zheyue.lab.RESULT"),androidx.core.content.ContextCompat.RECEIVER_EXPORTED)
        try {
            foreground()
            TunnelService.request(app,true)
            check(withTimeoutOrNull(10000) { store.session.first { it.phase==Phase.Running } } != null) {
                store.notice.value?.text ?: "VPN 未就绪"
            }
            val probe = launch { launchProbe(true,overseas) }
            var matched = false
            var direct = false
            var rule = ""
            var attributed = false
            withTimeout(26000) {
                do {
                    val flow = store.live!!.api.snapshot().flows.firstOrNull { it.host.contains(if (overseas) "github.com" else "gstatic") }
                    if (flow != null) {
                        matched = matched || flow.node == profile!!.selected
                        direct = direct || flow.node=="DIRECT"
                        rule=flow.rule
                        attributed = attributed || flow.app.isNotEmpty()
                    }
                    delay(100)
                } while (!result.isCompleted)
            }
            probe.join()
            delay(1100)
            val s = store.session.value
            android.util.Log.i("LabResult","$routeMode status ${result.await()} attributed $attributed selected $matched direct $direct rule $rule rx ${s.down} tx ${s.up}")
            assertEquals(if (overseas) 200 else 204,result.await())
            if (routeMode == Mode.Global || overseas) assertTrue("未记录代理节点",matched)
            else assertTrue("未记录规则路由",matched || direct && rule=="GeoIP")
            assertTrue(s.up>0 && s.down>0)
        } finally {
            app.unregisterReceiver(receiver)
            TunnelService.request(app,false)
            withTimeout(10000) { store.session.first { it.phase == Phase.Idle } }
        }
        Unit
    }
}
