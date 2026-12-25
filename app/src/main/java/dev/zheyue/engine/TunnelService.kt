package dev.zheyue.engine

import android.content.Context
import android.content.Intent
import android.net.*
import android.os.SystemClock
import android.os.Build
import dev.zheyue.*
import dev.zheyue.data.*
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.flow.update
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

/** 仅在 Android 返回系统 VPN 授权后启动。所有生命周期事件在服务作用域内串行处理。 */
class TunnelService : VpnService() {
    private val store get() = (application as Zheyue).store
    private val work = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    private var sessionJob: Job? = null
    private var lastCommand = 0
    private val networkVersion = AtomicInteger()
    private val connectivity by lazy { getSystemService(ConnectivityManager::class.java) }
    private val callback = object : ConnectivityManager.NetworkCallback() {
        /** 默认网络切换时保留原网卡，后续新建连接由系统选路。 */
        override fun onAvailable(network: Network) { networkVersion.incrementAndGet() }
    }

    /** 系统管理的 VPN 需要从系统设置关闭。旧系统不推测常开状态。 */
    private fun alwaysOn(): Boolean? = if (Build.VERSION.SDK_INT>=29) runCatching { isAlwaysOn }.getOrNull() else null

    /** 仅系统明确返回已开启时显示断线阻断已生效。 */
    private fun lockdown(): Boolean? = if (Build.VERSION.SDK_INT>=29) runCatching { isLockdownEnabled }.getOrNull() else null

