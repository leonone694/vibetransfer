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
import androidx.core.app.ServiceCompat
import com.freeftp.app.MainActivity
import com.freeftp.app.appContainer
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

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "文件传输", NotificationManager.IMPORTANCE_LOW))
        ServiceCompat.startForeground(
            this, NOTIFICATION, notification(queue.transfers.value),
            if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0,
        )
        queue.startWorkers()
        if (!observing) {
            observing = true
            scope.launch {
                queue.transfers.collectLatest { tasks ->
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

    private fun notification(tasks: List<TransferTask>): Notification {
        val open = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).putExtra(OPEN_QUEUE, true)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val active = tasks.filter { it.state == TransferState.RUNNING || it.state == TransferState.SAVING }
        val first = active.firstOrNull()
        val pending = tasks.count { it.state == TransferState.QUEUED }
        val knownTotal = active.isNotEmpty() && active.all { it.total > 0 }
        val progress = if (knownTotal) {
            (100 * active.sumOf { it.transferred.toDouble() } / active.sumOf { it.total.toDouble() }).toInt().coerceIn(0, 100)
        } else 0
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_upload)
            .setContentTitle(first?.displayName?.takeIf { active.size == 1 } ?: "Vibetransfer")
            .setContentText("进行中 ${active.size} 项 · 等待 $pending 项")
            .setProgress(100, progress, !knownTotal)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
            .build()
    }

    companion object {
        const val OPEN_QUEUE = "open-transfer-queue"
        private const val CHANNEL = "file-transfers"
        private const val NOTIFICATION = 1200

        fun start(context: Context) {
            context.startForegroundService(Intent(context, TransferService::class.java))
        }
    }
}
