/*
 * HaohaoChat v26.06.6: 推送自愈周期任务调度器
 *
 * 每 15 分钟运行一次 PushSelfHealWorker（WorkManager 周期任务的最小间隔）。
 * 使用 enqueueUniquePeriodicWork + UPDATE 策略：
 * - uniqueName 保证全局只有一份，不会重复注册
 * - UPDATE 幂等覆盖：随版本升级可刷新配置（如未来调整周期）
 *
 * 注册点（三处，防重复靠 uniqueName 幂等）：
 * 1. EmbeddedNtfyDistributor.handleRegister 成功后（主入口）
 * 2. BootReceiver 开机/升级时
 * 3. PushSelfHealWorker.doWork 末尾兜底
 */

package io.element.android.libraries.pushproviders.unifiedpush

import android.content.Context
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import java.util.concurrent.TimeUnit

object PushSelfHealScheduler {
    const val UNIQUE_NAME = "push_self_heal_periodic"
    private const val INTERVAL_MINUTES = 15L

    fun enqueue(context: Context) {
        try {
            val request = PeriodicWorkRequestBuilder<PushSelfHealWorker>(INTERVAL_MINUTES, TimeUnit.MINUTES)
                .build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                UNIQUE_NAME,
                ExistingPeriodicWorkPolicy.UPDATE,
                request,
            )
        } catch (e: Exception) {
            android.util.Log.e("PushSelfHealScheduler", "Failed to enqueue self-heal periodic work", e)
        }
    }
}
