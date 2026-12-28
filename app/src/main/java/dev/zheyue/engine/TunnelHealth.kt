package dev.zheyue.engine

import dev.zheyue.data.VpnEvent
import kotlinx.coroutines.CancellationException
import java.io.IOException

/** 只有已运行的内核发生本地故障时才可自动恢复。线路超时、空闲、用户停止都不计入。 */
internal class TunnelHealth {
    private var errors=0
    private var lastRecovery: Long?=null

    /** 正常采样打断连续失败，但保留最近一次恢复时间。 */
    fun success() { errors=0 }

    /** 用户停止会取消协程，配置回滚失败等主动关停也不得被重新拉起。 */
    fun confirm(reason: VpnEvent, closedByOwner: Boolean): Nothing {
        if (closedByOwner) throw dev.zheyue.data.InputError("内核已关闭，已停止连接")
        throw TunnelFault(reason)
    }

    /** 统计异常三次后独立检查本机控制接口。单独的解析错误或 HTTP 错误不等同于进程失效。 */
    fun failure(checkTun: () -> Boolean?): VpnEvent? {
        if (++errors<3) return null
        errors=0
        return try {
            if (checkTun()==false) VpnEvent.TunLost else null
        } catch (e: CancellationException) { throw e }
        catch (_: ControllerException) { null }
        catch (_: IOException) { VpnEvent.CoreUnavailable }
        catch (_: Exception) { null }
    }

    /** 限制同一服务会话的重启频率，短时间内再次退出时停止并交给用户处理。 */
    fun allowRecovery(now: Long): Boolean {
        val previous=lastRecovery
        if (previous!=null && now-previous<300_000L) return false
        lastRecovery=now
        errors=0
        return true
    }
}

/** 只传递本地健康检查产生的固定故障种类。 */
internal class TunnelFault(val reason: VpnEvent) : Exception()
