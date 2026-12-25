package dev.zheyue

import android.Manifest
import android.annotation.SuppressLint
import android.app.*
import android.content.*
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.VpnService
import android.os.Build
import android.provider.Settings
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.view.View
import android.widget.RemoteViews
import androidx.core.content.edit
import androidx.core.net.toUri
import androidx.work.*
import dev.zheyue.data.*
import dev.zheyue.engine.TunnelService
import dev.zheyue.ui.widgetFlag
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

/** 前台通知与断开后的普通通知各有一个固定 ID，服务退出后不需要后台驻留。 */
class StatusCenter(private val app: Zheyue) {
    private val store get() = app.store
    private val manager = app.getSystemService(NotificationManager::class.java)
    private val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    private val revision=MutableStateFlow(0)
    private val local=app.getSharedPreferences("notification",Context.MODE_PRIVATE)
    private val hidden=MutableStateFlow(local.getBoolean("hidden",false))
    val dismissedState=hidden.asStateFlow()
    private var activeToken: String?=null
    // Android 已创建的通道不能由应用提级。只迁移未被用户调整的旧版低重要性默认值。
    val channelId: String by lazy {
        val old=manager.getNotificationChannel(LEGACY)
        when {
            manager.getNotificationChannel(CHANNEL)!=null -> CHANNEL
            old==null -> CHANNEL
            old.importance!=NotificationManager.IMPORTANCE_LOW -> LEGACY
            Build.VERSION.SDK_INT<29 || old.hasUserSetImportance() -> LEGACY
            Build.VERSION.SDK_INT>=30 && old.hasUserSetSound() -> LEGACY
            else -> CHANNEL
        }
    }
    private var foreground=false
    private var managed=false
    private var last: Pair<StatusInfo,Int>?=null

    companion object {
        private const val LEGACY="vpn"
        const val CHANNEL="vpn_controls"
        const val ACTIVE=31
        const val IDLE=32
        const val CONNECT="dev.zheyue.notification.CONNECT"
        const val REFRESH="dev.zheyue.notification.REFRESH"
        const val DISMISS="dev.zheyue.notification.DISMISS"
    }

    /** 为可交互的代理控制使用普通重要性，频繁切换线路也不发声、不振动。 */
    private fun channel() {
        if (manager.getNotificationChannel(channelId)==null) {
            val ch=NotificationChannel(channelId,"代理控制",NotificationManager.IMPORTANCE_DEFAULT)
            ch.description="查看当前线路和套餐，直接连接或断开 VPN"
            ch.setSound(null,null)
            ch.enableVibration(false)
            ch.enableLights(false)
            ch.setShowBadge(false)
            manager.createNotificationChannel(ch)
        }
    }

    /** 供通知设置页识别系统实际采用的级别。 */
    fun lowImportance() = (manager.getNotificationChannel(channelId)?.importance ?: NotificationManager.IMPORTANCE_DEFAULT) < NotificationManager.IMPORTANCE_DEFAULT

