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

import androidx.activity.compose.BackHandler
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.core.view.WindowCompat
import dev.zheyue.engine.TunnelService

enum class Page(val title: String, val icon: Mark) {
    Home("首页",Mark.Home), Nodes("节点",Mark.Nodes), Profiles("订阅",Mark.Layers), Connections("连接",Mark.Pulse), Settings("设置",Mark.Gear)
}

/** 五栏导航用保存容器维持各页搜索与滚动状态，敏感字段只存在内存中。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable internal fun App(store: Store, importRequest: Int, updates: KernelUpdates=store.updates, connect: () -> Unit) {
    val prefs by store.prefs.collectAsStateWithLifecycle()
    val vault by store.vault.collectAsStateWithLifecycle()
    val notice by store.notice.collectAsStateWithLifecycle()
    val loaded by store.loaded.collectAsStateWithLifecycle()
    val update by updates.available.collectAsStateWithLifecycle()
    // 只观察连接状态的跳变，避免网速计时每秒触发检查。
    LaunchedEffect(store) {
        if (!BuildConfig.DEBUG) {
            var wasRunning=store.session.value.phase==Phase.Running
            store.session.collect { session ->
                val running=session.phase==Phase.Running
                if (running && !wasRunning) store.appUpdates.opened(store.prefs.value.appReminder,true)
                wasRunning=running
            }
        }
    }
    val appPrompt by store.appUpdates.prompt.collectAsStateWithLifecycle()
    val checkingApp by store.appUpdates.opening.collectAsStateWithLifecycle()
    val isDark = when (prefs.theme) {
        Appearance.Light -> false
        Appearance.Dark -> true
        Appearance.System -> isSystemInDarkTheme()
    }
    val view = LocalView.current
    val window = androidx.activity.compose.LocalActivity.current?.window ?: return
    SideEffect {
        WindowCompat.getInsetsController(window,view).apply {
            isAppearanceLightStatusBars = !isDark
            isAppearanceLightNavigationBars = !isDark
        }
        if (android.os.Build.VERSION.SDK_INT >= 29) window.isNavigationBarContrastEnforced = false
    }
    var page by rememberSaveable { mutableStateOf(Page.Home) }
    var routing by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(importRequest) { if (importRequest>0) { routing=false; page=Page.Profiles } }
    val saved = rememberSaveableStateHolder()
    val keyboard = LocalSoftwareKeyboardController.current
    val go: (Page) -> Unit = { keyboard?.hide(); page = it }
    BackHandler(!routing && page != Page.Home) { go(Page.Home) }
    LaunchedEffect(notice) {
        if (notice != null) {
            delay(if (notice?.undo == null) 3100 else 5000)
            store.notice.compareAndSet(notice,null)
        }
    }
    val theme = if (isDark) darkColorScheme(primary=dark.blue,surface=dark.card) else lightColorScheme(primary=light.blue,surface=light.card)
    MaterialTheme(colorScheme=theme) {
        CompositionLocalProvider(LocalEffects provides prefs) {
            val colors = colors(isDark)
            if (android.os.Build.VERSION.SDK_INT >= 29) SideEffect { view.isForceDarkAllowed = false }
            CompositionLocalProvider(LocalPalette provides colors) {
                // 同时有两个更新时优先提示应用，避免两个系统窗口叠在一起。
                val prompt=appPrompt
                val home=loaded && page==Page.Home && !routing
                if (prompt!=null && (prompt.manual || home)) {
                    AppUpdateNotice(store,prompt,connect=connect)
                } else if (home && !checkingApp && prefs.kernelReminder) update?.let { release ->
                    KernelNotice(store,release,updates::dismiss)
                }
                Column(Modifier.fillMaxSize().background(colors.base).windowInsetsPadding(WindowInsets.safeDrawing).imePadding(),
                    horizontalAlignment=Alignment.CenterHorizontally) {
                    val duration = motion(240)
                    Box(Modifier.widthIn(max=600.dp).fillMaxWidth().weight(1f)) {
                        if (routing) AppRoutingPage(store,prefs) { routing=false }
                        else AnimatedContent(page,transitionSpec={
                            val direction = if (targetState.ordinal > initialState.ordinal) 1 else -1
                            (fadeIn(tween(duration)) + slideInHorizontally(tween(duration)) { it*direction/22 })
                                .togetherWith(fadeOut(tween(duration/2)) + slideOutHorizontally(tween(duration)) { -it*direction/22 })
                                .using(null)
                        },label="页面") { current ->
                            saved.SaveableStateProvider(current.name) {
                                Box(Modifier.fillMaxSize().padding(horizontal=15.dp)) {
                                    when (current) {
                                        Page.Home -> Home(store,vault.current,prefs,{ routing=true },{ go(if (vault.current==null) Page.Profiles else Page.Nodes) }) {
                                            when (store.session.value.phase) {
                                                Phase.Idle -> if (vault.current != null) connect() else {
                                                    go(Page.Profiles)
                                                    store.message(if (loaded) "先添加你的订阅或本地配置" else "正在读取配置")
                                                }
                                                Phase.Starting,Phase.Running -> TunnelService.request(store.app,false)
                                                Phase.Stopping -> Unit
                                            }
                                        }
                                        Page.Nodes -> Nodes(store,vault.current) { go(Page.Profiles) }
                                        Page.Profiles -> Profiles(store,vault)
                                        Page.Connections -> Connections(store)
                                        Page.Settings -> Settings(store,prefs) { routing=true }
                                    }
                                }
                            }
                        }
                        androidx.compose.animation.AnimatedVisibility(notice!=null,Modifier.align(Alignment.BottomCenter).padding(horizontal=15.dp,vertical=10.dp),
                            enter=fadeIn(tween(duration))+slideInVertically(tween(duration)) { it/2 },
                            exit=fadeOut(tween(duration/2))+slideOutVertically(tween(duration)) { it/2 }) {
                            notice?.let { ToastBar(it,store) }
                        }
                    }
                    if (!routing && !WindowInsets.isImeVisible) Nav(page,go)
                }
            }
        }
    }
}

/** 底部图标与文字共享等宽点击区域，切换时只有图标短暂缩放。 */
@Composable private fun Nav(current: Page, go: (Page) -> Unit) {
    Row(Modifier.widthIn(max=600.dp).fillMaxWidth().height(72.dp).padding(horizontal=9.dp)) {
        Page.entries.forEach { page ->
            val active = page == current
            val tint by animateColorAsState(if (active) palette.blue else palette.muted,tween(motion(165)),label="导航")
            val emphasis = animateFloatAsState(if (active) 1.06f else 1f,if (reduced) snap() else spring(.5f,530f),label="选中图标")
            Column(Modifier.weight(1f).fillMaxHeight().semantics { selected = active }
                .tap(page.title,role=Role.Tab,scale=.9f) { go(page) },
                horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.Center) {
                Box(Modifier.graphicsLayer { scaleX=emphasis.value; scaleY=emphasis.value }) { Glyph(page.icon,tint,25,1.85f) }
                Spacer(Modifier.height(4.dp))
                Label(page.title,13,tint,active)
            }
        }
    }
}

