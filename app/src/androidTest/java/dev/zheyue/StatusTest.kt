package dev.zheyue

import android.app.Notification
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Parcel
import android.os.SystemClock
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import androidx.test.platform.app.InstrumentationRegistry
import dev.zheyue.data.*
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

/** 仅针对独立测试 APK。回环节点和示例套餐不会影响个人版或系统代理。 */
class StatusTest {
    private val inst=InstrumentationRegistry.getInstrumentation()
    private val app=inst.targetContext.applicationContext as Zheyue
    private val gb=1L shl 30
    private val date=LocalDate.of(2027,1,22).atStartOfDay(ZoneId.systemDefault()).toEpochSecond()
    private val usage=SubscriptionUsage(6*gb,60*gb,500*gb,date)
    private val sample=Fixture.profile().copy(usage=usage,url="https://example.invalid/plan")

    /** 实际序列化后在主线程加载展开视图，避免仅检查 Kotlin 对象而遗漏系统远程渲染错误。 */
    @Suppress("DEPRECATION")
    private fun load(info: StatusInfo, small: Boolean=false): View {
        val original=app.status.notification(info)
        val parcel=Parcel.obtain()
        val restored=try {
            original.writeToParcel(parcel,0)
            parcel.setDataPosition(0)
            Notification.CREATOR.createFromParcel(parcel)
        } finally { parcel.recycle() }
        assertEquals(Notification.VISIBILITY_SECRET,restored.visibility)
        val root=(if (small) restored.contentView else restored.bigContentView).apply(app,FrameLayout(app))
        val width=((if (small) 242 else 313)*app.resources.displayMetrics.density).toInt()
        root.measure(View.MeasureSpec.makeMeasureSpec(width,View.MeasureSpec.EXACTLY),View.MeasureSpec.UNSPECIFIED)
        root.layout(0,0,width,root.measuredHeight)
        assertTrue(root.height<=(if (small) 48 else 252)*app.resources.displayMetrics.density+1)
        return root
    }

