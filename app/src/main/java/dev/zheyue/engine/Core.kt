package dev.zheyue.engine

import android.content.Context
import android.os.ParcelFileDescriptor
import android.system.Os
import android.system.OsConstants
import dev.zheyue.data.*
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.Closeable
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/** 常驻启动线程保证 Linux 父线程生存期不短于子进程。 */
internal object Child {
    init { System.loadLibrary("launcher") }
    val launcher = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    /** 传递只在子进程有效的网卡和管道。 */
    external fun spawn(binary: String, home: String, input: Int, output: Int, tun: Int): Int
    /** 返回 0 表示仍在运行，正数为编码后的退出状态。 */
    external fun reap(pid: Int, block: Boolean): Int
}

/** 保护模式仍可按规则拦截请求，将直连目标改为所选节点，保留原配置供关闭后恢复。 */
internal fun protectedRules(source: List<String>): List<String> {
    val rules = source.map { rule ->
        val fields = rule.split(',').toMutableList()
        val index = if (fields.first()=="MATCH") 1 else 2
        if (fields.getOrNull(index)=="DIRECT") fields[index] = "GLOBAL"
        fields.joinToString(",")
    }
    // Mihomo 会跳过不支持 UDP 的策略组。不能让跳过 MATCH 后的隐式 DIRECT 接管。
    val complete=if (rules.lastOrNull()?.startsWith("MATCH,")==true) rules else rules + "MATCH,GLOBAL"
    return if (complete.last() in setOf("MATCH,REJECT","MATCH,REJECT-DROP")) complete else complete+"MATCH,REJECT"
}

/** 用固定模板隔离订阅文件的其他顶层字段。只在建立 VPN 后传入 fd 3。 */
fun coreConfig(profile: Profile, prefs: Prefs, withTun: Boolean, plan: TunnelPlan=TunnelPlan()): JSONObject {
    val nodes = listOf(profile.current) + profile.nodes.filterNot { it.name == profile.current.name }
    val servers = DnsEndpoint.custom(prefs.dns).orEmpty().ifEmpty {
        listOf("https://dns.alidns.com/dns-query","https://doh.pub/dns-query")
    }
    val dual=!withTun || !plan.compatibility
    val dns = JSONObject().put("enable",true).put("ipv6",dual)
        .put("enhanced-mode", if (prefs.fakeIp || prefs.protectIp) "fake-ip" else "redir-host")
        .put("fake-ip-range6",if (dual) "fc00:19:80::1/64" else "")
        .put("fake-ip-range","198.18.0.1/16").put("nameserver",JSONArray(servers))
        .put("default-nameserver",JSONArray(DnsEndpoint.bootstrap(servers)))
        .put("proxy-server-nameserver",JSONArray(profile.nodeServers.ifEmpty { servers }))
    if (withTun && plan.directV4 && !prefs.protectIp) {
        // 只限制 DIRECT 在拿到域名后的二次解析。保留上游已有的 h3 参数与代理端 AAAA。
        dns.put("direct-nameserver",JSONArray(servers.map { server ->
            server + (if ('#' in server) "&" else "#") + "disable-ipv6=true"
        }))
    }
    // 独立的节点解析器只负责代理服务器本身，不改变普通网站、系统或其他订阅的 DNS。
    if (profile.nodeDns.isNotEmpty()) dns.put("proxy-server-nameserver-policy",NodeDns.encode(profile.nodeDns))
    val group = JSONObject().put("name","GLOBAL").put("type","select").put("proxies",JSONArray(nodes.map { it.name }))
    val groups = JSONArray().put(group)
    // 校验和单个节点测速不运行订阅组的周期检查。启用防泄漏时禁止组内 DIRECT 绕过。
    val policy = profile.policy
    val usePolicy = withTun && policy.enabled && !prefs.protectIp
    if (usePolicy) policy.groups.forEach { item ->
        groups.put(item.config(policy.choices[item.name],DelayProbe.targets.first()))
    }
    if (!prefs.protectIp && policy.fakeIpFilter.isNotEmpty()) dns.put("fake-ip-filter",JSONArray(policy.fakeIpFilter))
    val rules = when {
        prefs.protectIp -> protectedRules(profile.rules)
        usePolicy -> policy.rules(profile.rules)
        else -> profile.rules
    }
    val root = JSONObject().put("mode",prefs.effectiveMode.name.lowercase()).put("allow-lan",false).put("ipv6",true)
        // 统一延迟由 Mihomo 在同一条链路上复测，避免将不同协议的首次握手直接计入节点 RTT。
        .put("unified-delay",true)
        .put("external-controller-unix","ctl.sock").put("log-level","info").put("find-process-mode","off")
        .put("profile",JSONObject().put("store-selected",false).put("store-fake-ip",false))
        .put("dns",dns).put("proxies",JSONArray(nodes.map { JSONObject(it.config) }))
        .put("proxy-groups",groups).put("rules",JSONArray(rules))
    if (withTun) root.put("tun",JSONObject().put("enable",true).put("stack","gvisor").put("mtu",plan.mtu)
        .put("file-descriptor",3).put("auto-route",false).put("auto-detect-interface",false)
        .put("inet6-address",if (dual) JSONArray(listOf("fdfe:dcba:9876::1/126")) else JSONArray())
        .put("dns-hijack",JSONArray(listOf("any:53","tcp://any:53"))))
    return root
}

