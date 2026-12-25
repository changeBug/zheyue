package dev.zheyue.engine

import android.content.Context
import android.net.ConnectivityManager
import android.os.Build
import android.system.OsConstants
import android.util.LruCache
import org.json.JSONObject
import java.net.InetAddress
import java.net.InetSocketAddress

/** 只在 VPN 存续期间按系统允许的连接元组查询应用名，不解析系统应用数据库。 */
internal class Owners(context: Context) {
    private val manager = context.getSystemService(ConnectivityManager::class.java)
    private val packages = context.packageManager
    private val labels = LruCache<String,String>(512)

    /** 缓存周期不超过一个 VPN 会话。已结束、不可见或无归属的连接允许返回空。 */
    fun lookup(id: String, metadata: JSONObject): String {
        if (Build.VERSION.SDK_INT < 29) return ""
        labels.get(id)?.let { return it }
        val result = runCatching {
            val protocol = when (metadata.optString("network").lowercase()) {
                "tcp" -> OsConstants.IPPROTO_TCP
                "udp" -> OsConstants.IPPROTO_UDP
                else -> return ""
            }
            val target = metadata.optJSONObject("vpnTarget")
            val src = address(metadata.optString("sourceIP"),metadata.optInt("sourcePort"))
            val dst = address(target?.optString("IP") ?: metadata.optString("destinationIP"),
                target?.optInt("Port") ?: metadata.optInt("destinationPort"))
            val uid = manager.getConnectionOwnerUid(protocol,src,dst)
            if (uid < 0) return@runCatching ""
            val pkg = packages.getPackagesForUid(uid)?.firstOrNull() ?: return@runCatching ""
            packages.getApplicationLabel(packages.getApplicationInfo(pkg,0)).toString()
        }.getOrDefault("")
        labels.put(id,result)
        return result
    }

    /** 严格限定数字地址，列表刷新时不为连接详情额外查询 DNS。 */
    private fun address(ip: String, port: Int): InetSocketAddress {
        require(ip.isNotBlank() && ip.matches(Regex("[0-9a-fA-F:.]+")) && (':' in ip || ip.matches(Regex("[0-9.]+"))))
        require(port in 1..65535)
        return InetSocketAddress(InetAddress.getByName(ip),port)
    }
}
