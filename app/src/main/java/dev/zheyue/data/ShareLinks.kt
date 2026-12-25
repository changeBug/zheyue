package dev.zheyue.data

import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.net.URLDecoder
import java.util.Base64

/** 分享链接只转换为内核可识别的出站项，不执行配置中的脚本或外部程序。 */
internal object ShareLinks {
    private val schemes = setOf("vmess","vless","trojan","hysteria","hy","hy2","hysteria2","tuic","anytls",
        "socks","socks5","socks5h","http","https","mierus")
    private val portSet = Regex("""^(.+@(?:\[[^]]+]|[^:/?#@]+):)([0-9]+(?:[,-][0-9]+)+)([/?#].*)?$""")
    private val flags = setOf("1","true","yes")
    private val named = mapOf("hy" to "hysteria","hy2" to "hysteria2","socks" to "socks5","socks5h" to "socks5",
        "https" to "http","mierus" to "mieru")

    /** 支持标准与 URL 安全的 Base64，以及缺少填充的链接。 */
    fun base64(s: String): String = Base64.getDecoder().decode(s.filterNot(Char::isWhitespace)
        .replace('-','+').replace('_','/')).decodeToString()

    /** URI 中的原始加号是字面字符，不能按表单编码转换为空格。 */
    private fun decode(text: String): String = URLDecoder.decode(text.replace("+","%2B"),"UTF-8")

    /** 限制参数数量，分割后再解码，避免把密码或路径中编码的 & 当作分隔符。 */
    private fun params(query: String): Map<String,String> = query.splitToSequence('&').take(96)
        .map { decode(it.substringBefore('=')) to decode(it.substringAfter('=',"")) }
        .filter { it.first.isNotBlank() }.toMap()

    /** 除内核内置选项外不允许运行其他插件。 */
    private fun ss(body: String): JSONObject {
        val plain=body.substringBefore('#').substringBefore('?').trimEnd('/')
        val spec=if ('@' in plain) plain else base64(plain)
        val remote=URI("ss://"+spec.substringAfterLast('@'))
        val encoded=decode(spec.substringBeforeLast('@'))
        val auth=if (':' in encoded) encoded else base64(encoded)
        require(':' in auth && remote.host!=null)
        val q=params(body.substringBefore('#').substringAfter('?',""))
        val out=JSONObject().put("type","ss").put("name",decode(body.substringAfter('#',remote.host)))
            .put("server",remote.host.trim('[',']')).put("port",remote.port).put("udp",true)
            .put("cipher",auth.substringBefore(':')).put("password",auth.substringAfter(':'))
        if (q["uot"] in flags || q["udp-over-tcp"] in flags) out.put("udp-over-tcp",true)
        val plugin=q["plugin"]?.takeIf(String::isNotBlank)?.split(';') ?: return out
        val opt=plugin.drop(1).associate { it.substringBefore('=') to it.substringAfter('=',"true") }
        val options=JSONObject()
        when (plugin.first()) {
            "obfs","obfs-local","simple-obfs" -> {
                out.put("plugin","obfs")
                options.put("mode",opt["obfs"]).put("host",opt["obfs-host"])
            }
            "v2ray-plugin" -> {
                out.put("plugin","v2ray-plugin")
                options.put("mode",opt["mode"] ?: "websocket").put("host",opt["host"]).put("path",opt["path"])
                    .put("tls",opt["tls"] in flags)
            }
            else -> throw InputError("分享链接使用了不支持的插件")
        }
        return out.put("plugin-opts",options)
    }

    /** SSR 的主机可能是 IPv6，从右侧读取五个固定字段。 */
    private fun ssr(body: String): JSONObject {
        val text=base64(body.substringBefore('#'))
        val fields=text.substringBefore("/?").split(':')
        val q=params(text.substringAfter("/?",""))
        val tail=fields.takeLast(5)
        val host=fields.dropLast(5).joinToString(":").trim('[',']')
        val out=JSONObject().put("name",q["remarks"]?.let(::base64)?.ifBlank { host } ?: host)
            .put("type","ssr").put("server",host).put("port",tail[0].toInt()).put("udp",true)
            .put("protocol",tail[1]).put("cipher",tail[2]).put("obfs",tail[3]).put("password",base64(tail[4]))
        q["obfsparam"]?.let { out.put("obfs-param",base64(it)) }
        q["protoparam"]?.let { out.put("protocol-param",base64(it)) }
        return out
    }