/** 每个实例有独立工作目录，校验与测速完全不接管设备流量。 */
class Core(private val context: Context, private val dir: File, private val diagnostic: ((String) -> Unit)? = null) : Closeable {
    val api = Controller(File(dir,"ctl.sock"),context)
    private var pid = -1
    // 上层主动关闭（例如切换配置回滚失败）与进程自行退出必须区分。
    @Volatile internal var closeRequested=false
        private set
    private val ready = AtomicBoolean()
    private val failed = AtomicBoolean()
    private var activeSettings: Prefs? = null
    private var hasTunnel = false
    // 切换订阅和回滚复用同一个 fd，不能重新猜测地址族或 MTU。
    private var tunnelPlan=TunnelPlan()
    private val updateRoute=UpdateRoute()
    internal val updateClient get()=updateRoute.client

    /** 只给持续运行的 VPN 实例附加更新入口，订阅验证和测速实例不监听端口。 */
    private fun runtimeConfig(profile:Profile,prefs:Prefs,tun:Boolean):JSONObject {
        val config=coreConfig(profile,prefs,tun,tunnelPlan)
        return if (tun) updateRoute.configure(config) else config
    }
    @Volatile private var configError: String? = null

    /** 只从启动错误提取序号和类别。内部报错可能含地址、密码或整行配置，不能原样显示。 */
    private fun describeError(line: String, profile: Profile): String? {
        val match = Regex("""proxy (\d{1,5}):""").find(line)
        if (match!=null) {
            val index=match.groupValues[1].toInt()
            val nodes=listOf(profile.current)+profile.nodes.filterNot { it.name==profile.current.name }
            val node=nodes.getOrNull(index) ?: return "内核无法加载节点，请检查协议配置"
            val position=profile.nodes.indexOf(node)+1
            val protocol=JSONObject(node.config).optString("type").takeIf { it.matches(Regex("[a-z0-9-]{1,16}")) }.orEmpty()
            return "第 $position 个节点（$protocol）配置无效，已保留原配置"
        }
        return when {
            "proxy group" in line -> "策略组无法加载，请检查分组成员和依赖"
            "rules[" in line -> "内核无法加载分流规则，请检查配置详情"
            "dns" in line.lowercase() -> "DNS 配置无法加载，请检查上游格式"
            else -> null
        }
    }

    /** 内核热重载同样需要离线地理库。仅首次使用时复制，避免改写正在读取的文件。 */
    private fun prepareGeo(profile: Profile) {
        val db = File(dir,"Country.mmdb")
        if (db.isFile || profile.rules.none { it.startsWith("GEOIP,") }) return
        val temp = File(dir,"Country.mmdb.tmp")
        context.assets.open("Country.mmdb").use { src -> temp.outputStream().use { src.copyTo(it) } }
        check(temp.renameTo(db))
    }

