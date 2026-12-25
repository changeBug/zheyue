package dev.zheyue.data

import dev.zheyue.BuildConfig

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import org.yaml.snakeyaml.LoaderOptions
import org.yaml.snakeyaml.Yaml
import org.yaml.snakeyaml.constructor.SafeConstructor
import java.util.UUID
import java.util.concurrent.TimeUnit

/** 面向用户的错误仅使用固定文案，避免把订阅中的凭证带入日志或提示。 */
class InputError(val text: String) : Exception(text)

object Subscription {
    /** 正文和流量数据来自同一份响应，避免为套餐信息额外下载一次订阅。 */
    class Response(val body: String, val usage: SubscriptionUsage?)
    const val LIMIT = 4 * 1024 * 1024
    private val http = OkHttpClient.Builder().connectTimeout(12, TimeUnit.SECONDS)
        .callTimeout(35, TimeUnit.SECONDS).followSslRedirects(false).build()
    private val supported = setOf("ss","ssr","socks5","http","vmess","vless","trojan","snell",
        "hysteria","hysteria2","tuic","wireguard","anytls","mieru","shadowquic","gost-relay","trusttunnel","sudoku","ssh")
    private val reserved = setOf("DIRECT","GLOBAL","REJECT","REJECT-DROP","PASS","COMPATIBLE")
    private val localRules = listOf("IP-CIDR,127.0.0.0/8,DIRECT,no-resolve","IP-CIDR,10.0.0.0/8,DIRECT,no-resolve",
        "IP-CIDR,172.16.0.0/12,DIRECT,no-resolve","IP-CIDR,192.168.0.0/16,DIRECT,no-resolve",
        "IP-CIDR,169.254.0.0/16,DIRECT,no-resolve","DOMAIN-SUFFIX,local,DIRECT")
    private val blockedKeys = setOf("private-key-path","certificate","private-key-file","ca","ca-file",
        "client-cert","client-key","tls-cert","tls-key","interface-name","routing-mark","dialer-proxy",
        "provider-name","ip-version-policy","pcs","ech-key","include","proxy-provider","external-controller","path-file")

    /** 统一兼容常用协议别名，不允许将 DIRECT 作为代理节点导入。 */
    private fun normalizeType(type: String): String = when (val key=type.lowercase().trim()) {
        "hy2" -> "hysteria2"
        "hy" -> "hysteria"
        "shadowsocks" -> "ss"
        "shadowsocksr" -> "ssr"
        "socks","socks5h" -> "socks5"
        "https" -> "http"
        "wg" -> "wireguard"
        else -> key
    }

    /** 只接受 HTTPS，禁止明文重定向和 URL 账号字段。 */
    fun valid(url: String): Boolean {
        val u = url.toHttpUrlOrNull() ?: return false
        return u.isHttps && u.username.isEmpty() && u.password.isEmpty() && url.length <= 8192
    }

    /** 只需要节点文本的实验工具继续使用这个入口。 */
    fun download(url: String): String = fetch(url).body

    /** 同时限制解压后的流量与请求时长，拒绝错误页面，解析可选的套餐信息。 */
    fun fetch(url: String): Response {
        if (!valid(url)) throw InputError("请输入有效的 HTTPS 订阅链接")
        val req = Request.Builder().url(url).header("User-Agent","clash.meta/${BuildConfig.MIHOMO}").build()
        return http.newCall(req).execute().use { response ->
            if (!response.isSuccessful) throw InputError("获取订阅失败（HTTP ${response.code}）")
            val body = response.body ?: throw InputError("订阅内容为空")
            val source = body.source()
            if (body.contentLength() > LIMIT || source.request(LIMIT + 1L)) throw InputError("订阅超过 4 MB")
            Response(source.readUtf8(),SubscriptionUsage.fromHeaders(response.headers))
        }
    }

