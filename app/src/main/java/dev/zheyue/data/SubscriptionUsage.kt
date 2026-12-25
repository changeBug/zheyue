package dev.zheyue.data

import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale

/** 服务商的套餐快照。时间戳以秒为单位，全部流量按字节保存，缺失值不同于 0。 */
data class SubscriptionUsage(
    val upload: Long?, val download: Long?, val total: Long?, val expire: Long?,
    val remainingNote: String? = null, val expiryNote: String? = null
) {
    // 防止不可信的极大计数相加后溢出并显示成低用量。
    val used: Long? = if (upload != null && download != null && upload <= Long.MAX_VALUE-download)
        upload+download else null
    val fraction: Float? = if (used != null && total != null && total>0)
        (used.toDouble()/total).coerceIn(0.0,1.0).toFloat() else null
    val exhausted: Boolean get() = used != null && total != null && total > 0 && used >= total
    val remaining: Long? = if (total!=null && used!=null && total>0) (total-used).coerceAtLeast(0) else null

    /** 到期日按设备时区展示，只有服务端确实返回了有效时间戳才显示。 */
    fun expiryDate(zone: ZoneId = ZoneId.systemDefault()): String? =
        expire?.let { Instant.ofEpochSecond(it).atZone(zone).toLocalDate().toString() } ?: expiryNote

    /** 套餐快照按服务商数据展示，实时流量不能重算多设备共享的配额。 */
    val remainingText get() = remaining?.let(::formatTraffic) ?: remainingNote

    /** 不用仅有的下载量冒充总用量，也不将缺失的总额解释为不限量。 */
    fun summary(): String {
        val part = when {
            used != null -> "已用 ${formatTraffic(used)}"
            download != null -> "已下载 ${formatTraffic(download)}"
            upload != null -> "已上传 ${formatTraffic(upload)}"
            remainingNote != null && total == null -> "剩余 $remainingNote"
            else -> ""
        }
        return when {
            total == null -> part
            part.isEmpty() -> "总量 ${formatTraffic(total)}"
            else -> "$part / ${formatTraffic(total)}"
        }
    }

    /** 仅保存已校验数值，原始响应头不写盘。 */
    fun encode(): JSONObject = JSONObject().put("upload",upload).put("download",download)
        .put("total",total).put("expire",expire).put("remainingNote",remainingNote).put("expiryNote",expiryNote)

    companion object {
        /** 对象存储有时会在套餐响应头前加元数据前缀，标准头存在时优先使用。 */
        fun fromHeaders(headers: okhttp3.Headers): SubscriptionUsage? {
            val standard = "subscription-userinfo"
            parse(headers.values(standard))?.let { return it }
            return headers.names().filter { it.endsWith("-$standard",true) }
                .firstNotNullOfOrNull { parse(headers.values(it)) }
        }

        /** 支持多行响应头、不同大小写及常见的秒、毫秒到期时间。忽略未知和无效字段。 */
        fun parse(headers: List<String>): SubscriptionUsage? {
            val values = mutableMapOf<String,Long>()
            for (header in headers) for (pair in header.split(';',',')) {
                val key = pair.substringBefore('=').trim().lowercase(Locale.ROOT)
                if (key !in fields) continue
                val text = pair.substringAfter('=',"").trim()
                // 个别服务端会返回小数形式的累计字节，精确截取整数部分，拒绝负数和溢出。
                val number = if (key in listOf("upload","download") && text.matches(fractional))
                    text.substringBefore('.').toLongOrNull() else text.toLongOrNull()
                if (number==null) continue
                if (number>=0) values[key] = number
            }
            return normalize(values)
        }

        private val fields = listOf("upload","download","total","expire")
        private val fractional = Regex("""\d{1,19}\.\d{1,18}""")

        /** 旧版没有套餐字段时仍可读取完整的订阅记录。 */
        fun decode(json: JSONObject?): SubscriptionUsage? {
            if (json==null) return null
            val usage = normalize(fields.associateWith { json.optLong(it,-1L) }.filterValues { it>=0 })
            val remaining = json.optString("remainingNote").takeIf { it.isNotBlank() && it.length<32 }
            val expiry = json.optString("expiryNote").takeIf { it.isNotBlank() && it.length==10 }
            if (remaining==null && expiry==null) return usage
            return (usage ?: SubscriptionUsage(null,null,null,null)).copy(remainingNote=remaining,expiryNote=expiry)
        }

        /** 零总额和零到期时间在服务商之间语义不一致，保留已知用量并隐藏有歧义的部分。 */
        private fun normalize(values: Map<String,Long>): SubscriptionUsage? {
            val expiry = values["expire"]?.let { if (it>=1_000_000_000_000L) it/1000 else it }
                ?.takeIf { it in 1L..253_402_300_799L }
            val quota = SubscriptionUsage(values["upload"],values["download"],values["total"]?.takeIf { it>0 },expiry)
            return quota.takeIf { it.upload!=null || it.download!=null || it.total!=null || it.expire!=null }
        }

        private val date = Regex("""(?:到期时间|到期日期|套餐到期|过期时间|有效期至|到期|expires?)\s*[：:|｜]?\s*(20\d\d)[年./-](\d{1,2})[月./-](\d{1,2})(?!\d)""",RegexOption.IGNORE_CASE)
        private val rest = Regex("""(?:剩余流量|流量剩余|剩余用量|traffic left)\s*[：:|｜]?\s*(\d{1,9}(?:\.\d{1,3})?)\s*([KMGT]?i?B)\b""",RegexOption.IGNORE_CASE)

        /** 日期必须为真实日历日期。遇到多份相互矛盾的备注时，不自行决定哪个套餐有效。 */
        fun withNotes(usage: SubscriptionUsage?, nodes: List<Node>): SubscriptionUsage? {
            val expiry = if (usage?.expire!=null) null else nodes.asSequence().mapNotNull { node ->
                val m = date.find(node.name)?.groupValues ?: return@mapNotNull null
                runCatching { LocalDate.of(m[1].toInt(),m[2].toInt(),m[3].toInt()).toString() }.getOrNull()
            }.distinct().take(2).singleOrNull()
            val remaining = if (usage?.remaining!=null) null else nodes.asSequence().mapNotNull { node ->
                val m = rest.find(node.name)?.groupValues ?: return@mapNotNull null
                "${m[1]} ${m[2].uppercase(Locale.ROOT).replace("IB","iB")}"
            }.distinct().take(2).singleOrNull()
            if (remaining==null && expiry==null) return usage
            return (usage ?: SubscriptionUsage(null,null,null,null)).copy(remainingNote=remaining,expiryNote=expiry)
        }
    }
}

/** 与订阅客户端常用的 1024 进制一致，保留 GB 量级，便于对照套餐总额。 */
fun formatTraffic(bytes: Long): String {
    val units = listOf("B","KB","MB","GB")
    var amount = bytes.toDouble()
    var index = 0
    while (amount>=1024 && index<units.lastIndex) { amount/=1024; index++ }
    val number = when {
        index==0 || amount==amount.toLong().toDouble() -> amount.toLong().toString()
        else -> String.format(Locale.ROOT,"%.1f",amount)
    }
    return "$number ${units[index]}"
}
