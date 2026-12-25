package dev.zheyue.data

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.net.Inet6Address
import java.net.InetAddress
import java.util.Locale

/** 上游地址统一验证。只解析字面量，导入时不会向待验证的 DNS 发出请求。 */
internal object DnsEndpoint {
    private val ports = mapOf("udp" to 53, "tcp" to 53, "tls" to 853, "quic" to 853, "https" to 443)
    private val labels = Regex("[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?")
    private val numeric = Regex("0x[a-f0-9]+")
    private val localSuffixes = setOf("local","localhost","localdomain","internal","home","lan","onion","invalid","test","arpa")
    private val ipv6Chars = Regex("[a-fA-F0-9:]{2,45}")

    /** 域名不能包含内核策略语法、本地域或数字 IP 的其他写法。 */
    fun domain(raw: String): String? {
        val host = raw.trim().trimEnd('.').lowercase(Locale.ROOT)
        if (host.length !in 3..253) return null
        val parts = host.split('.')
        return host.takeIf { parts.size>=2 && parts.all(labels::matches) && parts.last() !in localSuffixes &&
            parts.last().first() in 'a'..'z' && !numeric.matches(parts.last()) }
    }

    /** 远程订阅只允许公共地址；用户手动配置可指定自己的局域网 DNS。 */
    private fun allowedIp(host: String, manual: Boolean): Boolean {
        if (':' in host) {
            if (!ipv6Chars.matches(host)) return false
            val ip = runCatching { InetAddress.getByName(host) as? Inet6Address }.getOrNull() ?: return false
            if (ip.isAnyLocalAddress || ip.isLoopbackAddress || ip.isMulticastAddress || ip.isLinkLocalAddress) return false
            return manual || ip.address.first().toInt() and 0xe0 == 0x20
        }
        val octets = host.split('.')
        if (octets.size!=4 || !octets.all { it.length in 1..3 && it.all(Char::isDigit) &&
                it.toIntOrNull() in 0..255 && it.toInt().toString()==it }) return false
        val (a,b) = octets.map(String::toInt)
        if (a !in 1..223 || a==127 || a==169 && b==254 || a==198 && b in 18..19) return false
        return manual || !(a==10 || a==172 && b in 16..31 || a==192 && b==168 || a==100 && b in 64..127)
    }

    /** 支持 IP、IP:端口、UDP、TCP、DoT、DoQ、DoH。忽略订阅内跳过证书验证等片段指令。 */
    fun normalize(value: String, manual: Boolean = false): String? {
        val raw = value.trim()
        if (raw.length !in 2..2048 || raw.any { it.isISOControl() || it.isWhitespace() || it=='\\' }) return null
        val address = raw.substringBefore('#')
        val fragment = raw.substringAfter('#',"")
        if (manual && fragment.isNotEmpty() && fragment!="h3=true") return null
        val explicit = "://" in address
        val scheme = if (explicit) address.substringBefore("://").lowercase(Locale.ROOT) else "udp"
        val default = ports[scheme] ?: return null
        var rest = address.substringAfter("://",address)
        if (rest.count { it==':' }>=2 && ipv6Chars.matches(rest)) rest="[$rest]"
        if ('@' in rest || '?' in rest || rest.startsWith('/') || rest.endsWith(':')) return null
        // 用 HTTPS 解析器仅拆分 authority，不对输入做任何联网解析。单独恢复显式 443。
        val url = ("https://"+rest).toHttpUrlOrNull() ?: return null
        val host = url.host
        val literal = allowedIp(host,manual)
        if (!literal && (!explicit || domain(host)==null)) return null
        val authority = rest.substringBefore('/')
        val explicitPort = if (authority.startsWith("[")) authority.substringAfter(']').isNotEmpty() else ':' in authority
        val port = if (explicitPort) url.port else default
        if (!manual && port<1024 && port!=default) return null
        if (scheme!="https" && url.encodedPath!="/") return null
        val target = (if (':' in host) "[$host]" else host) + if (port==default) "" else ":$port"
        if (scheme=="https") {
            val h3 = if ("h3=true" in fragment.split('&')) "#h3=true" else ""
            return "https://$target${url.encodedPath}$h3"
        }
        return if (scheme=="udp" && literal && port==53 && ':' !in host) host else "$scheme://$target"
    }

    /** 手动 DNS 以逗号分隔，最多四个。空字符串回到应用默认解析器。 */
    fun custom(input: String): List<String>? {
        if (input.isBlank()) return emptyList()
        val entries = input.replace('，',',').split(',')
        if (entries.size>4) return null
        return entries.map { normalize(it,manual=true) ?: return null }.distinct()
    }

    /** 当上游使用域名时，bootstrap 必须是 IP，不能把域名回填给它自己。 */
    fun bootstrap(servers: List<String>): List<String> {
        val literals = servers.filter { server ->
            val authority = server.substringAfter("://").substringBefore('/').substringBefore('#')
            val host = if (authority.startsWith('[')) authority.substringAfter('[').substringBefore(']') else authority.substringBefore(':')
            allowedIp(host,true)
        }
        return literals.ifEmpty { listOf("223.5.5.5","119.29.29.29") }
    }
}
