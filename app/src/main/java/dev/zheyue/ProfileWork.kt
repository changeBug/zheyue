package dev.zheyue

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.work.*
import dev.zheyue.data.Profile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

/** 本地文件和非定时计划不会创建后台任务。 */
internal fun Profile.due(): Long? = if (auto) schedule.nextAfter(updated) else null

/** 每一期有独立名称，允许当前任务提交下一期而不取消自身。任务数据不包含链接、节点或凭据。 */
internal class ProfileWork(private val context: Context) {
    private val manager by lazy { WorkManager.getInstance(context) }

    /** 以随机订阅 ID 分组，删除和改期只影响一份订阅。 */
    private fun tag(id: String)="subscription-$id"

    /** 清理旧版本共用的 12 小时轮询，进程重启时保留各期现有任务和退避进度。 */
    fun restore(profiles: List<Profile>, reset: Boolean) {
        manager.cancelUniqueWork("refresh")
        for (item in profiles) if (reset) replace(item) else enqueue(item)
    }

    /** 删除订阅后终止尚未执行的请求和网络重试。 */
    fun cancel(id: String) {
        manager.cancelAllWorkByTag(tag(id))
    }

    /** 用户修改计划或调整系统时间时，用最新日期重新计算等待时长。 */
    fun replace(profile: Profile) {
        cancel(profile.id)
        enqueue(profile)
    }

    /** 以手机的本地日历确定下一次时间，联网后执行，失败时指数退避。 */
    fun enqueue(profile: Profile, force: Boolean=false) {
        val due=profile.due() ?: return
        val name=tag(profile.id)
        val job=OneTimeWorkRequestBuilder<RefreshWorker>()
            .setInputData(workDataOf("profile" to profile.id,"due" to due))
            .addTag(name)
            .setInitialDelay((due-System.currentTimeMillis()).coerceAtLeast(0),TimeUnit.MILLISECONDS)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL,15,TimeUnit.MINUTES)
            .build()
        val policy=if (force) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP
        manager.enqueueUniqueWork("$name-$due",policy,job).result.get()
    }
}

/** 系统调度后台更新，使用中的订阅延迟重试，永不自动中断 VPN。 */
class RefreshWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx,params) {
    /** 旧版全局任务没有 ID，迁移时直接结束。 */
    override suspend fun doWork() = withContext(Dispatchers.IO) {
        val id=inputData.getString("profile") ?: return@withContext Result.success()
        val store=(applicationContext as Zheyue).store
        if (store.refreshDue(id,inputData.getLong("due",-1))) Result.success() else Result.retry()
    }
}

/** 设备跨时区或手动校时后，重建尚未到期的任务。 */
class ScheduleClockReceiver : BroadcastReceiver() {
    /** 保持广播有效直到登记结束，不在主线程等待解密和任务数据库。 */
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action!=Intent.ACTION_TIME_CHANGED && intent.action!=Intent.ACTION_TIMEZONE_CHANGED) return
        val store=(context.applicationContext as Zheyue).store
        val token=goAsync()
        store.action { store.restoreSchedules(reset=true) }.invokeOnCompletion { token.finish() }
    }
}
