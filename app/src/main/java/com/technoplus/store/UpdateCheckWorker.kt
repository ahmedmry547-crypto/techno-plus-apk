package com.technoplus.store

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.work.Worker
import androidx.work.WorkerParameters
import org.json.JSONArray
import java.net.HttpURLConnection
import java.net.URL

class UpdateCheckWorker(
    private val ctx: Context,
    params: WorkerParameters
) : Worker(ctx, params) {

    override fun doWork(): Result {
        return try {
            val endpoint =
                "${BuildConfig.SUPABASE_URL}/rest/v1/store_apps?select=slug,name,version,package_name&published=eq.true"
            val conn = URL(endpoint).openConnection() as HttpURLConnection
            conn.requestMethod = "GET"
            conn.connectTimeout = 15000
            conn.readTimeout = 15000
            conn.setRequestProperty("apikey", BuildConfig.SUPABASE_ANON_KEY)
            conn.setRequestProperty("Authorization", "Bearer ${BuildConfig.SUPABASE_ANON_KEY}")

            if (conn.responseCode !in 200..299) {
                conn.disconnect()
                return Result.retry()
            }

            val body = conn.inputStream.bufferedReader().use { it.readText() }
            conn.disconnect()

            val prefs = ctx.getSharedPreferences("tp_updates", Context.MODE_PRIVATE)
            val seenInitialized = prefs.getBoolean("seen_initialized", false)
            val seenApps = (prefs.getStringSet("seen_apps", emptySet()) ?: emptySet()).toMutableSet()
            val arr = JSONArray(body)

            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                val slug = obj.optString("slug")
                val name = obj.optString("name", slug)
                val remoteVer = obj.optString("version")
                val pkg = obj.optString("package_name")

                if (slug.isBlank()) continue

                // 1) إشعار عند إضافة تطبيق جديد للمتجر
                if (seenInitialized && !seenApps.contains(slug)) {
                    sendAppNotification(
                        slug = slug,
                        notifId = ("new_$slug").hashCode(),
                        title = "تطبيق جديد في تكنو بلس",
                        text = "تمت إضافة $name الآن — اضغط للتفاصيل"
                    )
                }
                seenApps.add(slug)

                // 2) إشعار عند توفر تحديث لتطبيق متثبّت بالفعل
                if (remoteVer.isBlank() || pkg.isBlank() || pkg == "null") continue

                val installedVer = getInstalledVersion(pkg)
                if (installedVer.isNotEmpty() && installedVer != remoteVer) {
                    val key = "notified_$slug"
                    val lastNotified = prefs.getString(key, "")
                    if (lastNotified != remoteVer) {
                        sendAppNotification(
                            slug = slug,
                            notifId = slug.hashCode(),
                            title = "تحديث جديد متاح",
                            text = "إصدار $remoteVer من $name جاهز للتحديث الآن"
                        )
                        prefs.edit().putString(key, remoteVer).apply()
                    }
                }
            }

            prefs.edit()
                .putBoolean("seen_initialized", true)
                .putStringSet("seen_apps", seenApps)
                .apply()

            Result.success()
        } catch (_: Exception) {
            Result.retry()
        }
    }

    private fun getInstalledVersion(pkg: String): String {
        return try {
            val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                ctx.packageManager.getPackageInfo(pkg, PackageManager.PackageInfoFlags.of(0))
            } else {
                @Suppress("DEPRECATION")
                ctx.packageManager.getPackageInfo(pkg, 0)
            }
            info.versionName ?: ""
        } catch (_: Exception) {
            ""
        }
    }

    private fun sendAppNotification(slug: String, notifId: Int, title: String, text: String) {
        val intent = Intent(ctx, MainActivity::class.java).apply {
            putExtra("open_url", "${BuildConfig.STORE_URL}/app/$slug")
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pi = PendingIntent.getActivity(
            ctx,
            notifId,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notif = NotificationCompat.Builder(ctx, MainActivity.CHANNEL_UPDATES)
            .setSmallIcon(R.drawable.ic_launcher)
            .setContentTitle(title)
            .setContentText(text)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setContentIntent(pi)
            .setAutoCancel(true)
            .build()

        try {
            NotificationManagerCompat.from(ctx).notify(notifId, notif)
        } catch (_: SecurityException) {
        }
    }
}