    /** Android 的常开启动可能没有自定义 action，必须已有系统授权并由系统控制。 */
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastCommand = startId
        if (intent?.action==STOP) {
            if (sessionJob!=null && alwaysOn()==true) {
                store.message("始终开启的 VPN 请在系统 VPN 设置中关闭")
                return START_NOT_STICKY
            }
            if (sessionJob == null) stopSelfResult(startId) else stopTunnel()
            return START_NOT_STICKY
        }
        val systemStart = !BuildConfig.DEBUG && intent?.action in listOf(null,SERVICE_INTERFACE) &&
            (Build.VERSION.SDK_INT<29 || alwaysOn()==true) && prepare(this)==null
        if (intent?.action!=START && !systemStart) {
            if (sessionJob==null) stopSelfResult(startId)
            return START_NOT_STICKY
        }
        if (sessionJob != null) return START_NOT_STICKY
        try {
            (application as Zheyue).status.begin(this,alwaysOn()==true)
        } catch (_: RuntimeException) {
            store.message("系统限制了前台服务，请打开折跃检查 VPN 权限")
            stopSelf(startId)
            return START_NOT_STICKY
        }
        store.session.value = Session(phase=Phase.Starting,alwaysOn=alwaysOn())
        val job = work.launch {
            try {
                connectivity.registerDefaultNetworkCallback(callback)
                store.ready.await()
                // 变更名单仅替换当前服务内的网卡与内核。停止或撤销授权会取消整个循环。
                while (isActive) {
                    runTunnel()
                    ensureActive()
                }
            } catch (e: CancellationException) { throw e }
            catch (e: InputError) { store.message(e.text) }
            catch (e: Exception) { store.diagnostic?.invoke(e.javaClass.simpleName); store.message("VPN 启动失败，请检查系统授权与网络") }
        }
        sessionJob = job
        // 快速连点时任务可能在第一次调度之前被取消。此时协程体内的 finally 不会执行，
        // 因此由 Job 的完成回调统一回收服务，并在主线程串行处理授权撤销与界面请求。
        job.invokeOnCompletion { main.post { if (sessionJob === job) finishTunnel() } }
        return START_NOT_STICKY
    }

    /** 先配置双栈虚拟网卡，再按构建版本添加应用范围。 */
    private fun builder(): Builder {
        val b = Builder().setSession("折跃").setMtu(1500).setBlocking(true)
            .addAddress("198.18.0.1",30).addDnsServer("198.18.0.2").addRoute("0.0.0.0",0)
            // 同一个虚拟 DNS 已能回答 A 与 AAAA，不额外公布没有监听 DoT 的 IPv6 虚拟地址。
            .addAddress("fdfe:dcba:9876::1",126).addRoute("::",0)
        // 两种地址族都由网卡接管，代理服务器仍可按订阅的 ip-version 选择出站网络。
        return b
    }

    /** 网卡句柄始终由服务和内核共同持有，取消、异常、正常结束走同一释放路径。 */
    private suspend fun runTunnel() {
        val (profile,prefs) = store.mutation.withLock {
            val p = store.vault.value.current ?: throw InputError("请先添加订阅")
            p to store.prefs.value
        }
        currentCoroutineContext().ensureActive()
        val builder=builder()
        // 实验版只允许测试进程，正式版使用最新保存的应用范围。两种名单不能混用。
        val applied=if (BuildConfig.DEBUG) {
            builder.addAllowedApplication("dev.zheyue.lab.test")
            null
        } else builder.applyAppRouting(prefs.effectiveApps,this)
        val fd = builder.establish() ?: throw InputError("系统未授予 VPN 权限")
        fd.use {
            Core(this,File(filesDir,"tunnel"),store.diagnostic).use { core ->
                core.start(profile,prefs,fd.fd)
                currentCoroutineContext().ensureActive()
                store.mutation.withLock {
                    currentCoroutineContext().ensureActive()
                    store.live = core
                    store.session.value = Session(Phase.Running,SystemClock.elapsedRealtime(),alwaysOn=alwaysOn(),lockdown=lockdown(),appliedApps=applied)
                }
                try {
                    if (applied==null) collectStatistics(core)
                    else untilAppRoutingChanges(store.prefs,applied) { collectStatistics(core) }
                    currentCoroutineContext().ensureActive()
                    // 先禁用切换线路等操作，再退出两个 use 释放旧内核和网卡，避免新旧连接并存。
                    store.mutation.withLock {
                        currentCoroutineContext().ensureActive()
                        store.session.update { state ->
                            if (state.phase==Phase.Running) Session(phase=Phase.Starting,alwaysOn=state.alwaysOn,lockdown=state.lockdown)
                            else state
                        }
                    }
                } finally { store.cancelAutomatic(); store.live = null }
            }
        }
    }

    /** 基于单调时钟计算速率，网络变更时只关闭旧连接，已有虚拟网卡保持不变。 */
    private suspend fun collectStatistics(core: Core) = coroutineScope {
        var prev = SystemClock.elapsedRealtime()
        var version = networkVersion.get()
        var lastName = store.vault.value.current?.selected
        var lastProfile = ""
        var lastLabel = ""
        var wasAutomatic = false
        var lastCheck = 0L
        var probe: Job? = null
        var errors = 0
        while (currentCoroutineContext().isActive) {
            delay(1000)
            if (!core.alive()) throw InputError("内核已退出，VPN 已断开")
            val networkChanged = networkVersion.get() != version
            if (networkChanged) {
                version = networkVersion.get()
                if (store.prefs.value.reconnect) runCatching { core.api.call("/connections","DELETE") }
            }
            val profile = store.vault.value.current
            val revision = profile?.let { "${it.id}#${it.updated}" }.orEmpty()
            val nowTick = SystemClock.elapsedRealtime()
            val prefs = store.prefs.value
            val label = profile?.connectionLabel(prefs).orEmpty()
            val needAuto = profile?.usesAutomatic(prefs)==true
            if (needAuto && (!wasAutomatic || networkChanged || revision!=lastProfile || nowTick-lastCheck>=AutomaticChoice.PERIOD_MS)) {
                // 网络切换或订阅变更后立即重测；已有的前台测速可复用，无需重复发请求。
                if (!store.isTesting) store.measure(automatic=true)
                lastCheck=nowTick
            }
            if (networkChanged || lastName != profile?.selected || revision!=lastProfile || lastLabel!=label || wasAutomatic!=needAuto) {
                probe?.cancel()
                if (!needAuto && profile!=null && !profile.usesPolicy(prefs) && prefs.effectiveMode!=Mode.Direct)
                    probe = launch { store.measureSelected(core) }
            }
            wasAutomatic=needAuto
            if (profile != null && (lastName != profile.selected || lastProfile!=revision || lastLabel!=label)) {
                lastName = profile.selected
                lastProfile = revision
                lastLabel = label
            }
            val snap = try { core.api.snapshot() } catch (_: Exception) {
                if (++errors >= 3) throw InputError("内核没有响应，已释放 VPN")
                continue
            }
            errors = 0
            val now = SystemClock.elapsedRealtime()
            val elapsed = (now-prev).coerceAtLeast(1)
            val old = store.session.value
            if (old.phase != Phase.Running) break
            val rate = Rate(((snap.down-old.down)*1000/elapsed).coerceAtLeast(0),((snap.up-old.up)*1000/elapsed).coerceAtLeast(0))
            val pollSystem = (now-old.start)/1000L/5L != old.elapsed/5L
            store.session.compareAndSet(old,old.copy(elapsed=(now-old.start)/1000, down=snap.down, up=snap.up,
                alwaysOn=if (pollSystem) alwaysOn() else old.alwaysOn,lockdown=if (pollSystem) lockdown() else old.lockdown,
                samples=(old.samples + rate).takeLast(60), flows=snap.flows, counts=(old.counts + snap.flows.size).takeLast(60)))
            prev = now
        }
    }

    /** 回收在前台进行，只有完成之后才允许再次连接。 */
    private fun finishTunnel() {
        runCatching { connectivity.unregisterNetworkCallback(callback) }
        sessionJob = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        (application as Zheyue).status.end()
        // 先将本次停止提交给系统，最后再向桌面和应用发布可连接状态。
        // 若已有更新的指令排队，只结束已处理的那一批，避免误停尚未提到前台的新服务。
        stopSelfResult(lastCommand)
        store.session.value = Session()
    }

    /** 重复断开合并为一个操作。 */
    private fun stopTunnel() {
        val job = sessionJob ?: return
        store.session.value = store.session.value.copy(phase=Phase.Stopping)
        job.cancel()
    }

    /** 包括系统设置中手动撤销 VPN 的场景。 */
    override fun onRevoke() { main.post { stopTunnel() } }

    /** 服务销毁时停止统计并交由 use 块关闭所有资源。 */
    override fun onDestroy() {
        work.cancel()
        super.onDestroy()
    }

    companion object {
        const val START = "dev.zheyue.START"
        const val STOP = "dev.zheyue.STOP"
        /** 平台授权只交给 Activity 处理，服务从不绕过系统提示。 */
        fun request(context: Context, start: Boolean) {
            val i = Intent(context,TunnelService::class.java).setAction(if (start) START else STOP)
            if (start) context.startForegroundService(i) else context.startService(i)
        }
    }
}
