package dev.zheyue.ui

import android.graphics.Typeface
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import dev.zheyue.data.Phase
import dev.zheyue.data.WidgetInfo
import dev.zheyue.data.latencyText
import dev.zheyue.data.latencyValue

/** 浅色用较深的字色，深色提高明度。小组件、首页和节点列表共用同一组分档。 */
fun latencyColor(ms: Int, dark: Boolean): Int = when {
    ms in 1..199 -> if (dark) 0xFF46D69A.toInt() else 0xFF08764B.toInt()
    ms in 200..499 -> if (dark) 0xFFFFBB52.toInt() else 0xFF945200.toInt()
    else -> if (dark) 0xFFFF8589.toInt() else 0xFFC5313F.toInt()
}

/** 只强调数值和单位，保留上次、延迟等说明为灰色。Android 桌面仅支持系统可序列化的文字样式。 */
fun widgetLatency(info: WidgetInfo, phase: Phase, dark: Boolean, compact: Boolean): CharSequence {
    val label = latencyText(info.latency,info.probing,phase,compact)
    val ms = info.latency ?: return label
    if (info.probing || phase == Phase.Starting) return label
    val value = latencyValue(ms)
    val start = label.lastIndexOf(value)
    if (start < 0) return label
    return SpannableString(label).apply {
        setSpan(ForegroundColorSpan(latencyColor(ms,dark)),start,length,Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        setSpan(StyleSpan(Typeface.BOLD),start,length,Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    }
}

/** 文字本身仍传达具体时延，未测速和测量中不显示质量颜色。 */
@Composable fun Latency(ms: Int?, size: Int, testing: Boolean = false) {
    if (ms == null) Label(if (testing) "…" else "—",size,palette.muted)
    else Label(latencyValue(ms),size,Color(latencyColor(ms,palette.dark)),bold=true)
}
