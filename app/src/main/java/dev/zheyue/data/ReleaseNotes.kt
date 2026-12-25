package dev.zheyue.data

/** 只保存版本号和短摘要。链接由固定仓库和已校验的版本号拼接。 */
internal data class KernelRelease(val version: String, val notes: List<String> = emptyList()) {
    val url get()="https://github.com/MetaCubeX/mihomo/releases/tag/v$version"
}

/** 将常见的上游变更类型映射为中文。未识别的内容保留短原文，避免推测功能。 */
private fun summarize(change: String, fix: Boolean): String {
    val text=change.lowercase()
    val support=Regex("""^add (.+?) support$""").matchEntire(change)?.groupValues?.get(1)
    return when {
        fix && "trojan" in text && "ws" in text && "host" in text && "share link" in text ->
            "修复转换 Trojan WS 分享链接时丢失 Host 参数的问题"
        fix && "legacy ss" in text && "padded base64" in text ->
            "修复部分旧版 Shadowsocks 分享链接的解码问题"
        fix && "data los" in text && "naive outbound" in text -> "修复 Naive 出站连接丢失数据的问题"
        !fix && support!=null -> "新增对 $support 的支持"
        !fix && text.startsWith("support ") && " for " in text ->
            "为 ${change.substringAfter(" for ").replace(" outbound"," 出站")} 增加 ${change.drop(8).substringBefore(" for ")} 支持"
        else -> (if (fix) "修复 · " else "新增 · ")+change
    }
}

/** 从发布说明提取新增与修复，忽略提交号、作者、链接和下载区，不向翻译服务发请求。 */
internal fun releaseHighlights(body: String): List<String> {
    val features=linkedSetOf<String>()
    val fixes=linkedSetOf<String>()
    val entry=Regex("""\b(feat(?:ure)?|fix)(?:\([^)]{1,60}\))?!?\s*[:：]\s*(.+)""",RegexOption.IGNORE_CASE)
    val markdown=Regex("""\[([^]]{1,120})]\([^)]+\)""")
    for (line in body.take(48000).lineSequence()) {
        val match=entry.find(line.take(700)) ?: continue
        val fix=match.groupValues[1].equals("fix",true)
        val clean=markdown.replace(match.groupValues[2],"$1").replace("\u0060","")
            .substringBefore(" by @").substringBefore(" (#").substringBefore(" http").trim()
        if (clean.isEmpty() || "://" in clean || clean.startsWith("test:",true)) continue
        val summary=summarize(clean,fix)
        (if (fix) fixes else features).add(if (summary.length<=76) summary else summary.take(75)+"…")
    }
    // 摘要保留功能和修复两类，优先列出能明确解释的条目。
    val ordered=fixes.sortedBy { it.startsWith("修复 ·") }
    return (features.take(2)+ordered+features.drop(2)).take(4)
}
