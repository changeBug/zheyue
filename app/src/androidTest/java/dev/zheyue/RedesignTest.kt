package dev.zheyue

import android.graphics.Bitmap
import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import dev.zheyue.ui.App
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.view.Window
import androidx.compose.ui.test.*
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import dev.zheyue.data.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.sin

/** 用同一组固定示例验证状态、余额和订阅选择，个人包不会加载这些数据。 */
class RedesignTest {
    private lateinit var screen: MainActivity
    private lateinit var store: Store
    @get:Rule val ui = createEmptyComposeRule()
    private val gb = 1L shl 30
    private val expiry = LocalDate.of(2027,1,22).atStartOfDay(ZoneId.systemDefault()).toEpochSecond()
    private val plan = SubscriptionUsage(6*gb,60*gb,500*gb,expiry)
    private val active = Fixture.profile().copy(title="云游",url="https://example.invalid/primary",
        autoSelect=true,favorites=setOf("东京 01"),usage=plan)
    private val second = Fixture.profile().copy(title="备用线路",url="https://example.invalid/backup",selected="大阪 02",
        usage=SubscriptionUsage(2*gb,30*gb,200*gb,expiry + 78*86400L))

    /** 覆盖测试进程的内存，使用固定曲线和日本节点。 */
    private fun prepare() {
        screen = foreground()
        check(screen.packageName == "dev.zheyue.lab")
        store = (screen.application as Zheyue).store
        ui.waitUntil(15000) { store.loaded.value }
        store.notice.value=null
        store.allowWidgetProbes=false
        store.prefs.value = Prefs(theme=Appearance.Light,haptic=false)
        store.vault.value = Vault(listOf(active,second),active.id)
        store.delays.value = Fixture.names.zip(listOf(38,52,64,72,81,156,218)).toMap()
        store.session.value = Session()
    }

