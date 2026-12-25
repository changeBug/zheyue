package dev.zheyue.ui

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.interaction.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.foundation.text.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.platform.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.input.*
import androidx.compose.ui.text.style.*
import androidx.compose.ui.unit.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.zheyue.*
import dev.zheyue.data.*
import kotlinx.coroutines.*

@Immutable
data class Palette(val dark: Boolean, val base: Color, val card: Color, val ink: Color, val muted: Color,
    val faint: Color, val line: Color, val blue: Color, val field: Color, val selected: Color, val red: Color)
val light = Palette(false,Color(0xFFF3F4F8),Color.White,Color(0xFF101116),Color(0xFF636572),Color(0xFF898C97),
    Color(0xFFE0E2EA),Color(0xFF006EFF),Color(0xFFE7E9F0),Color.White,Color(0xFFE13C36))
val dark = Palette(true,Color(0xFF101114),Color(0xFF222328),Color(0xFFF8F9FB),Color(0xFFC0C1CA),Color(0xFF989BA5),
    Color(0xFF414248),Color(0xFF299CFF),Color(0xFF2A2B31),Color(0xFF55565F),Color(0xFFFF716B))
val LocalPalette = staticCompositionLocalOf { light }
val LocalEffects = compositionLocalOf { Prefs() }
val palette: Palette @Composable get() = LocalPalette.current
val reduced: Boolean @Composable get() = LocalEffects.current.reduced
val corners = RoundedCornerShape(22.dp)

/** 按系统动画缩放设置播放，应用内也可单独关闭。 */
@Composable fun motion(ms: Int) = if (reduced) 0 else ms

/** 颜色在同一时间轴上插值，避免主题切换时出现两种背景。 */
@Composable fun colors(isDark: Boolean): Palette {
    val fraction by animateFloatAsState(if (isDark) 1f else 0f,tween(motion(275)),label="主题")
    return Palette(isDark, lerp(light.base,dark.base,fraction), lerp(light.card,dark.card,fraction),
        lerp(light.ink,dark.ink,fraction),lerp(light.muted,dark.muted,fraction),lerp(light.faint,dark.faint,fraction),
        lerp(light.line,dark.line,fraction),lerp(light.blue,dark.blue,fraction),lerp(light.field,dark.field,fraction),
        lerp(light.selected,dark.selected,fraction),lerp(light.red,dark.red,fraction))
}

/** 触感只响应确认的点击，按下缩小、松手轻微回弹，拖动滚动不误触。 */
@Composable fun Modifier.tap(label: String, enabled: Boolean = true, scale: Float = .965f, role: Role = Role.Button, action: () -> Unit): Modifier {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val fx = LocalEffects.current
    val haptic = LocalHapticFeedback.current
    val size = animateFloatAsState(if (pressed && !fx.reduced) scale else 1f,
        if (fx.reduced) snap() else if (pressed) tween(85) else spring(.67f,500f),label="按下")
    return graphicsLayer { scaleX = size.value; scaleY = size.value }
        .clickable(interactionSource=interaction,indication=null,enabled=enabled,role=role,onClickLabel=label) {
            if (fx.haptic) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            action()
        }
}

/** 统一正文、数字与标题样式，长文本按容器宽度省略。 */
@Composable fun Label(text: String, size: Int = 16, color: Color = palette.ink, bold: Boolean = false,
    modifier: Modifier = Modifier, lines: Int = 1, align: TextAlign? = null) {
    Text(text,modifier,color,fontSize=size.sp,fontWeight=if (bold) FontWeight.SemiBold else FontWeight.Normal,
        maxLines=lines,overflow=TextOverflow.Ellipsis,textAlign=align,
        style=TextStyle(fontFeatureSettings="tnum",platformStyle=PlatformTextStyle(includeFontPadding=false)))
}