    /** 同时检查系统权限、应用总开关和单独通道。 */
    fun enabled() = runCatching {
        (Build.VERSION.SDK_INT<33 || app.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)==PackageManager.PERMISSION_GRANTED) &&
            manager.areNotificationsEnabled() && manager.getNotificationChannel(channelId)?.importance!=NotificationManager.IMPORTANCE_NONE
    }.getOrDefault(false)

    /** 页面恢复或系统主题改变后重画通知，计时交由系统 Chronometer 负责。 */
    fun invalidate() { revision.update { it+1 } }

    /** 划掉通知后不因重进页面或套餐刷新而重发，手动恢复或下次连接才解除。 */
    fun dismiss(value: Boolean) {
        local.edit { putBoolean("hidden",value) }
        hidden.value=value
        invalidate()
    }

    /** 系统可能在重连之后才投递上一条删除事件，不能让它隐藏新的连接。 */
    fun onDismissed(token: String?) {
        if (foreground && token==activeToken || !foreground && token==null) dismiss(true)
    }

    /** 返回当前卡片是否已由用户收起。 */
    fun dismissed() = hidden.value

    /** 观察业务数据而非轮询控制器。秒表、连接列表和无关节点变化不会触发通知重发。 */
    fun observe() {
        runCatching { channel() }
        store.scope.launch(Dispatchers.Main) {
            store.ready.await()
            val session=store.session.map { Triple(it.phase,it.start,it.alwaysOn) }.distinctUntilChanged()
            val config=combine(store.vault,store.prefs,session,revision) { _,_,_,r -> r }
            val speed=combine(store.delays,store.probing,store.testing) { _,_,_ -> Unit }
            combine(config,speed,store.refreshingPlan,store.planResult) { _,_,_,_ -> Unit }.collect {
                runCatching { publish() }
            }
        }
        store.scope.launch {
            store.planResult.collectLatest { value ->
                if (value!=null) {
                    delay(4500)
                    store.planResult.compareAndSet(value,null)
                }
            }
        }
    }

    /** 在同一线程读取最新状态，避免排队中的旧事件在断开后重新发出连接中通知。 */
    private fun read(session: Session=store.session.value) = statusInfo(store.vault.value.current,store.prefs.value,
        session,store.delays.value,store.probing.value?.name,store.testingSelected,store.refreshingPlan.value,store.planResult.value)

    /** 首次前台化必须同步执行，不能等待订阅解密、权限回调或网络连接。 */
    fun begin(service: VpnService, always: Boolean) {
        channel()
        manager.cancel(IDLE)
        activeToken=android.os.SystemClock.elapsedRealtimeNanos().toString()
        val info=read(Session(phase=Phase.Starting,alwaysOn=always))
        service.startForeground(ACTIVE,notification(info))
        managed=always
        foreground=true
        last=null
        dismiss(false)
    }

    /** 停止前台后才允许发布普通待机通知，不将待机伪装成 VPN 服务。 */
    fun end() {
        foreground=false
        activeToken=null
        managed=false
        last=null
        invalidate()
    }

    /** 系统若禁止通知仍允许 VPN 运行。普通通知只有取得授权后才发布。 */
    @SuppressLint("MissingPermission")
    private fun publish() {
        val session=store.session.value
        val idle=session.phase==Phase.Idle
        if (idle==foreground || !idle && dismissed()) return
        val info=read(if (session.phase==Phase.Starting) session.copy(alwaysOn=managed) else session)
        val key=info to revision.value
        if (last==key) return
        if (idle && (info.id==null || !info.keep || dismissed())) {
            manager.cancel(IDLE)
        } else if (enabled()) {
            manager.notify(if (idle) IDLE else ACTIVE,notification(info))
        } else {
            last=null
            return
        }
        last=key
    }

    /** 仅打开本应用的透明确认页，已有 VPN 授权时会直接连接。 */
    fun connectIntent() = Intent(app,WidgetActivity::class.java).setAction(CONNECT)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)

    /** 对常开 VPN 只提供系统管理入口，不能通过通知绕过常开策略。 */
    fun manageIntent() = Intent(Settings.ACTION_VPN_SETTINGS).takeIf { it.resolveActivity(app.packageManager)!=null }
        ?: Intent(app,MainActivity::class.java)

    /** 已连接和未连接使用不同 PendingIntent，重复点按也不反转当前状态。 */
    private fun primary(info: StatusInfo): PendingIntent? = when {
        info.phase==Phase.Stopping -> null
        info.phase==Phase.Idle -> PendingIntent.getActivity(app,51,connectIntent(),flags)
        info.managed -> PendingIntent.getActivity(app,52,manageIntent(),flags)
        else -> PendingIntent.getService(app,53,Intent(app,TunnelService::class.java).setAction(TunnelService.STOP),flags)
    }

    /** 不携带地址、请求头或授权密钥，异步任务必须复核本地订阅版本。 */
    private fun refresh(info: StatusInfo): PendingIntent? {
        if (!info.remote || info.refreshing) return null
        val intent=Intent(app,StatusReceiver::class.java).setAction(REFRESH)
            .setData(android.net.Uri.Builder().scheme("zheyue").authority("plan").appendPath(info.id).appendPath(info.revision.toString()).build())
        return PendingIntent.getBroadcast(app,54,intent,flags)
    }

    /** 折叠态保留直接开关。大字体、窄屏和兼容模式改用系统自带操作区。 */
    internal fun notification(info: StatusInfo): Notification {
        val settings=app.resources.configuration
        val simple=info.plain || settings.fontScale>1.15f || settings.screenWidthDp<350
        val tap=PendingIntent.getActivity(app,50,Intent(app,MainActivity::class.java),flags)
        val builder=Notification.Builder(app,channelId).setSmallIcon(R.drawable.ic_notify)
            .setContentTitle(info.title).setContentText(info.summary).setSubText("VPN")
            .setContentIntent(tap).setOngoing(info.phase!=Phase.Idle).setOnlyAlertOnce(true)
            .setCategory(Notification.CATEGORY_SERVICE).setVisibility(Notification.VISIBILITY_SECRET)
            .setColor(app.getColor(R.color.shade_blue)).setShowWhen(false)
        if (Build.VERSION.SDK_INT>=31 && info.phase!=Phase.Idle)
            builder.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
        val active=info.phase!=Phase.Idle
        val delete=Intent(app,StatusReceiver::class.java).setAction(DISMISS)
        // 把标识放入 data，确保不同连接不会共享被 FLAG_UPDATE_CURRENT 覆盖的回调。
        if (active) delete.data="zheyue://dismiss/$activeToken".toUri()
        builder.setDeleteIntent(PendingIntent.getBroadcast(app,55,delete,flags))
        val main=if (info.controls) primary(info) else null
        val update=if (info.controls) refresh(info) else null
        if (!info.controls) {
            // 前台服务仍需提供通知。此处不附带线路、套餐、计时器或代理操作。
            builder.setContentTitle("VPN ${info.state}").setContentText("点按打开折跃").setSubText(null)
        } else if (simple) {
            val text=listOf(info.detail,info.plan,if (info.refreshing) "刷新中…" else info.feedback.orEmpty())
                .filter { it.isNotBlank() }.joinToString("\n")
            builder.setStyle(Notification.BigTextStyle().bigText(text))
            if (info.running) builder.setWhen(System.currentTimeMillis()-(android.os.SystemClock.elapsedRealtime()-info.start))
                .setShowWhen(true).setUsesChronometer(true)
            if (main!=null) builder.addAction(Notification.Action.Builder(null,info.action,main).build())
            if (update!=null) builder.addAction(Notification.Action.Builder(null,"刷新套餐",update).build())
        } else {
            builder.setStyle(Notification.DecoratedCustomViewStyle())
                .setCustomContentView(compact(info,main))
                .setCustomBigContentView(expanded(info,main,update))
        }
        return builder.build().apply {
            // 仅保护前台连接，断开后的普通待机卡片仍可批量清理。
            if (active) flags=flags or Notification.FLAG_NO_CLEAR
        }
    }

    /** 部分系统点通知是打开应用。右侧保留独立的 48dp 操作区，不依赖系统的展开手势。 */
    private fun compact(info: StatusInfo, main: PendingIntent?): RemoteViews {
        val view=RemoteViews(app.packageName,R.layout.status_compact)
        val summary=listOfNotNull(info.remaining?.let { "剩余 $it" },info.expiry).joinToString(" · ")
        val title=SpannableString(info.title)
        if (info.running) title.setSpan(ForegroundColorSpan(app.getColor(R.color.shade_green)),0,info.state.length,Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        view.setTextViewText(R.id.shade_compact_title,title)
        view.setTextViewText(R.id.shade_compact_detail,summary.ifEmpty { info.summary })
        // 颜色只表达会话状态，按钮标题和无障碍说明表达点击后要执行的动作。
        view.setImageViewResource(R.id.shade_compact_power,if (info.running) R.drawable.shade_power_on else R.drawable.shade_power_off)
        view.setContentDescription(R.id.shade_compact_power,info.action)
        view.setOnClickPendingIntent(R.id.shade_compact_power,main)
        view.visible(R.id.shade_compact_power,main!=null)
        return view
    }

    /** 展开视图保留国旗、状态色和两个独立按钮，空字段从布局中移除。 */
    private fun expanded(info: StatusInfo, main: PendingIntent?, update: PendingIntent?): RemoteViews {
        val v=RemoteViews(app.packageName,R.layout.status_expanded)
        val dot=when (info.phase) {
            Phase.Running -> R.color.shade_green
            Phase.Idle -> R.color.shade_muted
            else -> R.color.shade_amber
        }
        v.setTextViewText(R.id.shade_state,SpannableString("●  ${info.state}").apply {
            setSpan(ForegroundColorSpan(app.getColor(dot)),0,1,Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            setSpan(android.text.style.RelativeSizeSpan(.72f),0,1,Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        })
        v.setTextViewText(R.id.shade_feedback,info.feedback.orEmpty())
        val timer=info.running && info.feedback==null
        v.visible(R.id.shade_timer,timer)
        v.setChronometer(R.id.shade_timer,info.start,null,timer)
        v.visible(R.id.shade_flag,info.country.length==2)
        if (info.country.length==2) v.setImageViewBitmap(R.id.shade_flag,widgetFlag(info.country,app.resources.displayMetrics.density))
        v.setTextViewText(R.id.shade_node,info.node)
        v.setTextViewText(R.id.shade_delay,info.detail)
        val tint=when {
            !info.running || info.probing || info.delay==null -> R.color.shade_muted
            info.delay<=0 || info.delay>=500 -> R.color.shade_red
            info.delay>=200 -> R.color.shade_amber
            else -> R.color.shade_green
        }
        v.setTextColor(R.id.shade_delay,app.getColor(tint))
        v.visible(R.id.shade_plan,info.remaining!=null || info.expiry!=null)
        v.visible(R.id.shade_left,info.remaining!=null)
        v.visible(R.id.shade_right,info.expiry!=null)
        v.visible(R.id.shade_divider,info.remaining!=null && info.expiry!=null)
        v.setTextViewText(R.id.shade_amount,info.remaining.orEmpty())
        v.setTextColor(R.id.shade_amount,app.getColor(if (info.exhausted) R.color.shade_red else R.color.shade_blue))
        v.setTextViewText(R.id.shade_date,info.expiry.orEmpty())
        v.setTextViewText(R.id.shade_main_label,info.action)
        v.setImageViewResource(R.id.shade_power,if (info.running) R.drawable.power_glyph else R.drawable.shade_stop)
        v.setTextColor(R.id.shade_main_label,if (info.running) Color.WHITE else app.getColor(R.color.shade_ink))
        v.setInt(R.id.shade_main,"setBackgroundResource",if (info.running) R.drawable.shade_active else R.drawable.shade_neutral)
        v.setOnClickPendingIntent(R.id.shade_main,main)
        v.visible(R.id.shade_refresh,info.remote)
        v.setTextViewText(R.id.shade_refresh_label,if (info.refreshing) "刷新中…" else "刷新套餐")
        v.setOnClickPendingIntent(R.id.shade_refresh,update)
        return v
    }

    /** RemoteViews 重用旧布局时显式恢复显示状态。 */
    private fun RemoteViews.visible(id: Int, show: Boolean) = setViewVisibility(id,if (show) View.VISIBLE else View.GONE)
}

/** 广播只负责提交任务，下载不占用广播的短生命周期，也不从后台打开界面。 */
class StatusReceiver: BroadcastReceiver() {
    /** 删除通知只影响显示，不发送停止服务指令。相同订阅的刷新请求合并。 */
    override fun onReceive(context: Context, intent: Intent) {
        val app=context.applicationContext as Zheyue
        if (intent.action==StatusCenter.DISMISS) {
            app.status.onDismissed(intent.data?.lastPathSegment)
            return
        }
        if (intent.action!=StatusCenter.REFRESH) return
        val path=intent.data?.pathSegments ?: return
        if (path.size!=2) return
        val revision=path[1].toLongOrNull() ?: return
        val pending=goAsync()
        app.store.scope.launch {
            try {
                val request=OneTimeWorkRequestBuilder<PlanWorker>()
                    .setInputData(workDataOf("id" to path[0],"revision" to revision)).build()
                WorkManager.getInstance(app).enqueueUniqueWork("plan-"+path[0],ExistingWorkPolicy.KEEP,request)
                    .result.get(6,java.util.concurrent.TimeUnit.SECONDS)
            } catch (_: Exception) { app.store.message("套餐刷新暂不可用，请稍后重试") }
            finally { pending.finish() }
        }
    }
}

/** 用与首页一致的刷新逻辑，只提交当前订阅同一版本的套餐快照。 */
class PlanWorker(ctx: Context, params: WorkerParameters): CoroutineWorker(ctx,params) {
    /** 进程重建后重新读取加密配置，忽略已经切换或修改的订阅。 */
    override suspend fun doWork(): Result {
        val store=(applicationContext as Zheyue).store
        store.ready.await()
        val p=store.vault.value.current ?: return Result.success()
        if (p.id==inputData.getString("id") && p.updated==inputData.getLong("revision",-1L))
            store.refreshPlan(p.id,p.updated).join()
        return Result.success()
    }
}
