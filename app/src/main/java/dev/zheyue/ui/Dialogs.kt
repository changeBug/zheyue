package dev.zheyue.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

/** 统一的弹窗外壳。操作与可滚动内容分开，软键盘出现时仍可取消或提交。 */
@Composable internal fun Panel(title: String, icon: Mark, dismiss: () -> Unit, primary: String? = null,
    confirm: () -> Unit = {}, destructive: Boolean = false, enabled: Boolean = true, cancel: String = "取消",
    content: @Composable ColumnScope.() -> Unit) {
    Dialog(onDismissRequest=dismiss,properties=DialogProperties(usePlatformDefaultWidth=false)) {
        val shape = RoundedCornerShape(26.dp)
        val ms = motion(190)
        val progress = remember { Animatable(if (ms==0) 1f else 0f) }
        LaunchedEffect(ms) { progress.animateTo(1f,tween(ms,easing=FastOutSlowInEasing)) }
        val tint = if (destructive) dangerText() else palette.blue
        Box(Modifier.fillMaxWidth().padding(18.dp).imePadding(),contentAlignment=Alignment.Center) {
            Column(Modifier.widthIn(max=410.dp).fillMaxWidth().semantics { paneTitle=title }
                .graphicsLayer {
                    alpha=progress.value
                    scaleX=.958f+.042f*progress.value
                    scaleY=scaleX
                }.shadow(12.dp,shape).clip(shape).background(palette.card)
                .border(.8.dp,if (palette.dark) Color.White.copy(.12f) else Color.White,shape)
                .padding(horizontal=20.dp,vertical=19.dp)) {
                Row(verticalAlignment=Alignment.CenterVertically) {
                    Box(Modifier.size(46.dp).background(tint.copy(.115f),RoundedCornerShape(14.dp)),contentAlignment=Alignment.Center) {
                        Glyph(icon,tint,26,1.9f)
                    }
                    Spacer(Modifier.width(13.dp))
                    Label(title,21,bold=true,modifier=Modifier.weight(1f).semantics { heading() },lines=2)
                }
                Spacer(Modifier.height(16.dp))
                key(title) {
                    Column(Modifier.weight(1f,fill=false).fillMaxWidth().verticalScroll(rememberScrollState()),content=content)
                }
                Spacer(Modifier.height(17.dp))
                if (primary!=null && LocalDensity.current.fontScale>1.45f) {
                    PanelButton(primary,true,enabled,destructive,Modifier.fillMaxWidth(),confirm)
                    Spacer(Modifier.height(9.dp))
                    PanelButton(cancel,false,true,false,Modifier.fillMaxWidth(),dismiss)
                } else Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(11.dp)) {
                    PanelButton(cancel,false,true,false,Modifier.weight(1f),dismiss)
                    if (primary!=null) PanelButton(primary,true,enabled,destructive,Modifier.weight(1f),confirm)
                }
            }
        }
    }
}

/** 危险操作在亮色下使用更深的红色，确保小字对比度。 */
@Composable internal fun dangerText() = if (palette.dark) Color(0xFFFF8989) else Color(0xFFBE303A)

/** 取消按钮保留中性色，主要动作通过颜色、字重和按钮标题共同表示。 */
@Composable private fun PanelButton(label: String, primary: Boolean, enabled: Boolean, danger: Boolean, modifier: Modifier, press: () -> Unit) {
    val fill = when {
        !enabled -> palette.field
        !primary -> if (palette.dark) Color(0xFF404149) else palette.field
        danger -> Color(0xFFC52838)
        else -> Color(0xFF0064EB)
    }
    val text = when {
        !enabled -> palette.muted
        primary -> Color.White
        else -> palette.ink
    }
    Box(modifier.heightIn(min=49.dp).tap(label,enabled=enabled,action=press)
        .background(fill,RoundedCornerShape(15.dp)).padding(horizontal=5.dp,vertical=10.dp),contentAlignment=Alignment.Center) {
        Label(label,16,text,true,lines=2,align=TextAlign.Center)
    }
}

/** 标题、补充说明、选中状态共享一个触控区域。 */
@Composable internal fun MenuLine(icon: Mark, title: String, caption: String = "", selectedItem: Boolean? = null,
    danger: Boolean=false, click: () -> Unit) {
    val tint = if (danger) dangerText() else if (selectedItem==true) palette.blue else palette.ink
    Row(Modifier.fillMaxWidth().heightIn(min=52.dp).semantics {
        selectedItem?.let { selected=it }
    }.tap(title,scale=.983f,action=click).padding(vertical=8.dp),verticalAlignment=Alignment.CenterVertically) {
        Glyph(icon,if (danger || selectedItem==true) tint else palette.muted,20)
        Spacer(Modifier.width(11.dp))
        Column(Modifier.weight(1f)) {
            Label(title,16,tint,true,lines=3)
            if (caption.isNotBlank()) {
                Spacer(Modifier.height(3.dp))
                Label(caption,13,palette.muted,lines=3)
            }
        }
        Spacer(Modifier.width(6.dp))
        if (selectedItem==true) Glyph(Mark.Check,palette.blue,21,2.6f)
        else if (selectedItem==null && !danger) Glyph(Mark.Chevron,palette.faint,17)
    }
}

/** 长提示由弹窗整体滚动，避免系统字体放大后关键信息被截断。 */
@Composable internal fun Note(text: String, color: Color=palette.muted) {
    Label(text,14,color,modifier=Modifier.fillMaxWidth().padding(vertical=4.dp),lines=Int.MAX_VALUE)
}
