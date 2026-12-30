package dev.zheyue.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import dev.zheyue.data.HomeAppScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** 只在后台解析当前尺寸所需的小图。包更新、卸载或图标不可用时保持相同占位尺寸。 */
@Composable internal fun AppIcon(pkg: String, side: Int, describe: Boolean=true) {
    val context=LocalContext.current
    val px=with(LocalDensity.current) { side.dp.roundToPx() }
    key(pkg,px) {
        val icon by produceState<Pair<ImageBitmap,String>?>(null) {
            value=withContext(Dispatchers.IO) {
                runCatching {
                    val pm=context.packageManager
                    val info=pm.getApplicationInfo(pkg,0)
                    info.loadIcon(pm).toBitmap(px,px).asImageBitmap() to info.loadLabel(pm).toString()
                }.getOrNull()
            }
        }
        Box(Modifier.size(side.dp).clip(RoundedCornerShape(23)).background(palette.field),contentAlignment=Alignment.Center) {
            icon?.let { Image(it.first,if (describe) it.second else null,Modifier.fillMaxSize()) }
                ?: Glyph(Mark.Apps,palette.faint,side*3/5)
        }
    }
}

/** 以可用空间决定露出多少个图标，溢出数量总能看见。 */
@Composable internal fun IconStrip(packages: Set<String>, limit: Int, size: Int, modifier: Modifier=Modifier) {
    Row(modifier,verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(9.dp)) {
        for (pkg in packages.take(limit)) AppIcon(pkg,size)
        if (packages.size>limit) Label("+${packages.size-limit}",13,palette.muted)
    }
}

/** 首页仅选名单是分应用页的快捷入口。自动重连期间区分当前接管与下次预览。 */
@Composable internal fun HomeApps(scope: HomeAppScope, open: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min=55.dp).tap("查看分应用代理",scale=.985f,action=open)
        .padding(horizontal=20.dp,vertical=7.dp),verticalAlignment=Alignment.CenterVertically) {
        Label(if (scope.pending && !scope.activeOnly) "下次仅代理" else "仅代理",15,bold=true)
        Spacer(Modifier.width(12.dp))
        BoxWithConstraints(Modifier.weight(1f)) {
            val count=scope.packages.size
            val fit=((maxWidth.value+9f)/40f).toInt().coerceIn(0,5)
            val limit=if (count>fit) (fit-1).coerceAtLeast(0) else fit
            if (limit>0) IconStrip(scope.packages,limit,31)
        }
        Label(if (scope.pending) "重连中" else "${scope.packages.size} 个应用",14,
            if (scope.pending) palette.blue else palette.muted)
        Spacer(Modifier.width(6.dp))
        Glyph(Mark.Chevron,palette.faint,18)
    }
}
