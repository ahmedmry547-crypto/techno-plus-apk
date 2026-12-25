package com.technoplus.store

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage

class TechnoFirebaseService : FirebaseMessagingService() {

    override fun onMessageReceived(message: RemoteMessage) {
        val title = message.notification?.title
            ?: message.data["title"]
            ?: "متجر تكنو بلس"
        val body = message.notification?.body
            ?: message.data["body"]
            ?: "تحديث جديد متاح الآن!"

        val slug = message.data["slug"]
        val openUrl = message.data["open_url"]
            ?: message.data["url"]
            ?: if (!slug.isNullOrBlank()) "${BuildConfig.STORE_URL}/app/$slug" else BuildConfig.STORE_URL

        showNotification(title, body, openUrl)
    }

    override fun onNewToken(token: String) {
        super.onNewToken(token)
        // الاشتراك في القناة العامة يتم تلقائياً من MainActivity
    }

    private fun showNotification(title: String, body: String, openUrl: String) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                MainActivity.CHANNEL_UPDATES,
                "إشعارات التحديثات",
                NotificationManager.IMPORTANCE_HIGH
            )
            nm.createNotificationChannel(channel)
        }

        val intent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra("open_url", openUrl)
        }

        val pendingFlags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        } else {
            PendingIntent.FLAG_UPDATE_CURRENT
        }

        val pendingIntent = PendingIntent.getActivity(
            this,
            (System.currentTimeMillis() and 0x7fffffff).toInt(),
            intent,
            pendingFlags
        )

        val notif = NotificationCompat.Builder(this, MainActivity.CHANNEL_UPDATES)
            .setSmallIcon(R.drawable.ic_launcher)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)
            .build()

        nm.notify((System.currentTimeMillis() and 0x7fffffff).toInt(), notif)
    }
}
