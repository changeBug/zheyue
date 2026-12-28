package dev.zheyue

import android.app.Application
import android.content.Context
import dev.zheyue.data.*
import dev.zheyue.engine.Core
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File

class Zheyue : Application() {
    val store by lazy { Store(this) }
    val status by lazy { StatusCenter(this) }

    /** 只观察会改变桌面显示的值，网速、秒表和其他节点的测速不会产生额外的桌面 IPC。 */
    override fun onCreate() {
        super.onCreate()
        status.observe()
        store.scope.launch {
            val details = combine(store.vault,store.delays,store.probing,store.testing) { vault,delays,probe,testing ->
                widgetInfo(vault.current,delays,probe?.name,testing)
            }.distinctUntilChanged()
            combine(store.session.map { it.phase }.distinctUntilChanged(),
                store.prefs.map { it.theme }.distinctUntilChanged(),details) { phase,theme,info ->
                Triple(phase,theme,info)
            }.collect { runCatching { PowerWidget.update(this@Zheyue) } }
        }
    }

    /** 跟随系统主题时同步刷新桌面。 */
    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        status.invalidate()
        store.scope.launch { runCatching { PowerWidget.update(this@Zheyue) } }
    }
}

/** 进程级状态。Activity 重建不应重启隧道，后台刷新与前台编辑共享一个写入锁。 */
class Store(val app: Context) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    internal val appUpdates=AppUpdates(app,scope,route={
        if (session.value.phase==Phase.Running) checkNotNull(live?.updateClient) else null
    })
    private val storage = Storage(app)
    val vault = MutableStateFlow(Vault())
    val prefs = MutableStateFlow(storage.settings())
    val session = MutableStateFlow(Session())
    internal val log=DiagnosticLog(scope,app.noBackupFilesDir,prefs.value.recordDiagnostics)
    internal val reconnectRequested=MutableStateFlow(false)

    /** 仅向现有服务发送一次请求，不启动新服务，不改节点、分流或名单。 */
    internal fun reconnect() {
        if (session.value.phase==Phase.Running && reconnectRequested.compareAndSet(false,true)) {
            log.event(VpnEvent.Manual)
            log.sample(session.value)
        }
    }

    val notice = MutableStateFlow<Notice?>(null)
    val delays = MutableStateFlow<Map<String,Int>>(emptyMap())
    internal class Probe(val name: String)
    internal val probing = MutableStateFlow<Probe?>(null)
    internal var allowWidgetProbes = true
    val busy = MutableStateFlow(false)
    val updating = MutableStateFlow<String?>(null)
    val switching = MutableStateFlow(false)
    val refreshingPlan = MutableStateFlow<String?>(null)
    val planResult = MutableStateFlow<PlanResult?>(null)
    internal val progress = MutableStateFlow<ProbeProgress?>(null)
    internal val testing = combine(progress,vault) { round,data ->
        round?.includes(data.current?.selected)==true
    }.distinctUntilChanged()
    internal val testingSelected get() = progress.value?.includes(vault.value.current?.selected)==true
    internal val isTesting get() = progress.value!=null
    val loaded = MutableStateFlow(false)
    val mutation = Mutex()
    private val schedules=ProfileWork(app)
    private val refreshLock=Mutex()
    private val entries=EntryGate()
    private val firstProfileReady=CompletableDeferred<Unit>()
    private var readFailed = false
    @Volatile var live: Core? = null
    internal var diagnostic: ((String) -> Unit)? = null
    @Volatile private var measure: Job? = null
    private var autoRound = 0
    private var pendingFullProbe = false
    @Volatile private var backgroundProbe = false

    val ready = scope.async {
        try {
            val saved = storage.read()
            delays.value = saved.current?.recentDelays().orEmpty()
            vault.value = saved
        }
        catch (_: Exception) { readFailed = true; message("无法解密本机订阅，已保留原文件") }
        finally { loaded.value = true }
    }

    init {
        scope.launch {
            try { restoreSchedules(reset=false) }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { message("订阅定时任务未恢复，请重新打开应用") }
        }
    }

    /** 事件通过状态发送，点击撤销后只应用于原订阅。 */
    fun message(text: String, undo: String? = null) {
        notice.value = Notice(text,undo,vault.value.current?.id)
    }

    /** 普通偏好即时持久化。 */
    @Synchronized fun preference(change: (Prefs) -> Prefs) {
        val next = change(prefs.value)
        storage.save(next)
        if (next.recordDiagnostics!=prefs.value.recordDiagnostics) log.enable(next.recordDiagnostics)
        prefs.value = next
    }

    /** 失败不覆盖内存中的可用版本。 */
    private fun save(data: Vault) {
        if (readFailed) throw InputError("本机订阅尚未解密，未覆盖任何数据")
        storage.write(data)
        vault.value = data
    }

    /** 只在持有写锁时替换出口。重载或存储失败要恢复原配置，不能只改界面。 */
    private fun saveRoute(next: Vault) {
        val before = vault.value.current
        val target = next.current
        if (before==null || target==null || session.value.phase==Phase.Idle) {
            save(next)
            return
        }
        if (session.value.phase!=Phase.Running) throw InputError("连接状态正在变化，请稍后再试")
        val core = live ?: throw InputError("连接未就绪，请稍后再试")
        val mode = prefs.value.mode
        try {
            core.replace(target,mode)
            check(live===core && session.value.phase==Phase.Running)
            save(next)
        } catch (e: Exception) {
            if (live===core && session.value.phase==Phase.Running) {
                try { core.replace(before,mode) }
                catch (_: Exception) {
                    core.close()
                    throw InputError("内核无法恢复，已断开并保留原订阅")
                }
            }
            throw InputError("切换未完成，已保留原订阅")
        }
    }

    /** 捕获展示友好的失败信息，保留协程取消信号。 */
    fun action(block: suspend () -> Unit) = scope.launch {
        try { ready.await(); block() }
        catch (e: CancellationException) { throw e }
        catch (e: InputError) { message(e.text) }
        catch (_: Exception) { message("操作未完成，请检查网络或配置后重试") }
    }

    /** 校验下载内容并单独启动无网卡的内核。只在校验完成后串行提交。 */
    suspend fun import(title: String, url: String, auto: Boolean, raw: String? = null, old: Profile? = null, background: Boolean = false, plan: UpdateSchedule? = null) {
        ready.await()
        if (!busy.compareAndSet(false,true)) throw InputError("订阅正在更新")
        updating.value = old?.id
        try {
            val response = if (raw == null) Subscription.fetch(url.trim()) else Subscription.Response(raw,null)
            val new = try { Subscription.parse(response.body,title,url.trim(),auto,old,response.usage) }
                catch (e: InputError) { throw e }
                catch (_: Exception) { throw InputError("无法解析订阅，请使用 Clash YAML 或节点链接列表") }
            Core(app,File(app.filesDir,"validate")).use { it.start(new,prefs.value) }
            mutation.withLock {
                val v = vault.value
                val latest = v.profiles.find { it.id == new.id }
                if (old != null && (latest == null || latest.updated != old.updated || latest.url != old.url))
                    throw InputError("订阅已更改，请刷新后重试")
                if (old == null && new.url.isNotEmpty() && v.profiles.any { it.url == new.url }) throw InputError("该链接已经导入")
                currentCoroutineContext().ensureActive()
                if (latest!=null && old?.schedule!=latest.schedule && (background || plan!=null))
                    throw InputError("更新计划已更改，请重新打开订阅")
                if (latest != null && v.current?.id == new.id && background) ensureIdle()
                if (latest!=null && latest.policy.enabled && !new.policy.enabled)
                    throw InputError("更新缺少已启用的订阅策略，已保留原配置")
                val names = new.nodes.map { it.name }.toSet()
                if (latest!=null && latest.selected !in names && new.warnings.any { it.startsWith("已跳过") })
                    throw InputError("更新中有节点无法解析，已保留当前线路")
                val schedule = if (new.url.isBlank()) UpdateSchedule.manual else plan ?: latest?.schedule ?: new.schedule
                val final = if (latest == null) new.copy(schedule=schedule) else new.copy(selected=latest.selected.takeIf { it in names } ?: new.selected,
                    favorites=latest.favorites.intersect(names),autoSelect=latest.autoSelect,
                    policy=new.policy.inherit(latest.policy),
                    schedule=schedule)
                val all = if (latest == null) v.profiles + final else v.profiles.map { if (it.id == final.id) final else it }
                val active = v.current?.id ?: final.id
                val next = Vault(all,active)
                if (final.id==active) saveRoute(next) else save(next)
                if (final.id == active) clearMeasurements()
                // 后台任务只登记下一期，不能取消自己。主动刷新可清掉此前的重试。
                if (background) schedules.enqueue(final) else schedules.replace(final)
            }
            if (!background) {
                val status = if (old == null) "已导入 ${new.nodes.size} 个节点" else "订阅已更新"
                message(if (new.warnings.isEmpty()) status else "$status，点订阅卡片查看兼容说明")
            }
        } finally { updating.value=null; busy.value = false }
    }

    /** 首页仅更新套餐快照。请求期间发生切换或完整更新时，丢弃迟到的结果。 */
    fun refreshPlan(expected: String, revision: Long?=null) = action {
        val source = vault.value.current?.takeIf { it.id==expected && (revision==null || revision==it.updated) && it.url.isNotBlank() } ?: return@action
        if (!refreshingPlan.compareAndSet(null,source.id)) return@action
        planResult.value=null
        try {
            val response = Subscription.fetch(source.url)
            val parsed = Subscription.parse(response.body,source.title,source.url,source.auto,source,response.usage)
            mutation.withLock {
                val v = vault.value
                val latest = v.current ?: return@withLock
                if (latest.id!=source.id || latest.updated!=source.updated || latest.url!=source.url) return@withLock
                val updated = latest.copy(usage=parsed.usage)
                if (latest.usage!=updated.usage) save(v.copy(profiles=v.profiles.map { if (it.id==updated.id) updated else it }))
                val result=if (updated.usage!=null) "套餐信息已刷新" else "服务商未提供套餐信息"
                planResult.value=PlanResult(source.id,source.updated,result)
                message(result)
            }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) {
            val current=vault.value.current
            if (current?.id==source.id && current.updated==source.updated) {
                planResult.value=PlanResult(source.id,source.updated,"刷新失败，已保留上次数据")
                message("刷新失败，已保留上次的套餐信息")
            }
        }
        finally { refreshingPlan.compareAndSet(source.id,null) }
    }

    /** 只提交当前订阅的周期，保留下载时间、节点和运行中的 VPN。 */
    suspend fun saveSchedule(id: String, plan: UpdateSchedule) = withContext(Dispatchers.IO) {
        mutation.withLock {
            val data=vault.value
            val source=data.profiles.find { it.id==id && it.url.isNotBlank() } ?: throw InputError("该订阅已移除")
            if (source.schedule!=plan) {
                val updated=source.copy(schedule=plan.copy(since=System.currentTimeMillis()))
                save(data.copy(profiles=data.profiles.map { if (it.id==id) updated else it }))
                schedules.replace(updated)
            }
        }
        message("已保存订阅更新计划")
    }

    /** 系统时钟或时区变化时重新换算本地时间，和编辑操作共用写锁。 */
    internal suspend fun restoreSchedules(reset: Boolean) {
        ready.await()
        if (readFailed) return
        mutation.withLock {
            schedules.restore(vault.value.profiles,reset)
        }
    }

    /** 每个工作只携带订阅 ID 和到期时间。执行前检查计划，已过期的任务不访问网络。 */
    internal suspend fun refreshDue(id: String, due: Long): Boolean {
        ready.await()
        if (readFailed) return false
        val profile=vault.value.profiles.find { it.id==id } ?: return true
        if (profile.due()!=due || due>System.currentTimeMillis()) {
            schedules.enqueue(profile,force=profile.due()==due)
            return true
        }
        return autoRefresh(profile)
    }

    /** 多份自动任务串行使用验证内核，用户编辑、手动刷新或取消计划后不再提交旧结果。 */
    private suspend fun autoRefresh(source: Profile): Boolean = refreshLock.withLock {
        val data=vault.value
        val current=data.profiles.find { it.id==source.id } ?: return@withLock true
        if (source.updated!=current.updated || source.schedule!=current.schedule || !current.auto) return@withLock true
        if (data.current?.id==source.id && session.value.phase!=Phase.Idle) return@withLock false
        try {
            import(current.title,current.url,true,old=current,background=true)
            true
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { false }
    }

    /** 活跃隧道不替换底层节点表，避免界面和真正出口不一致。 */
    private fun ensureIdle() {
        if (session.value.phase != Phase.Idle) throw InputError("请先断开，再更改正在使用的订阅")
    }

    /** 切换活动配置或删除用户明确指定的配置。 */
    fun changeProfile(id: String, remove: Boolean = false, expectedUpdate: Long? = null) = action {
        if (!switching.compareAndSet(false,true)) return@action
        try { mutation.withLock {
            val v = vault.value
            val item = v.profiles.find { it.id==id } ?: throw InputError("该订阅已移除")
            if (expectedUpdate!=null && item.updated!=expectedUpdate) throw InputError("订阅刚刚更新，请重新确认")
            if (!remove && v.current?.id==id) return@withLock
            if (remove && v.current?.id == id) ensureIdle()
            val items = v.profiles.filterNot { remove && it.id == id }
            val active = if (!remove) id else items.find { it.id == v.active }?.id ?: items.firstOrNull()?.id.orEmpty()
            val next = Vault(items,active)
            if (!remove) saveRoute(next) else save(next)
            if (v.active != active) clearMeasurements()
            if (remove) schedules.cancel(id)
            message(if (remove) "已删除订阅" else "已切换至${item.title}")
        } } finally { switching.value=false }
    }

    /** 策略选择只应用于对应的订阅版本。启用分组时暂停单一出口的自动选择。 */
    fun policy(source: Profile, enabled: Boolean, choices: Map<String,String>) = action {
        if (!switching.compareAndSet(false,true)) return@action
        try { mutation.withLock {
            val v=vault.value
            val item=v.profiles.find { it.id==source.id && it.updated==source.updated } ?: throw InputError("请重新打开最新配置")
            if (enabled && prefs.value.protectIp) throw InputError("请先关闭 IP 防泄漏再启用订阅策略")
            if (enabled && item.policy.targets.isEmpty()) throw InputError("没有可用的订阅策略")
            val nextPolicy = item.policy.inherit(item.policy.copy(enabled=enabled,choices=choices))
            val updated=item.copy(policy=nextPolicy,autoSelect=if (enabled) false else item.autoSelect)
            val next=v.copy(profiles=v.profiles.map { if (it.id==item.id) updated else it })
            if (v.current?.id==item.id) saveRoute(next) else save(next)
            message(if (enabled) "订阅策略已保存，在规则模式下生效" else "已恢复首页节点")
        } } finally { switching.value=false }
    }

    /** 分应用例外需要重新建立 Android 网卡，连接中不能仅切换界面开关。 */
    fun protect(enabled: Boolean) = action {
        mutation.withLock {
            if (session.value.phase!=Phase.Idle) throw InputError("请先断开 VPN，再更改 IP 防泄漏")
            preference { it.copy(protectIp=enabled) }
            message(if (enabled) "IP 防泄漏将在连接时生效" else "已恢复原来的分流设置")
        }
    }

    /** 开启后立刻检测，关闭时固定当前实际节点。手动测速已在运行时直接复用这一轮。 */
    fun automatic(expected: String, enabled: Boolean) = action {
        mutation.withLock {
            val v=vault.value
            val p=v.current?.takeIf { it.id==expected } ?: return@action
            if (p.usesPolicy(prefs.value))
                throw InputError("请先在订阅中关闭分组策略")
            if (p.autoSelect==enabled) return@action
            val updated=p.copy(autoSelect=enabled)
            save(v.copy(profiles=v.profiles.map { if (it.id==p.id) updated else it }))
            if (!enabled && backgroundProbe) measure?.cancel()
            if (enabled) autoRound=0
        }
        if (enabled) measure(automatic=true,first=true)
        else message("已固定当前节点")
    }

    /** 选择及收藏只更新当前订阅。内核成功切换后才更新显示。 */
    fun choose(name: String, star: Boolean = false, undo: Boolean = false, expected: String? = null) = action {
        mutation.withLock {
            val v = vault.value
            val p = v.current ?: return@withLock
            if (expected != null && p.id != expected) return@withLock
            val node = p.nodes.find { it.name == name } ?: return@withLock
            val next = if (star) p.copy(favorites=if (name in p.favorites) p.favorites-name else p.favorites+name)
            else {
                if (p.selected == name && !p.autoSelect) return@withLock
                if (session.value.phase in listOf(Phase.Starting,Phase.Stopping)) throw InputError("请等待连接状态稳定")
                if (p.usesPolicy(prefs.value))
                    throw InputError("当前使用订阅策略，请先在策略组里选择")
                if (name!=p.selected) live?.api?.select(name)
                p.copy(selected=name,autoSelect=false)
            }
            try { save(v.copy(profiles=v.profiles.map { if (it.id == p.id) next else it })) }
            catch (e: Exception) {
                if (!star) live?.api?.select(p.selected)
                throw e
            }
            if (!star) {
                if (backgroundProbe) measure?.cancel()
                message("已切换至${node.label}",if (!undo && prefs.value.undo && name!=p.selected) p.selected else null)
            }
        }
    }

    /** 与内核同步后更新模式。 */
    fun mode(value: Mode) = action {
        mutation.withLock {
            if (value==Mode.Direct && prefs.value.protectIp) throw InputError("请先在设置中关闭 IP 防泄漏")
            if (session.value.phase in listOf(Phase.Starting,Phase.Stopping)) throw InputError("请等待连接状态稳定")
            live?.api?.mode(value)
            preference { it.copy(mode=value) }
            if (live!=null) log.routing(prefs.value,session.value.appliedApps,vault.value.current?.usesPolicy(prefs.value)==true)
            if (vault.value.current?.usesAutomatic(prefs.value)!=true) cancelAutomatic()
        }
    }

    /** 切换配置时废弃旧测速结果。 */
    @Synchronized private fun clearMeasurements() {
        pendingFullProbe=false
        measure?.cancel()
        autoRound=0
        probing.value = null
        delays.value = vault.value.current?.recentDelays().orEmpty()
    }

    /** 缓存也使用加密配置文件，并与修改节点、收藏共用一把写入锁。 */
    private suspend fun cacheMeasurements(source: Profile, samples: Map<String,Int>) {
        if (samples.isEmpty()) return
        mutation.withLock {
            val v = vault.value
            val p = v.current ?: return@withLock
            if (p.id != source.id || p.updated != source.updated) return@withLock
            val now = System.currentTimeMillis()
            val data = p.measurements + samples.mapValues { LatencySample(it.value,now) }
            val updated = p.copy(measurements=data)
            // 缓存失败不影响正在使用的隧道，内存中的本次结果依然有效。
            runCatching { save(v.copy(profiles=v.profiles.map { if (it.id==p.id) updated else it })) }
        }
    }

    /** 连接、切换节点、切换网络时仅检测当前线路一次，断开时随服务一起取消。 */
    internal suspend fun measureSelected(core: Core) {
        if (!allowWidgetProbes || isTesting) return
        val status=(app as Zheyue).status
        if (PowerWidget.installedIds(app).isEmpty() && (!prefs.value.showControls || status.dismissed() || !status.enabled())) return
        val source = vault.value.current ?: return
        val probe = Probe(source.selected)
        probing.value = probe
        try {
            // 合并短时间内连续选择和网络变化，避免向已经切走的节点重复发请求。
            delay(450)
            if (isTesting || probing.value !== probe || live !== core || vault.value.current?.selected != probe.name) return
            val result = runCatching { core.api.delayMs(probe.name) }.getOrDefault(-1)
            currentCoroutineContext().ensureActive()
            val latest = vault.value.current
            if (isTesting || probing.value !== probe || live !== core ||
                latest?.id != source.id || latest.updated != source.updated || latest.selected != probe.name) return
            delays.update { it + (probe.name to result) }
            cacheMeasurements(source,mapOf(probe.name to result))
        } finally { probing.compareAndSet(probe,null) }
    }

    /** 自动结果必须仍属于同一订阅和同一轮操作。先切换内核再保存，写入失败回滚。 */
    private suspend fun finishMeasurement(source: Profile, samples: Map<String,Int>, automatic: Boolean, first: Boolean) {
        mutation.withLock {
            currentCoroutineContext().ensureActive()
            val v = vault.value
            val p = v.current?.takeIf { it.id==source.id && it.updated==source.updated } ?: return
            val best = if (p.usesAutomatic(prefs.value)) AutomaticChoice.best(p,samples,first) else null
            val now = System.currentTimeMillis()
            val stamp = p.measurements + samples.mapValues { LatencySample(it.value,now) }
            val stable = session.value.phase in listOf(Phase.Idle,Phase.Running)
            val next = if (stable && best!=null && best!=p.selected) best else p.selected
            if (next!=p.selected) live?.api?.select(next)
            val saved = p.copy(selected=next,measurements=stamp)
            try { save(v.copy(profiles=v.profiles.map { if (it.id==p.id) saved else it })) }
            catch (e: Exception) {
                if (next!=p.selected) live?.api?.select(p.selected)
                throw e
            }
            val ok = samples.values.count { it>0 }
            when {
                ok==0 && (first || !automatic) -> message(if (p.needsRefresh) "旧版订阅缺少解析配置，请先在订阅页刷新"
                    else "所有节点检测失败，请检查网络或在订阅卡片查看兼容说明")
                next!=p.selected || first && best!=null -> message("自动选择 · ${saved.current.label}  ${samples[next]} ms")
                !automatic -> message("测速完成，$ok / ${samples.size} 个节点可用")
            }
        }
    }

    /** 只提交同一份订阅的结果，避免切换和刷新后出现别的订阅的同名节点耗时。 */
    private suspend fun probeBatch(test: Core, p: Profile, targets: List<Node>, parallelism: Int,
        measured: java.util.concurrent.ConcurrentHashMap<String,Int>) = coroutineScope {
        val queue = java.util.concurrent.ConcurrentLinkedQueue(targets)
        repeat(minOf(parallelism,targets.size)) {
            launch {
                while (isActive) {
                    val name = queue.poll()?.name ?: break
                    val result = try { test.api.delayMs(name) }
                    catch (e: CancellationException) { throw e }
                    catch (_: Exception) { INVALID_RESPONSE }
                    ensureActive()
                    val current = vault.value.current
                    if (current?.id!=p.id || current.updated!=p.updated) break
                    // 同一节点首轮只出队一次。并发完成使用原子递增，补测覆盖旧值但不重复计数。
                    val initial = measured.put(name,result)==null
                    delays.update { previous ->
                        val latest=vault.value.current
                        if (latest?.id==p.id && latest.updated==p.updated) previous + (name to result) else previous
                    }
                    progress.update { it?.advance(initial) }
                }
            }
        }
    }

    /** 首次进入先更新当前订阅再测速，其余订阅不阻塞首轮测速。 */
    internal fun onEntry() {
        val event=entries.enter(prefs.value)
        if (!event.launch) {
            if (event.probe) action {
                // 冷启动下载期间反复进出，避免先对即将替换的旧节点发起测速。
                firstProfileReady.await()
                if (prefs.value.autoProbe && prefs.value.probeOnReturn) measure(opening=true)
            }
            return
        }
        action {
            val data=vault.value
            val startup=data.profiles.filter { it.auto && it.schedule.cycle==UpdateCycle.Launch }
            val active=data.current
            try {
                if (active!=null && session.value.phase==Phase.Idle) {
                    if (active in startup) autoRefreshOnEntry(active)
                    else if ((active.due() ?: Long.MAX_VALUE)<=System.currentTimeMillis()) autoRefresh(active)
                } else if (active!=null && active in startup) {
                    scope.launch { refreshOnLaunch(active) }
                }
            } finally {
                if (event.probe && prefs.value.autoProbe) measure(opening=true)
                firstProfileReady.complete(Unit)
            }
            for (item in startup) if (item.id!=active?.id) scope.launch { refreshOnLaunch(item) }
        }
    }

    /** 使用中的线路延后更新，切换订阅、停止 VPN 或修改计划时重新校验。 */
    private suspend fun refreshOnLaunch(source: Profile) {
        combine(session,vault,busy) { state,data,working ->
            val current=data.profiles.find { it.id==source.id }
            current?.schedule!=source.schedule || current.updated!=source.updated ||
                (!working && (state.phase==Phase.Idle || data.current?.id!=source.id))
        }.first { it }
        autoRefreshOnEntry(source)
    }

    /** 一份订阅下载失败不会影响其他订阅，也不会阻止旧节点正常测速。 */
    private suspend fun autoRefreshOnEntry(source: Profile) {
        if (!autoRefresh(source)) message("启动更新未完成，已保留原订阅")
    }

    /** 前台和手动测速覆盖所有节点，后台择优可以按批次检测。 */
    internal fun measure(automatic: Boolean=false, first: Boolean=false, opening: Boolean=false) {
        startMeasurement(automatic,first,opening,null,null)
    }

    /** 按钮只申请本行或完整分组的测速，不执行选路操作。 */
    internal fun measureTarget(source: Profile, target: ProbeTarget) {
        startMeasurement(false,false,false,source,target)
    }

    /** 同一时刻只允许一个独立测速内核。局部按钮不会误停已有任务。 */
    @Synchronized private fun startMeasurement(automatic: Boolean, first: Boolean, opening: Boolean,
        source: Profile?, target: ProbeTarget?) {
        val p=vault.value.current
        if (source!=null && (p?.id!=source.id || p.updated!=source.updated)) return
        val running=measure
        if (running!=null) {
            if (target!=null) return
            if (opening && progress.value?.target!=null) {
                pendingFullProbe=true
                return
            }
            if (!automatic && !opening) {
                pendingFullProbe=false
                running.cancel()
            } else if (opening && (running.isCancelled || backgroundProbe && progress.value?.total!=p?.nodes?.size)) {
                // 大订阅的后台择优只测一部分。合并多次进入，先释放旧探测器，停止按钮同时取消排队任务。
                pendingFullProbe=true
                running.cancel()
            }
            return
        }
        if (p==null || p.nodes.isEmpty()) {
            if (!opening && !automatic) message("请先导入订阅")
            return
        }
        if (automatic && !p.usesAutomatic(prefs.value)) return
        val targets=target?.resolve(p) ?: if (automatic) AutomaticChoice.batch(p,autoRound++) else p.nodes
        if (targets.isEmpty()) return
        backgroundProbe=automatic
        progress.value=ProbeProgress(targets.size,delays.value,target=target,
            members=if (targets.size==p.nodes.size) null else targets.mapTo(hashSetOf()) { it.name })
        probing.value=null
        val job=action {
            val measured=java.util.concurrent.ConcurrentHashMap<String,Int>()
            Core(app,File(app.filesDir,"probe")).use { test ->
                test.start(if (target==null) p else AutomaticChoice.probeProfile(p,targets),prefs.value)
                probeBatch(test,p,targets,4,measured)
            }
            val retry=AutomaticChoice.retries(targets,measured)
            if (retry.isNotEmpty()) {
                progress.update { it?.copy(retryTotal=retry.size) }
                // 释放首轮连接池和 DNS 缓存再补测。独立探测器启动失败仍需保存已测出的有效结果。
                delay(500)
                val latest=vault.value.current
                if (latest?.id!=p.id || latest.updated!=p.updated) return@action
                try {
                    Core(app,File(app.filesDir,"probe")).use { fresh ->
                        fresh.start(AutomaticChoice.probeProfile(p,retry),prefs.value)
                        probeBatch(fresh,p,retry,2,measured)
                    }
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) { currentCoroutineContext().ensureActive() }
            }
            if (target==null) finishMeasurement(p,measured,automatic || opening,first)
            else {
                // 局部样本不代表全订阅，不能用来替换当前线路或触发自动选择。
                cacheMeasurements(p,measured)
                currentCoroutineContext().ensureActive()
                when (target) {
                    is ProbeTarget.Single -> measured[target.name]?.let {
                        message("${targets.single().label} · ${latencyValue(it)}")
                    }
                    is ProbeTarget.Group -> {
                        val ok=measured.values.filter { it>0 }
                        val summary=ok.minOrNull()?.let { "最快 $it ms" } ?: "暂无可用节点"
                        message("${target.name ?: "未分组"} · ${ok.size}/${targets.size} 可用，$summary")
                    }
                }
            }
        }
        measure=job
        // 任务可能在第一次调度前就被停止。完成回调覆盖该路径，并确保旧内核关闭后才能重新测速。
        job.invokeOnCompletion {
            synchronized(this) {
                if (measure===job) {
                    measure=null
                    backgroundProbe=false
                    progress.value=null
                    if (pendingFullProbe) {
                        pendingFullProbe=false
                        measure(opening=true)
                    }
                }
            }
        }
    }

    /** 断开隧道后停止由连接触发的自动检测，保留用户手动发起的检测。 */
    @Synchronized fun cancelAutomatic() {
        if (backgroundProbe) measure?.cancel()
    }
}
