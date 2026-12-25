package dev.zheyue.data

import org.json.JSONArray
import org.json.JSONObject

/** 应用范围决定 Android 接管哪些应用，接管之后才执行首页的规则、全局或直连策略。 */
enum class AppMode(val key: String, val title: String) {
    All("all","全部代理"), Only("only","仅代理选中应用"), Bypass("bypass","绕过选中应用")
}

/** 使用稳定编号关联两套名单，重命名不影响已有选择。 */
data class AppGroup(val id: String, val name: String, val packages: Set<String>)

/** 保存建网时的策略和实际注册成功的包，后续编辑不能改变正在运行的 VPN。 */
data class AppliedApps(val mode: AppMode, val requested: Set<String>, val registered: Set<String>) {
    /** 修改分组名字或调整重复来源不影响网卡，无需重连。 */
    fun matches(routing: AppRouting) = mode==routing.mode && requested==routing.selectedPackages()
}

/** 首页以当前网卡为准，尚未连接时预览保存的名单。 */
internal data class HomeAppScope(val packages: Set<String>, val pending: Boolean, val activeOnly: Boolean)

/** 从仅选切走或切入时标记待重连，禁止把下一次才生效的选择误报成当前线路。 */
internal fun homeAppScope(routing: AppRouting, active: AppliedApps?): HomeAppScope? {
    val only=active?.mode==AppMode.Only
    if (!only && routing.mode!=AppMode.Only) return null
    return HomeAppScope(if (only) active!!.registered else routing.selectedPackages(),
        active!=null && !active.matches(routing),only)
}

/** 单选应用与分组独立保存，取消一个组不会删除其他来源仍然选中的应用。 */
data class AppSelection(val packages: Set<String> = emptySet(), val groupIds: Set<String> = emptySet()) {
    /** 切换一个分组的引用，成员名单始终在使用时展开。 */
    fun toggle(id: String) = copy(groupIds=if (id in groupIds) groupIds-id else groupIds+id)

    /** 保存独立来源，避免把某个组的成员永久写入单选名单。 */
    fun encode() = JSONObject().put("apps",JSONArray(packages)).put("groups",JSONArray(groupIds))
}

/** 两种选择模式各自保留勾选状态，共享可编辑的分组定义。 */
data class AppRouting(
    val mode: AppMode=AppMode.All,
    val only: AppSelection=AppSelection(),
    val bypass: AppSelection=AppSelection(),
    val groups: List<AppGroup> = emptyList()
) {
    val selection get() = when (mode) {
        AppMode.Only -> only
        AppMode.Bypass -> bypass
        AppMode.All -> AppSelection()
    }

    /** 合并所有生效来源，包名去重。同名应用仍可按不同包名分别选择。 */
    fun selectedPackages(): Set<String> {
        val picked=selection
        return buildSet {
            addAll(picked.packages)
            for (group in groups) if (group.id in picked.groupIds) addAll(group.packages)
        }
    }

    /** 只修改当前模式下的勾选。 */
    fun select(value: AppSelection) = when (mode) {
        AppMode.Only -> copy(only=value)
        AppMode.Bypass -> copy(bypass=value)
        AppMode.All -> this
    }

    /** 新建后默认勾选在当前名单；修改已有组时保留它在两套名单中的开关状态。 */
    fun saveGroup(group: AppGroup): AppRouting {
        if (groups.any { it.id==group.id }) return copy(groups=groups.map { if (it.id==group.id) group else it })
        return copy(groups=groups+group).select(selection.copy(groupIds=selection.groupIds+group.id))
    }

    /** 删除定义时同步解除两套名单的引用，保留另外单独勾选的成员。 */
    fun removeGroup(id: String) = copy(groups=groups.filterNot { it.id==id },
        only=only.copy(groupIds=only.groupIds-id),bypass=bypass.copy(groupIds=bypass.groupIds-id))

    /** 一个偏好项原子保存模式、分组和引用，防止读取半份编辑结果。 */
    fun encode(): String = JSONObject().put("mode",mode.key).put("only",only.encode()).put("bypass",bypass.encode())
        .put("groups",JSONArray().apply {
            for (group in groups) put(JSONObject().put("id",group.id).put("name",group.name).put("apps",JSONArray(group.packages)))
        }).toString()

    companion object {
        /** 升级前只有排除名单。只有从未保存过新版配置才读取旧值。 */
        fun legacy(excluded: Set<String>) = AppRouting(if (excluded.isEmpty()) AppMode.All else AppMode.Bypass,
            bypass=AppSelection(excluded.toSet()))

        /** 将成员恢复成集合，不保留空包名。 */
        private fun JSONObject.names(key: String) = getJSONArray(key).strings().filter { it.isNotBlank() }.toSet()

        /** 恢复一套勾选来源，去除不存在的分组。 */
        private fun JSONObject.selectionFor(key: String, ids: Set<String>) = getJSONObject(key).let {
            AppSelection(it.names("apps"),it.names("groups").intersect(ids))
        }

        /** 配置损坏时保留空白名单的阻断语义，不能静默变成全部接管。 */
        fun decode(raw: String?, oldExcluded: Set<String>): AppRouting {
            if (raw==null) return legacy(oldExcluded)
            return runCatching {
                val root=JSONObject(raw)
                val mode=AppMode.entries.first { it.key==root.getString("mode") }
                val list=root.getJSONArray("groups")
                val groups=List(list.length()) { i ->
                    val item=list.getJSONObject(i)
                    AppGroup(item.getString("id"),item.getString("name"),item.names("apps"))
                }
                val ids=groups.map { it.id }.toSet()
                require(ids.size==groups.size)
                AppRouting(mode,root.selectionFor("only",ids),root.selectionFor("bypass",ids),groups)
            }.getOrElse { AppRouting(AppMode.Only) }
        }
    }
}
