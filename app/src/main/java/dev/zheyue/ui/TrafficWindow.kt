package dev.zheyue.ui

import dev.zheyue.data.Rate

/** 曲线每秒前进一格。移动期间额外保留即将移出左边界的样本。 */
internal class TrafficWindow private constructor(
    val values: List<Rate>, val ceiling: Float, private val prior: Float, val sliding: Boolean
) {
    companion object {
        const val COUNT=60

        /** 用空读数左补齐首次连接的数据，横轴始终覆盖相同的时间范围。 */
        fun initial(samples: List<Rate>, tiny: Boolean): TrafficWindow {
            val values=List((COUNT-samples.size).coerceAtLeast(0)) { Rate() }+samples.takeLast(COUNT)
            val peak=values.maxOf { maxOf(it.down,it.up) }.toFloat().coerceAtLeast(if (tiny) 1f else 1024f)
            return TrafficWindow(values,peak,peak,false)
        }
    }

    /** 只对连续样本平移，回到前台、跨多次采样和断开重连都直接定位到新窗口。 */
    fun advance(next: TrafficWindow, animate: Boolean): TrafficWindow {
        if (!animate || values.takeLast(COUNT-1)!=next.values.dropLast(1)) return next
        // 旧峰值刚移出时逐秒收窄纵轴，避免一个低速读数突然放大到整张卡片。
        val target=maxOf(next.ceiling,ceiling*.8f)
        return TrafficWindow(listOf(values[values.size-COUNT])+next.values,target,ceiling,true)
    }

    /** 历史样本共用同一比例尺，新点按目标高度计算，避免瞬时大峰值越界。 */
    fun ratio(value: Long, index: Int, progress: Float): Float {
        val target=value/ceiling
        if (!sliding || index==values.lastIndex || progress>=1f) return target
        val before=value/prior
        return before+(target-before)*progress
    }
}

/** 每帧复用坐标和切线数组。曲线端点与右侧圆点用同一条三次曲线计算。 */
internal class TrafficLine(private val window: TrafficWindow, private val upload: Boolean) {
    val points=FloatArray(window.values.size)
    val tangent=FloatArray(points.size)

    /** 下载与上传各自沿用原有基线，投影到当前可见高度。 */
    private fun position(i: Int, progress: Float, height: Float): Float {
        val sample=window.values[i]
        val ratio=window.ratio(if (upload) sample.up else sample.down,i,progress)
        return height*(if (upload) .96f-.80f*ratio else .9f-.79f*ratio)
    }

    /** 相邻差分同向时取调和平均，极值处切线置平。边界切线随旧点移出、新点进入而连续改变。 */
    fun update(progress: Float, height: Float) {
        for (i in points.indices) points[i]=position(i,progress,height)
        if (window.sliding) {
            // 直接从上一帧实际显示的高度出发，避免纵轴缩放先把圆点压低、随后又拉高。
            val start=position(points.lastIndex-1,0f,height)
            val t=progress*progress*(3f-2f*progress)
            points[points.lastIndex]=start+(points.last()-start)*t
        }
        for (i in 1 until points.lastIndex) {
            val a=points[i]-points[i-1]
            val b=points[i+1]-points[i]
            tangent[i]=if (a*b>0f) 2f*a*b/(a+b) else 0f
        }
        if (window.sliding) {
            tangent[1]*=1f-progress
            tangent[points.lastIndex-1]*=progress
        }
    }

    /** 最后一段逐渐伸长，最右侧圆点始终和路径终点重合。 */
    val edge get()=points.last()
}
