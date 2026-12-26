package com.joetr.andy.mobile.data.screen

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
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.joetr.andy.MainActivity
import com.joetr.andy.R
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

/**
 * Keeps a Screen Sharing connection open for up to 3 minutes while Andy is in the background,
 * preventing Android's `APP_BACKGROUND` network block from immediately tearing down the session.
 */
class ScreenSessionService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_DISCONNECT) {
            requestDisconnect()
            stopSelf()
            return START_NOT_STICKY
        }
        val hostName = intent?.getStringExtra(EXTRA_HOST_NAME) ?: "Mac"
        try {
            val notification = buildNotification(this, hostName, isConnected)
            val serviceType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
            } else {
                0
            }
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, serviceType)
            isRunning = true
        } catch (error: Exception) {
            Log.w(TAG, "Could not start screen session foreground service", error)
            stopSelf()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        isRunning = false
        super.onDestroy()
    }

    companion object {
        private const val TAG = "ScreenSessionService"
        private const val CHANNEL_ID = "andy_screen_session"
        private const val NOTIFICATION_ID = 4102
        private const val ACTION_DISCONNECT = "com.joetr.andy.action.SCREEN_DISCONNECT"
        private const val EXTRA_HOST_NAME = "host_name"

        @Volatile
        var isRunning: Boolean = false
            private set

        @Volatile
        private var isConnected: Boolean = false

        private val _disconnects = MutableSharedFlow<Unit>(
            extraBufferCapacity = 1,
            onBufferOverflow = BufferOverflow.DROP_OLDEST,
        )
        val disconnects: SharedFlow<Unit> = _disconnects.asSharedFlow()

        fun start(context: Context, hostName: String) {
            val intent = Intent(context, ScreenSessionService::class.java)
                .putExtra(EXTRA_HOST_NAME, hostName)
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            }.onFailure { Log.w(TAG, "Failed to start ScreenSessionService", it) }
        }

        fun setConnected(context: Context, hostName: String, connected: Boolean) {
            isConnected = connected
            if (!isRunning) return
            runCatching {
                val manager = context.getSystemService(NotificationManager::class.java)
                manager.notify(NOTIFICATION_ID, buildNotification(context, hostName, connected))
            }
        }

        fun stop(context: Context) {
            isConnected = false
            runCatching { context.stopService(Intent(context, ScreenSessionService::class.java)) }
        }

        private fun requestDisconnect() {
            _disconnects.tryEmit(Unit)
        }

        private fun buildNotification(context: Context, hostName: String, connected: Boolean): Notification {
            val manager = context.getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID,
                    "Screen Sharing session",
                    NotificationManager.IMPORTANCE_LOW,
                ).apply {
                    description = "Keeps an active Mac Screen Sharing session open briefly in the background."
                    setShowBadge(false)
                },
            )
            val openIntent = Intent(context, MainActivity::class.java)
                .setAction(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_LAUNCHER)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
            val disconnectIntent = Intent(context, ScreenSessionService::class.java)
                .setAction(ACTION_DISCONNECT)
            return NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(if (connected) "Screen Sharing · $hostName" else "Connecting to $hostName")
                .setContentText(
                    if (connected) {
                        "Stream paused in background; stays open for 3 minutes."
                    } else {
                        "Waiting for remote screen."
                    },
                )
                .setOngoing(true)
                .setSilent(true)
                .setCategory(NotificationCompat.CATEGORY_SERVICE)
                .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
                .setContentIntent(
                    PendingIntent.getActivity(context, 0, openIntent, PendingIntent.FLAG_IMMUTABLE),
                )
                .addAction(
                    0,
                    "Disconnect",
                    PendingIntent.getService(context, 1, disconnectIntent, PendingIntent.FLAG_IMMUTABLE),
                )
                .build()
        }
    }
}
