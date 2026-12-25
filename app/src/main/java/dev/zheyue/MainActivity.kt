package dev.zheyue

import android.app.Activity
import android.content.Intent
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.edit
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import dev.zheyue.engine.TunnelService
import dev.zheyue.ui.App

class MainActivity : ComponentActivity() {
    private val store get() = (application as Zheyue).store
    private var importRequest by mutableIntStateOf(0)
    private var newOpening=true

    /** 冷启动和从后台回到主界面各测速和检查应用更新一次，权限对话框收起或页面重绘不触发。 */
    override fun onStart() {
        super.onStart()
        if (newOpening) {
            store.measureOnEntry()
            if (!BuildConfig.DEBUG) store.appUpdates.opened(store.prefs.value.appReminder)
        }
        newOpening=false
    }

    /** 配置变化沿用同一次打开的结果，应用退到后台后才准备下一次检查。 */
    override fun onStop() {
        if (!isChangingConfigurations) newOpening=true
        super.onStop()
    }
    private val permission = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) launchTunnel()
        else store.message("未授权 VPN，连接已取消")
    }
    private val notifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        (application as Zheyue).status.invalidate()
        if (!granted) store.message("可以从首页或桌面组件断开 VPN")
    }

    /** 从系统通知设置返回后同步渠道状态，无需重连。 */
    override fun onResume() {
        super.onResume()
        (application as Zheyue).status.invalidate()
    }

    /** 每次启动前检查系统是否仍然授予 VPN 权限。 */
    internal fun connect() {
        runCatching {
            val intent = VpnService.prepare(this)
            if (intent != null) permission.launch(intent) else launchTunnel()
        }.onFailure { store.message("系统无法打开 VPN 授权窗口，请检查系统 VPN 设置") }
    }

    /** Android 13 及以上仅首次连接请求通知权限；拒绝不会阻止手动控制 VPN。 */
    private fun launchTunnel() {
        runCatching { TunnelService.request(this,true) }
            .onFailure { store.message("系统限制了 VPN 启动，请检查前台服务权限") }
            .onSuccess {
                val options = getPreferences(MODE_PRIVATE)
                if (Build.VERSION.SDK_INT >= 33 && !options.getBoolean("asked",false)) {
                    options.edit { putBoolean("asked",true) }
                    notifications.launch(android.Manifest.permission.POST_NOTIFICATIONS)
                }
            }
    }

    /** 保留系统触控手势区域，由 Compose 处理键盘和安全边距。 */
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (lastNonConfigurationInstance!=null) newOpening=false
        enableEdgeToEdge()
        if (Build.VERSION.SDK_INT >= 29) window.decorView.isForceDarkAllowed = false
        if (intent.action == IMPORT && savedInstanceState==null) importRequest++
        setContent { App(store,importRequest,connect=::connect) }
    }

    /** 小组件首次使用且没有配置时，直接定位到导入页。 */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.action == IMPORT) importRequest++
    }

    companion object { const val IMPORT="dev.zheyue.OPEN_PROFILES" }
}
