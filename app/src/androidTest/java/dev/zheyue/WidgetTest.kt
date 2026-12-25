package dev.zheyue

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.Intent
import android.net.VpnService
import androidx.test.platform.app.InstrumentationRegistry
import dev.zheyue.data.Phase
import dev.zheyue.engine.TunnelService
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.Test
import org.junit.Assert.*

class WidgetTest {
    /** 点击后立即取消，即使内核尚未启动也应释放服务，下一次连接仍可用。 */
    @Test fun cancelDuringStartup() = runBlocking {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Zheyue
        check(app.packageName == "dev.zheyue.lab")
        val screen = foreground()
        app.store.ready.await()
        assertNull(VpnService.prepare(app))
        app.store.diagnostic = { android.util.Log.i("LabCancel",it) }
        try {
            repeat(3) {
                TunnelService.request(screen,true)
                withTimeout(5000) { app.store.session.first { it.phase != Phase.Idle } }
                TunnelService.request(screen,false)
                withTimeout(6000) { app.store.session.first { it.phase == Phase.Idle } }
                assertNull(app.store.live)
            }
            TunnelService.request(screen,true)
            val state = withTimeoutOrNull(15000) { app.store.session.first { it.phase == Phase.Running } }
            check(state != null) { "重连未就绪，阶段 ${app.store.session.value.phase}，提示 ${app.store.notice.value?.text}" }
            assertTrue(app.store.live?.alive() == true)
        } finally {
            app.store.diagnostic = null
            TunnelService.request(screen,false)
            withTimeout(6000) { app.store.session.first { it.phase == Phase.Idle } }
        }
        Unit
    }

    /** 使用组件同一入口验证两次点击分别建立和释放 VPN。 */
    @Test fun toggle() = runBlocking {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Zheyue
        check(ctx.packageName=="dev.zheyue.lab")
        val screen = foreground()
        ctx.store.ready.await()
        assertNotNull(ctx.store.vault.value.current)
        assertNull(VpnService.prepare(ctx))
        val wm = ctx.getSystemService(AppWidgetManager::class.java)
        android.util.Log.i("LabWidget","pinSupported ${wm.isRequestPinAppWidgetSupported}")
        val action = PendingIntent.getActivity(ctx,42,Intent(ctx,WidgetActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        try {
            action.send(screen,0,null)
            withTimeout(8500) { ctx.store.session.first { it.phase==Phase.Running } }
            delay(750)
            assertTrue(ctx.store.live?.alive()==true)
            action.send(screen,0,null)
            withTimeout(6000) { ctx.store.session.first { it.phase==Phase.Idle } }
            assertNull(ctx.store.live)
        } finally {
            if (ctx.store.session.value.phase != Phase.Idle) TunnelService.request(ctx,false)
        }
        Unit
    }
}