    /** 拒绝从远程配置读取本地文件和重定向内核路由。 */
    private fun clean(value: Any?, depth: Int = 0): Any {
        if (depth > 16) throw InputError("节点配置嵌套过深")
        return when (value) {
            is Map<*,*> -> JSONObject().apply {
                for ((k,v) in value) {
                    if (k !is String || v == null) continue
                    val key = k.lowercase().replace('_','-')
                    if (key in blockedKeys || key=="private-key" && normalizeType(value["type"].toString())!="wireguard") continue
                    put(k,clean(v,depth+1))
                }
            }
            is List<*> -> JSONArray(value.map { clean(it,depth+1) })
            is String, is Number, is Boolean -> value
            else -> throw InputError("节点字段格式不正确")
        }
    }

    /** 支持常见 YAML 锚点和合并键。限制实际展开后的总量，递归引用或膨胀内容立即中止。 */
    private fun verifySize(value: Any?, depth: Int=0, remaining: LongArray=longArrayOf(8L*LIMIT,350_000L)) {
        if (depth>32 || --remaining[1]<0 || remaining[0]<0) throw InputError("展开后的配置过大或嵌套过深")
        when (value) {
            is Map<*,*> -> value.forEach { (k,v) ->
                if (k is List<*> || k is Map<*,*>) throw InputError("配置字段名称不能是集合")
                if (k is String) remaining[0] -= k.length.toLong()
                verifySize(v,depth+1,remaining)
            }
            is List<*> -> value.forEach { verifySize(it,depth+1,remaining) }
            is String -> remaining[0] -= value.length.toLong()
        }
        if (remaining[0]<0) throw InputError("展开后的配置过大")
    }