    /** 只导出本应用的示例内容区域供检查，不读取用户实际的通知面板。 */
    private fun capture(root: View, name: String) {
        val bitmap=Bitmap.createBitmap(root.width,root.height,Bitmap.Config.ARGB_8888)
        val canvas=Canvas(bitmap)
        canvas.drawColor(if (app.resources.configuration.uiMode and 48==32) 0xff23252a.toInt() else 0xffffffff.toInt())
        root.draw(canvas)
        app.filesDir.resolve(name+".png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG,100,it) }
        bitmap.recycle()
    }

    /** 采样图标左侧的实色区，直接核实 Android 跨进程绘制的按钮底色。 */
    private fun assertPowerColor(root: View, button: Int, running: Boolean) {
        val view=root.findViewById<View>(button)
        val pixels=Bitmap.createBitmap(view.width,view.height,Bitmap.Config.ARGB_8888)
        try {
            view.draw(Canvas(pixels))
            val x=if (button==R.id.shade_main) view.width/10 else view.width/4
            val expected=app.getColor(if (running) R.color.shade_active else R.color.shade_neutral)
            assertEquals(expected,pixels.getPixel(x,view.height/2))
        } finally { pixels.recycle() }
    }

    /** 在不同状态下检查真实控件内容、时钟、点击区、空行折叠与系统模板。 */
    @Test fun layouts() {
        check(app.packageName=="dev.zheyue.lab")
        val manager=app.getSystemService(ConnectivityManager::class.java)
        val existing=manager.getNetworkCapabilities(manager.activeNetwork)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
        println("当前默认网络是 VPN = $existing")
        val service=app.packageManager.getServiceInfo(ComponentName(app,VpnTile::class.java),0)
        assertEquals("android.permission.BIND_QUICK_SETTINGS_TILE",service.permission)
        val info=statusInfo(sample,Prefs(),Session(Phase.Running,SystemClock.elapsedRealtime()-5348000),
            mapOf("东京 01" to 38),null,false,null,null)
        inst.runOnMainSync {
            val protectedFlags=Notification.FLAG_ONGOING_EVENT or Notification.FLAG_NO_CLEAR
            for (phase in Phase.entries) {
                val n=app.status.notification(info.copy(phase=phase))
                assertEquals(if (phase==Phase.Idle) 0 else protectedFlags,n.flags and protectedFlags)
                assertNotNull(n.deleteIntent)
            }
            val minimal=app.status.notification(info.copy(controls=false))
            assertEquals("VPN 已连接",minimal.extras.getCharSequence(Notification.EXTRA_TITLE))
            assertEquals("点按打开折跃",minimal.extras.getCharSequence(Notification.EXTRA_TEXT))
            assertTrue(minimal.actions.isNullOrEmpty())
            assertEquals(protectedFlags,minimal.flags and protectedFlags)
            app.status.onDismissed("old-session")
            assertFalse(app.status.dismissed())
            val active=load(info)
            assertEquals("东京 01",active.findViewById<TextView>(R.id.shade_node).text.toString())
            assertEquals("38 ms",active.findViewById<TextView>(R.id.shade_delay).text.toString())
            assertEquals("434 GB",active.findViewById<TextView>(R.id.shade_amount).text.toString())
            assertEquals("2027-01-22",active.findViewById<TextView>(R.id.shade_date).text.toString())
            assertTrue(active.findViewById<View>(R.id.shade_refresh).hasOnClickListeners())
            assertTrue(active.findViewById<View>(R.id.shade_main).hasOnClickListeners())
            assertPowerColor(active,R.id.shade_main,true)
            capture(active,"shade-on")
            val compact=load(info,true)
            assertEquals("断开代理",compact.findViewById<View>(R.id.shade_compact_power).contentDescription)
            assertTrue(compact.findViewById<View>(R.id.shade_compact_power).hasOnClickListeners())
            assertPowerColor(compact,R.id.shade_compact_power,true)
            capture(compact,"shade-compact")
            val idle=load(info.copy(phase=Phase.Idle))
            val smallIdle=load(info.copy(phase=Phase.Idle),true)
            assertPowerColor(smallIdle,R.id.shade_compact_power,false)
            assertPowerColor(idle,R.id.shade_main,false)
            assertEquals("开启代理",smallIdle.findViewById<View>(R.id.shade_compact_power).contentDescription)
            capture(smallIdle,"shade-compact-off")
            assertEquals("开启代理",idle.findViewById<TextView>(R.id.shade_main_label).text.toString())
            assertEquals(View.GONE,idle.findViewById<View>(R.id.shade_timer).visibility)
            capture(idle,"shade-off")
            val local=load(info.copy(remaining=null,expiry=null,remote=false))
            assertEquals(View.GONE,local.findViewById<View>(R.id.shade_plan).visibility)
            assertEquals(View.GONE,local.findViewById<View>(R.id.shade_refresh).visibility)
            val partial=load(info.copy(expiry=null))
            assertEquals(View.GONE,partial.findViewById<View>(R.id.shade_right).visibility)
            assertEquals(View.GONE,partial.findViewById<View>(R.id.shade_divider).visibility)
            assertEquals(listOf("断开代理","刷新套餐"),app.status.notification(info.copy(plain=true)).actions.map { it.title.toString() })
            assertEquals(listOf("管理 VPN"),app.status.notification(info.copy(managed=true,remote=false,plain=true)).actions.map { it.title.toString() })
        }
    }

    /** 向通知管理器提交一份待机卡片，检验套餐变更与收起后恢复，不启动 VPN。 */
    @Test fun idle() = runBlocking(Dispatchers.IO) {
        check(app.packageName=="dev.zheyue.lab")
        val store=app.store
        store.ready.await()
        check(app.status.enabled()) { "需要允许测试包通知" }
        val manager=app.getSystemService(NotificationManager::class.java)
        val local=sample.copy(url="")
        val data=Vault(listOf(local),local.id)
        Storage(app).write(data)
        store.vault.value=data
        app.status.dismiss(false)
        withTimeout(6000) { while (manager.activeNotifications.none { it.id==StatusCenter.IDLE }) delay(150) }
        store.preference { it.copy(showControls=false) }
        withTimeout(6000) { while (manager.activeNotifications.any { it.id==StatusCenter.IDLE }) delay(150) }
        assertFalse(Storage(app).settings().showControls)
        store.preference { it.copy(showControls=true) }
        withTimeout(6000) { while (manager.activeNotifications.none { it.id==StatusCenter.IDLE }) delay(150) }
        assertTrue(Storage(app).settings().showControls)
        store.vault.value=Vault(listOf(local.copy(usage=usage.copy(total=600*gb))),local.id)
        withTimeout(6000) { while (manager.activeNotifications.none {
            it.id==StatusCenter.IDLE && it.notification.extras.getCharSequence(Notification.EXTRA_TEXT).toString().contains("534 GB")
        }) delay(150) }
        app.status.dismiss(true)
        withTimeout(6000) { while (manager.activeNotifications.any { it.id==StatusCenter.IDLE }) delay(150) }
        store.vault.value=data
        app.status.dismiss(false)
        withTimeout(6000) { while (manager.activeNotifications.none { it.id==StatusCenter.IDLE }) delay(150) }
        assertEquals(Phase.Idle,store.session.value.phase)
        delay(500)
        Unit
    }
}