    /** 按内核格式保留各类传输的路径、主机头和服务名，未知传输不能静默退化为 TCP。 */
    private fun transport(node: JSONObject, kind: String, q: Map<String,String>) {
        val net=when {
            kind=="tcp" && q["headerType"]=="http" -> "http"
            kind=="http" -> "h2"
            kind.isBlank() || kind=="raw" -> "tcp"
            else -> kind
        }
        val path=q["path"].orEmpty().ifEmpty { "/" }
        val host=q["host"].orEmpty()
        val opt=JSONObject()
        if (node.optString("type")=="trojan" && net !in listOf("ws","httpupgrade","grpc","tcp")) throw InputError("不支持的 Trojan 传输")
        when (net) {
            "tcp" -> return
            "ws","httpupgrade" -> {
                opt.put("path",path)
                if (host.isNotBlank()) opt.put("headers",JSONObject().put("Host",host))
                if (net=="httpupgrade") opt.put("v2ray-http-upgrade",true)
                q["ed"]?.toIntOrNull()?.takeIf { it in 1..65535 }?.let {
                    opt.put("max-early-data",it).put("early-data-header-name",q["eh"] ?: "Sec-WebSocket-Protocol")
                }
            }
            "grpc" -> opt.put("grpc-service-name",q["serviceName"] ?: q["path"].orEmpty().trimStart('/'))
            "h2" -> {
                opt.put("path",path)
                if (host.isNotBlank()) opt.put("host",JSONArray(host.split(',')))
            }
            "http" -> {
                opt.put("path",JSONArray(path.split(',')))
                if (host.isNotBlank()) opt.put("headers",JSONObject().put("Host",JSONArray(host.split(','))))
                q["method"]?.let { opt.put("method",it) }
            }
            "xhttp" -> {
                // extra 可以包含另一个传输栈，不能绕开 YAML 路径的筛选。
                if (!q["extra"].isNullOrBlank()) throw InputError("复杂 XHTTP 链接请使用 Clash YAML")
                opt.put("path",path).put("host",host).put("mode",q["mode"] ?: "auto")
            }
            else -> throw InputError("未支持的节点传输")
        }
        val code=if (net=="httpupgrade") "ws" else net
        node.put("network",code).put("$code-opts",opt)
    }

    /** 传统 VMess JSON 使用独立的字段名，再与 URI 形式共享传输解析。 */
    private fun vmess(body: String): JSONObject {
        val raw=JSONObject(base64(body.substringBefore('#')))
        val server=raw.getString("add")
        val node=JSONObject().put("type","vmess").put("name",raw.optString("ps").ifBlank { server })
            .put("server",server).put("port",raw.getInt("port")).put("uuid",raw.getString("id"))
            .put("alterId",raw.optInt("aid",0)).put("cipher",raw.optString("scy").ifBlank { "auto" })
            .put("tls",raw.optString("tls") in setOf("tls","true","1")).put("udp",true)
        val host=raw.optString("host")
        val sni=raw.optString("sni").ifEmpty { host.substringBefore(',') }
        if (sni.isNotBlank()) node.put("servername",sni)
        raw.optString("alpn").takeIf { it.isNotBlank() }?.let { node.put("alpn",JSONArray(it.split(','))) }
        raw.optString("fp").takeIf { it.isNotBlank() }?.let { node.put("client-fingerprint",it) }
        transport(node,raw.optString("net","tcp"),mapOf("host" to host,"path" to raw.optString("path"),"headerType" to raw.optString("type")))
        return node
    }

