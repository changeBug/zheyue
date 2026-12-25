package dev.zheyue

import dev.zheyue.data.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File

/** 版本清单、下载边界和摘要离线测试。 */
class AppReleaseTest {
    private val raw="""{"schema":1,"packageName":"dev.zheyue","versionCode":9,"versionName":"0.1.8",
        "source":"release","size":3,"sha256":"ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
        "notes":["更新提示","下载进度"]}"""

    /** 版本比较按数字分段，等版、旧版和预发布绝不误报。 */
    @Test fun stableVersions() {
        assertTrue(newerAppVersion("1.20.0","1.19.99"))
        assertTrue(newerAppVersion("1.19.100","1.19.99"))
        assertTrue(newerAppVersion("2.0.0","1.99.99"))
        for (v in listOf("1.19.9","1.19.35","1.19.36-alpha","x","999999999999.1.2"))
            assertFalse(newerAppVersion(v,"1.19.35"))
    }

    /** 只接受比当前构建和显示版本都更新的稳定版。 */
    @Test fun stableOnly() {
        val release=parseAppRelease(raw)
        assertTrue(release.newerThan(8,"0.1.7"))
        assertFalse(release.newerThan(9,"0.1.7"))
        assertFalse(release.newerThan(8,"0.1.8"))
        assertFalse(release.newerThan(8,"0.1.10"))
        assertEquals(listOf("更新提示","下载进度"),release.notes)
        assertEquals("https://github.com/changeBug/zheyue/releases/download/v0.1.8/Zheyue-0.1.8-arm64.apk",release.endpoint)
        assertTrue(runCatching { parseAppRelease(raw.replace("release","git")) }.isFailure)
    }

    /** 跨包名、目录穿越、异常摘要或过大文件都在联网下载前拒绝。 */
    @Test fun invalidManifest() {
        for ((key,value) in listOf("schema" to 2,"packageName" to "dev.zheyue.lab","versionCode" to -1,
            "versionName" to "0.1.8-beta","versionName" to "../","source" to "https://example.org/",
            "sha256" to "invalid","size" to 0,"size" to 200000000,"notes" to org.json.JSONArray())) {
            assertTrue(key,runCatching { parseAppRelease(JSONObject(raw).put(key,value).toString()) }.isFailure)
        }
    }

    /** 无长度响应仍逐字节核对，截断、篡改和超长都不能通过。 */
    @Test fun verifyBytesAndProgress() {
        val file=File.createTempFile("apk-test",".tmp")
        try {
            val release=parseAppRelease(raw)
            var last=0L
            writeApk("abc".byteInputStream(),file,release) { last=it }
            assertEquals(3L,last)
            assertEquals("abc",file.readText())
            for (body in listOf("","ab","abcx","bad","<html>"))
                assertTrue(runCatching { writeApk(body.byteInputStream(),file,release) {} }.isFailure)
        } finally { file.delete() }
    }
}
