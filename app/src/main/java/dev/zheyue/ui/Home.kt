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

import kotlin.math.roundToInt

/** 首页按 V5 的两张卡片与独立模式条排版，窄屏仅压缩间距和图表，不缩小点击区。 */
@Composable fun Home(store: Store, profile: Profile?, prefs: Prefs, openRouting: () -> Unit, nodes: () -> Unit, power: () -> Unit) {
    val session by store.session.collectAsStateWithLifecycle()
    val latency by store.delays.collectAsStateWithLifecycle()
    val refreshing by store.refreshingPlan.collectAsStateWithLifecycle()
    val remaining = profile?.usage?.remainingText
    val expiry = profile?.usage?.expiryDate()
    val scope=remember(session.appliedApps,prefs.appRouting,prefs.protectIp) {
        homeAppScope(prefs.effectiveApps,session.appliedApps)
    }
    val planHeight = when {
        remaining!=null && expiry!=null -> 78.dp
        remaining!=null || expiry!=null -> 52.dp
        else -> 0.dp
    }
    val darkMode = palette.dark
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val h = maxHeight - if (scope==null) 0.dp else 56.dp
        val gap = ((h.value-planHeight.value-570f)/7f).coerceIn(12f,21f).dp
        val hero = ((h-planHeight)*.237f).coerceIn(135.dp,169.dp)
        val graph = (h - 73.dp - hero - 58.dp - gap*2 - 218.dp - 15.dp - planHeight).coerceIn(64.dp,150.dp)
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
            Header("折跃") {
                val progress by store.progress.collectAsStateWithLifecycle()
                progress?.let { round ->
                    Row(Modifier.height(44.dp).tap("查看测速进度",action=nodes).padding(horizontal=7.dp),
                        verticalAlignment=Alignment.CenterVertically) {
                        Glyph(Mark.Speed,palette.blue,17)
                        Label(round.label,13,palette.blue,true,Modifier.padding(start=4.dp))
                    }
                }
                if (profile!=null && profile.url.isNotEmpty()) {
                    RefreshAction("刷新套餐信息",refreshing==profile.id,refreshing==null,circle=true) {
                        store.refreshPlan(profile.id)
                    }
                    Spacer(Modifier.width(6.dp))
                }
                IconAction(if (darkMode) Mark.Moon else Mark.Sun,"切换主题",palette.ink,true) {
                    store.preference { it.copy(theme=if (darkMode) Appearance.Light else Appearance.Dark) }
                }
            }
            Sheet {
                Row(Modifier.fillMaxWidth().heightIn(min=hero).padding(horizontal=24.dp),verticalAlignment=Alignment.CenterVertically) {
                    val requested by store.reconnectRequested.collectAsStateWithLifecycle()
                    Status(session,Modifier.weight(1f),requested,store::reconnect)
                    Power(session.phase,(hero*.715f).coerceIn(96.dp,117.dp),power)
                }
                Line(20)
                Row(Modifier.fillMaxWidth().height(57.dp).tap("选择节点",scale=.981f,action=nodes)
                    .padding(start=26.dp,end=18.dp),verticalAlignment=Alignment.CenterVertically) {
                    val grouped = profile?.usesPolicy(prefs)==true
                    val current = if (grouped) null else profile?.current
                    Flag(current?.country.orEmpty(),29)
                    Spacer(Modifier.width(14.dp))
                    Row(Modifier.weight(1f),verticalAlignment=Alignment.CenterVertically) {
                        Label(if (grouped) "订阅策略 · 按规则分流" else current?.label ?: "添加订阅",17,bold=true,modifier=Modifier.weight(1f,fill=false))
                        if (profile?.usesAutomatic(prefs)==true) Label("自动",12,palette.blue,true,
                            Modifier.padding(start=8.dp).background(palette.blue.copy(.12f),CircleShape).padding(horizontal=8.dp,vertical=3.dp))
                    }
                    val ms = latency[current?.name]
                    if (ms != null) Latency(ms,16)
                    Spacer(Modifier.width(6.dp))
                    Glyph(Mark.Chevron,palette.faint,20,2.4f)
                }
                if (remaining!=null || expiry!=null) {
                    Line(20)
                    HomePlan(remaining,expiry,profile?.usage?.exhausted==true)
                }
                if (scope!=null) {
                    Line(20)
                    HomeApps(scope,openRouting)
                }
            }
            Spacer(Modifier.height(gap))
            Segment(Mode.entries.map { it.label },prefs.effectiveMode.ordinal) { store.mode(Mode.entries[it]) }
            Spacer(Modifier.height(gap))
            Sheet {
                Column(Modifier.padding(horizontal=21.dp)) {
                    Row(Modifier.fillMaxWidth().height(54.dp).padding(top=6.dp),verticalAlignment=Alignment.CenterVertically) {
                        Label("实时速率",19,bold=true,modifier=Modifier.weight(1f))
                        Label("60 秒",14,palette.muted)
                    }
                    val current = session.samples.lastOrNull() ?: Rate()
                    Row(Modifier.fillMaxWidth().heightIn(min=60.dp),verticalAlignment=Alignment.CenterVertically) {
                        Speed("下载",current.down,Modifier.weight(1f),false)
                        Box(Modifier.width(.7.dp).height(54.dp).background(palette.line))
                        Speed("上传",current.up,Modifier.weight(1f).padding(start=22.dp),true)
                    }
                    Traffic(session.samples,graph,quiet=session.phase!=Phase.Running)
                    Line()
                    Row(Modifier.fillMaxWidth().height(56.dp),verticalAlignment=Alignment.CenterVertically) {
                        Label("本次流量",16,bold=true,modifier=Modifier.weight(1f))
                        val (n,u) = human(session.down+session.up)
                        Label("$n $u",17,bold=true)
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
        }
    }
}

/** 单项横排，双项对齐成两列。放大字体或屏幕过窄时上下排列，保证日期完整。 */
@Composable private fun HomePlan(remaining: String?, expiry: String?, exhausted: Boolean) {
    val fields = listOfNotNull(remaining?.let { "剩余流量" to it },expiry?.let { "到期时间" to it })
    BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal=24.dp)) {
        val width = maxWidth.value / LocalDensity.current.fontScale
        val narrow = width < 285
        val warning = if (palette.dark) Color(0xFFFF8589) else Color(0xFFC5313F)
        val highlight = if (exhausted) warning else if (palette.dark) Color(0xFF54B1FF) else Color(0xFF0061E5)
        if (fields.size==2 && !narrow) {
            Row(Modifier.fillMaxWidth().heightIn(min=77.dp).padding(vertical=10.dp),verticalAlignment=Alignment.CenterVertically) {
                fields.forEachIndexed { i,field ->
                    if (i>0) Box(Modifier.width(.7.dp).height(46.dp).background(palette.line))
                    Column(Modifier.weight(if (i==0) .47f else .53f).padding(start=if (i>0) 21.dp else 0.dp,end=3.dp)) {
                        Label(field.first,14,palette.muted)
                        Spacer(Modifier.height(3.dp))
                        Label(field.second,if (field.second.length>10) 17 else 20,if (i==0) highlight else palette.ink,true,lines=2)
                    }
                }
            }
        } else Column(Modifier.fillMaxWidth()) {
            fields.forEach { (title,value) ->
                val color = if (title=="剩余流量") highlight else palette.ink
                if (width<208) {
                    Column(Modifier.padding(vertical=7.dp)) {
                        Label(title,14,palette.muted)
                        Label(value,18,color,true,lines=2)
                    }
                } else Row(Modifier.fillMaxWidth().heightIn(min=51.dp),verticalAlignment=Alignment.CenterVertically) {
                    Label(title,15,palette.muted,modifier=Modifier.weight(1f))
                    Label(value,18,color,true,lines=2)
                }
            }
        }
    }
}

