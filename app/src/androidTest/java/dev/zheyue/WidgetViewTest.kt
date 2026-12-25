package dev.zheyue

import android.graphics.Typeface
import android.os.Parcel
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.widget.FrameLayout
import android.widget.RemoteViews
import android.widget.TextView
import androidx.test.platform.app.InstrumentationRegistry
import dev.zheyue.data.Phase
import dev.zheyue.data.WidgetInfo
import dev.zheyue.ui.latencyColor
import dev.zheyue.ui.widgetFlag
import dev.zheyue.ui.widgetLatency
import org.junit.Assert.*
import org.junit.Test

/** 离线模拟跨进程传给系统桌面的 RemoteViews，检验主题、长短布局与桌面支持的文字样式。 */
class WidgetViewTest {
    /** 按实际 RemoteViews 序列化协议往返，避免只验证应用进程内的文字。 */
    private fun roundTrip(view: RemoteViews): RemoteViews {
        val parcel = Parcel.obtain()
        return try {
            view.writeToParcel(parcel,0)
            parcel.setDataPosition(0)
            RemoteViews.CREATOR.createFromParcel(parcel)
        } finally { parcel.recycle() }
    }

    /** 亮色、深色，正常、高延迟和超时均只强调结果部分；检测中保持中性。 */
    @Test fun display() {
        val instr = InstrumentationRegistry.getInstrumentation()
        val ctx = instr.targetContext
        check(ctx.packageName == "dev.zheyue.lab")
        instr.runOnMainSync {
            val flag = widgetFlag("US",ctx.resources.displayMetrics.density)
            assertEquals(0,flag.getPixel(0,0))
            val parent = FrameLayout(ctx)
            for (compact in listOf(false,true)) {
                for (dark in listOf(false,true)) {
                    for (ms in listOf(142,318,1212,-1)) {
                        val info = WidgetInfo("示例 01","示例 01","US",ms,false)
                        val text = widgetLatency(info,Phase.Idle,dark,compact)
                        val view = RemoteViews(ctx.packageName,if (compact) R.layout.widget_narrow else R.layout.widget)
                        view.setImageViewBitmap(R.id.widget_flag,flag)
                        view.setTextViewText(R.id.widget_delay,text)
                        val layout = roundTrip(view).apply(ctx,parent)
                        val result = layout.findViewById<TextView>(R.id.widget_delay).text as Spanned
                        val color = result.getSpans(0,result.length,ForegroundColorSpan::class.java).single()
                        val weight = result.getSpans(0,result.length,StyleSpan::class.java).single()
                        assertEquals(latencyColor(ms,dark),color.foregroundColor)
                        assertEquals(Typeface.BOLD,weight.style)
                        val value = if (ms>0) "$ms ms" else "超时"
                        assertEquals(value,result.subSequence(result.getSpanStart(color),result.getSpanEnd(color)).toString())
                        assertEquals(result.getSpanStart(color),result.getSpanStart(weight))
                        assertTrue(widgetLatency(info.copy(probing=true),Phase.Running,dark,compact) is String)
                    }
                }
            }
        }
    }
}
