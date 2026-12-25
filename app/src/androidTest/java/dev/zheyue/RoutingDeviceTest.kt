package dev.zheyue

import android.net.VpnService
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.ParcelFileDescriptor
import androidx.core.content.ContextCompat
import android.graphics.Bitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.activity.compose.setContent
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import dev.zheyue.data.*
import dev.zheyue.engine.applyAppRouting
import dev.zheyue.ui.App
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/** 只在独立测试包运行，复用正式版的应用选择器、配置存储和 Android 过滤器，不替换用户的 VPN。 */
class RoutingDeviceTest {
    @get:Rule val ui=createEmptyComposeRule()
    private val app=(InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Zheyue)
        .also { check(it.packageName=="dev.zheyue.lab") }
    private val store=app.store
    private val target="dev.zheyue"

    /** 使用真实 Android Builder 校验仅选与绕过互斥，缺失应用不能退化为全量 VPN。 */
    @Test fun nativeFilters() {
        val vpn=object: VpnService() { init { attachBaseContext(app) } }
        val selection=AppSelection(setOf(target,"dev.zheyue.missing",app.packageName))
        for (mode in AppMode.entries) {
            val builder=vpn.Builder()
            val result=builder.applyAppRouting(AppRouting(mode,selection,selection),app)
            assertEquals(if (mode==AppMode.All) emptySet() else setOf(target),result.registered)
            val opposite=runCatching {
                if (mode==AppMode.Only) builder.addDisallowedApplication(app.packageName)
                else builder.addAllowedApplication(target)
            }.exceptionOrNull()
            assertTrue(opposite is UnsupportedOperationException)
        }
        for (list in listOf(emptySet(),setOf("dev.zheyue.missing",app.packageName))) {
            val error=runCatching {
                vpn.Builder().applyAppRouting(AppRouting(AppMode.Only,AppSelection(list)),app)
            }.exceptionOrNull()
            assertTrue(error is InputError)
        }
    }

    /** 点击当前界面的唯一文本按钮。 */
    private fun press(text: String) {
        ui.waitUntil(6000) { ui.onAllNodesWithText(text).fetchSemanticsNodes().size==1 }
        ui.onNodeWithText(text).performClick()
        ui.waitForIdle()
    }

