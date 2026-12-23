package com.example.photosearch

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.os.PowerManager
import kotlin.concurrent.thread

/** One model and one database for the whole app. */
object Shared {
    private var clip: Clip? = null
    private var index: PhotoIndex? = null

    @Synchronized
    fun clip(context: Context) = clip ?: Clip(context.applicationContext).also { clip = it }

    @Synchronized
    fun index(context: Context) = index ?: PhotoIndex(context.applicationContext, clip(context))
        .also { it.setWriteAheadLoggingEnabled(true); index = it }
}

data class IndexState(val running: Boolean, val done: Int, val total: Int, val message: String)

/** Keeps indexing while the app is in the background or the screen is off. */
class IndexService : Service() {
    @Volatile private var cancelled = false
    private var worker: Thread? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, "فهرسة الصور", NotificationManager.IMPORTANCE_LOW))
        startForeground(1, notification(0, 0), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        if (worker?.isAlive == true) return START_NOT_STICKY

        cancelled = false
        state = IndexState(true, 0, 0, "بجهّز الفهرسة...")
        worker = thread {
            val lock = getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "photosearch:index")
            lock.acquire(6 * 60 * 60 * 1000L)
            var message = ""
            try {
                var last = 0L
                val failed = Shared.index(this).sync({ cancelled }) { done, total ->
                    state = IndexState(true, done, total, "بفهرس الصور: $done من $total")
                    val now = System.currentTimeMillis()
                    if (now - last > 1000) {
                        last = now
                        manager.notify(1, notification(done, total))
                    }
                }
                if (failed > 0) message = "معرفتش أقرا $failed صورة"
            } catch (e: Throwable) {
                message = "حصلت مشكلة في الفهرسة: ${e.message}"
            } finally {
                state = IndexState(false, 0, 0, message)
                if (lock.isHeld) lock.release()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    // Android 15 limits how long this kind of service can run per day
    override fun onTimeout(startId: Int, fgsType: Int) {
        cancelled = true
        stopSelf()
    }

    override fun onDestroy() {
        cancelled = true
        super.onDestroy()
    }

    private fun notification(done: Int, total: Int): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_menu_search)
            .setContentTitle("بفهرس صورك")
            .setContentText(if (total > 0) "$done من $total" else "بجهّز...")
            .setProgress(total, done, total == 0)
            .setContentIntent(open)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .build()
    }

    companion object {
        private const val CHANNEL = "index"
        @Volatile var state = IndexState(false, 0, 0, "")
    }
}