/** 连接状态采用原位交叉淡化，计时器只在真正启动成功后走动。 */
@Composable private fun Status(session: Session, modifier: Modifier, requested: Boolean, reconnect: () -> Unit) {
    val active = session.phase == Phase.Running
    val label = when (session.phase) {
        Phase.Idle -> "未连接"
        Phase.Starting -> "连接中"
        Phase.Running -> "已连接"
        Phase.Stopping -> "断开中"
    }
    val dot by animateColorAsState(when (session.phase) {
        Phase.Idle -> palette.faint
        Phase.Running -> Color(0xFF2BCA70)
        else -> Color(0xFFFFA01A)
    },tween(motion(250)),label="连接状态")
    Column(modifier) {
        Row(verticalAlignment=Alignment.CenterVertically) {
            Box(Modifier.size(13.dp).background(dot,CircleShape))
            Spacer(Modifier.width(10.dp))
            Crossfade(label,animationSpec=tween(motion(175)),label="状态") { Label(it,26,bold=true,lines=2) }
        }
        Spacer(Modifier.height(8.dp))
        val caption = when (session.phase) {
            Phase.Idle -> "点击连接"
            Phase.Starting -> "点击取消"
            Phase.Running -> duration(session.elapsed)
            Phase.Stopping -> "请稍候"
        }
        Label(caption,if (active) 19 else 17,palette.muted,modifier=Modifier.padding(start=23.dp),lines=2)
        if (active) {
            Box(Modifier.padding(start=12.dp).heightIn(min=44.dp)
                .tap("一键重连",enabled=!requested,action=reconnect),contentAlignment=Alignment.Center) {
                Row(Modifier.background(palette.blue.copy(.10f),CircleShape)
                    .padding(horizontal=11.dp,vertical=5.dp),verticalAlignment=Alignment.CenterVertically) {
                    Glyph(Mark.Refresh,palette.blue,15)
                    Label(if (requested) "重连中" else "一键重连",13,palette.blue,true,Modifier.padding(start=5.dp))
                }
            }
        }
    }
}

