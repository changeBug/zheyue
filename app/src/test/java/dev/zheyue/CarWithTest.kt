package dev.zheyue

import dev.zheyue.data.*
import dev.zheyue.engine.standaloneService
import dev.zheyue.ui.*
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element

/** 目录补充和 VPN 路由选择是两个独立步骤。 */
class CarWithTest {
    private val normal=LocalApp("org.example","Example")
    private val hidden=LocalApp("com.miui.carlink","智慧车联")
    private val other=LocalApp("org.example.background","其他服务",extra=true)

    /** 清单与已知服务目录保持一致，不申请全应用查询权限。 */
    @Test fun scopedVisibility() {
        val manifest=File("src/main/AndroidManifest.xml")
        val doc=DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(manifest)
        val queries=doc.getElementsByTagName("queries").item(0) as Element
        val nodes=queries.getElementsByTagName("package")
        val packages=(0 until nodes.length).map { (nodes.item(it) as Element).getAttribute("android:name") }
        assertEquals(interconnectServices.keys,packages.toSet())
        assertEquals(packages.size,packages.distinct().size)
        assertTrue("android.printservice.PrintService" in manifest.readText())
        assertFalse("QUERY_ALL_PACKAGES" in manifest.readText())
    }

    /** 旧版 CarWith 的检索方式继续可用。 */
    @Test fun aliases() {
        for (word in listOf("CarWith","carwith","小米车机互联","车机","智慧车联","com.miui.carlink")) {
            assertTrue(hidden.matchesQuery(word))
            assertFalse(normal.matchesQuery(word))
        }
        assertTrue(normal.matchesQuery("example"))
    }

    /** 即使系统只提供通用名称，按类别、品牌或包名也能搜到。 */
    @Test fun deviceCategories() {
        val catalog=interconnectServices.keys.map { LocalApp(it,"Service") }
        assertEquals(6,catalog.filteredApps("车机",false,emptySet()).size)
        for (term in listOf("androidauto","HiCar","Car+","JoviInCar","CarLife","投屏","跨屏","小米互传")) {
            assertTrue(term,catalog.any { it.matchesQuery(term) })
        }
        for ((pkg,term) in mapOf("com.xiaomi.smarthome" to "智能家居","com.qnap.qfile" to "nas",
                "com.xiaomi.router" to "路由器","com.gopro.smarty" to "相机","com.xiaomi.wearable" to "穿戴")) {
            assertTrue(term,LocalApp(pkg,"App").matchesQuery(term))
        }
        assertTrue(catalog.filteredApps("unknown",true,emptySet()).isEmpty())
    }

    /** 只补充可单独分流的服务，跳过共享 UID、系统核心和已失效项目。 */
    @Test fun independentIdentity() {
        val pkg=hidden.pkg
        val owners=arrayOf(pkg)
        assertTrue(standaloneService(true,true,true,false,false,pkg,owners))
        assertFalse(standaloneService(false,true,true,false,false,pkg,owners))
        assertFalse(standaloneService(true,false,true,false,false,pkg,owners))
        assertFalse(standaloneService(true,true,false,false,false,pkg,owners))
        assertFalse(standaloneService(true,true,true,true,false,pkg,owners))
        assertFalse(standaloneService(true,true,true,false,true,pkg,owners))
        assertFalse(standaloneService(true,true,true,false,false,pkg,owners+"other"))
        assertFalse(standaloneService(true,true,true,false,false,pkg,null))
    }

    /** 收起扩展列表后仍能看见已选服务，搜索也不会产生隐式选中。 */
    @Test fun collapseExtras() {
        val all=listOf(normal,hidden,other)
        assertEquals(listOf(normal,hidden),all.filteredApps("",false,emptySet()))
        assertEquals(listOf(other),all.filteredApps("background",true,emptySet()))
        assertEquals(all,all.filteredApps("",false,setOf(other.pkg)))
        assertTrue(all.filteredApps("background",false,emptySet()).isEmpty())
    }

    /** 仅按当前生效的模式分流，避免后台服务因切换分组或保护模式被意外绕过。 */
    @Test fun explicitBypass() {
        val routed=AppRouting(mode=AppMode.Bypass,bypass=AppSelection(setOf(hidden.pkg)),
            only=AppSelection(setOf(normal.pkg)),groups=listOf(AppGroup("group","设备",setOf(other.pkg))))
        val saved=AppRouting.decode(routed.encode(),emptySet())
        assertEquals(setOf(hidden.pkg,normal.pkg,other.pkg),saved.savedPackages())
        assertEquals(setOf(hidden.pkg),saved.selectedPackages())
        assertEquals(setOf(normal.pkg),saved.copy(mode=AppMode.Only).selectedPackages())
        assertTrue(saved.copy(mode=AppMode.All).selectedPackages().isEmpty())
        assertEquals(AppMode.All,Prefs(appRouting=saved,protectIp=true).effectiveApps.mode)
    }
}
