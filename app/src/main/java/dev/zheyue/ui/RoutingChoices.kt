package dev.zheyue.ui

import dev.zheyue.data.AppRouting

/** 类别用于搜索和说明，绝不参与代理范围决策。 */
internal data class DeviceApp(val category: String, val aliases: String)

/** 只查询已知的无桌面入口服务。普通应用仅附加搜索词，不扩大系统的包可见范围。 */
internal val interconnectServices=mapOf(
    "com.miui.carlink" to DeviceApp("车机互联","CarWith 小米车机互联 小米智慧车联"),
    "com.google.android.projection.gearhead" to DeviceApp("车机互联","Android Auto 安卓汽车 谷歌车联"),
    "com.huawei.hicar" to DeviceApp("车机互联","华为 HiCar 智行"),
    "com.oplus.ocar" to DeviceApp("车机互联","OPPO Car+ 车联 一加"),
    "com.vivo.car.networking" to DeviceApp("车机互联","vivo Jovi InCar 智能车载"),
    "com.baidu.carlife" to DeviceApp("车机互联","百度 CarLife+ 车联"),
    "com.milink.service" to DeviceApp("投屏","小米互联互通 MiLink 无线投屏"),
    "com.xiaomi.mirror" to DeviceApp("跨屏协同","小米妙享 MIUI+ 互联互通"),
    "com.xiaomi.mi_connect_service" to DeviceApp("设备互联","小米通信互联 互联互通 Mi Connect"),
    "com.miui.mishare.connectivity" to DeviceApp("文件互传","小米互传 Mi Share Xiaomi Share"),
    "com.samsung.android.smartmirroring" to DeviceApp("投屏","三星 Smart View 无线投屏")
)

/** 普通联网应用保留真实名称，按类别也可搜到同类设备的配套工具。 */
private val companionApps=mapOf(
    "com.mi.car.mobile" to DeviceApp("汽车应用","小米汽车 车机互联"),
    "com.xiaomi.smarthome" to DeviceApp("智能家居","米家 Mi Home Xiaomi Home"),
    "com.google.android.apps.chromecast.app" to DeviceApp("智能家居","Google Home Chromecast 投屏"),
    "com.hpplay.happycast" to DeviceApp("投屏","乐播投屏"),
    "org.localsend.localsend_app" to DeviceApp("文件互传","LocalSend 局域网传输"),
    "com.xiaomi.router" to DeviceApp("路由器","小米 WiFi Mi Wi-Fi"),
    "com.tplink.tether" to DeviceApp("路由器","TP-Link Tether"),
    "com.synology.DSfile" to DeviceApp("NAS","群晖 Synology DS file"),
    "com.qnap.qfile" to DeviceApp("NAS","威联通 QNAP Qfile"),
    "jp.co.canon.ic.cameraconnect" to DeviceApp("相机传图","佳能 Camera Connect"),
    "jp.co.sony.ips.portalapp" to DeviceApp("相机传图","索尼 Creators' App"),
    "com.gopro.smarty" to DeviceApp("相机传图","GoPro Quik"),
    "com.xiaomi.wearable" to DeviceApp("穿戴设备","小米运动健康 Mi Fitness 手表 手环"),
    "com.xiaomi.hm.health" to DeviceApp("穿戴设备","Zepp Life 小米运动 手环"),
    "com.samsung.android.app.watchmanager" to DeviceApp("穿戴设备","三星 Galaxy Wearable 手表")
)

/** 没有启动图标的应用显示包名，便于确认选择。未安装项仍可从旧名单移除。 */
internal data class LocalApp(
    val pkg: String, val title: String, val available: Boolean=true,
    val device: DeviceApp?=interconnectServices[pkg] ?: companionApps[pkg],
    val extra: Boolean=false
) {
    /** 忽略大小写、空格和连字符，允许用 AndroidAuto、Wi-Fi 等不同写法定位。 */
    fun matchesQuery(word: String): Boolean {
        if (word.isBlank() || title.contains(word,true) || pkg.contains(word,true)) return true
        val target=word.searchKey()
        return target.isNotEmpty() && (title.searchKey().contains(target) ||
            device?.let { (it.category+" "+it.aliases).searchKey().contains(target) }==true)
    }
}

/** 只对检索词归一化，包名身份和保存值不变。 */
private fun String.searchKey()=lowercase().filterNot { it.isWhitespace() || it=='-' }

/** 补查曾选中的后台应用。关闭扩展显示后仍可修改原有名单和暂未启用的分组。 */
internal fun AppRouting.savedPackages()=buildSet {
    addAll(only.packages)
    addAll(bypass.packages)
    groups.forEach { addAll(it.packages) }
}

/** 勾选后收起更多应用时保留该行，防止用户误以为名单已自动清空。 */
internal fun List<LocalApp>.filteredApps(query: String, more: Boolean, chosen: Set<String>) =
    filter { (more || !it.extra || it.pkg in chosen) && it.matchesQuery(query) }
