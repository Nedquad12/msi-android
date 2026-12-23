package com.membahassahamindonesia.android

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.webkit.CookieManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.google.firebase.FirebaseApp
import com.google.firebase.messaging.FirebaseMessaging
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread

/**
 * Pengelola channel notifikasi OS Android & sinkronisasi token FCM ke server VIP MSI.
 */
object NotificationHelper {
    const val CHANNEL_SIGNALS = "msi_signals"
    const val CHANNEL_PRICE_ALERTS = "msi_price_alerts"
    const val EXTRA_OPEN_URL = "msi_open_url"

    private const val VIP_ORIGIN = "https://vip.membahassahamindonesia.com"
    private const val REGISTER_URL = "$VIP_ORIGIN/api/push/register"
    private const val PREFS_NAME = "msi_fcm_prefs"
    private const val KEY_LAST_TOKEN = "last_sent_token"
    private const val KEY_LAST_COOKIE = "last_sent_cookie"

    fun ensureChannels(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

        val sigChannel = NotificationChannel(
            CHANNEL_SIGNALS,
            "Signal AI (Entry, TP & CL)",
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "Notifikasi real-time Signal AI saat entry baru, Take Profit (TP), dan Cut Loss (CL)."
        }

        val alertChannel = NotificationChannel(
            CHANNEL_PRICE_ALERTS,
            "Price & % Change Alert",
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "Notifikasi saat target harga atau persentase perubahan harian asset tercapai."
        }

        nm.createNotificationChannel(sigChannel)
        nm.createNotificationChannel(alertChannel)
    }

    fun canPostNotifications(context: Context): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) return false
        }
        return NotificationManagerCompat.from(context).areNotificationsEnabled()
    }

    fun show(
        context: Context,
        title: String,
        body: String,
        url: String = "/signal",
        channelId: String = CHANNEL_SIGNALS,
        tag: String = ""
    ) {
        if (!canPostNotifications(context)) return
        ensureChannels(context)

        val resolvedChannel = when (channelId) {
            CHANNEL_PRICE_ALERTS -> CHANNEL_PRICE_ALERTS
            else -> CHANNEL_SIGNALS
        }
        val targetUrl = when {
            url.startsWith("https://") -> url
            url.startsWith("/") -> "$VIP_ORIGIN$url"
            else -> "$VIP_ORIGIN/signal"
        }

        val openIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_OPEN_URL, targetUrl)
        }
        val reqCode = (if (tag.isNotBlank()) tag else "$title|$body").hashCode() and 0x7FFFFFFF
        val pi = PendingIntent.getActivity(
            context,
            reqCode,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notif = NotificationCompat.Builder(context, resolvedChannel)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(title.ifBlank { "MSI" })
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setAutoCancel(true)
            .setContentIntent(pi)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setDefaults(NotificationCompat.DEFAULT_ALL)
            .build()

        try {
            NotificationManagerCompat.from(context).notify(reqCode, notif)
        } catch (_: SecurityException) {
            // Izin notifikasi dicabut user
        }
    }

    fun syncCurrentFcmToken(context: Context) {
        try {
            if (FirebaseApp.getApps(context).isEmpty()) return
            FirebaseMessaging.getInstance().token.addOnSuccessListener { token ->
                if (!token.isNullOrBlank()) {
                    registerFcmToken(context.applicationContext, token)
                }
            }
        } catch (_: Exception) {
            // Abaikan bila google-services.json belum dikonfigurasi
        }
    }

    fun registerFcmToken(context: Context, token: String) {
        if (token.isBlank()) return
        val cookies = try {
            CookieManager.getInstance().getCookie(VIP_ORIGIN)
        } catch (_: Exception) {
            null
        }
        if (cookies.isNullOrBlank() || !cookies.contains("msi_vip_sid=")) return

        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val cookieHash = cookies.hashCode().toString()
        if (prefs.getString(KEY_LAST_TOKEN, "") == token && prefs.getString(KEY_LAST_COOKIE, "") == cookieHash) {
            return
        }

        thread(isDaemon = true) {
            var conn: HttpURLConnection? = null
            try {
                val payload = JSONObject().apply {
                    put("token", token)
                    put("platform", "android")
                }.toString()
                conn = (URL(REGISTER_URL).openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = 8000
                    readTimeout = 8000
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json")
                    setRequestProperty("Cookie", cookies)
                }
                conn.outputStream.use { it.write(payload.toByteArray(Charsets.UTF_8)) }
                if (conn.responseCode in 200..299) {
                    prefs.edit()
                        .putString(KEY_LAST_TOKEN, token)
                        .putString(KEY_LAST_COOKIE, cookieHash)
                        .apply()
                }
            } catch (_: Exception) {
                // Coba lagi di sesi berikutnya
            } finally {
                conn?.disconnect()
            }
        }
    }
}