    /** 只保存隔离应用的布局，内容使用本地示例，不包含真实订阅或系统通知。 */
    private fun screenshot(name: String) {
        ui.waitForIdle()
        Thread.sleep(550)
        val image=ui.onRoot().captureToImage().asAndroidBitmap()
        app.filesDir.resolve("routing-$name.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG,100,it) }
    }

    /** 两组共用同一成员，查看首页去重和分组入口，确认删除只在主页面保存时生效。 */
    @Test fun groupPreview() {
        foreground()
        ui.waitUntil(10000) { store.loaded.value }
        val one=AppGroup("a","GPT",setOf(target,"com.android.vending"))
        val two=AppGroup("b","游戏",setOf("com.android.vending","com.android.settings"))
        val routing=AppRouting(AppMode.Only).saveGroup(one).saveGroup(two)
        store.prefs.value=Prefs(theme=Appearance.Dark,haptic=false,appRouting=routing)
        val gb=1L shl 30
        val profile=Fixture.profile().copy(url="https://example.invalid",usage=SubscriptionUsage(6*gb,60*gb,500*gb,null,expiryNote="2027-01-22"))
        store.vault.value=Vault(listOf(profile),profile.id)
        store.delays.value=mapOf(profile.selected to 38)
        store.notice.value=null
        store.session.value=Session(Phase.Running,elapsed=5168,down=gb,
            samples=List(60) { Rate((2_000_000L+1_000_000*kotlin.math.sin(it*.4)).toLong(),350000L) })
        try {
            ui.onNodeWithText("3 个应用").assertIsDisplayed()
            screenshot("home")
            press("3 个应用")
            ui.onNodeWithText("已选 2 个分组，共 3 个应用。").assertIsDisplayed()
            screenshot("options")
            ui.onNodeWithContentDescription("编辑GPT").performClick()
            ui.onNodeWithContentDescription("搜索应用").performTextInput(target)
            ui.onNodeWithContentDescription("搜索应用").performImeAction()
            ui.waitUntil(6000) { ui.onAllNodesWithText("折跃").fetchSemanticsNodes().isNotEmpty() }
            screenshot("editor")
            press("删除分组")
            press("删除")
            ui.onNodeWithText("已选 1 个分组，共 2 个应用。").assertExists()
            assertEquals(routing,store.prefs.value.appRouting)
        } finally { store.session.value=Session() }
    }

    /** 通过包名筛选本机已有的正式版，只向实验包写入选择。 */
    @Test fun createEditAndSave() {
        foreground()
        ui.waitUntil(10000) { store.loaded.value }
        store.prefs.value=Prefs(theme=Appearance.Dark,haptic=false)
        store.notice.value=null
        press("设置")
        ui.onNodeWithText("分应用代理").performScrollTo().performClick()
        press("仅代理选中应用")
        ui.onNodeWithText("保存").assertIsNotEnabled()
        press("新建")
        ui.onNodeWithContentDescription("输入分组名称").performTextInput("GPT")
        ui.onNodeWithContentDescription("搜索应用").performTextInput(target)
        ui.waitUntil(12000) { ui.onAllNodesWithText("折跃").fetchSemanticsNodes().isNotEmpty() }
        press("折跃")
        press("完成")
        ui.onNodeWithText("已选 1 个分组，共 1 个应用。").assertExists()
        press("保存")
        val saved=Storage(app).settings().appRouting
        assertEquals(AppMode.Only,saved.mode)
        assertEquals(setOf(target),saved.selectedPackages())
        press("首页")
        ui.onNodeWithText("1 个应用").assertIsDisplayed().performClick()
        ui.onNodeWithContentDescription("编辑GPT").performClick()
        ui.onNodeWithContentDescription("输入分组名称").performTextReplacement("AI")
        press("完成")
        ui.onNodeWithText("AI").assertExists()
        press("绕过选中应用")
        ui.onNodeWithText("已选 0 个分组，共 0 个应用。").assertExists()
        press("AI")
        press("保存")
        val final=Storage(app).settings().appRouting
        assertEquals(AppMode.Bypass,final.mode)
        assertEquals(setOf(target),final.selectedPackages())
        assertEquals(setOf(target),final.copy(mode=AppMode.Only).selectedPackages())
        ui.onNodeWithText("1 个应用").assertDoesNotExist()
    }

    /** 用模拟上游稳定版检查弹窗关闭、重复打开、手动检查失败和版本相等。 */
    @Test fun upgradeDialog() {
        val screen=foreground()
        ui.waitUntil(10000) { store.loaded.value }
        val version="99.0.1"
        store.preference { it.copy(kernelReminder=true) }
        val updates=KernelUpdates(store.scope,BuildConfig.MIHOMO) { KernelRelease(version,listOf("测试版本说明")) }
        ui.runOnUiThread { screen.setContent { App(store,0,updates) { } } }
        repeat(2) {
            ui.runOnUiThread { updates.opened() }
            ui.waitUntil(10000) { updates.available.value?.version==version }
            ui.onNodeWithText("发现新版内核").assertIsDisplayed()
            ui.onNodeWithText("v$version").assertIsDisplayed()
            ui.onNodeWithText("测试版本说明").assertIsDisplayed()
            if (it==1) press("不再弹出")
            press("知道了")
            assertNull(updates.available.value)
        }
        assertFalse(Storage(app).settings().kernelReminder)
        ui.runOnUiThread { updates.opened() }
        ui.waitUntil(10000) { updates.available.value!=null }
        ui.onNodeWithText("发现新版内核").assertDoesNotExist()
        ui.runOnUiThread { updates.dismiss() }
        store.preference { it.copy(kernelReminder=true) }
        runBlocking {
            assertEquals("1.0.0",KernelUpdates(store.scope,"1.0.0") { KernelRelease("1.0.0") }.manual()?.version)
            assertNull(KernelUpdates(store.scope,"1.0.0") { error("offline") }.manual())
        }
    }

    /** 手动指定检查阶段时，对两个独立 UID 执行相同的 HTTPS 请求；不主动打开或修改任何 VPN。 */
    @Test fun compareScope() = runBlocking(Dispatchers.IO) {
        val expected=InstrumentationRegistry.getArguments().getString("vpn") ?: return@runBlocking
        val cm=app.getSystemService(ConnectivityManager::class.java)
        val network=cm.getNetworkCapabilities(cm.activeNetwork)
        val vpn=network?.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
        val selected=runCatching {
            val conn=java.net.URL("https://api.github.com/zen").openConnection() as javax.net.ssl.HttpsURLConnection
            try {
                conn.useCaches=false
                conn.connectTimeout=8000
                conn.readTimeout=8000
                conn.instanceFollowRedirects=false
                conn.responseCode
            } finally { conn.disconnect() }
        }.getOrDefault(-1)
        android.util.Log.i("ZyRouteCheck","candidate uid="+android.os.Process.myUid()+" vpn="+vpn+" https="+selected)
        val result=CompletableDeferred<Int>()
        val receiver=object: BroadcastReceiver() {
            /** 对照进程只发送状态码，不传输响应正文。 */
            override fun onReceive(ctx: Context, intent: Intent) { result.complete(intent.getIntExtra("status",-1)) }
        }
        ContextCompat.registerReceiver(app,receiver,IntentFilter("dev.zheyue.lab.RESULT"),ContextCompat.RECEIVER_EXPORTED)
        try {
            val cmd="am start -W -n dev.zheyue.lab.test/dev.zheyue.ProbeActivity --ez compareScope true --ez overseas true"
            val fd=InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(cmd)
            ParcelFileDescriptor.AutoCloseInputStream(fd).use { it.readBytes() }
            val control=withTimeout(23000) { result.await() }
            android.util.Log.i("ZyRouteCheck","control https="+control)
            assertEquals(expected.toBoolean(),vpn)
            assertEquals(200,selected)
            assertEquals(200,control)
        } finally { app.unregisterReceiver(receiver) }
    }

    /** 仅查询官方稳定版元数据，验证本机网络和重复检查路径。 */
    @Test fun stableEndpoint() {
        val latest=KernelReleases.latest()
        assertEquals(latest,KernelReleases.latest())
        println("Mihomo stable tag: "+latest.version)
        android.util.Log.i("ZyReleaseCheck","version="+latest.version+" highlights="+latest.notes.size)
    }
}
