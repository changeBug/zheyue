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
import java.net.Inet4Address
import java.net.Inet6Address

/** 仅在 Android 返回系统 VPN 授权后启动。所有生命周期事件在服务作用域内串行处理。 */
class TunnelService : VpnService() {
    private val store get() = (application as Zheyue).store
    private val work = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    private var sessionJob: Job? = null
    private var lastCommand = 0
    private val networks=NetworkTracker()
    private var nextRebuildAt=0L
    private val connectivity by lazy { getSystemService(ConnectivityManager::class.java) }
    private val callback = object : ConnectivityManager.NetworkCallback() {
        /** 应用自身在 VPN 之外，只监听此进程的默认网络，不能混用备用蜂窝链路。 */
        override fun onAvailable(network: Network) {
            networks.available(network.networkHandle)
            store.log.event(VpnEvent.Available)
        }

        /** 不在回调里同步查询系统。门户认证和系统验证状态不代表地址族可达性。 */
        override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
            val physical=caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN) &&
                !caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
            networks.capability(network.networkHandle,physical,SystemClock.elapsedRealtime())
        }

        /** 排除链路本地地址和不可达路由。保留特定前缀、内网 IPv6 及 NAT64。 */
        override fun onLinkPropertiesChanged(network: Network, link: LinkProperties) {
            val routes=link.routes.filter { Build.VERSION.SDK_INT<33 || it.type==RouteInfo.RTN_UNICAST }
            val addresses=link.linkAddresses.map { it.address }.filterNot {
                it.isAnyLocalAddress || it.isLoopbackAddress || it.isLinkLocalAddress || it.isMulticastAddress
            }
            val has6=addresses.any { it is Inet6Address }
            val route6=routes.any { it.isDefaultRoute && it.destination.address is Inet6Address }
            val v4=addresses.any { it is Inet4Address } &&
                routes.any { it.isDefaultRoute && it.destination.address is Inet4Address }
            val partial=has6 || route6 || routes.any {
                val address=it.destination.address
                address is Inet6Address && !address.isLinkLocalAddress && !address.isMulticastAddress && !address.isLoopbackAddress
            }
            val path=NetworkPath(network.networkHandle,v4,has6 && route6,partial,
                Build.VERSION.SDK_INT>=30 && link.nat64Prefix!=null,
                link.dnsServers.mapNotNull { it.hostAddress }.toSet(),if (Build.VERSION.SDK_INT>=29) link.mtu else 0)
            networks.changed(path,SystemClock.elapsedRealtime())
        }

        /** 断网保留当前隧道，不能据此判定内核异常。 */
        override fun onLost(network: Network) {
            networks.lost(network.networkHandle)
            store.log.event(VpnEvent.Lost)
        }
    }

    /** 首次启动短暂等待链路回调。离线或系统未回报则保持原双栈配置。 */
    private suspend fun initialPath(): NetworkPath? = withTimeoutOrNull(1200) {
        var path=networks.stable(SystemClock.elapsedRealtime(),350)
        while (path==null) {
            delay(50)
            path=networks.stable(SystemClock.elapsedRealtime(),350)
        }
        path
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
            store.log.event(VpnEvent.Stop)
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
        store.log.event(if (systemStart) VpnEvent.SystemStart else VpnEvent.Start)
        try {
            (application as Zheyue).status.begin(this,alwaysOn()==true)
        } catch (_: RuntimeException) {
            store.log.event(VpnEvent.ForegroundDenied)
            store.message("系统限制了前台服务，请打开折跃检查 VPN 权限")
            stopSelf(startId)
            return START_NOT_STICKY
        }
        store.session.value = Session(phase=Phase.Starting,alwaysOn=alwaysOn())
        val job = work.launch {
            try {
                connectivity.registerDefaultNetworkCallback(callback)
                store.ready.await()
                val health=TunnelHealth()
                var reconnecting=false
                // 重建只发生在同一服务内，前一轮网卡和内核完全关闭后才允许建立下一轮。
                while (isActive) {
                    store.reconnectRequested.value=false
                    try {
                        runTunnel(health,reconnecting)
                    } catch (fault: TunnelFault) {
                        ensureActive()
                        store.log.event(fault.reason)
                        if (!health.allowRecovery(SystemClock.elapsedRealtime())) {
                            store.log.event(VpnEvent.Limit)
                            throw InputError("内核短时间内多次异常，请查看诊断日志")
                        }
                        store.log.event(VpnEvent.Recover)
                        store.message("内核异常，正在恢复连接")
                    }
                    ensureActive()
                    reconnecting=true
                }
            } catch (e: CancellationException) { throw e }
            catch (e: InputError) { store.log.event(VpnEvent.StartFailed); store.message(e.text) }
            catch (e: Exception) { store.log.event(VpnEvent.StartFailed); store.diagnostic?.invoke(e.javaClass.simpleName); store.message("VPN 启动失败，请检查系统授权与网络") }
        }
        sessionJob = job
        // 快速连点时任务可能在第一次调度之前被取消。此时协程体内的 finally 不会执行，
        // 因此由 Job 的完成回调统一回收服务，并在主线程串行处理授权撤销与界面请求。
        job.invokeOnCompletion { main.post { if (sessionJob === job) finishTunnel() } }
        return START_NOT_STICKY
    }

    /** 不调用 allowFamily，兼容模式中未配置的 IPv6 由 Android 阻止，避免绕过 VPN。 */
    private fun builder(plan: TunnelPlan): Builder {
        val b = Builder().setSession("折跃").setMtu(plan.mtu).setBlocking(true)
            .addAddress("198.18.0.1",30).addDnsServer("198.18.0.2").addRoute("0.0.0.0",0)
        // Android 10 起，目标 API 29 以上应用建立的 VPN 默认按流量计费。
        // false 让系统动态继承底层网络的计费属性，切到蜂窝或计费热点时仍受流量限制。
        if (Build.VERSION.SDK_INT>=29) b.setMetered(false)
        if (!plan.compatibility) b.addAddress("fdfe:dcba:9876::1",126).addRoute("::",0)
        return b
    }

    /** 网卡句柄始终由服务和内核共同持有，取消、异常、正常结束走同一释放路径。 */
    private suspend fun runTunnel(health: TunnelHealth, reconnecting: Boolean) {
        val path=initialPath()
        val (profile,prefs) = store.mutation.withLock {
            val p = store.vault.value.current ?: throw InputError("请先添加订阅")
            p to store.prefs.value
        }
        currentCoroutineContext().ensureActive()
        val plan=path?.plan(prefs.ipv4Compatibility) ?: TunnelPlan()
        val monitor=PathMonitor(path,plan,prefs.ipv4Compatibility)
        store.log.network(path?.family ?: NetworkFamily.Unknown,plan)
        val builder=builder(plan)
        // 实验版只允许测试进程，正式版使用最新保存的应用范围。两种名单不能混用。
        val applied=if (BuildConfig.DEBUG) {
            builder.addAllowedApplication("dev.zheyue.lab.test")
            null
        } else builder.applyAppRouting(prefs.effectiveApps,this)
        store.log.routing(prefs,applied,profile.usesPolicy(prefs))
        store.log.event(VpnEvent.Establish)
        val fd = builder.establish() ?: throw InputError("系统未授予 VPN 权限")
        fd.use {
            val observe: (String) -> Unit = { line ->
                store.log.observe(line)
                store.diagnostic?.invoke(line)
            }
            Core(this,File(filesDir,"tunnel"),observe).use { core ->
                store.log.event(VpnEvent.StartCore)
                core.start(profile,prefs,fd.fd,plan)
                currentCoroutineContext().ensureActive()
                store.mutation.withLock {
                    currentCoroutineContext().ensureActive()
                    store.live = core
                    store.session.value = Session(Phase.Running,SystemClock.elapsedRealtime(),alwaysOn=alwaysOn(),lockdown=lockdown(),appliedApps=applied)
                }
                health.success()
                store.log.event(if (reconnecting) VpnEvent.Reconnected else VpnEvent.Running)
                try {
                    untilAppRoutingChanges(store.prefs,applied,store.reconnectRequested) { collectStatistics(core,health,monitor) }
                    currentCoroutineContext().ensureActive()
                    if (applied?.matches(store.prefs.value.effectiveApps)==false) store.log.event(VpnEvent.ScopeChange)
                } finally {
                    // 释放前先阻止对旧内核的操作。主动停止期间保持 Stopping，取消信号由外层继续处理。
                    withContext(NonCancellable) {
                        store.mutation.withLock {
                            store.session.update { state ->
                                if (state.phase==Phase.Running) Session(phase=Phase.Starting,alwaysOn=state.alwaysOn,lockdown=state.lockdown)
                                else state
                            }
                            store.cancelAutomatic()
                            store.live=null
                        }
                    }
                }
            }
        }
    }

    /** 分开处理 DNS、会话和网卡。切网不计入内核故障恢复次数。 */
    private fun handleNetwork(core: Core, monitor: PathMonitor): Boolean {
        val now=SystemClock.elapsedRealtime()
        val path=networks.stable(now) ?: return false
        val reconnect=store.prefs.value.reconnect
        val action=monitor.accept(path,reconnect)
        if (action==PathAction.None) return false
        if (action==PathAction.Rebuild) {
            // 反复交接时只对冷却结束后的稳定出口重新建网，不向外层排队多个启动请求。
            if (now>=nextRebuildAt && store.session.value.phase==Phase.Running) {
                nextRebuildAt=now+15_000L
                store.log.event(VpnEvent.Reconfigure)
                store.reconnectRequested.value=true
            }
            return false
        }
        val flushed=runCatching { core.api.call("/cache/dns/flush","POST") }.isSuccess
        store.log.event(if (flushed) VpnEvent.DnsFlush else VpnEvent.FlushFailed)
        if (action!=PathAction.Reset) return false
        val reset=runCatching { core.api.call("/connections","DELETE") }.isSuccess
        store.log.event(if (reset) VpnEvent.NetworkReset else VpnEvent.ResetFailed)
        return true
    }

    /** 基于单调时钟计算速率，网络回调只提交快照，由同一个协程消费。 */
    private suspend fun collectStatistics(core: Core, health: TunnelHealth, monitor: PathMonitor) = coroutineScope {
        var prev = SystemClock.elapsedRealtime()
        var lastName = store.vault.value.current?.selected
        var lastProfile = ""
        var lastLabel = ""
        var wasAutomatic = false
        var lastCheck = 0L
        var probe: Job? = null
        var lastSample = prev
        var statsFailed=false
        while (currentCoroutineContext().isActive) {
            delay(1000)
            if (!core.alive()) health.confirm(VpnEvent.CoreExit,core.closeRequested)
            val networkChanged=handleNetwork(core,monitor)
            currentCoroutineContext().ensureActive()
            if (store.reconnectRequested.value) break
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
                if (lastProfile.isNotEmpty() && (lastName!=profile.selected || lastProfile!=revision)) {
                    store.log.event(VpnEvent.RouteChange)
                }
                lastName = profile.selected
                lastProfile = revision
                lastLabel = label
            }
            val snap = try { core.api.snapshot() }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) {
                currentCoroutineContext().ensureActive()
                if (!statsFailed) store.log.event(VpnEvent.StatsFailed)
                statsFailed=true
                // 与统计接口独立核验，解析失败、统计响应过大或业务请求超时均不直接重启。
                val problem=health.failure {
                    val tun=core.api.call("/configs").optJSONObject("tun")
                    tun?.opt("enable") as? Boolean
                }
                if (problem!=null) health.confirm(problem,core.closeRequested)
                continue
            }
            health.success()
            if (statsFailed) store.log.event(VpnEvent.StatsBack)
            statsFailed=false
            val now = SystemClock.elapsedRealtime()
            val elapsed = (now-prev).coerceAtLeast(1)
            val old = store.session.value
            if (old.phase != Phase.Running) break
            val rate = Rate(((snap.down-old.down)*1000/elapsed).coerceAtLeast(0),((snap.up-old.up)*1000/elapsed).coerceAtLeast(0))
            val pollSystem = (now-old.start)/1000L/5L != old.elapsed/5L
            store.session.compareAndSet(old,old.copy(elapsed=(now-old.start)/1000, down=snap.down, up=snap.up,
                alwaysOn=if (pollSystem) alwaysOn() else old.alwaysOn,lockdown=if (pollSystem) lockdown() else old.lockdown,
                samples=(old.samples + rate).takeLast(60), flows=snap.flows, counts=(old.counts + snap.flows.size).takeLast(60)))
            if (now-lastSample>=30_000L) {
                lastSample=now
                if (snap.flows.isNotEmpty()) store.log.sample(store.session.value)
            }
            prev = now
        }
    }

    /** 回收在前台进行，只有完成之后才允许再次连接。 */
    private fun finishTunnel() {
        runCatching { connectivity.unregisterNetworkCallback(callback) }
        sessionJob = null
        store.reconnectRequested.value=false
        store.log.event(VpnEvent.End)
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
    override fun onRevoke() {
        store.log.event(VpnEvent.Revoked)
        main.post { stopTunnel() }
    }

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
