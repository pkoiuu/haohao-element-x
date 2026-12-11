/*
 * HaohaoChat v26.06.6: 推送服务周期性自愈 Worker
 *
 * 背景:
 * 此前 WebSocket 断连后重连耗尽 20 次上限即永久放弃，恢复完全依赖系统事件
 * (START_STICKY 重启 / FGS 6h 超时 / 网络回调 / 开机广播)，导致推送延迟 1-4 小时。
 *
 * 本 Worker 每 15 分钟周期检查推送服务健康状况：
 * - PushForegroundService 存活且 WebSocket 已连接 → 健康
 * - PushForegroundService 存活但 WS 断开 → 复用 reconnect() 快速重连
 * - PushForegroundService 已被系统/ROM 杀死 → 重启前台服务
 *
 * ⚠️ 注意: 判断推送存活只认 PushForegroundService.getInstance()?.isConnected()，
 *    勿与 FetchPushForegroundServiceManager（拉消息用的 3 分钟临时服务）混淆。
 */

package io.element.android.libraries.pushproviders.unifiedpush

import android.content.Context
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.WorkManager
import androidx.work.WorkerParameters

class PushSelfHealWorker(
    context: Context,
    params: WorkerParameters,
) : CoroutineWorker(context, params) {

    companion object {
        private const val LOG_TAG = "PushSelfHealWorker"
        private const val PREFS_NAME = "push_foreground_prefs"
        private const val PREF_KEY_TOPIC = "saved_topic"
    }

    override suspend fun doWork(): Result {
        Log.d(LOG_TAG, "doWork: self-heal check started")
        val appContext = applicationContext

        // 从 SharedPreferences 读取已注册的 topic（服务被 kill 后恢复用）
        val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val topic = prefs.getString(PREF_KEY_TOPIC, null)

        // 没有已保存的 topic = 从未注册过推送 / 已退订 → 取消周期任务，无需自愈
        if (topic == null) {
            Log.i(LOG_TAG, "No saved topic, cancelling periodic self-heal")
            WorkManager.getInstance(appContext).cancelUniqueWork(PushSelfHealScheduler.UNIQUE_NAME)
            return Result.success()
        }

        val fgs = PushForegroundService.getInstance()

        // 健康：服务在且 WebSocket 已连接
        if (fgs != null && fgs.isConnected()) {
            Log.d(LOG_TAG, "Push service healthy (FGS alive, WS connected)")
            // 兜底：确保周期任务仍被调度（防外部误 cancel）
            PushSelfHealScheduler.enqueue(appContext)
            return Result.success()
        }

        // 服务在但 WS 断开 → 复用孤儿 API reconnect() 快速重连
        if (fgs != null) {
            Log.w(LOG_TAG, "FGS alive but WS disconnected, calling reconnect()")
            fgs.reconnect()
            PushSelfHealScheduler.enqueue(appContext)
            return Result.success()
        }

        // 服务没了 → 通过 expedited WorkManager 中转重启前台服务
        // HaohaoChat v26.06.7 修复: 原实现直接 startForegroundService()，在 Android 12+
        // 后台场景（白名单外设备）抛 ForegroundServiceStartNotAllowedException → catch 后
        // Result.retry() 无限静默失败，"周期自愈"承诺实际不生效。
        // 现与 BootReceiver/onTimeout/onTaskRemoved 路径统一：走 expedited Worker 获取
        // 短时间前台执行权限后合法重启 FGS。
        Log.w(LOG_TAG, "FGS is dead, scheduling restart via expedited PushServiceRecoveryWorker (topic=$topic)")
        return try {
            val request = androidx.work.OneTimeWorkRequestBuilder<PushServiceRecoveryWorker>()
                .setInitialDelay(1, java.util.concurrent.TimeUnit.SECONDS) // 短延迟等待系统就绪
                .setExpedited(androidx.work.OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                .build()
            androidx.work.WorkManager.getInstance(appContext).enqueueUniqueWork(
                "push_self_heal_service_start",
                androidx.work.ExistingWorkPolicy.REPLACE,
                request,
            )
            Log.i(LOG_TAG, "✅ Scheduled expedited PushServiceRecoveryWorker to restart FGS")
            PushSelfHealScheduler.enqueue(appContext)
            Result.success()
        } catch (e: Exception) {
            Log.e(LOG_TAG, "❌ Failed to schedule recovery worker, will retry", e)
            Result.retry()
        }
    }
}
