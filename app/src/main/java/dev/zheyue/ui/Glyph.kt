package dev.zheyue.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import java.util.Locale

/** 使用统一的 24 单位画布，图标保持同一线宽和端点。 */
enum class Mark(val d: String) {
    Play("M7 4.7 Q7 3 8.5 3.9 L20 11.1 Q21.3 12 20 12.9 L8.5 20.1 Q7 21 7 19.3 Z"),
    Pen("M4 16 L16.5 3.5 Q18 2 19.5 3.5 L20.5 4.5 Q22 6 20.5 7.5 L8 20 L3 21 Z M15 5 L19 9"),
    Trash("M3 6 H21 M9 6 V3 H15 V6 M5.5 6 L6.5 20 Q6.5 21 8 21 H16 Q17.5 21 17.5 20 L18.5 6 M10 10 V17 M14 10 V17"),
    Shield("M12 2 L20 5 V11 Q20 18 12 22 Q4 18 4 11 V5 Z M8.5 11.5 L11 14 L16 9"),
    Home("M3.5 10 L12 2.9 L20.5 10 V20 Q20.5 21 19 21 H15 V15 H9 V21 H5 Q3.5 21 3.5 20 Z"),
    Nodes("M15.5 6 A3.5 3.5 0 1 1 8.5 6 A3.5 3.5 0 1 1 15.5 6 M9 17.5 A3.5 3.5 0 1 1 2 17.5 A3.5 3.5 0 1 1 9 17.5 M22 17.5 A3.5 3.5 0 1 1 15 17.5 A3.5 3.5 0 1 1 22 17.5 M10 9 L7 14 M14 9 L17 14 M9 18 H15"),
    Layers("M2 7 L12 2 L22 7 L12 12 Z M2 12 L12 17 L22 12 M2 17 L12 22 L22 17"),
    Pulse("M2 12 H7 L10 3 L14 21 L17 12 H22"),
    Gear("M9.5 4 L10 2 H14 L14.5 4 L17 5.5 L19.4 5 L21.5 8.5 L20 10 V14 L21.5 15.5 L19.4 19 L17 18.5 L14.5 20 L14 22 H10 L9.5 20 L7 18.5 L4.6 19 L2.5 15.5 L4 14 V10 L2.5 8.5 L4.6 5 L7 5.5 Z M15.5 12 A3.5 3.5 0 1 1 8.5 12 A3.5 3.5 0 1 1 15.5 12"),
    Sun("M17.5 12 A5.5 5.5 0 1 1 6.5 12 A5.5 5.5 0 1 1 17.5 12 M12 1 V3 M12 21 V23 M1 12 H3 M21 12 H23 M4 4 L5.6 5.6 M18.4 18.4 L20 20 M20 4 L18.4 5.6 M5.6 18.4 L4 20"),
    Moon("M20.8 14 A9 9 0 1 1 10 3.2 A7.8 7.8 0 0 0 20.8 14 Z"),
    Power("M12 2.5 V12 M6.1 5.7 A9 9 0 1 0 17.9 5.7"),
    Chevron("M9 5 L16 12 L9 19"),
    Up("M12 21 V3 M5 10 L12 3 L19 10"), Down("M12 3 V21 M5 14 L12 21 L19 14"),
    Search("M17 10 A7 7 0 1 1 3 10 A7 7 0 1 1 17 10 M15 15 L21 21"),
    Star("M12 2 L15.4 8.3 L22 9.4 L17.2 14.4 L18.3 21.2 L12 18.1 L5.7 21.2 L6.8 14.4 L2 9.4 L8.6 8.3 Z"),
    Check("M4 12 L9 17 L20 6"), Speed("M3 18 A10 10 0 1 1 21 18 M12 14 L18 9 M12 4 V6 M5 7 L6.5 8.5 M2.5 13 H4.5 M19.5 13 H21.5 M13 14 A1 1 0 1 1 11 14 A1 1 0 1 1 13 14"),
    Plus("M12 3 V21 M3 12 H21"), Close("M5 5 L19 19 M19 5 L5 19"),
    Refresh("M20 10 A8 8 0 0 0 5 7 M20 4 V10 H14 M4 14 A8 8 0 0 0 19 17 M4 20 V14 H10"),
    Eye("M2 12 Q12 -3 22 12 Q12 27 2 12 Z M15 12 A3 3 0 1 1 9 12 A3 3 0 1 1 15 12"),
    Hidden("M3 3 L21 21 M5 7 L2 12 Q9 22 17 17 M10 5 Q17 4 22 12 L20 15 M9 10 Q8 16 14 15"),
    Lock("M5 10 H19 V21 H5 Z M8 10 V7 A4 4 0 0 1 16 7 V10 M12 14 V17"),
    Filter("M2 4 H22 L14 13 V20 L10 22 V13 Z"),
    Apps("M3 3 H10 V10 H3 Z M14 3 H21 V10 H14 Z M3 14 H10 V21 H3 Z M14 14 H21 V21 H14 Z"),
    Phone("M7 2 H17 Q19 2 19 4 V20 Q19 22 17 22 H7 Q5 22 5 20 V4 Q5 2 7 2 M10 19 H14"),
    Spark("M11 3 Q11 11 3 12 Q11 13 11 21 Q12 13 20 12 Q12 11 11 3 Z M19 2 V7 M16.5 4.5 H21.5"),
    Undo("M9 4 L3 10 L9 16 M3 10 H15 A5 5 0 0 1 15 20 H11"),
    Time("M21.5 12 A9.5 9.5 0 1 1 2.5 12 A9.5 9.5 0 1 1 21.5 12 M12 6 V12 L16 14"),
    Globe("M22 12 A10 10 0 1 1 2 12 A10 10 0 1 1 22 12 M2 12 H22 M12 2 Q3 12 12 22 Q21 12 12 2"),
    File("M5 2 H14 L20 8 V22 H5 Z M14 2 V8 H20 M9 13 H16 M9 17 H14")
}