/** 卡片阴影避免深色下出现光晕。 */
@Composable fun Sheet(modifier: Modifier = Modifier, inside: @Composable ColumnScope.() -> Unit) {
    val shade = Color(0x3026395A)
    Column(modifier.fillMaxWidth().shadow(if (palette.dark) 0.dp else 6.dp,corners,ambientColor=shade,spotColor=shade)
        .clip(corners).background(palette.card),content=inside)
}

/** 内缩分隔线。 */
@Composable fun Line(inset: Int = 0) {
    Box(Modifier.fillMaxWidth().padding(horizontal=inset.dp).height(.65.dp).background(palette.line))
}

/** 保持大标题基线和右侧点击面积。 */
@Composable fun Header(title: String, actions: @Composable RowScope.() -> Unit = {}) {
    Row(Modifier.fillMaxWidth().height(73.dp).padding(start=9.dp,end=3.dp),verticalAlignment=Alignment.CenterVertically) {
        Label(title,30,bold=true,modifier=Modifier.weight(1f))
        actions()
    }
}

/** 小图标按钮保留 48dp 触控区域。 */
@Composable fun IconAction(icon: Mark, desc: String, color: Color = palette.blue, circle: Boolean = false, onClick: () -> Unit) {
    Box(Modifier.size(48.dp).semantics { contentDescription = desc }.tap(desc,scale=.88f,action=onClick),contentAlignment=Alignment.Center) {
        Box(Modifier.size(40.dp).background(if (circle) palette.field else Color.Transparent,CircleShape),contentAlignment=Alignment.Center) {
            Glyph(icon,color,23)
        }
    }
}

/** 刷新时保持按钮位置，进度只显示在请求所属的订阅上。 */
@Composable fun RefreshAction(label: String, busy: Boolean, enabled: Boolean, circle: Boolean=false, refresh: () -> Unit) {
    Box(Modifier.size(48.dp).semantics {
        contentDescription=label
        if (busy) stateDescription="正在刷新"
    }.tap(label,enabled && !busy,.89f,action=refresh),contentAlignment=Alignment.Center) {
        Box(Modifier.size(40.dp).background(if (circle) palette.field else Color.Transparent,CircleShape),contentAlignment=Alignment.Center) {
            if (busy && !reduced) CircularProgressIndicator(Modifier.size(20.dp),color=palette.blue,strokeWidth=2.dp)
            else Glyph(if (busy) Mark.Time else Mark.Refresh,if (enabled || busy) palette.blue else palette.faint,23)
        }
    }
}

/** 滑块本体移动，文字保持原位，避免重排。 */
@Composable fun Segment(items: List<String>, index: Int, choose: (Int) -> Unit) {
    val position = animateFloatAsState(index.toFloat(),if (reduced) snap() else spring(.83f,530f),label="模式")
    BoxWithConstraints(Modifier.fillMaxWidth().height(47.dp).clip(RoundedCornerShape(16.dp)).background(palette.field).padding(4.dp)) {
        val w = maxWidth/items.size
        val rounded = RoundedCornerShape(13.dp)
        Box(Modifier.offset { IntOffset((w.toPx()*position.value).toInt(),0) }.width(w).fillMaxHeight()
            .shadow(3.dp,rounded).background(palette.selected,rounded))
        Row {
            items.forEachIndexed { i,label ->
                val c by animateColorAsState(if (i == index) (if (palette.dark) palette.ink else palette.blue) else palette.muted,
                    tween(motion(155)),label="选中")
                Box(Modifier.weight(1f).fillMaxHeight().semantics { selected = index==i }.tap(label,role=Role.Tab) { choose(i) },contentAlignment=Alignment.Center) {
                    Label(label,16,c,true)
                }
            }
        }
    }
}

