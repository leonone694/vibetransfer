package com.freeftp.app.transfer

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.text.format.Formatter
import androidx.core.app.ServiceCompat
import com.freeftp.app.MainActivity
import com.freeftp.app.appContainer
import com.freeftp.core.transfer.TransferDirection
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

class TransferService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val queue get() = appContainer.session.transfers
    private var observing = false
    private val trackedTasks = linkedSetOf<String>()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "文件传输", NotificationManager.IMPORTANCE_LOW))
        val initial = queue.transfers.value
        track(initial)
        ServiceCompat.startForeground(
            this, NOTIFICATION, notification(initial),
            if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0,
        )
        queue.startWorkers()
        if (!observing) {
            observing = true
            scope.launch {
                queue.transfers.collectLatest { tasks ->
                    track(tasks)
                    if (tasks.none { it.state.isActive }) {
                        delay(750)
                        stopSelf()
                    } else {
                        manager.notify(NOTIFICATION, notification(tasks))
                    }
                }
            }
        }
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        queue.onServiceTimeout()
        stopSelf(startId)
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun track(tasks: List<TransferTask>) {
        val present = tasks.mapTo(HashSet()) { it.id }
        trackedTasks.retainAll(present)
        for (task in tasks) {
            when {
                task.state == TransferState.CANCELLED -> trackedTasks.remove(task.id)
                !task.state.isTerminal -> trackedTasks.add(task.id)
            }
        }
    }

    private fun notification(tasks: List<TransferTask>): Notification {
        val open = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).putExtra(OPEN_QUEUE, true)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val active = tasks.filter { it.state == TransferState.RUNNING || it.state == TransferState.SAVING }
        val pending = tasks.count { it.state == TransferState.QUEUED }
        val percent = queuePercent(tasks)
        val downloadSpeed = tasks.filter {
            it.state == TransferState.RUNNING && it.direction == TransferDirection.DOWNLOAD
        }.sumOf { it.speed }
        val uploadSpeed = tasks.filter {
            it.state == TransferState.RUNNING && it.direction == TransferDirection.UPLOAD
        }.sumOf { it.speed }
        val speeds = "↓ ${rate(downloadSpeed)}  ↑ ${rate(uploadSpeed)}"
        val waiting = if (pending > 0) " · 等待 $pending" else ""
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(
                if (downloadSpeed > 0 && uploadSpeed == 0L) android.R.drawable.stat_sys_download
                else android.R.drawable.stat_sys_upload,
            )
            .setContentTitle("传输队列 · $percent%")
            .setContentText("$speeds · 进行中 ${active.size}$waiting")
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
            .build()
    }

    private fun queuePercent(tasks: List<TransferTask>): Int {
        val batch = tasks.filter {
            it.id in trackedTasks && it.state != TransferState.CANCELLED && it.state != TransferState.FAILED
        }
        if (batch.isEmpty()) return 0
        val completed = batch.sumOf { task ->
            when {
                task.state == TransferState.COMPLETED || task.state == TransferState.SKIPPED -> 1.0
                task.total > 0 -> (task.transferred.toDouble() / task.total).coerceIn(0.0, 1.0)
                else -> 0.0
            }
        }
        return (completed * 100 / batch.size).toInt().coerceIn(0, 100)
    }

    private fun rate(bytesPerSecond: Long): String =
        "${Formatter.formatFileSize(this, bytesPerSecond)}/s"

    companion object {
        const val OPEN_QUEUE = "open-transfer-queue"
        private const val CHANNEL = "file-transfers"
        private const val NOTIFICATION = 1200

        fun start(context: Context) {
            context.startForegroundService(Intent(context, TransferService::class.java))
        }
    }
}