/** 一次按压仅触发一次状态变化。只在连接中旋转进度弧，连接后静止。 */
@Composable private fun Power(phase: Phase, diameter: Dp, press: () -> Unit) {
    val busy = phase == Phase.Starting || phase == Phase.Stopping
    val active = phase == Phase.Running
    val label = when (phase) {
        Phase.Idle -> "连接 VPN"
        Phase.Starting -> "取消连接"
        Phase.Running -> "断开 VPN"
        Phase.Stopping -> "正在断开"
    }
    // 完成 VPN 初始化后才点亮蓝色。过渡态保留进度环，关闭时使用中性材质。
    val top by animateColorAsState(when {
        active -> Color(0xFF32B6FF)
        busy -> if (palette.dark) Color(0xFF27486B) else Color(0xFFEDF6FF)
        else -> if (palette.dark) Color(0xFF474950) else Color(0xFFF8F9FC)
    },tween(motion(260)),label="按键高光")
    val bottom by animateColorAsState(when {
        active -> Color(0xFF0052F7)
        busy -> if (palette.dark) Color(0xFF152C49) else Color(0xFFC9E2FF)
        else -> if (palette.dark) Color(0xFF303137) else Color(0xFFE0E4EE)
    },tween(motion(260)),label="按键底色")
    val tint by animateColorAsState(when {
        active -> Color.White
        busy -> if (palette.dark) Color(0xFF75BEFF) else Color(0xFF0066EE)
        else -> if (palette.dark) Color(0xFFC9CCD5) else Color(0xFF606571)
    },tween(motion(180)),label="电源颜色")
    val shade = if (palette.dark) Color.Black else if (active) Color(0xA2337CE2) else Color(0x70434C63)
    val pulse = remember { Animatable(1f) }
    val less = reduced
    LaunchedEffect(phase,less) {
        pulse.snapTo(1f)
        if (phase == Phase.Running && !less) {
            pulse.animateTo(1.035f,tween(135))
            pulse.animateTo(1f,spring(.64f,430f))
        }
    }
    Box(Modifier.size(diameter).semantics { contentDescription=label }.tap(label,phase!=Phase.Stopping,.91f,action=press)
        .graphicsLayer { scaleX=pulse.value; scaleY=pulse.value }
        .shadow(if (active) 12.dp else 7.dp,CircleShape,ambientColor=shade,spotColor=shade)
        .background(Brush.verticalGradient(0f to top,.45f to lerp(top,bottom,.65f),1f to bottom),CircleShape)
        .border(1.dp,Brush.verticalGradient(listOf(Color.White.copy(if (palette.dark) .14f else .55f),if (active) Color.Transparent else palette.faint.copy(.3f))),CircleShape),
        contentAlignment=Alignment.Center) {
        Glyph(Mark.Power,tint,(diameter.value*.43f).toInt(),2.15f)
        if (busy) {
            val angle = if (less) null else rememberInfiniteTransition(label="连接").animateFloat(0f,360f,
                infiniteRepeatable(tween(1050,easing=LinearEasing)),label="进度")
            Canvas(Modifier.fillMaxSize().padding(3.dp)) {
                drawArc(tint,angle?.value ?: -90f,96f,false,style=Stroke(3.dp.toPx(),cap=StrokeCap.Round))
            }
        }
    }
}

/** 速率使用较小的独立单位，保持数值基线对齐。 */
@Composable private fun Speed(name: String, value: Long, modifier: Modifier, upload: Boolean) {
    val (number,unit) = if (value==0L) "0" to "KB" else human(value)
    Column(modifier) {
        Row(verticalAlignment=Alignment.CenterVertically) {
            Glyph(if (upload) Mark.Up else Mark.Down,if (upload) Color(0xFF0BC9D9) else palette.blue,19,2.65f)
            Spacer(Modifier.width(5.dp))
            Label(name,15,palette.muted)
        }
        // 字号按列宽决定，同一设备上切换位数或单位不改变行高及下方曲线的起点。
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val width=maxWidth.value/LocalDensity.current.fontScale
            val digits=((width-5f)/3.85f).toInt().coerceIn(18,33)
            Row {
                Label(number,digits,bold=true,modifier=Modifier.alignByBaseline())
                Spacer(Modifier.width(5.dp))
                Label("$unit/s",minOf(16,digits/2+1),palette.muted,modifier=Modifier.alignByBaseline())
            }
        }
    }
}

