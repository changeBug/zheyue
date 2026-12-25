package dev.zheyue

import android.content.ContextWrapper
import androidx.activity.compose.setContent
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import dev.zheyue.data.*
import dev.zheyue.ui.App
import dev.zheyue.ui.AppUpdateNotice
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/** 使用隔离应用的缓存和偏好。真实下载测试仅校验已安装的个人版，不授予安装权限。 */
class AppUpdateDeviceTest {
    @get:Rule val ui=createEmptyComposeRule()
    private val app=(InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Zheyue)
        .also { check(it.packageName=="dev.zheyue.lab") }
    private val store=app.store

    /** 在原应用主题里验证逐项说明、关闭及提醒偏好持久化。 */
    @Test fun notice() {
        val screen=foreground()
        val release=AppRelease("99.0.0",999,5000000,"a".repeat(64),listOf("应用更新测试","下载进度测试"),"release")
        val updates=AppUpdates(app,store.scope) { release }
        store.preference { it.copy(appReminder=true) }
        ui.runOnUiThread {
            screen.setContent {
                App(store,0) {}
                val prompt by updates.prompt.collectAsState()
                prompt?.let { AppUpdateNotice(store,it,updates) }
            }
            updates.opened(true)
        }
        ui.waitUntil(8000) { updates.prompt.value!=null }
        ui.onNodeWithText("下载进度测试").assertIsDisplayed()
        ui.onNodeWithText("应用更新测试").assertIsDisplayed()
        ui.onNodeWithText("不再提醒").performClick()
        ui.onNodeWithText("关闭").performClick()
        assertFalse(Storage(app).settings().appReminder)
        ui.runOnUiThread { updates.opened(false) }
        ui.waitUntil(8000) { !updates.opening.value }
        assertNull(updates.prompt.value)
        runBlocking { assertNull(updates.manual()) }
        ui.onNodeWithText("立即下载").assertIsDisplayed()
        ui.onNodeWithText("不再提醒").assertDoesNotExist()
        ui.onNodeWithText("稍后提醒").performClick()
        assertFalse(Storage(app).settings().appReminder)
        store.preference { it.copy(appReminder=true) }
    }

    /** 仅显式传入待验证的发布版本时联网，其他自动测试不下载大文件。 */
    @Test fun publishedUpdate() {
        val args=InstrumentationRegistry.getArguments()
        val version=args.getString("release") ?: return
        val channel=args.getString("channel")
        val release=runBlocking {
            if (channel==null) GitHubUpdates.latest()
            else AppRelease(version,args.getString("code")!!.toInt(),args.getString("size")!!.toLong(),
                args.getString("sha")!!,listOf("检查下载进度","检查签名并交给系统安装"),channel)
        }
        assertEquals(version,release.version)
        // 只让 PackageManager 按个人版身份读取公开的版本和签名，文件始终留在实验包缓存。
        val target=object:ContextWrapper(app) {
            /** 返回需要覆盖升级的目标包名。 */
            override fun getPackageName()="dev.zheyue"
        }
        @Suppress("DEPRECATION")
        val old=app.packageManager.getPackageInfo(target.packageName,0)
        @Suppress("DEPRECATION")
        val updates=AppUpdates(target,store.scope,old.versionCode,old.versionName!!) { release }
        val screen=foreground()
        ui.runOnUiThread {
            screen.setContent {
                App(store,0) {}
                val prompt by updates.prompt.collectAsState()
                prompt?.let { AppUpdateNotice(store,it,updates) }
            }
            updates.opened(true)
        }
        ui.waitUntil(8000) { updates.prompt.value!=null }
        ui.onNodeWithText("立即下载").performClick()
        ui.waitUntil(15000) { updates.prompt.value?.stage!=UpdateStage.Offer }
        ui.onNodeWithText("取消下载").performClick()
        assertNull(updates.prompt.value)
        runBlocking { assertNull(updates.manual()) }
        ui.onNodeWithText("立即下载").performClick()
        var intermediate=false
        ui.waitUntil(240000) {
            val state=updates.prompt.value
            if (state!=null && state.bytes in 1 until release.size) intermediate=true
            state?.stage in listOf(UpdateStage.Failed,UpdateStage.Ready)
        }
        val result=checkNotNull(updates.prompt.value)
        assertEquals(UpdateStage.Ready,result.stage)
        assertEquals(release.size,result.bytes)
        assertTrue(intermediate)
        ui.onNodeWithText("100%").assertIsDisplayed()
        ui.onNodeWithText("安装更新").assertIsDisplayed()
        val file=checkNotNull(result.file)
        assertTrue(runCatching { UpdateInstaller.verify(app,file,release) }.isFailure)
        val intent=UpdateInstaller.install(app,file)
        assertEquals("content",intent.data?.scheme)
        assertEquals(release.size,app.contentResolver.openAssetFileDescriptor(intent.data!!,"r")!!.use { it.length })
        android.util.Log.i("ZyUpdateTest","verified $version bytes=${result.bytes} progress=100%")
        updates.dismiss()
    }
}
