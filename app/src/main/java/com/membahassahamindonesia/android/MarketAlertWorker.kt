package com.membahassahamindonesia.android

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.math.ceil
import kotlin.math.floor

/**
 * Worker notifikasi pergerakan Indeks (IHSG, IHSC, ASX200, FTSE, DAX, CAC, SPY, QQQ, HSI), BTC, dan XAU.
 *
 * Aturan notifikasi per hari (WIB):
 * - Pemicu awal: naik >= +1% atau turun <= -2%.
 * - Setelah pernah memicu, notifikasi berikutnya dikirim tiap kelipatan 1% baru
 *   (misal setelah +1%, tunggu >= +2% atau turun <= -1%; setelah -2%, tunggu <= -3% atau naik >= +1%).
 * - Tidak memakai Firebase / pelacak pihak ketiga; hanya membaca JSON resmi dari vip.membahassahamindonesia.com.
 */
class MarketAlertWorker(
    appContext: Context,
    params: WorkerParameters
) : Worker(appContext, params) {

    companion object {
        private const val ALERTS_URL = "https://vip.membahassahamindonesia.com/api/public/market-alerts"
        private const val PREFS_NAME = "msi_market_alerts"
        private const val KEY_DATE = "last_date"
        private const val CHANNEL_ID = "msi_market_alerts"
        private const val PERIODIC_WORK_NAME = "msi_market_alerts_periodic"
        private const val IMMEDIATE_WORK_NAME = "msi_market_alerts_now"

        fun ensureChannel(context: Context) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                val channel = NotificationChannel(
                    CHANNEL_ID,
                    "Pergerakan Indeks, BTC & XAU",
                    NotificationManager.IMPORTANCE_DEFAULT
                ).apply {
                    description = "Notifikasi saat indeks, BTC, atau XAU naik >= 1% / turun <= -2% dan tiap kelipatan 1%."
                }
                nm.createNotificationChannel(channel)
            }
        }

        fun schedule(context: Context) {
            ensureChannel(context)
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()

            val periodic = PeriodicWorkRequestBuilder<MarketAlertWorker>(15, TimeUnit.MINUTES)
                .setConstraints(constraints)
                .build()

            val wm = WorkManager.getInstance(context)
            wm.enqueueUniquePeriodicWork(
                PERIODIC_WORK_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                periodic
            )

            // Cek sekali segera saat aplikasi dibuka
            val now = OneTimeWorkRequestBuilder<MarketAlertWorker>()
                .setConstraints(constraints)
                .build()
            wm.enqueueUniqueWork(IMMEDIATE_WORK_NAME, ExistingWorkPolicy.REPLACE, now)
        }
    }

    override fun doWork(): Result {
        if (!canPostNotifications()) return Result.success()

        val body = fetchJson() ?: return Result.retry()
        val root = try {
            JSONObject(body)
        } catch (_: Exception) {
            return Result.success()
        }

        val date = root.optString("date", "").trim()
        val items = root.optJSONArray("items") ?: return Result.success()
        if (items.length() == 0) return Result.success()

        val prefs = applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val editor = prefs.edit()

        // Reset level notifikasi setiap ganti hari (WIB)
        val savedDate = prefs.getString(KEY_DATE, "")
        if (date.isNotEmpty() && date != savedDate) {
            editor.clear()
            editor.putString(KEY_DATE, date)
            editor.apply()
        }

        val currentPrefs = applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val updates = currentPrefs.edit()
        var changed = false

        for (i in 0 until items.length()) {
            val obj = items.optJSONObject(i) ?: continue
            val symbol = obj.optString("symbol", "").uppercase(Locale.US).trim()
            val name = obj.optString("name", symbol).trim()
            val price = obj.optDouble("price", Double.NaN)
            val pct = obj.optDouble("changePct", Double.NaN)
            if (symbol.isEmpty() || price.isNaN() || pct.isNaN()) continue

            val key = "level_$symbol"
            val last = currentPrefs.getInt(key, 0)
            val upStep = floor(pct).toInt()
            val downStep = ceil(pct).toInt()

            val newLevel: Int? = when {
                // Pemicu awal hari ini: naik >= +1% atau turun <= -2%
                last == 0 && pct >= 1.0 -> upStep
                last == 0 && pct <= -2.0 -> downStep
                // Sudah pernah notif: naik per +1% atau turun per -1% (lewati 0%)
                last != 0 && pct >= 1.0 && upStep > last -> upStep
                last != 0 && pct <= -1.0 && downStep < last -> downStep
                else -> null
            }

            if (newLevel != null) {
                updates.putInt(key, newLevel)
                changed = true
                sendNotification(symbol, name, price, pct)
            }
        }

        if (changed) updates.apply()
        return Result.success()
    }

    private fun canPostNotifications(): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                applicationContext,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) return false
        }
        return NotificationManagerCompat.from(applicationContext).areNotificationsEnabled()
    }

    private fun fetchJson(): String? {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(ALERTS_URL).openConnection() as HttpURLConnection).apply {
                connectTimeout = 8000
                readTimeout = 8000
                useCaches = false
                setRequestProperty("Accept", "application/json")
            }
            if (conn.responseCode != 200) return null
            conn.inputStream.bufferedReader().use { it.readText() }
        } catch (_: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }

    private fun sendNotification(symbol: String, name: String, price: Double, pct: Double) {
        ensureChannel(applicationContext)

        val openIntent = Intent(applicationContext, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pi = PendingIntent.getActivity(
            applicationContext,
            symbol.hashCode(),
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val dir = if (pct >= 0) "Naik" else "Turun"
        val sign = if (pct > 0) "+" else ""
        val pctStr = "$sign${String.format(Locale.US, "%.2f", pct)}%"
        val priceStr = formatPrice(price)

        val title = "$name $dir $pctStr"
        val text = "Harga: $priceStr • Tap untuk buka MSI"

        val notif = NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(title)
            .setContentText(text)
            .setAutoCancel(true)
            .setContentIntent(pi)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .build()

        try {
            NotificationManagerCompat.from(applicationContext)
                .notify(symbol.hashCode() and 0x7FFFFFFF, notif)
        } catch (_: SecurityException) {
            // Izin notifikasi dicabut user
        }
    }

    private fun formatPrice(v: Double): String {
        val sym = DecimalFormatSymbols(Locale.US)
        val pattern = if (v >= 100) "#,##0.##" else "#,##0.####"
        return DecimalFormat(pattern, sym).format(v)
    }
}