/** 整段历史沿时间轴平移，裁去两端多余部分，保留原有渐变和线宽。 */
private fun DrawScope.trace(line: TrafficLine, progress: Float, tint: Color, filled: Boolean, thick: Float) {
    line.update(progress,size.height)
    val points=line.points
    val tangent=line.tangent
    val step=size.width/(TrafficWindow.COUNT-1)
    val shift=if (points.size>TrafficWindow.COUNT) progress*step else 0f
    val path=Path()
    path.moveTo(-shift,points.first())
    for (i in 1..points.lastIndex) {
        val x=if (i==points.lastIndex) size.width else i*step-shift
        val span=x-((i-1)*step-shift)
        path.cubicTo(x-2f*span/3f,points[i-1]+tangent[i-1]/3f,x-span/3f,points[i]-tangent[i]/3f,x,points[i])
    }
    clipRect {
        if (filled) {
            val area=Path().apply {
                addPath(path)
                lineTo(size.width,size.height)
                lineTo(-shift,size.height)
                close()
            }
            drawPath(area,Brush.verticalGradient(listOf(tint.copy(.28f),tint.copy(.005f))))
        }
        drawPath(path,tint,style=Stroke(thick.dp.toPx(),cap=StrokeCap.Round))
    }
    if (filled) drawCircle(tint,3.5.dp.toPx(),Offset(size.width,line.edge))
}

/** 速率与连接数共用动画。拖动时冻结采样，以免用户查看的历史读数跳动。 */
@Composable fun Traffic(samples: List<Rate>, height: Dp, tiny: Boolean = false, quiet: Boolean = false) {
    val blue = if (quiet) palette.faint.copy(.68f) else palette.blue
    val mint = if (quiet) palette.faint.copy(.32f) else Color(0xFF25CCDC)
    val smooth = !reduced
    var focus by remember { mutableIntStateOf(-1) }
    var held by remember { mutableStateOf(emptyList<Rate>()) }
    val raw = if (focus>=0) held else samples
    val incoming=remember(raw,tiny) { TrafficWindow.initial(raw,tiny) }
    val latest by rememberUpdatedState(samples)
    val animate=smooth && focus<0 && !quiet && raw.isNotEmpty()
    var window by remember(tiny) { mutableStateOf(incoming) }
    LaunchedEffect(incoming,animate) {
        window=window.advance(incoming,animate && window.values.takeLast(TrafficWindow.COUNT)!=incoming.values)
    }
    // 动画和数据在同一帧切换。新窗口首次绘制必从零开始，不会借用上一次的终点进度。
    val progress=remember(window) { Animatable(if (window.sliding) 0f else 1f) }
    val down=remember(window) { TrafficLine(window,false) }
    val up=remember(window) { if (tiny) null else TrafficLine(window,true) }
    LaunchedEffect(progress) {
        if (window.sliding) progress.animateTo(1f,tween(960,easing=LinearEasing))
    }
    val gesture = if (tiny) Modifier else Modifier.pointerInput(Unit) {
        detectHorizontalDragGestures(onDragStart={ held=latest; focus=((it.x/size.width)*59).roundToInt().coerceIn(0,59) },
            onDragEnd={ focus=-1 },onDragCancel={ focus=-1 }) { change,_ ->
            change.consume()
            focus=((change.position.x/size.width)*59).roundToInt().coerceIn(0,59)
        }
    }
    Box(Modifier.fillMaxWidth().height(height).then(gesture)) {
        Canvas(Modifier.fillMaxSize().padding(vertical=if (tiny) 5.dp else 11.dp,horizontal=3.dp)) {
            val factor=if (animate) progress.value else 1f
            trace(down,factor,blue,true,2f)
            if (up!=null) trace(up,factor,mint,false,1.5f)
            if (focus >= 0) {
                val x = size.width*focus/59f
                drawLine(blue.copy(.6f),Offset(x,0f),Offset(x,size.height),1.dp.toPx())
                drawCircle(blue,4.dp.toPx(),Offset(x,down.points[down.points.size-TrafficWindow.COUNT+focus]))
            }
        }
        if (focus >= 0) {
            val (n,u) = human(incoming.values[focus].down)
            Label("${59-focus} 秒前  ↓ $n $u/s",12,Color.White,modifier=Modifier.align(Alignment.TopCenter)
                .background(Color(0xDA232834),RoundedCornerShape(9.dp)).padding(horizontal=9.dp,vertical=4.dp))
        }
    }
}
