package dev.zheyue

import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.view.WindowManager
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import dev.zheyue.data.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.*

/** 样例状态只在测试进程内存中展示，不写入订阅或用户偏好文件。 */
class VisualTest {
    private lateinit var screen: MainActivity
    @get:Rule val ui = createEmptyComposeRule()

    /** 只截取折跃窗口，不捕捉系统通知和任何其他应用。 */
    private fun capture(name: String) {
        ui.waitForIdle()
        Thread.sleep(320)
        val window = screen.window
        val view = window.decorView
        val image = Bitmap.createBitmap(view.width,view.height,Bitmap.Config.ARGB_8888)
        val done = CountDownLatch(1)
        var result = -1
        PixelCopy.request(window,image,{ code -> result=code; done.countDown() }, Handler(Looper.getMainLooper()))
        assertTrue(done.await(5,TimeUnit.SECONDS))
        assertEquals(PixelCopy.SUCCESS,result)
        screen.filesDir.resolve("v5-$name.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG,100,it) }
    }

    /** 校验 V5 的两种主题和每一栏。 */
    @Test fun reference() {
        screen = foreground()
        val store = (screen.application as Zheyue).store
        check(screen.packageName=="dev.zheyue.lab")
        ui.waitUntil(15000) { store.loaded.value }
        val p = Fixture.profile().let { it.copy(favorites=setOf(it.selected),url="https://example.invalid/") }
        val sample = List(60) { i ->
            Rate(((5.7 + sin(i*.36)*.9 + i*.034 + sin(i*.17)*.7)*1048576).toLong(),((.4+.19*sin(i*.49))*1048576).toLong())
        }.dropLast(1)+Rate(8661238,333824)
        val flows = listOf("github.com" to "GitHub","cdn.jsdelivr.net" to "Chrome").map { (host,app) ->
            FlowInfo(host,host,app,"TCP","东京 01",System.currentTimeMillis()-206000,13421772,333824,"Match")
        }
        ui.runOnUiThread {
            screen.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            store.prefs.value=Prefs(theme=Appearance.Light,haptic=false)
            store.vault.value=Vault(listOf(p),p.id)
            store.delays.value=Fixture.names.zip(listOf(38,52,64,72,81,156,218)).toMap()
            store.session.value=Session(Phase.Running,0,5168,1450000000,74711000,sample,flows,(0..59).map { 6+it/12+(2*sin(it*.33)).toInt() })
        }
        ui.onNodeWithText("已连接").assertIsDisplayed()
        capture("light")
        store.prefs.value=store.prefs.value.copy(theme=Appearance.Dark)
        capture("dark")
        store.prefs.value=store.prefs.value.copy(theme=Appearance.Light)
        ui.onNodeWithText("节点").performClick()
        ui.onNodeWithText("东京 01").assertIsDisplayed()
        store.message("已切换至东京 01","大阪 02")
        capture("nodes")
        store.notice.value=null
        ui.onNodeWithText("收藏").performClick()
        ui.onNodeWithText("大阪 02").assertDoesNotExist()
        ui.onNodeWithText("全部").performClick()
        ui.onNodeWithText("大阪 02").assertIsDisplayed()
        ui.onAllNodesWithText("订阅").onLast().performClick()
        ui.onNodeWithContentDescription("个人线路").performTextInput("备用线路")
        ui.onNodeWithContentDescription("粘贴 HTTPS 订阅链接").performTextInput("https://example.invalid/")
        ui.runOnUiThread {
            screen.getSystemService(android.view.inputmethod.InputMethodManager::class.java)
                .hideSoftInputFromWindow(screen.window.decorView.windowToken,0)
        }
        Thread.sleep(450)
        if (ui.onAllNodesWithText("导入订阅").fetchSemanticsNodes().isEmpty()) {
            ui.onAllNodesWithText("订阅").onLast().performClick()
        }
        capture("profiles")
        store.prefs.value=store.prefs.value.copy(theme=Appearance.Dark)
        ui.onAllNodesWithText("连接").onLast().performClick()
        ui.onNodeWithText("cdn.jsdelivr.net").performClick()
        capture("connections")
        store.prefs.value=store.prefs.value.copy(theme=Appearance.Light)
        ui.onAllNodesWithText("设置").onLast().performClick()
        ui.onNodeWithText("跟随系统",substring=true).assertExists()
        capture("settings")
    }
}