/** 二态切换使用自绘胶囊，滑块位置和色彩共用动画时长。 */
@Composable fun Toggle(on: Boolean) {
    val progress = animateFloatAsState(if (on) 1f else 0f,tween(motion(215)),label="切换")
    val fill = palette.blue
    val off = if (palette.dark) Color(0xFF4A4A50) else Color(0xFFDADCE4)
    Canvas(Modifier.size(51.dp,30.dp)) {
        drawRoundRect(lerp(off,fill,progress.value),cornerRadius=CornerRadius(size.height/2))
        val x = size.height/2 + (size.width-size.height)*progress.value
        drawCircle(Color.Black.copy(.08f),13.6.dp.toPx(),Offset(x,center.y+1.dp.toPx()))
        drawCircle(Color.White,12.8.dp.toPx(),Offset(x,center.y))
    }
}

/** 整行可按，读屏按开关状态播报。 */
@Composable fun SwitchRow(name: String, value: Boolean, icon: Mark? = null, change: (Boolean) -> Unit) {
    val desc = if (value) "开启" else "关闭"
    Row(Modifier.fillMaxWidth().heightIn(min=54.dp).semantics { stateDescription = desc }
        .tap(name,scale=.987f,role=Role.Switch) { change(!value) }.padding(vertical=6.dp),verticalAlignment=Alignment.CenterVertically) {
        if (icon != null) { Glyph(icon,palette.muted,21); Spacer(Modifier.width(11.dp)) }
        Label(name,16,modifier=Modifier.weight(1f),lines=2)
        Toggle(value)
    }
}

/** 编辑区适配密文、搜索和普通文本，焦点高亮不改变尺寸。 */
@Composable fun Field(text: String, hint: String, secure: Boolean = false, search: Boolean = false, url: Boolean = false,
    change: (String) -> Unit) {
    val focus = remember { MutableInteractionSource() }
    val focused by focus.collectIsFocusedAsState()
    var reveal by remember { mutableStateOf(false) }
    val stroke by animateColorAsState(if (focused) palette.blue.copy(.75f) else Color.Transparent,tween(motion(150)),label="输入焦点")
    val shape = RoundedCornerShape(12.dp)
    Row(Modifier.fillMaxWidth().height(if (search) 42.dp else 48.dp).background(palette.field,shape)
        .border(1.dp,stroke,shape).padding(start=13.dp,end=5.dp),verticalAlignment=Alignment.CenterVertically) {
        if (search) { Glyph(Mark.Search,palette.muted,21); Spacer(Modifier.width(8.dp)) }
        BasicTextField(text,change,Modifier.weight(1f).semantics { contentDescription=hint },singleLine=true,
            textStyle=TextStyle(color=palette.ink,fontSize=16.sp),interactionSource=focus,cursorBrush=SolidColor(palette.blue),
            visualTransformation=if (secure && !reveal) PasswordVisualTransformation() else VisualTransformation.None,
            keyboardOptions=KeyboardOptions(keyboardType=when {
                secure -> KeyboardType.Password
                url -> KeyboardType.Uri
                else -> KeyboardType.Text
            },autoCorrectEnabled=!secure && !url,imeAction=ImeAction.Done),
            decorationBox={ inner ->
                Box(Modifier.fillMaxWidth().heightIn(min=40.dp),contentAlignment=Alignment.CenterStart) {
                    if (text.isEmpty()) Label(hint,16,palette.faint)
                    inner()
                }
            })
        if (secure) IconAction(if (reveal) Mark.Eye else Mark.Hidden,if (reveal) "隐藏链接" else "显示链接",palette.muted) { reveal = !reveal }
        else if (search && text.isNotEmpty()) IconAction(Mark.Close,"清除搜索",palette.muted) { change("") }
    }
}

/** 主操作与等待状态使用相同的高度，避免界面抖动。 */
@Composable fun Primary(title: String, working: Boolean = false, click: () -> Unit) {
    Box(Modifier.fillMaxWidth().height(50.dp).tap(title,!working,action=click)
        .background(if (palette.dark) Color(0xFF087CFB) else palette.blue,RoundedCornerShape(13.dp)),contentAlignment=Alignment.Center) {
        if (working) CircularProgressIndicator(Modifier.size(23.dp),color=Color.White,strokeWidth=2.dp)
        else Label(title,17,Color.White,true)
    }
}