    /** 生成常见协议的内联节点，异常由上层计数，绝不把原始 URI 写入提示或日志。 */
    fun parse(line: String): JSONObject {
        require(line.length in 6..65536)
        val scheme=line.substringBefore("://").lowercase()
        val body=line.substringAfter("://")
        if (scheme=="ss") return ss(body)
        if (scheme=="ssr") return ssr(body)
        if (scheme=="vmess" && '@' !in body) return vmess(body)
        require(scheme in schemes)
        val type=named[scheme] ?: scheme
        val ports=if (type=="hysteria2") portSet.matchEntire(body)?.groupValues else null
        val normalized=if (ports==null) body else ports[1]+ports[2].substringBefore(',').substringBefore('-')+ports[3]
        val uri=URI("$scheme://"+normalized.replace(" ","%20"))
        val host=uri.host?.trim('[',']') ?: throw InputError("节点缺少有效主机")
        val q=params(uri.rawQuery.orEmpty())
        val original=uri.rawUserInfo.orEmpty()
        val name=decode(uri.rawFragment.orEmpty()).ifBlank { q["profile"] ?: host }
        val default=when (scheme) { "http" -> 80; "socks","socks5","socks5h" -> 1080; else -> 443 }
        val n=JSONObject().put("type",type).put("name",name).put("server",host)
            .put("port",if (uri.port<0) default else uri.port).put("udp",type!="http")
        val username=decode(original.substringBefore(':'))
        val password=decode(original.substringAfter(':',""))
        val sni=q["sni"] ?: q["peer"] ?: q["serverName"]
        sni?.let { n.put(if (type in listOf("vmess","vless","socks5","http")) "servername" else "sni",it) }
        q["alpn"]?.let { n.put("alpn",JSONArray(it.split(',').map(String::trim))) }
        q["fp"]?.let { n.put("client-fingerprint",it) }
        (q["pinSHA256"] ?: q["hpkp"] ?: q["pcs"])?.let { n.put("fingerprint",it) }
        when (type) {
            "vmess","vless","trojan" -> {
                if (type=="trojan") n.put("password",decode(original))
                else {
                    n.put("uuid",username).put("tls",q["security"] in setOf("tls","reality","xtls"))
                    if (type=="vmess") n.put("alterId",0).put("cipher",q["encryption"] ?: "auto")
                    q["flow"]?.let { n.put("flow",it) }
                    if (q["packetEncoding"]=="packet") n.put("packet-addr",true)
                    else if (q["packetEncoding"]!="none") n.put("xudp",true)
                    if (q["security"]=="reality") {
                        require(!q["pbk"].isNullOrBlank())
                        n.put("reality-opts",JSONObject().put("public-key",q["pbk"]).put("short-id",q["sid"].orEmpty()))
                        if (!n.has("client-fingerprint")) n.put("client-fingerprint","chrome")
                    }
                }
                transport(n,q["type"].orEmpty().lowercase(),q)
            }
            "tuic" -> {
                if (':' in original) n.put("uuid",username).put("password",password) else n.put("token",username)
                (q["congestion_control"] ?: q["congestion-controller"])?.let { n.put("congestion-controller",it) }
                (q["udp_relay_mode"] ?: q["udp-relay-mode"])?.let { n.put("udp-relay-mode",it) }
                if (q["disable_sni"] in flags) n.put("disable-sni",true)
            }
            "hysteria","hysteria2" -> {
                if (type=="hysteria2") n.put("password",decode(original))
                else n.put("auth-str",q["auth"] ?: decode(original)).put("protocol",q["protocol"] ?: "udp")
                (q["mport"] ?: q["ports"] ?: ports?.get(2))?.let { n.put("ports",it) }
                (q["up"] ?: q["upmbps"])?.let { n.put("up",it) }
                (q["down"] ?: q["downmbps"])?.let { n.put("down",it) }
                q["obfs"]?.let { n.put("obfs",it).put("obfs-password",q["obfs-password"]) }
            }
            "anytls" -> n.put("password",if (':' in original) password else username)
            "http","socks5","mieru" -> {
                if (original.isNotEmpty()) n.put("username",username).put("password",password)
                if (scheme=="https" || q["tls"] in flags) n.put("tls",true)
                if (type=="mieru") {
                    val port=q["port"]?.toIntOrNull() ?: throw InputError("Mieru 链接需要单一端口")
                    require(uri.rawQuery.orEmpty().split('&').count { it.startsWith("port=") }==1)
                    n.put("port",port).put("transport",q["protocol"] ?: "TCP")
                    q["multiplexing"]?.let { n.put("multiplexing",it) }
                }
            }
        }
        return n
    }
}
