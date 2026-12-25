package dev.zheyue

import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import androidx.core.service.quicksettings.PendingIntentActivityWrapper
import androidx.core.service.quicksettings.TileServiceCompat
import dev.zheyue.data.Phase
import dev.zheyue.engine.TunnelService
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

/** 控制中心只在系统绑定期间观察状态，离开面板就释放，不在待机时启动常驻服务。 */
class VpnTile : TileService() {
    private val app get() = application as Zheyue
    private var observer: Job?=null

    /** 系统每次展开面板时都从实际会话同步，包含应用内和系统断开的情况。 */
    override fun onStartListening() {
        super.onStartListening()
        observer?.cancel()
        observer=app.store.scope.launch(Dispatchers.Main.immediate) {
            app.store.ready.await()
            app.store.session.map { it.phase to it.alwaysOn }.distinctUntilChanged().collect { (phase,managed) ->
                val tile=qsTile ?: return@collect
                val hint=when (phase) {
                    Phase.Idle -> "未连接"
                    Phase.Starting -> "连接中"
                    Phase.Running -> if (managed==true) "始终开启" else "已连接"
                    Phase.Stopping -> "断开中"
                }
                tile.label="折跃 VPN"
                tile.contentDescription="折跃 VPN，$hint"
                if (Build.VERSION.SDK_INT>=29) tile.subtitle=hint
                if (Build.VERSION.SDK_INT>=30) tile.stateDescription=hint
                tile.state=when (phase) {
                    Phase.Running -> Tile.STATE_ACTIVE
                    Phase.Stopping -> Tile.STATE_UNAVAILABLE
                    else -> Tile.STATE_INACTIVE
                }
                runCatching { tile.updateTile() }
            }
        }
    }

    /** 面板收起后停止观察。 */
    override fun onStopListening() {
        observer?.cancel()
        observer=null
        super.onStopListening()
    }

    /** 兼容部分厂商直接销毁绑定服务的行为。 */
    override fun onDestroy() {
        observer?.cancel()
        super.onDestroy()
    }

    /** 锁屏时先解锁，再核对实际状态，避免误触断开连接。 */
    override fun onClick() {
        super.onClick()
        if (isLocked) unlockAndRun { toggle() } else toggle()
    }

    /** 开启统一走透明授权页，避免厂商后台启动前台服务限制。 */
    private fun toggle() {
        val session=app.store.session.value
        runCatching {
            when {
                session.phase==Phase.Stopping -> Unit
                session.phase==Phase.Idle -> open(app.status.connectIntent())
                session.alwaysOn==true -> open(app.status.manageIntent())
                else -> TunnelService.request(this,false)
            }
        }.onFailure { runCatching { open(Intent(this,MainActivity::class.java)) } }
    }

    /** Android 14 及以上必须通过 PendingIntent 折叠面板并启动授权窗口。 */
    private fun open(intent: Intent) {
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val pending=PendingIntentActivityWrapper(this,61,intent,PendingIntent.FLAG_UPDATE_CURRENT,false)
        TileServiceCompat.startActivityAndCollapse(this,pending)
    }
}