/** 图标不单独接管点击，外层统一设置可访问名称及热区。 */
@Composable fun Glyph(icon: Mark, color: Color = palette.ink, side: Int = 22, weight: Float = 1.85f, fill: Boolean = false) {
    val path = remember(icon) { PathParser().parsePathString(icon.d).toPath() }
    Canvas(Modifier.size(side.dp)) {
        scale(size.width/24f,size.height/24f,Offset.Zero) {
            if (fill) drawPath(path,color)
            drawPath(path,color,style=Stroke(weight,cap=StrokeCap.Round,join=StrokeJoin.Round))
        }
    }
}

/** 国旗圆形裁切，用系统旗帜字体兜底；日本旗小尺寸手工绘制以避免边缘变形。 */
@Composable fun Flag(code: String, side: Int = 30) {
    Box(Modifier.size(side.dp).shadow(1.dp,CircleShape).clip(CircleShape).background(Color.White),contentAlignment=Alignment.Center) {
        if (code.length != 2) Glyph(Mark.Globe,Color(0xFF7B8594),side-6)
        else Canvas(Modifier.size(side.dp)) { countryFlag(code) }
    }
}

/** 桌面 RemoteViews 与应用共用同一套旗帜绘制，避免依赖桌面启动器的表情字体。 */
fun widgetFlag(code: String, density: Float): android.graphics.Bitmap {
    val px = (20 * density).toInt().coerceIn(24,120)
    val image = ImageBitmap(px,px)
    CanvasDrawScope().draw(Density(density),LayoutDirection.Ltr,Canvas(image),Size(px.toFloat(),px.toFloat())) {
        val circle = Path().apply { addOval(Rect(Offset.Zero,size)) }
        clipPath(circle) {
            drawCircle(Color.White)
            countryFlag(code)
        }
    }
    return image.asAndroidBitmap()
}

/** 常见国家优先使用矢量图，其余按原来的地区代码生成系统旗帜。 */
private fun DrawScope.countryFlag(code: String) {
    if (code in listOf("JP","NL","US","SG","GB")) return flatFlag(code)
    val text = code.uppercase(Locale.US).map { String(Character.toChars(0x1F1E6 + it.code-65)) }.joinToString("")
    val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = android.graphics.Paint.Align.CENTER
        textSize = size.width * 1.33f
    }
    drawContext.canvas.nativeCanvas.drawText(text,center.x,center.y-(paint.descent()+paint.ascent())/2f,paint)
}

/** 高频国家使用平面矢量旗帜，避免系统表情字体把左上角的星月裁掉。 */
private fun DrawScope.flatFlag(code: String) {
    val red = Color(0xFFD71939)
    val blue = Color(0xFF193B80)
    val white = Color.White
    val w = size.width
    when (code) {
        "JP" -> drawCircle(Color(0xFFCE002D),w*.225f)
        "NL" -> {
            drawRect(Color(0xFFB11C34),size=Size(w,w/3))
            drawRect(Color(0xFF214688),Offset(0f,2*w/3),Size(w,w/3))
        }
        "US" -> {
            for (index in 0..12 step 2) drawRect(red,Offset(0f,w*index/13),Size(w,w/13))
            drawRect(blue,size=Size(w*.51f,w*7/13))
            repeat(5) { y -> repeat(5) { x ->
                drawCircle(white,w*.017f,Offset(w*(.05f+.091f*x+.04f*(y%2)),w*(.056f+.102f*y)))
            } }
        }
        "SG" -> {
            drawRect(Color(0xFFE51D37),size=Size(w,w*.5f))
            drawCircle(white,w*.161f,Offset(.338f*w,.29f*w))
            drawCircle(Color(0xFFE51D37),w*.147f,Offset(.409f*w,.29f*w))
            for (i in 0..4) {
                val a = 2*Math.PI*i/5-Math.PI/2
                drawCircle(white,.022f*w,Offset((.418f+.084f*kotlin.math.cos(a).toFloat())*w,(.29f+.084f*kotlin.math.sin(a).toFloat())*w))
            }
        }
        "GB" -> {
            drawRect(blue)
            for (color in listOf(white,red)) {
                val line = w * if (color==white) .16f else .065f
                drawLine(color,Offset(0f,.14f*w),Offset(w,.86f*w),line)
                drawLine(color,Offset(0f,.86f*w),Offset(w,.14f*w),line)
            }
            for (color in listOf(white,red)) {
                val line = w * if (color==white) .32f else .19f
                drawLine(color,Offset(center.x,0f),Offset(center.x,w),line)
                drawLine(color,Offset(0f,center.y),Offset(w,center.y),line)
            }
        }
    }
}
