package dev.zheyue

import android.app.Activity
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.net.VpnService
import android.os.Bundle
import android.view.View
import android.widget.RemoteViews
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.lifecycleScope
import dev.zheyue.data.*
import dev.zheyue.engine.TunnelService
import dev.zheyue.ui.widgetFlag
import dev.zheyue.ui.widgetLatency
import kotlinx.coroutines.launch

/** 使用标准 RemoteViews，组件与应用共享连接状态，不在桌面常驻轮询。 */
class PowerWidget : AppWidgetProvider() {
    /** 添加、重启或桌面重建时读取本机状态。 */
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        render(context,ids)
    }

    /** 窄于一行文字的桌面格子只显示开关。 */
    override fun onAppWidgetOptionsChanged(context: Context, manager: AppWidgetManager, id: Int, options: Bundle) {
        render(context,intArrayOf(id))
    }

    /** 升级安装后刷新旧的 PendingIntent。 */
    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context,intent)
        if (intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) update(context)
    }

    companion object {
        /** 部分厂商会接受请求但不显示固定窗口，最终以系统分配的组件 ID 为准。 */
        fun installedIds(context: Context): Set<Int> = runCatching {
            context.getSystemService(AppWidgetManager::class.java)
                .getAppWidgetIds(ComponentName(context,PowerWidget::class.java)).toSet()
        }.getOrDefault(emptySet())

        /** 只有系统桌面声明支持时才调用固定小组件接口。 */
        fun pin(context: Context): Boolean {
            val manager = context.getSystemService(AppWidgetManager::class.java)
            return runCatching {
                manager.isRequestPinAppWidgetSupported &&
                    manager.requestPinAppWidget(ComponentName(context,PowerWidget::class.java),null,null)
            }.getOrDefault(false)
        }

        /** 同时更新所有已放置的组件。 */
        fun update(context: Context) {
            val ids = installedIds(context)
            if (ids.isNotEmpty()) render(context,ids.toIntArray())
        }

        /** 使用真实连接状态；未授权或冷启动时由透明 Activity 完成检查。 */
        private fun render(context: Context, ids: IntArray) {
            val store = (context.applicationContext as Zheyue).store
            val phase = store.session.value.phase
            val active = phase == Phase.Running
            val profile = store.vault.value.current
            val info = widgetInfo(profile,store.delays.value,store.probing.value?.name,store.testingSelected)
            val flag = info.country.takeIf { it.length == 2 }?.let { widgetFlag(it,context.resources.displayMetrics.density) }
            val dark = when (store.prefs.value.theme) {
                Appearance.Light -> false
                Appearance.Dark -> true
                Appearance.System -> context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
            }
            val state = when (phase) {
                Phase.Idle -> "未连接"
                Phase.Starting -> "连接中"
                Phase.Running -> "已连接"
                Phase.Stopping -> "断开中"
            }
            val manager = context.getSystemService(AppWidgetManager::class.java)
            val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            val intent = Intent(context,WidgetActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            val toggle = PendingIntent.getActivity(context,42,intent,flags)
            val content = PendingIntent.getActivity(context,43,Intent(context,MainActivity::class.java),flags)
            for (id in ids) {
                val bounds = manager.getAppWidgetOptions(id)
                val width = bounds.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH).takeIf { it>0 } ?: 166
                val height = bounds.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT).takeIf { it>0 } ?: 84
                // 窄长网格把节点放在整行，横向较宽的 MIUI 网格保持左信息右开关。
                val iconOnly = width < 102
                val stacked = width in 102..148 && height >= 74
                val compact = width < 149
                val view = RemoteViews(context.packageName,if (stacked) R.layout.widget_narrow else R.layout.widget)
                if (!stacked) view.setViewVisibility(R.id.widget_info,if (iconOnly) View.GONE else View.VISIBLE)
                val showState = height >= 57 || profile == null
                view.setViewVisibility(R.id.widget_state,if (showState) View.VISIBLE else View.GONE)
                view.setViewVisibility(R.id.widget_delay,if (profile == null) View.GONE else View.VISIBLE)
                view.setViewVisibility(R.id.widget_flag,if (flag == null || (!stacked && width < 133)) View.GONE else View.VISIBLE)
                if (flag != null) view.setImageViewBitmap(R.id.widget_flag,flag)
                view.setInt(R.id.widget_card,"setBackgroundResource",if (dark) R.drawable.widget_dark else R.drawable.widget_light)
                view.setTextColor(R.id.widget_title,if (dark) Color.WHITE else Color.rgb(16,17,22))
                val secondary = if (dark) Color.rgb(182,189,204) else Color.rgb(87,97,116)
                val green = if (dark) Color.rgb(68,213,152) else Color.rgb(1,123,80)
                view.setTextColor(R.id.widget_state,if (active) green else secondary)
                view.setTextColor(R.id.widget_delay,secondary)
                view.setTextViewText(R.id.widget_state,if (compact) state else "折跃 · $state")
                view.setTextViewText(R.id.widget_title,if (width>=245) info.fullName else info.name)
                view.setContentDescription(R.id.widget_title,info.fullName)
                view.setTextViewText(R.id.widget_delay,widgetLatency(info,phase,dark,compact))
                view.setInt(R.id.widget_button,"setBackgroundResource",if (active) R.drawable.power_on else R.drawable.power_off)
                view.setImageViewResource(R.id.widget_button,if (active) R.drawable.power_glyph else R.drawable.power_idle)
                val action = when (phase) {
                    Phase.Idle -> "连接折跃 VPN"
                    Phase.Starting -> "取消连接"
                    Phase.Running -> "断开折跃 VPN"
                    Phase.Stopping -> "正在断开"
                }
                val description = if (iconOnly) "${info.fullName}，$state，$action" else "$state，$action"
                view.setContentDescription(R.id.widget_button,description)
                view.setOnClickPendingIntent(R.id.widget_card,toggle)
                view.setOnClickPendingIntent(R.id.widget_button,toggle)
                view.setOnClickPendingIntent(R.id.widget_node,content)
                view.setOnClickPendingIntent(R.id.widget_state,content)
                manager.updateAppWidget(id,view)
            }
        }
    }
}

