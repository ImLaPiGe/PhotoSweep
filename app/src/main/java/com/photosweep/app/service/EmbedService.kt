package com.photosweep.app.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.photosweep.app.App
import com.photosweep.app.R
import com.photosweep.app.ml.SiglipEmbedder
import com.photosweep.app.pipeline.Phase
import com.photosweep.app.pipeline.PipelineState
import com.photosweep.app.pipeline.PipelineStateHolder
import com.photosweep.app.pipeline.ScanPipeline
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 全量推理前台服务：常驻通知显示进度，支持暂停/继续/停止。
 * 状态写入 [PipelineStateHolder] 供 UI 观察；进度存 Room，杀进程后可续跑。
 */
class EmbedService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var job: Job? = null

    @Volatile
    private var paused = false

    @Volatile
    private var stopRequested = false

    private lateinit var dao: com.photosweep.app.data.PhotoDao

    override fun onCreate() {
        super.onCreate()
        dao = (application as App).db.photoDao()
        createChannel()
        // 状态变化时同步通知栏（节流）
        scope.launch {
            var last = 0L
            PipelineStateHolder.state.collectLatest { s ->
                val now = SystemClock.elapsedRealtime()
                if (now - last >= 600 || s.phase != Phase.RUNNING) {
                    last = now
                    runCatching { notifyProgress(s) }
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_PAUSE -> {
                paused = true
                if (job?.isActive == true) {
                    PipelineStateHolder.update { it.copy(phase = Phase.PAUSED, message = "已暂停") }
                } else {
                    // 服务已被系统回收但界面还停留在“推理中”：只改状态，让按钮恢复可用
                    if (PipelineStateHolder.state.value.phase == Phase.RUNNING) {
                        PipelineStateHolder.update { it.copy(phase = Phase.PAUSED, message = "已暂停") }
                    }
                    finish()
                }
            }
            ACTION_STOP -> {
                stopRequested = true
                paused = false
                val running = job
                if (running?.isActive == true) {
                    scope.launch { running.join(); finish() }
                } else {
                    val s = PipelineStateHolder.state.value
                    if (s.phase == Phase.RUNNING || s.phase == Phase.PAUSED) {
                        PipelineStateHolder.update { it.copy(phase = Phase.STOPPED, message = "已停止 · 已保留进度，可继续") }
                    }
                    finish()
                }
            }
            else -> { // START / RESUME
                paused = false
                stopRequested = false
                startForegroundInternal("准备中…", 0, 0)
                if (job?.isActive != true) {
                    job = scope.launch { runPipeline() }
                }
            }
        }
        return START_NOT_STICKY
    }

    private suspend fun runPipeline() {
        PipelineStateHolder.set(PipelineState(phase = Phase.RUNNING, message = "准备中…"))
        val app = application as App
        val proto = withContext(Dispatchers.IO) { app.proto }
        // 升级后补齐原始判定，并按当前本地偏好重算；新推理的照片也会实时叠加偏好
        val taste = app.rescorer.syncWithFeedback()
        val prefs = getSharedPreferences("pipeline", MODE_PRIVATE)
        val ver = "${SiglipEmbedder.MODEL_ID}:${SiglipEmbedder.PREPROCESS_VER}"
        if (prefs.getString("model_ver", null) != ver) {
            withContext(Dispatchers.IO) { dao.resetAll() }
            prefs.edit().putString("model_ver", ver).apply()
        }
        val pipeline = ScanPipeline(
            context = applicationContext,
            dao = dao,
            proto = proto,
            taste = taste,
            embedderProvider = {
                withContext(Dispatchers.IO) { SiglipEmbedder.load(applicationContext) }
            },
            isPaused = { paused },
            isStopped = { stopRequested },
            onState = { PipelineStateHolder.set(it) },
        )
        try {
            pipeline.run()
        } finally {
            val s = PipelineStateHolder.state.value
            // 若扫描过程中用户新增了反馈，收尾时用最新偏好统一重算一次，避免尾段新照片用旧偏好
            if (s.phase == Phase.DONE) {
                runCatching { withContext(Dispatchers.IO) { app.rescorer.syncWithFeedback() } }
            }
            if (s.phase == Phase.DONE || s.phase == Phase.ERROR || s.phase == Phase.STOPPED) {
                finish()
            }
        }
    }

    private fun finish() {
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                stopForeground(STOP_FOREGROUND_DETACH)
            } else {
                @Suppress("DEPRECATION")
                stopForeground(false)
            }
        }
        stopSelf()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    // ---------- 通知 ----------

    private fun createChannel() {
        val ch = NotificationChannel(CHANNEL_ID, "全量推理进度", NotificationManager.IMPORTANCE_LOW)
        ch.description = "显示相册全量 AI 推理进度"
        ch.setShowBadge(false)
        getSystemService(NotificationManager::class.java).createNotificationChannel(ch)
    }

    private fun startForegroundInternal(text: String, done: Int, total: Int) {
        val n = buildNotification(text, done, total)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(NOTIF_ID, n)
        }
    }

    private fun notifyProgress(s: PipelineState) {
        if (stopRequested) return
        val text = when (s.phase) {
            Phase.DONE -> s.message.ifEmpty { "已完成" }
            Phase.ERROR -> s.message
            else -> s.message.ifEmpty { "全量推理中 ${s.done}/${s.total}" }
        }
        val nm = getSystemService(NotificationManager::class.java)
        nm.notify(NOTIF_ID, buildNotification(text, s.done, s.total))
    }

    private fun buildNotification(text: String, done: Int, total: Int): Notification {
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_scan)
            .setContentTitle("相册清扫")
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
        if (total > 0) {
            builder.setProgress(total, done, false)
        } else {
            builder.setProgress(0, 0, true)
        }
        return builder.build()
    }

    companion object {
        const val ACTION_START = "com.photosweep.app.action.START"
        const val ACTION_PAUSE = "com.photosweep.app.action.PAUSE"
        const val ACTION_STOP = "com.photosweep.app.action.STOP"
        private const val CHANNEL_ID = "embed_progress"
        private const val NOTIF_ID = 1001

        fun start(ctx: Context) = send(ctx, ACTION_START)
        fun pause(ctx: Context) = send(ctx, ACTION_PAUSE)
        fun stop(ctx: Context) = send(ctx, ACTION_STOP)

        private fun send(ctx: Context, action: String) {
            val i = Intent(ctx, EmbedService::class.java).setAction(action)
            try {
                if (action == ACTION_START) {
                    ContextCompat.startForegroundService(ctx, i)
                } else {
                    ctx.startService(i)
                }
            } catch (_: Throwable) {
                // 服务未在运行或后台启动受限时忽略
            }
        }
    }
}