    /** 提取白名单配置，禁止订阅控制本地监听、脚本、文件路径及管理接口。 */
    fun parse(raw: String, title: String, url: String, auto: Boolean, old: Profile? = null, usage: SubscriptionUsage? = null): Profile {
        val input = raw.trim().removePrefix("\uFEFF").trim()
        if (input.isEmpty() || input.length > LIMIT) throw InputError("订阅为空或超过 4 MB")
        val entries: List<JSONObject>
        var dns: Map<*,*>? = null
        var root: Map<*,*> = emptyMap<Any,Any>()
        val warnings = mutableListOf<String>()
        val providers = linkedMapOf<String,List<String>>()
        var skipped = 0
        if (input.startsWith("{") || Regex("(?m)^\\s*['\"]?(?:proxies|proxy-providers)['\"]?\\s*:").containsMatchIn(input)) {
            val opts = LoaderOptions().apply {
                isAllowDuplicateKeys = false
                maxAliasesForCollections = 128
                nestingDepthLimit = 32
                codePointLimit = LIMIT
            }
            val map = Yaml(SafeConstructor(opts)).load<Any>(input) as? Map<*,*> ?: throw InputError("订阅格式错误")
            verifySize(map)
            root = map
            dns = map["dns"] as? Map<*,*>
            val proxies = (map["proxies"] as? List<*>).orEmpty().toMutableList()
            val sources = map["proxy-providers"] as? Map<*,*>
            var omitted = 0
            sources?.forEach { (key,value) ->
                val spec = value as? Map<*,*>
                val inline = spec?.get("payload") as? List<*>
                if (key is String && spec?.get("type")=="inline" && inline!=null && spec["override"]==null) {
                    providers[key]=inline.mapNotNull { ((it as? Map<*,*>)?.get("name") as? String)?.trim() }
                    proxies.addAll(inline)
                } else omitted++
            }
            if (omitted>0) warnings.add("$omitted 个外部节点集合未加载，请使用内联订阅")
            if (proxies.isEmpty()) throw InputError("没有内联节点，请使用包含 proxies 的 Clash 配置")
            if (proxies.size>2048) throw InputError("节点数量超过 2048")
            entries = proxies.mapNotNull { item ->
                val node = item as? Map<*,*>
                val type = normalizeType(node?.get("type")?.toString().orEmpty())
                if (node==null || type !in supported || node.containsKey("dialer-proxy") ||
                    type=="ssh" && node.containsKey("private-key")) { skipped++; null }
                else (clean(node) as JSONObject).apply {
                    if (node["type"].toString().equals("https",true)) put("tls",true)
                    put("type",type)
                    if (type in setOf("hysteria2","hysteria") && !has("port") && has("ports"))
                        put("port",optString("ports").substringBefore(',').substringBefore('-').toIntOrNull())
                }
            }
            if (map.keys.any { it in setOf("script","listeners","external-controller","mixed-port","tun","sniffer","hosts") })
                warnings.add("脚本、监听、网卡、嗅探与 hosts 由折跃管理，不采用订阅设置")
            if (dns!=null && dns["enable"]!=false && listOf("proxy-server-nameserver","nameserver","default-nameserver").any { field ->
                val value=dns[field]
                value!=null && NodeDns.servers(value).isEmpty()
            }) warnings.add("部分 DNS 地址格式不支持，已使用可用上游")
        } else {
            val links = if ("://" in input) input else ShareLinks.base64(input)
            entries = links.lineSequence().map(String::trim).filter { it.isNotEmpty() && !it.startsWith('#') }
                .take(2049).mapNotNull { line ->
                    try { ShareLinks.parse(line) } catch (_: Exception) { skipped++; null }
                }.toList()
        }
        if (entries.isEmpty()) throw InputError("没有可用节点，请检查协议或改用 Clash YAML / JSON")
        if (entries.size+skipped>2048) throw InputError("节点数量超过 2048")
        if (skipped>0) warnings.add("已跳过 $skipped 个不支持的节点或外部依赖")
        val unverified = entries.count { it.optBoolean("skip-cert-verify") }
        if (unverified>0) warnings.add("$unverified 个节点由订阅指定跳过证书验证，请确认来源可信")
        val names = mutableSetOf<String>()
        val nodes = entries.mapIndexed { index,obj ->
            var key = obj.optString("name").trim()
            if (obj.optString("type") !in supported) throw InputError("订阅含不支持的节点类型")
            if (obj.optString("server").isBlank() || obj.optInt("port") !in 1..65535)
                throw InputError("第 ${index+1} 个节点的地址或端口不正确")
            // URI 列表没有按名称引用的分组，允许重名并按列表顺序稳定编号。YAML 重名则拒绝歧义。
            if (root.isEmpty() && key in names) {
                val base = key.take(188)
                var suffix = 2
                while ("$base ($suffix)" in names) suffix++
                key="$base ($suffix)"
            }
            if (key.isBlank() || key.length > 200 || key.any { it.isISOControl() } ||
                key.uppercase() in reserved || !names.add(key)) throw InputError("第 ${index+1} 个节点名称重复、为空或与保留名称冲突")
            Node(key,obj.put("name",key).toString())
        }
        val nodeTypes = entries.associate { it.getString("name") to it.getString("type") }
        val (rules,policy) = PolicyReader.read(root,nodeTypes,providers,localRules,warnings,old?.policy)
        val nodeDns = NodeDns.extract(dns,nodes)
        if (dns!=null && dns["enable"]!=false && listOf("nameserver-policy","proxy-server-nameserver-policy").any { key ->
            val policies=dns[key] as? Map<*,*>
            policies!=null && (policies.size>512 || policies.values.take(512).any { NodeDns.servers(it).isEmpty() })
        }) warnings.add("节点 DNS 规则含无法使用的地址或超出数量限制，未匹配时使用节点默认上游")
        return Profile(old?.id ?: UUID.randomUUID().toString(), title.trim().ifBlank { "个人线路" }.take(48),
            url,if (!auto || url.isBlank()) UpdateSchedule.manual else old?.schedule?.takeIf { it.enabled } ?: UpdateSchedule(),
            System.currentTimeMillis(),nodes,rules,
            old?.selected?.takeIf { it in names } ?: nodes.first().name,old?.favorites.orEmpty().intersect(names),
            nodeDns=nodeDns,usage=SubscriptionUsage.withNotes(usage,nodes),autoSelect=old?.autoSelect ?: false,
            nodeServers=NodeDns.defaults(dns),warnings=warnings,policy=policy)
    }
}
