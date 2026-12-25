package dev.zheyue

import dev.zheyue.data.Rate
import dev.zheyue.ui.TrafficLine
import dev.zheyue.ui.TrafficWindow
import org.junit.Assert.*
import org.junit.Test

/** 逐帧验证历史曲线连续性，独立于设备帧率、真实速率与系统主题。 */
class TrafficWindowTest {
    private val base=List(60) { Rate(1024L+it*35,5000L-it*42) }

    /** 新旧窗口首尾帧的点与切线一致，排除刷新瞬间的倒跳。 */
    @Test fun consecutiveFrames() {
        val start=TrafficWindow.initial(base,false)
        val end=TrafficWindow.initial(base.drop(1)+Rate(5000000,1),false)
        val window=start.advance(end,true)
        assertTrue(window.sliding)
        for (upload in listOf(false,true)) {
            val line=TrafficLine(window,upload)
            for (t in 0..1) {
                val reference=TrafficLine(if (t==0) start else end,upload)
                reference.update(1f,300f)
                line.update(t.toFloat(),300f)
                for (i in 0..59) {
                    assertEquals(reference.points[i],line.points[i+t],.001f)
                    assertEquals(reference.tangent[i],line.tangent[i+t],.001f)
                }
                assertEquals(reference.points.last(),line.edge,.001f)
            }
        }
    }

    /** 突发峰值不能让圆点越界或回弹，低速历史在同一比例尺下连续缩放。 */
    @Test fun risingPeak() {
        val next=TrafficWindow.initial(base.drop(1)+Rate(50000000,0),false)
        val line=TrafficLine(TrafficWindow.initial(base,false).advance(next,true),false)
        var last=300f
        for (i in 0..120) {
            val t=i/120f
            line.update(t,300f)
            val edge=line.edge
            assertTrue(edge in 0f..300f)
            assertTrue(line.points.all { it in 0f..300f })
            assertTrue(edge<=last+.001f)
            last=edge
        }
    }

    /** 峰值退出时逐步恢复比例，跳过多次采样、拖动或关动画时直接用最新数据。 */
    @Test fun expiryAndReset() {
        val start=TrafficWindow.initial(listOf(Rate(1000000,0))+base.take(59),false)
        val end=TrafficWindow.initial(base,false)
        assertEquals(800000f,start.advance(end,true).ceiling,.01f)
        assertSame(end,start.advance(end,false))
        assertSame(end,TrafficWindow.initial(emptyList(),false).advance(end,true))
        assertEquals(60,TrafficWindow.initial(emptyList(),true).values.size)
    }
}