    /** 仅保存受测窗口的像素，不包含设备状态栏或其他应用。 */
    private fun capture(name: String, target: Window = screen.window) {
        ui.waitForIdle()
        Thread.sleep(420)
        val view = target.decorView
        val image = Bitmap.createBitmap(view.width,view.height,Bitmap.Config.ARGB_8888)
        val latch = CountDownLatch(1)
        var status = -1
        PixelCopy.request(target,image,{ code -> status=code; latch.countDown() },Handler(Looper.getMainLooper()))
        assertTrue(latch.await(5,TimeUnit.SECONDS))
        assertEquals(PixelCopy.SUCCESS,status)
        screen.filesDir.resolve("v12-$name.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG,100,it) }
        image.recycle()
    }

    /** 连接中的示例只供界面比较，不启动 VPN。 */
    private fun exampleSession(): Session {
        val samples = List(59) { i -> Rate(((5.4+sin(i*.36)*1.1+i*.038+sin(i*.16)*.7)*1048576).toLong(),
            ((.75+.26*sin(i*.44))*1048576).toLong()) } + Rate(8661238,333824)
        return Session(Phase.Running,0,5168,1450000000,74711000,samples)
    }

    /** 双项、单项和无信息均要保留手动刷新入口，本地配置则应隐藏入口。 */
    @Test fun home() {
        prepare()
        ui.onNodeWithText("点击连接").assertIsDisplayed()
        ui.onNodeWithText("434 GB").assertIsDisplayed()
        ui.onNodeWithText("2027-01-22").assertIsDisplayed()
        ui.onNodeWithContentDescription("刷新套餐信息").assertIsDisplayed()
        capture("off")
        store.session.value = Session(Phase.Starting)
        ui.onNodeWithText("点击取消").assertIsDisplayed()
        capture("starting")
        store.session.value = exampleSession()
        ui.onNodeWithText("已连接").assertIsDisplayed()
        capture("on")
        store.prefs.value = store.prefs.value.copy(theme=Appearance.Dark)
        capture("night")
        store.vault.value = Vault(listOf(active.copy(usage=plan.copy(expire=null))),active.id)
        ui.onNodeWithText("434 GB").assertIsDisplayed()
        ui.onNodeWithText("到期时间").assertDoesNotExist()
        capture("remaining")
        store.vault.value = Vault(listOf(active.copy(usage=SubscriptionUsage(null,null,null,expiry))),active.id)
        ui.onNodeWithText("剩余流量").assertDoesNotExist()
        ui.onNodeWithText("2027-01-22").assertIsDisplayed()
        capture("expiry")
        store.vault.value = Vault(listOf(active.copy(usage=null)),active.id)
        ui.onNodeWithText("到期时间").assertDoesNotExist()
        ui.onNodeWithText("剩余流量").assertDoesNotExist()
        ui.onNodeWithContentDescription("刷新套餐信息").assertIsDisplayed()
        capture("hidden")
        store.vault.value = Vault(listOf(active.copy(url="",usage=null)),active.id)
        ui.onNodeWithContentDescription("刷新套餐信息").assertDoesNotExist()
        store.session.value=Session()
    }

    /** 截取由 Compose 标记的应用弹窗区域，不包含通知和其他应用。 */
    private fun panel(name: String) {
        ui.waitForIdle()
        Thread.sleep(420)
        val img = ui.onNode(isDialog()).captureToImage().asAndroidBitmap()
        screen.filesDir.resolve("v12-$name.png").outputStream().use { img.compress(Bitmap.CompressFormat.PNG,100,it) }
    }

    /** 取消后活动订阅和选中节点均需保持不变，确认后首页随之切换。 */
    @Test fun subscriptions() {
        prepare()
        ui.onNodeWithText("节点").performClick()
        ui.onNodeWithText("自动选择").assertExists()
        capture("nodes")
        store.prefs.value=store.prefs.value.copy(theme=Appearance.Dark)
        capture("nodes-night")
        store.prefs.value=store.prefs.value.copy(theme=Appearance.Light)
        ui.onAllNodesWithText("订阅").onLast().performClick()
        ui.onNodeWithText("已用 66 GB / 500 GB").assertIsDisplayed()
        ui.onNodeWithText("2027-01-22 到期").assertIsDisplayed()
        ui.onNodeWithContentDescription("使用订阅 备用线路").assertIsDisplayed()
        capture("profiles")
        ui.onNodeWithContentDescription("使用订阅 备用线路").performClick()
        ui.onNodeWithText("确认使用").assertIsDisplayed()
        panel("confirm")
        ui.onNodeWithText("取消").performClick()
        assertTrue(store.vault.value.active==active.id)
        store.prefs.value=store.prefs.value.copy(theme=Appearance.Dark)
        capture("profiles-night")
        ui.onNodeWithContentDescription("管理订阅 备用线路").performClick()
        ui.onNodeWithText("使用此订阅").assertIsDisplayed()
        panel("manage")
        ui.onNodeWithText("删除订阅").performClick()
        ui.onNodeWithText("删除").assertIsDisplayed()
        panel("delete")
        ui.onNodeWithText("取消").performClick()
        assertTrue(store.vault.value.profiles.size==2)
        ui.onNodeWithContentDescription("使用订阅 备用线路").performClick()
        panel("confirm-night")
        ui.onNodeWithText("确认使用").performClick()
        ui.waitUntil(10000) { store.vault.value.active==second.id }
        store.notice.value=null
        ui.onNodeWithText("首页").performClick()
        ui.onNodeWithText("大阪 02").assertIsDisplayed()
        ui.onNodeWithText("168 GB").assertIsDisplayed()
        assertTrue(store.session.value.phase==Phase.Idle)
    }

    /** 检查保护开关不能静默启用，DNS 地址无效时禁止保存。 */
    @Test fun settings() {
        prepare()
        ui.onNodeWithText("设置").performClick()
        ui.onNodeWithText("IP 防泄漏").assertIsDisplayed()
        capture("settings")
        ui.onNodeWithText("DNS 设置").performClick()
        panel("dns")
        ui.onNodeWithContentDescription("留空使用默认 DNS").performTextInput("abc.invalid")
        ui.onNodeWithText("保存").assertIsNotEnabled()
        ui.onNodeWithContentDescription("留空使用默认 DNS").performTextReplacement("tls://dns.example.org")
        ui.onNodeWithText("保存").assertIsEnabled()
        ui.onNodeWithText("取消").performClick()
        ui.onNodeWithText("IP 防泄漏").performClick()
        panel("privacy")
        assertFalse(store.prefs.value.protectIp)
        ui.onNodeWithText("开启保护").performClick()
        ui.waitUntil(5000) { store.prefs.value.protectIp }
        store.notice.value=null
        ui.onNodeWithText("首页").performClick()
        ui.onNodeWithText("直连").performClick()
        ui.waitUntil(5000) { store.notice.value?.text?.contains("防泄漏")==true }
        assertEquals(Mode.Rule,store.prefs.value.effectiveMode)
        store.protect(false)
        ui.waitUntil(5000) { !store.prefs.value.protectIp }
        ui.onNodeWithText("连接").performClick()
        ui.onNodeWithContentDescription("按协议筛选").performClick()
        ui.onNodeWithText("TCP").performClick()
        ui.onNode(isDialog()).assertDoesNotExist()
    }

    /** 一组引用其他组，并包含相同的节点。浏览、收藏、手选都不应误触策略开关。 */
    @Test fun nodeSections() {
        prepare()
        val groups=listOf(
            PolicyGroup("亚洲优选","url-test",Fixture.names.take(4),300,50),
            PolicyGroup("欧美备用","fallback",Fixture.names.takeLast(2),300,50),
            PolicyGroup("出口选择","select",listOf("亚洲优选","欧美备用","东京 01","大阪 02","DIRECT"),300,50)
        )
        val item=active.copy(policy=RoutingPolicy(groups,mapOf(active.rules.lastIndex to "出口选择")))
        store.vault.value=Vault(listOf(item,second),item.id)
        ui.onNodeWithText("节点").performClick()
        ui.onNodeWithText("分组").performClick()
        capture("sections-folded")
        ui.onNodeWithContentDescription("展开分组 亚洲优选").performClick()
        ui.onNodeWithText("38 ms").assertIsDisplayed()
        ui.onNodeWithText("自动选择 · 4 个节点").assertExists()
        capture("sections")
        store.prefs.value=store.prefs.value.copy(theme=Appearance.Dark)
        capture("sections-night")
        ui.onNodeWithContentDescription("收藏大阪 02").performClick()
        ui.waitUntil(5000) { "大阪 02" in store.vault.value.current!!.favorites }
        ui.onNodeWithContentDescription("收起分组 亚洲优选").performClick()
        ui.onNodeWithContentDescription("展开分组 出口选择").performClick()
        ui.onNodeWithText("手动选择 · 6 个节点").assertExists()
        ui.onNodeWithContentDescription("取消收藏大阪 02").assertExists()
        ui.onNodeWithText("52 ms").assertExists()
        assertFalse(store.vault.value.current!!.policy.enabled)
        assertTrue(store.vault.value.current!!.autoSelect)
        assertEquals("东京 01",store.vault.value.current!!.selected)
        ui.onNodeWithText("大阪 02").performClick()
        ui.waitUntil(5000) { store.vault.value.current!!.selected=="大阪 02" }
        assertFalse(store.vault.value.current!!.autoSelect)
        store.notice.value=null
        ui.onNodeWithText("收藏").performClick()
        ui.onNodeWithText("大阪 02").assertIsDisplayed()
        ui.onNodeWithText("分组").performClick()
        ui.onNodeWithContentDescription("搜索分组或节点").performTextInput("伦敦")
        ui.onNodeWithText("伦敦 01").assertExists()
        ui.onNodeWithText("东京 01").assertDoesNotExist()
    }

    /** 启用订阅策略后仅修改对应的手选组，两次操作分别验证取消和确认。 */
    @Test fun switchInSection() {
        prepare()
        val groups=listOf(PolicyGroup("出站线路","select",Fixture.names.take(3),300,50))
        val item=active.copy(policy=RoutingPolicy(groups,mapOf(active.rules.lastIndex to "出站线路"),enabled=true),autoSelect=false)
        store.vault.value=Vault(listOf(item,second),item.id)
        ui.onNodeWithText("节点").performClick()
        ui.onNodeWithText("分组").performClick()
        ui.onNodeWithContentDescription("展开分组 出站线路").performClick()
        ui.onNodeWithText("大阪 02").performClick()
        ui.onNodeWithText("取消").performClick()
        assertTrue(store.vault.value.current!!.policy.choices.isEmpty())
        ui.onNodeWithText("大阪 02").performClick()
        panel("section-confirm")
        ui.onNodeWithText("确认切换").performClick()
        ui.waitUntil(5000) { store.vault.value.current!!.policy.choices["出站线路"]=="大阪 02" }
        assertEquals("东京 01",store.vault.value.current!!.selected)
        assertTrue(store.vault.value.current!!.policy.enabled)
    }

    /** 用含真实策略结构的回环样例确认组选择、切换和配置详情。 */
    @Test fun policies() {
        prepare()
        val rules=RoutingPolicy(listOf(
            PolicyGroup("自动选择","url-test",Fixture.names,300,50),
            PolicyGroup("备用节点","fallback",Fixture.names,300,50),
            PolicyGroup("代理出口","select",listOf("自动选择","备用节点","东京 01","大阪 02"),300,50)
        ),mapOf(active.rules.lastIndex to "代理出口"))
        val item=active.copy(policy=rules,warnings=listOf("未支持的规则 PROCESS-NAME 2 条"))
        store.vault.value=Vault(listOf(item,second),item.id)
        ui.onAllNodesWithText("订阅").onLast().performClick()
        ui.onNodeWithContentDescription("管理订阅 云游").performClick()
        ui.onNodeWithText("配置详情").performClick()
        ui.onNodeWithText("未支持的规则 PROCESS-NAME 2 条").assertExists()
        panel("details")
        ui.onNodeWithText("完成").performClick()
        ui.onNodeWithContentDescription("管理订阅 云游").performClick()
        ui.onNodeWithText("订阅策略").performClick()
        ui.onNodeWithText("使用订阅策略").performClick()
        ui.onNodeWithText("代理出口").performClick()
        ui.onNodeWithText("大阪 02").performClick()
        panel("groups")
        ui.onNodeWithText("保存").performClick()
        ui.waitUntil(5000) { store.vault.value.current?.policy?.enabled==true }
        assertEquals("大阪 02",store.vault.value.current?.policy?.choices?.get("代理出口"))
        assertFalse(store.vault.value.current!!.autoSelect)
        ui.onNodeWithText("首页").performClick()
        ui.onNodeWithText("订阅策略 · 按规则分流").assertIsDisplayed()
    }

    /** 只放大测试窗口的字体，避免修改设备的全局显示设置。 */
    @Test fun largeType() {
        prepare()
        ui.runOnUiThread {
            screen.setContent {
                val density=LocalDensity.current
                CompositionLocalProvider(LocalDensity provides Density(density.density,1.6f)) {
                    App(store,0) { }
                }
            }
        }
        ui.onNodeWithText("434 GB").assertIsDisplayed()
        ui.onNodeWithText("2027-01-22").assertIsDisplayed()
        capture("large")
        ui.onAllNodesWithText("订阅").onLast().performClick()
        ui.onNodeWithContentDescription("使用订阅 备用线路").performScrollTo().performClick()
        ui.onNodeWithText("确认使用").assertIsDisplayed()
        ui.onNodeWithText("取消").assertIsDisplayed()
        panel("large-confirm")
        ui.onNodeWithText("取消").performClick()
        assertEquals(active.id,store.vault.value.current?.id)
    }


}