/** 由桌面点击直接进入本组件，不经后台广播二次拉起页面。 */
class WidgetActivity : ComponentActivity() {
    private val store get() = (application as Zheyue).store
    private val permission = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode==Activity.RESULT_OK) startVpn() else finish()
    }

    /** 已有配置且授权有效时，不打开应用首页。 */
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        asking = savedInstanceState?.getBoolean("asking") == true
        if (asking) return
        lifecycleScope.launch {
            store.ready.await()
            // 通知和快捷开关发出的“开启”只允许启动，迟到的点击不能断开刚建立的隧道。
            if (intent.action==StatusCenter.CONNECT && store.session.value.phase!=Phase.Idle) {
                finish()
                return@launch
            }
            when {
                store.session.value.phase==Phase.Stopping -> finish()
                store.session.value.phase!=Phase.Idle -> {
                    runCatching { TunnelService.request(this@WidgetActivity,false) }
                        .onFailure { Toast.makeText(this@WidgetActivity,"请从折跃首页断开 VPN",Toast.LENGTH_LONG).show() }
                    finish()
                }
                store.vault.value.current==null -> {
                    startActivity(Intent(this@WidgetActivity,MainActivity::class.java)
                        .setAction(MainActivity.IMPORT).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
                    finish()
                }
                else -> {
                    runCatching {
                        val prepare = VpnService.prepare(this@WidgetActivity)
                        if (prepare == null) startVpn() else {
                            asking=true
                            permission.launch(prepare)
                        }
                    }.onFailure {
                        Toast.makeText(this@WidgetActivity,"请从折跃首页完成 VPN 授权",Toast.LENGTH_LONG).show()
                        finish()
                    }
                }
            }
        }
    }

    private var asking = false

    /** 避免弹出系统 VPN 确认时因旋转而发送两次授权请求。 */
    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean("asking",asking)
        super.onSaveInstanceState(outState)
    }

    /** 在桌面操作带来的前台窗口内启动，厂商限制时给出可操作的说明。 */
    private fun startVpn() {
        runCatching { TunnelService.request(this,true) }.onFailure {
            Toast.makeText(this,"请打开折跃连接，并检查后台运行权限",Toast.LENGTH_LONG).show()
        }
        finish()
    }
}