    /** 复用已授权的同一张网卡。先由内核解析配置，只有确认新组和网卡状态后上层才提交。 */
    fun replace(profile: Profile, mode: Mode) {
        val settings = checkNotNull(activeSettings).copy(mode=mode)
        prepareGeo(profile)
        val json = runtimeConfig(profile,settings,hasTunnel).toString().replace("\\/","/")
        api.call("/configs?force=false","PUT",JSONObject().put("payload",json),timeout=12500)
        check(!failed.get() && alive())
        check(api.call("/proxies/GLOBAL").getString("now")==profile.selected)
        val config = api.call("/configs")
        check(config.getString("mode").equals(settings.effectiveMode.name,true))
        if (hasTunnel) check(config.getJSONObject("tun").optBoolean("enable"))
        // 防止旧订阅已经建立的长连接在界面切换后继续通过原出口传输。
        api.call("/connections","DELETE")
        activeSettings=settings
    }

    /** 启动后同时验证 API 与 TUN，避免把仅有 VPN 图标误报为成功。 */
    suspend fun start(p: Profile, settings: Prefs, fd: Int = -1, plan: TunnelPlan=TunnelPlan()) {
        tunnelPlan=plan
        // Android JSONObject 将 / 写为 \/。内核使用 YAML 解析器，不接受该可选 JSON 转义。
        val input = runtimeConfig(p,settings,fd >= 0).toString().replace("\\/","/").toByteArray()
        val bin = context.applicationInfo.nativeLibraryDir + "/libmihomo.so"
        if (!File(bin).canExecute()) throw InputError("找不到适用的内核，请安装 arm64 完整版")
        dir.mkdirs()
        File(dir,"ctl.sock").delete()
        // 地理分流使用随包校验过的离线库，避免首次连接前依赖外部下载。
        prepareGeo(p)
        val (readFromApp,writer) = ParcelFileDescriptor.createPipe()
        val (reader,writeToApp) = ParcelFileDescriptor.createPipe()
        try {
            withContext(Child.launcher + NonCancellable) {
                pid = Child.spawn(bin,dir.path,readFromApp.fd,writeToApp.fd,fd)
            }
            if (pid <= 0) throw InputError("无法启动本机内核")
            readFromApp.close()
            writeToApp.close()
            // 排空管道避免内核写满阻塞，绝不向 logcat 转发 URL 和节点内容。
            thread(isDaemon=true,name="core-events") {
                runCatching {
                    ParcelFileDescriptor.AutoCloseInputStream(reader).bufferedReader().useLines { lines ->
                        lines.forEach { line ->
                            if (fd>=0) updateRoute.observe(line)
                            diagnostic?.invoke(line)
                            if (!ready.get() && "parse config error" in line.lowercase()) configError=describeError(line,p)
                            if ("Tun adapter listening at" in line) ready.set(true)
                            if ("Start TUN listening error" in line) failed.set(true)
                        }
                    }
                }
            }
            ParcelFileDescriptor.AutoCloseOutputStream(writer).use { it.write(input) }
            repeat(100) {
                if (failed.get()) throw InputError("虚拟网卡初始化失败")
                if (!alive()) throw InputError(configError ?: "内核未能加载配置，请检查节点或规则")
                if ((fd < 0 || ready.get()) && runCatching { api.call("/proxies/GLOBAL").getString("now") }.getOrNull() == p.current.name) {
                    hasTunnel = fd >= 0
                    activeSettings = settings
                    return
                }
                delay(60)
            }
            throw InputError("内核启动超时，请检查配置")
        } catch (e: Throwable) {
            if (pid <= 0) reader.close()
            close()
            throw e
        } finally {
            readFromApp.close()
            writeToApp.close()
            writer.close()
            input.fill(0)
        }
    }

    /** 仅在完成回收前记录有效 PID。 */
    @Synchronized fun alive(): Boolean {
        if (pid > 0) {
            val code = Child.reap(pid,false)
            if (code != 0) {
                diagnostic?.invoke("child status $code")
                pid = -1
            }
        }
        return pid > 0
    }

    /** 先正常关闭，超时后只终止本实例尚未被回收的子进程。 */
    @Synchronized override fun close() {
        closeRequested=true
        if (alive()) {
            runCatching { Os.kill(pid,OsConstants.SIGTERM) }
            for (i in 0..24) {
                if (!alive()) break
                Thread.sleep(20)
            }
            if (alive()) {
                runCatching { Os.kill(pid,OsConstants.SIGKILL) }
                Child.reap(pid,true)
                pid = -1
            }
        }
        updateRoute.close()
        dir.deleteRecursively()
    }
}