/** 短暂的撤销提示只作用于触发它的配置。 */
@Composable private fun ToastBar(notice: Notice, store: Store) {
    val shape = RoundedCornerShape(18.dp)
    Row(Modifier.fillMaxWidth().shadow(7.dp,shape)
        .background(if (palette.dark) Color(0xFF35363F) else Color(0xFA262831),shape)
        .border(.7.dp,Color.White.copy(.13f),shape).heightIn(min=55.dp)
        .semantics { liveRegion=LiveRegionMode.Polite }.tap("关闭提示") { store.notice.compareAndSet(notice,null) }
        .padding(horizontal=15.dp,vertical=5.dp),verticalAlignment=Alignment.CenterVertically) {
        if (notice.undo != null) { Glyph(Mark.Check,Color.White,20,2.4f); Spacer(Modifier.width(10.dp)) }
        Label(notice.text,15,Color.White,true,Modifier.weight(1f),3)
        if (notice.undo != null) Box(Modifier.height(48.dp).tap("撤销") {
            store.notice.compareAndSet(notice,null)
            store.choose(notice.undo,undo=true,expected=notice.profile)
        }.padding(horizontal=8.dp),contentAlignment=Alignment.Center) { Label("撤销",15,Color(0xFF67BCFF),true) }
    }
}
