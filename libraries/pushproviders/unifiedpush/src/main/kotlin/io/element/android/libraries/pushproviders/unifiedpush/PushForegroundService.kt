/*
 * HaohaoChat 推送前台服务
 *
 * 功能: 保持 ntfy WebSocket 长连接在后台存活
 *
 * 技术实现:
 * - 使用 startForeground() 显示常驻通知，绕过 Android Doze 模式
 * - 返回 START_STICKY，进程被杀后自动重启
 * - 管理 NtfyWebSocketClient 生命周期
 *
 * 为什么需要这个服务:
 * Android 系统会在应用后台时杀死网络连接和进程。
 * 没有前台服务，WebSocket 会在几秒到几分钟内断开，
 * 导致推送消息无法接收。这是嵌入式分发器的核心基础设施。
 */

package io.element.android.libraries.pushproviders.unifiedpush

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkRequest
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat

/**
 * 推送前台服务 — 保持 WebSocket 连接在后台存活
 */
class PushForegroundService : Service() {

    companion object {
        private const val LOG_TAG = "PushFGService"
        private const val NOTIFICATION_ID = 9001
        private const val CHANNEL_ID = "push_foreground_channel"
        private const val CHANNEL_NAME = "推送服务"
        // HaohaoChat: SharedPreferences 用于持久化 topic，支持服务被 kill 后恢复
        private const val PREFS_NAME = "push_foreground_prefs"
        private const val PREF_KEY_TOPIC = "saved_topic"
        // HaohaoChat: 持久化 lastMessageId，新 NtfyWebSocketClient 实例可恢复，避免断连期间消息丢失
        private const val PREF_KEY_LAST_MSG_ID = "last_message_id"

        // 单例引用，供 EmbeddedNtfyDistributor 调用
        @Volatile private var instance: PushForegroundService? = null

        /**
         * 启动推送前台服务
         */
        fun start(context: Context) {
            val intent = Intent(context, PushForegroundService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        /**
         * 停止推送前台服务
         */
        fun stop(context: Context) {
            val intent = Intent(context, PushForegroundService::class.java)
            context.stopService(intent)
        }

        /**
         * 获取当前运行的实例（用于管理 WebSocket）
         */
        fun getInstance(): PushForegroundService? = instance
    }

    @Volatile private var wsClient: NtfyWebSocketClient? = null
    @Volatile private var currentTopic: String? = null
    // HaohaoChat v26.06.4: 网络状态监听，网络恢复时自动重连 WebSocket
    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    // HaohaoChat v26.06.5: WifiLock 防止 WiFi 休眠 (无 SIM 卡时 WiFi 是唯一网络通道)
    private var wifiLock: WifiManager.WifiLock? = null
    // HaohaoChat v26.06.5: WakeLock 确保处理推送消息时 CPU 不休眠
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
        Log.i(LOG_TAG, "onCreate: PushForegroundService created")
        createNotificationChannel()
        registerNetworkCallback()
        acquireWifiLock()
        acquireWakeLock()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        Log.i(LOG_TAG, "onStartCommand: starting foreground")

        // 显示常驻通知
        // HaohaoChat v26.06.5: 使用 specialUse FGS 类型替代 dataSync
        // dataSync 在 Android 15+ (targetSdk=36) 有 6h 超时限制，超时后系统强制停止
        // specialUse 专为无法归入标准类型的场景设计，适合 UnifiedPush 长连接
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
                // Android 15+ (API 35+): 使用 specialUse 类型
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            } else {
                // Android 14: dataSync 仍可用且无超时限制
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            }
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, fgsType)
        } else {
            // Android 13 及以下: 使用 ServiceCompat 统一调用
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, 0)
        }

        // HaohaoChat: 从 intent 获取 topic，或从 SharedPreferences 恢复（服务被 kill 后重启）
        val topic = intent?.getStringExtra("topic") ?: getSavedTopic()
        if (topic != null && (currentTopic == null || currentTopic != topic)) {
            startWebSocket(topic)
        } else if (wsClient == null && currentTopic != null) {
            // 服务重启后重新连接
            startWebSocket(currentTopic!!)
        } else if (wsClient == null && topic != null) {
            // HaohaoChat: currentTopic 为 null 但 SharedPreferences 有 topic（服务被 kill 重启后）
            startWebSocket(topic)
        }

        // START_STICKY: 进程被杀后自动重启
        return START_STICKY
    }

    override fun onDestroy() {
        super.onDestroy()
        Log.i(LOG_TAG, "onDestroy: stopping WebSocket")
        unregisterNetworkCallback()
        releaseWifiLock()
        releaseWakeLock()
        try {
            wsClient?.disconnect()
            wsClient = null
        } catch (_: Exception) {}
        currentTopic = null
        instance = null
    }

    // HaohaoChat v26.06.5: Android 15+ FGS 超时回调
    // dataSync 类型有 6h 超时限制，specialUse 类型也有超时
    // 超时后系统会强制停止 FGS，需要在此安排 WorkManager 恢复
    override fun onTimeout(startId: Int) {
        super.onTimeout(startId)
        Log.w(LOG_TAG, "⚠️ FGS onTimeout called (startId=$startId) — system requested FGS stop")
        // 安排 WorkManager 在短延迟后重新启动推送服务
        scheduleRecoveryViaWorkManager()
        // 主动停止服务，避免系统强制杀死
        stopSelf(startId)
    }

    // HaohaoChat v26.06.6: 用户从最近任务划掉 App 时自动恢复推送服务
    // Manifest 已设 stopWithTask="false"，正常情况下服务不会被划掉而停；
    // 此兜底用于部分 ROM 强制杀进程/任务后，尽快恢复推送连接。
    // Android 12+ 后台禁止直接 startForegroundService，必须走 WorkManager expedited。
    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        Log.w(LOG_TAG, "onTaskRemoved: task removed, scheduling push service recovery")
        // 立即走 expedited 重启（配额耗尽时降级为普通任务）
        scheduleRecoveryViaWorkManager(expedited = true)
        // 周期自愈兜底（15 分钟内必恢复）
        PushSelfHealScheduler.enqueue(this)
    }

    /**
     * 通过 WorkManager 安排服务恢复
     * Android 15+ FGS 超时后不能直接重启 FGS，必须通过 WorkManager expedited
     *
     * @param expedited 是否使用 expedited 请求（onTaskRemoved 划掉任务时用，获取临时前台豁免）
     */
    private fun scheduleRecoveryViaWorkManager(expedited: Boolean = false) {
        try {
            val builder = androidx.work.OneTimeWorkRequestBuilder<PushServiceRecoveryWorker>()
                .setInitialDelay(if (expedited) 0 else 5, java.util.concurrent.TimeUnit.SECONDS)
            if (expedited) {
                builder.setExpedited(androidx.work.OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
            }
            androidx.work.WorkManager.getInstance(this).enqueueUniqueWork(
                "push_service_recovery",
                androidx.work.ExistingWorkPolicy.REPLACE,
                builder.build()
            )
            Log.i(LOG_TAG, "Scheduled PushServiceRecoveryWorker via WorkManager (expedited=$expedited)")
        } catch (e: Exception) {
            Log.e(LOG_TAG, "Failed to schedule recovery worker", e)
        }
    }

    // ==================== SharedPreferences 持久化 ====================

    // HaohaoChat: 服务被系统 kill 后以 START_STICKY 重启时 intent 为 null，
    // 从 SharedPreferences 恢复 topic 以重新建立 WebSocket 连接

    private fun saveTopic(topic: String) {
        try {
            getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putString(PREF_KEY_TOPIC, topic)
                .apply()
        } catch (e: Exception) {
            Log.w(LOG_TAG, "Failed to save topic", e)
        }
    }

    private fun getSavedTopic(): String? {
        return try {
            getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getString(PREF_KEY_TOPIC, null)
        } catch (e: Exception) {
            null
        }
    }

    private fun clearSavedTopic() {
        try {
            getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .remove(PREF_KEY_TOPIC)
                .apply()
        } catch (_: Exception) {}
    }

    override fun onBind(intent: Intent?): IBinder? = null

    // ==================== 网络状态监听 (v26.06.4) ====================

    // HaohaoChat v26.06.4: 监听网络变化，网络恢复时自动重连 WebSocket
    // 这是"完全收不到消息"的核心修复：手机无网络时 WebSocket 断开，
    // 网络恢复后如果没有主动重连，推送将永久不可用
    private fun registerNetworkCallback() {
        try {
            val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
            val request = NetworkRequest.Builder().build()
            networkCallback = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    Log.i(LOG_TAG, "Network available, reconnecting WebSocket")
                    val topic = currentTopic
                    if (topic != null) {
                        // 网络恢复，主动重连
                        startWebSocket(topic)
                    }
                }
                override fun onLost(network: Network) {
                    Log.w(LOG_TAG, "Network lost, WebSocket will reconnect automatically")
                }
            }
            cm.registerNetworkCallback(request, networkCallback!!)
            Log.i(LOG_TAG, "Network callback registered")
        } catch (e: Exception) {
            Log.w(LOG_TAG, "Failed to register network callback", e)
        }
    }

    private fun unregisterNetworkCallback() {
        networkCallback?.let {
            try {
                val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                cm?.unregisterNetworkCallback(it)
            } catch (_: Exception) {}
        }
        networkCallback = null
    }

    // ==================== WifiLock & WakeLock (v26.06.5) ====================

    // HaohaoChat v26.06.5: WifiLock 防止 WiFi 在屏幕关闭时休眠
    // 无 SIM 卡时 WiFi 是唯一网络通道，WiFi 休眠 = 推送断开
    // WIFI_MODE_FULL_HIGH_PERF: 最高性能模式，不降低 WiFi 功耗
    private fun acquireWifiLock() {
        try {
            val wifiManager = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            wifiLock = wifiManager?.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "haohao_push_wifi_lock")
            wifiLock?.let { lock ->
                lock.setReferenceCounted(false)
                if (!lock.isHeld) {
                    lock.acquire()
                    Log.i(LOG_TAG, "✅ WifiLock acquired (WIFI_MODE_FULL_HIGH_PERF)")
                }
            }
        } catch (e: Exception) {
            Log.w(LOG_TAG, "Failed to acquire WifiLock", e)
        }
    }

    private fun releaseWifiLock() {
        try {
            wifiLock?.let { lock ->
                if (lock.isHeld) {
                    lock.release()
                    Log.i(LOG_TAG, "WifiLock released")
                }
            }
            wifiLock = null
        } catch (_: Exception) {}
    }

    // HaohaoChat v26.06.5: WakeLock 确保处理推送消息时 CPU 不休眠
    // PARTIAL_WAKE_LOCK: 仅保持 CPU 运行，不点亮屏幕
    private fun acquireWakeLock() {
        try {
            val powerManager = applicationContext.getSystemService(Context.POWER_SERVICE) as? PowerManager
            wakeLock = powerManager?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "haohao_push_wake_lock")
            wakeLock?.let { lock ->
                lock.setReferenceCounted(false)
                if (!lock.isHeld) {
                    lock.acquire()
                    Log.i(LOG_TAG, "✅ WakeLock acquired (PARTIAL_WAKE_LOCK)")
                }
            }
        } catch (e: Exception) {
            Log.w(LOG_TAG, "Failed to acquire WakeLock", e)
        }
    }

    private fun releaseWakeLock() {
        try {
            wakeLock?.let { lock ->
                if (lock.isHeld) {
                    lock.release()
                    Log.i(LOG_TAG, "WakeLock released")
                }
            }
            wakeLock = null
        } catch (_: Exception) {}
    }

    /**
     * 主动重连 WebSocket（供外部调用）
     */
    fun reconnect() {
        val topic = currentTopic ?: getSavedTopic()
        if (topic != null) {
            Log.i(LOG_TAG, "Manual reconnect to topic=$topic")
            startWebSocket(topic)
        }
    }

    /**
     * 启动或切换 WebSocket 连接到指定 topic
     */
    fun connectToTopic(topic: String) {
        currentTopic = topic
        // HaohaoChat: 持久化 topic 到 SharedPreferences，支持服务被 kill 后恢复
        saveTopic(topic)
        startWebSocket(topic)
    }

    /**
     * 断开当前 WebSocket 连接
     */
    fun disconnect() {
        try {
            wsClient?.disconnect()
            wsClient = null
        } catch (_: Exception) {}
        currentTopic = null
        // HaohaoChat: 清除持久化的 topic
        clearSavedTopic()
    }

    /**
     * 当前是否已连接
     */
    fun isConnected(): Boolean = wsClient?.isConnected() == true

    // ==================== 私有方法 ====================

    private fun startWebSocket(topic: String) {
        Log.i(LOG_TAG, "startWebSocket: connecting to topic=$topic")

        // HaohaoChat: 设置 currentTopic 并持久化，防止 onStartCommand 重复调用时断开已有连接
        // 原代码未设置 currentTopic，导致每次 onStartCommand 都判断 currentTopic == null 为 true，重复断开重连
        currentTopic = topic
        saveTopic(topic)

        // 先断开旧连接
        try { wsClient?.disconnect() } catch (_: Exception) {}
        wsClient = null

        // 创建新客户端并连接
        wsClient = NtfyWebSocketClient()

        // HaohaoChat: 恢复 lastMessageId，避免断连期间消息丢失
        val savedMsgId = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(PREF_KEY_LAST_MSG_ID, null)
        wsClient!!.restoreLastMessageId(savedMsgId)

        // HaohaoChat: 设置回调，将 lastMessageId 持久化到 SharedPreferences
        wsClient!!.onMessageIdUpdated = { id ->
            try {
                getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    .edit()
                    .putString(PREF_KEY_LAST_MSG_ID, id)
                    .apply()
            } catch (_: Exception) {}
        }

        // HaohaoChat v26.06.5: 认证失败回调 — 通知用户服务端 ACL 配置错误
        wsClient!!.onAuthFailed = {
            Log.e(LOG_TAG, "🚫 WebSocket auth failed! ntfy ACL may be 'write-only', need 'read-write'")
            updateNotification("⚠️ 推送认证失败 - 请检查服务端 ACL 配置")
        }

        val connected = wsClient!!.connect(topic) { message ->
            handlePushMessage(message)
        }

        if (connected) {
            Log.i(LOG_TAG, "✅ WebSocket connected for topic=$topic")
            // 更新通知显示状态
            updateNotification("推送服务运行中 ($topic)")
        } else {
            Log.e(LOG_TAG, "❌ Failed to connect WebSocket for topic=$topic")
        }
    }

    /**
     * 处理从 ntfy 收到的推送消息
     *
     * 关键修复:
     * 1. 解析 ntfy JSON 提取实际 Matrix 通知负载
     * 2. 使用正确的 extra key 名称: token + bytesMessage (与 connector 库一致)
     * 3. 发送 ACTION_MESSAGE 广播给 connector
     */
    private fun handlePushMessage(message: String) {
        Log.d(LOG_TAG, "handlePushMessage: received ${message.take(120)}")

        try {
            // ntfy 发送的 JSON 格式:
            // {"id":"xxx","time":1234,"event":"message","topic":"up_xxx","message":"{...}","title":"...","priority":...}
            //
            // 其中 "message" 字段包含 Synapse 通过 Matrix Gateway 发送的实际通知数据
            // 我们需要提取这个内部消息作为 UnifiedPush 的 payload

            val matrixPayload = extractMatrixPayload(message)

            val messageIntent = Intent(ACTION_MESSAGE).apply {
                // ⚠️ 关键修复: connector 库 MessagingReceiver.onReceive() 使用 "token" 查找 instance
                // HaohaoChat: 进程被 kill 后 currentInstance 为 null，从 SharedPreferences 恢复
                val token = EmbeddedNtfyDistributor.getSavedInstance(this@PushForegroundService) ?: ""
                putExtra(EXTRA_TOKEN, token)
                // ⚠️ 关键修复: connector 库使用 getByteArrayExtra("bytesMessage") 读取消息
                putExtra(EXTRA_BYTES_MESSAGE, matrixPayload.toByteArray(Charsets.UTF_8))

                // 可选：消息 ID 用于 ACK
                putExtra(EXTRA_MESSAGE_ID, java.util.UUID.randomUUID().toString())

                // 显式定向到本应用的 connector
                `package` = packageName

                // 高优先级广播
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
                }
            }

            sendBroadcast(messageIntent)
            Log.d(LOG_TAG, "✅ Forwarded push message to connector (${matrixPayload.length} bytes)")
        } catch (e: Exception) {
            Log.e(LOG_TAG, "❌ Failed to forward push message", e)
        }
    }

    /**
     * 从 ntfy JSON 中提取 Matrix 通知负载
     *
     * ntfy 消息格式示例:
     * {"id":"abc","time":1234567890,"event":"message","topic":"up_xxx",
     *  "message":"{\"notification\":{\"event_id\":\"$xxx\",...}}",
     *  "priority":4,"tags":["matrix"]}
     *
     * 我们需要提取 "message" 字段的内容作为 UnifiedPush 的 payload
     * ⚠️ 使用 JSONObject 解析，自动处理 JSON 转义字符
     */
    private fun extractMatrixPayload(ntfyJson: String): String {
        return try {
            val json = org.json.JSONObject(ntfyJson)
            json.optString("message", ntfyJson)
        } catch (e: Exception) {
            Log.w(LOG_TAG, "extractMatrixPayload failed, using raw", e)
            ntfyJson
        }
    }

    // ==================== 通知相关 ====================

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                CHANNEL_NAME,
                NotificationManager.IMPORTANCE_MIN
            ).apply {
                description = "保持推送连接在后台活跃"
                setShowBadge(false)
                setSound(null, null)
                enableVibration(false)
            }
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(contentText: String = "正在监听推送通知..."): Notification {
        // 点击通知打开主界面
        val launchIntent = packageManager.getLaunchIntentForPackage(packageName)
        val pendingIntent = PendingIntent.getActivity(
            this, 0, launchIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Haohao聊天 推送服务")
            .setContentText(contentText)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentIntent(pendingIntent)
            .setOngoing(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .build()
    }

    private fun updateNotification(text: String) {
        val notificationManager = getSystemService(NotificationManager::class.java)
        notificationManager.notify(NOTIFICATION_ID, buildNotification(text))
    }
}
