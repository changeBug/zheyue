package dev.zheyue

import dev.zheyue.data.*
import okhttp3.Headers
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.time.ZoneId

/** 套餐信息属于订阅快照，不与本次连接计数混用。 */
class PlanTest {
    private val gb = 1L shl 30

    /** 标准头、带存储厂商前缀的响应头、多行、大小写与小数字节数均可读。 */
    @Test fun headers() {
        val storage = Headers.Builder().add("X-Amz-Meta-Subscription-Userinfo",
            "Upload=6442450944.123; download=64424509440.6; total=536870912000; expire=1800576000000")
        val usage = SubscriptionUsage.fromHeaders(storage.build())!!
        assertEquals(66*gb,usage.used)
        assertEquals("434 GB",usage.remainingText)
        assertEquals("已用 66 GB / 500 GB",usage.summary())
        assertEquals("2027-01-22",usage.expiryDate(ZoneId.of("UTC")))
        assertEquals(.132f,usage.fraction!!,.0001f)
        val standard = storage.add("Subscription-Userinfo","UPLOAD=0; total=1024").add("subscription-userinfo","download=512").build()
        assertEquals("512 B",SubscriptionUsage.fromHeaders(standard)?.remainingText)
        assertNull(SubscriptionUsage.fromHeaders(Headers.Builder().add("BadSubscription-Userinfo","total=200").build()))
    }

    /** 缺失、零值、过期、部分信息和异常大整数不能展示出虚假的剩余额度。 */
    @Test fun incomplete() {
        assertNull(SubscriptionUsage.parse(emptyList()))
        assertNull(SubscriptionUsage.parse(listOf("upload=-1; download=-0.5; total=0; expire=0; unknown=111")))
        val partial=SubscriptionUsage.parse(listOf("download=1024;total=8192"))!!
        assertEquals("已下载 1 KB / 8 KB",partial.summary())
        assertNull(partial.remainingText)
        assertNull(partial.fraction)
        val huge=SubscriptionUsage.parse(listOf("upload=9223372036854775807;download=2;total=3333;expire=9223372036854775807"))!!
        assertNull(huge.remainingText)
        assertNull(huge.expiryDate())
        val over=SubscriptionUsage(30,80,100,null)
        assertTrue(over.exhausted)
        assertEquals(1f,over.fraction)
        assertEquals("0 B",over.remainingText)
        assertEquals("100 B",SubscriptionUsage(0,0,100,null).remainingText)
    }

    /** 服务端无到期值时只识别无冲突的明确备注，不能推断相似的节点编号。 */
    @Test fun notes() {
        val info=listOf(Node("剩余流量： 21.6 GB","{}"),Node("到期时间：2027年1月22日","{}"))
        val parsed=SubscriptionUsage.withNotes(null,info)!!
        assertEquals("21.6 GB",parsed.remainingText)
        assertEquals("2027-01-22",parsed.expiryDate())
        assertEquals(parsed,SubscriptionUsage.decode(parsed.encode()))
        assertNull(SubscriptionUsage.withNotes(null,listOf(Node("到期: 2027/02/30","{}"),Node("东京 2027-01-22","{}"))))
        assertNull(SubscriptionUsage.withNotes(null,info + Node("套餐到期: 2027.03.08","{}"))?.expiryDate())
        assertEquals("4 GB",SubscriptionUsage.withNotes(SubscriptionUsage(gb,gb,6*gb,null),info)?.remainingText)
    }

    /** 老版本升级时标记一次完整刷新，保留选择、收藏、缓存。 */
    @Test fun legacy() {
        val p=Subscription.parse("http://127.0.0.1:1234#A","线路","https://example.org/sub",false)
            .copy(favorites=setOf("A"),measurements=mapOf("A" to LatencySample(CONNECTION_FAILED,11)))
        val json=JSONObject(Vault(listOf(p),p.id).encode().decodeToString())
        val entry=json.getJSONArray("profiles").getJSONObject(0)
        listOf("nodeDns","nodeServers","usage","needsRefresh","autoSelect","policy","warnings").forEach(entry::remove)
        val read=decodeVault(json.toString().toByteArray()).current!!
        assertEquals(p.copy(needsRefresh=true),read)
        val updated=Subscription.parse("http://127.0.0.1:1234#A",p.title,p.url,false,read)
        assertFalse(updated.needsRefresh)
        assertEquals(p.favorites,updated.favorites)
    }
}
